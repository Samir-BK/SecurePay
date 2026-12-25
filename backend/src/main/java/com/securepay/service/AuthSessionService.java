package com.securepay.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.securepay.config.AuthSessionProperties;
import com.securepay.dto.response.AuthResponse;
import com.securepay.dto.response.UserResponse;
import com.securepay.enums.UserStatus;
import com.securepay.exception.AuthSessionException;
import com.securepay.mapper.UserMapper;
import com.securepay.repository.AuthSessionRepository;
import com.securepay.repository.UserRepository;
import com.securepay.security.JwtService;

@Service
public class AuthSessionService {

    public record Issued(AuthResponse auth, String refreshToken, long maxAge) {
        @Override
        public String toString() {
            return "Issued[redacted]";
        }
    }

    private final AuthSessionRepository sessions;
    private final UserRepository users;
    private final JwtService jwt;
    private final AuthSessionProperties properties;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();

    public AuthSessionService(AuthSessionRepository sessions, UserRepository users, JwtService jwt,
            AuthSessionProperties properties, PlatformTransactionManager transactions) {
        this.sessions = sessions;
        this.users = users;
        this.jwt = jwt;
        this.properties = properties;
        tx = new TransactionTemplate(transactions);
        tx.setTimeout(10);
    }

    public Issued login(UserResponse authenticated, String oldToken) {
        return tx.execute(status -> {
            var user = users.findById(authenticated.id()).orElseThrow(AuthSessionException::new);
            if (user.getStatus() != UserStatus.ACTIVE || user.getRole() != authenticated.role()) {
                throw new AuthSessionException();
            }
            var previous = find(oldToken);
            if (previous != null) {
                sessions.lock(previous.sessionId()).ifPresent(s -> sessions.revoke(s.id()));
            }
            var session = sessions.create(user.getId(), user.getRole(),
                    properties.absoluteTtl().toSeconds(), properties.idleTtl().toSeconds());
            return issue(UserMapper.toResponse(user), session);
        });
    }

    public Issued refresh(String raw, UUID expectedSession) {
        // Return denials so reuse/expiry revocation commits before the controller receives 401.
        Issued result = tx.execute(status -> {
            var token = find(raw);
            if (token == null || (expectedSession != null && !expectedSession.equals(token.sessionId()))) {
                return null;
            }
            var session = sessions.lock(token.sessionId()).orElse(null);
            if (session == null) {
                return null;
            }
            var current = users.findById(session.userId()).orElse(null);
            // Re-read after the session lock: another refresh may have consumed this hash.
            var lockedToken = find(raw);
            if (!session.active() || current == null || current.getStatus() != UserStatus.ACTIVE
                    || current.getRole() != session.role() || lockedToken == null || lockedToken.consumed()) {
                sessions.revoke(session.id());
                return null;
            }
            if (!sessions.consume(hash(raw))) {
                sessions.revoke(session.id());
                return null;
            }
            sessions.renew(session.id(), properties.idleTtl().toSeconds());
            return issue(UserMapper.toResponse(current), sessions.lock(session.id()).orElseThrow());
        });
        if (result == null) {
            throw new AuthSessionException();
        }
        return result;
    }

    public void logout(String raw, UUID expectedSession) {
        Boolean matched = tx.execute(status -> {
            var token = find(raw);
            if (token == null) {
                return expectedSession == null;
            }
            if (expectedSession != null && !expectedSession.equals(token.sessionId())) {
                return false;
            }
            sessions.lock(token.sessionId()).ifPresent(s -> sessions.revoke(s.id()));
            return true;
        });
        if (!Boolean.TRUE.equals(matched)) {
            throw new AuthSessionException();
        }
    }

    private AuthSessionRepository.Refresh find(String token) {
        return token != null && token.matches("[A-Za-z0-9_-]{43}")
                ? sessions.refresh(hash(token)).orElse(null) : null;
    }

    private Issued issue(UserResponse user, AuthSessionRepository.Session session) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.addRefresh(session.id(), hash(refresh));
        long lifetime = Math.min(jwt.getExpirationSeconds(),
                Duration.between(Instant.now(), session.expiresAt()).toSeconds());
        if (lifetime < 1) {
            throw new AuthSessionException();
        }
        var response = new AuthResponse(jwt.generateToken(user, session.id(), lifetime), "Bearer", lifetime, user);
        return new Issued(response, refresh, Duration.between(Instant.now(), session.expiresAt()).toSeconds());
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("Required digest unavailable");
        }
    }
}

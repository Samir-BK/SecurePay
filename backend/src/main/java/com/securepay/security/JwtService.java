package com.securepay.security;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import com.securepay.dto.response.UserResponse;

@Service
public class JwtService {

    private final JwtEncoder jwtEncoder;
    private final long expirationSeconds;
    private final String issuer;
    private final String audience;

    public JwtService(
            JwtEncoder jwtEncoder,
            @Value("${securepay.jwt.expiration-seconds}")
            long expirationSeconds,
            @Value("${securepay.jwt.issuer}") String issuer,
            @Value("${securepay.jwt.audience}") String audience) {

        if (expirationSeconds <= 0 || expirationSeconds > 900) {
            throw new IllegalArgumentException(
                    "JWT expiration must be between 1 and 900 seconds"
            );
        }

        this.jwtEncoder = jwtEncoder;
        this.expirationSeconds = expirationSeconds;
        this.issuer = issuer;
        this.audience = audience;
    }

    public String generateToken(UserResponse user, UUID sessionId) {
        return generateToken(user, sessionId, expirationSeconds);
    }

    public String generateToken(UserResponse user, UUID sessionId, long lifetime) {
        if (sessionId == null || lifetime <= 0 || lifetime > expirationSeconds) {
            throw new IllegalArgumentException("Invalid session token lifetime");
        }

        Instant now = Instant.now();

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(user.id().toString())
                .audience(List.of(audience))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(lifetime))
                .id(UUID.randomUUID().toString())
                .claim("role", user.role().name())
                .claim("sid", sessionId.toString())
                .build();

        JwsHeader header = JwsHeader
                .with(MacAlgorithm.HS256)
                .type("JWT")
                .build();

        return jwtEncoder.encode(
                JwtEncoderParameters.from(header, claims)
        ).getTokenValue();
    }

    public long getExpirationSeconds() {
        return expirationSeconds;
    }
}
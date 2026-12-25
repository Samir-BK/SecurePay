package com.securepay.security;

import java.util.List;
import java.util.UUID;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import com.securepay.entity.User;
import com.securepay.enums.UserStatus;
import com.securepay.repository.UserRepository;
import com.securepay.repository.AuthSessionRepository;

@Component
public class SecurePayJwtAuthenticationConverter
        implements Converter<Jwt, AbstractAuthenticationToken> {

    private final UserRepository userRepository;
    private final AuthSessionRepository sessions;

    public SecurePayJwtAuthenticationConverter(
            UserRepository userRepository, AuthSessionRepository sessions) {
        this.sessions=sessions;

        this.userRepository = userRepository;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {

        UUID userId;

        try {
            userId = UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException ex) {
            throw invalidToken();
        }

        User user = userRepository.findById(userId)
                .orElseThrow(this::invalidToken);

        if (user.getStatus() != UserStatus.ACTIVE) {
            throw invalidToken();
        }

        if (!user.getRole().name().equals(
                jwt.getClaimAsString("role"))) {

            throw invalidToken();
        }

        UUID session;
        try { session=UUID.fromString(jwt.getClaimAsString("sid")); }
        catch(RuntimeException invalid) { throw invalidToken(); }
        if(!sessions.active(session,userId,user.getRole().name())) throw invalidToken();

        SimpleGrantedAuthority authority =
                new SimpleGrantedAuthority(
                        "ROLE_" + user.getRole().name()
                );

        return new JwtAuthenticationToken(
                jwt,
                List.of(authority),
                userId.toString()
        );
    }

    private OAuth2AuthenticationException invalidToken() {

        return new OAuth2AuthenticationException(
                new OAuth2Error(
                        "invalid_token",
                        "Invalid or inactive user",
                        null
                )
        );
    }
}
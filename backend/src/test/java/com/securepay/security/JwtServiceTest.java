package com.securepay.security;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;

import com.securepay.config.JwtConfig;
import com.securepay.dto.response.UserResponse;
import com.securepay.enums.Role;
import com.securepay.enums.UserStatus;

class JwtServiceTest {

    private JwtConfig jwtConfig;
    private JwtEncoder jwtEncoder;
    private JwtDecoder jwtDecoder;
    private JwtService jwtService;
    private UserResponse user;

    private static final String ISSUER = "securepay";
    private static final String AUDIENCE = "securepay-api";
    private static final long EXPIRATION = 900;

    @BeforeEach
    void setUp() {

        jwtConfig = new JwtConfig();

        SecretKey secretKey = generateSecretKey();

        jwtEncoder = jwtConfig.jwtEncoder(secretKey);

        jwtDecoder = jwtConfig.jwtDecoder(
                secretKey,
                ISSUER,
                AUDIENCE
        );

        jwtService = new JwtService(
                jwtEncoder,
                EXPIRATION,
                ISSUER,
                AUDIENCE
        );

        user = new UserResponse(
                UUID.randomUUID(),
                "Samir",
                "BK",
                "samir@example.com",
                Role.CUSTOMER,
                UserStatus.ACTIVE,
                Instant.now()
        );
    }

    @Test
    void shouldGenerateValidToken() {

        String token = jwtService.generateToken(user,UUID.randomUUID());

        assertNotNull(token);
        assertEquals(3, token.split("\\.").length);

        assertDoesNotThrow(() -> jwtDecoder.decode(token));
    }

    @Test
    void shouldContainCorrectUserIdentity() {

        Jwt jwt = jwtDecoder.decode(
                jwtService.generateToken(user,UUID.randomUUID())
        );

        assertEquals(user.id().toString(), jwt.getSubject());
    }

    @Test
    void shouldContainCorrectRole() {

        Jwt jwt = jwtDecoder.decode(
                jwtService.generateToken(user,UUID.randomUUID())
        );

        assertEquals("CUSTOMER", jwt.getClaimAsString("role"));
    }

    @Test
    void shouldHaveCorrectExpiration() {

        Jwt jwt = jwtDecoder.decode(
                jwtService.generateToken(user,UUID.randomUUID())
        );

        assertNotNull(jwt.getIssuedAt());
        assertNotNull(jwt.getExpiresAt());

        assertEquals(
                EXPIRATION,
                jwt.getExpiresAt().getEpochSecond()
                        - jwt.getIssuedAt().getEpochSecond()
        );
    }

    @Test
    void shouldGenerateUniqueTokenIdentifiers() {

        Jwt first = jwtDecoder.decode(
                jwtService.generateToken(user,UUID.randomUUID())
        );

        Jwt second = jwtDecoder.decode(
                jwtService.generateToken(user,UUID.randomUUID())
        );

        assertNotNull(first.getId());
        assertNotNull(second.getId());
        assertNotEquals(first.getId(), second.getId());
    }

    @Test
    void shouldRejectExpiredToken() {

        Instant now = Instant.now();

        String token = createToken(
                jwtEncoder,
                ISSUER,
                AUDIENCE,
                now.minusSeconds(1800),
                now.minusSeconds(300)
        );

        assertThrows(
                JwtException.class,
                () -> jwtDecoder.decode(token)
        );
    }

    @Test
    void shouldRejectTamperedSignature() {

        String token = jwtService.generateToken(user,UUID.randomUUID());

        String[] parts = token.split("\\.");

        String signature = parts[2];

        char replacement =
                signature.charAt(0) == 'A' ? 'B' : 'A';

        String tamperedToken =
                parts[0] + "." + parts[1] + "."
                        + replacement + signature.substring(1);

        assertThrows(
                JwtException.class,
                () -> jwtDecoder.decode(tamperedToken)
        );
    }

    @Test
    void shouldRejectIncorrectSigningKey() {

        JwtEncoder incorrectEncoder =
                jwtConfig.jwtEncoder(generateSecretKey());

        Instant now = Instant.now();

        String token = createToken(
                incorrectEncoder,
                ISSUER,
                AUDIENCE,
                now,
                now.plusSeconds(EXPIRATION)
        );

        assertThrows(
                JwtException.class,
                () -> jwtDecoder.decode(token)
        );
    }

    @Test
    void shouldRejectIncorrectIssuer() {

        Instant now = Instant.now();

        String token = createToken(
                jwtEncoder,
                "untrusted-issuer",
                AUDIENCE,
                now,
                now.plusSeconds(EXPIRATION)
        );

        assertThrows(
                JwtException.class,
                () -> jwtDecoder.decode(token)
        );
    }

    @Test
    void shouldRejectIncorrectAudience() {

        Instant now = Instant.now();

        String token = createToken(
                jwtEncoder,
                ISSUER,
                "another-api",
                now,
                now.plusSeconds(EXPIRATION)
        );

        assertThrows(
                JwtException.class,
                () -> jwtDecoder.decode(token)
        );
    }

    @Test
    void shouldRejectMissingExpiration() {

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(user.id().toString())
                .audience(List.of(AUDIENCE))
                .issuedAt(Instant.now())
                .id(UUID.randomUUID().toString())
                .claim("sid",UUID.randomUUID().toString())
                .claim("role", "CUSTOMER")
                .build();

        String token = encodeToken(jwtEncoder, claims);

        assertThrows(
                JwtException.class,
                () -> jwtDecoder.decode(token)
        );
    }

    @Test
    void shouldRejectMissingSubject() {

        Instant now = Instant.now();

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .audience(List.of(AUDIENCE))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(EXPIRATION))
                .id(UUID.randomUUID().toString())
                .claim("sid",UUID.randomUUID().toString())
                .claim("role", "CUSTOMER")
                .build();

        String token = encodeToken(jwtEncoder, claims);

        assertThrows(
                JwtException.class,
                () -> jwtDecoder.decode(token)
        );
    }

    private SecretKey generateSecretKey() {

        byte[] key = new byte[32];

        new SecureRandom().nextBytes(key);

        return new SecretKeySpec(key, "HmacSHA256");
    }

    private String createToken(
            JwtEncoder encoder,
            String issuer,
            String audience,
            Instant issuedAt,
            Instant expiresAt) {

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(user.id().toString())
                .audience(List.of(audience))
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim("sid",UUID.randomUUID().toString())
                .claim("role", "CUSTOMER")
                .build();

        return encodeToken(encoder, claims);
    }

    @Test
    void shouldRejectLegacyJwtWithoutSessionIdentity() {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(ISSUER).audience(List.of(AUDIENCE))
                .subject(user.id().toString()).issuedAt(now).expiresAt(now.plusSeconds(60))
                .id(UUID.randomUUID().toString()).claim("role", "CUSTOMER").build();
        String legacy = encodeToken(jwtEncoder, claims);
        assertThrows(JwtException.class, () -> jwtDecoder.decode(legacy));
    }

    private String encodeToken(
            JwtEncoder encoder,
            JwtClaimsSet claims) {

        JwsHeader header = JwsHeader
                .with(MacAlgorithm.HS256)
                .type("JWT")
                .build();

        return encoder.encode(
                JwtEncoderParameters.from(header, claims)
        ).getTokenValue();
    }
}
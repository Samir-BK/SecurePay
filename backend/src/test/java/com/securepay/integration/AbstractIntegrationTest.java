package com.securepay.integration;

import java.security.SecureRandom;
import java.util.Base64;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class AbstractIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres =
            new PostgreSQLContainer("postgres:17")
                    .withDatabaseName("securepay_test")
                    .withUsername("test_user")
                    .withPassword("test_password");

    private static final String JWT_SECRET = generateJwtSecret();

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {

        // Financial tests never provision/connect to a developer's Kafka broker.
        registry.add("securepay.api.auth-per-minute", () -> 100000);
        registry.add("securepay.api.requests-per-minute", () -> 100000);
        registry.add("securepay.api.sensitive-per-minute", () -> 100000);
        registry.add("securepay.kafka.enabled", () -> false);
        registry.add("spring.kafka.admin.auto-create", () -> false);
        registry.add("securepay.outbox.publisher.enabled", () -> false);
        registry.add("securepay.fraud.consumer.enabled",() -> false);
        registry.add("securepay.transfers.async-enabled", () -> false);
        registry.add("securepay.jwt.secret", () -> JWT_SECRET);
        registry.add("securepay.jwt.expiration-seconds", () -> 900);
        registry.add("securepay.jwt.issuer", () -> "securepay");
        registry.add("securepay.jwt.audience", () -> "securepay-api");
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.securepay.service.AuthSessionService authSessions;

    /** Test-only fixture: mint through the actual persisted-session authority, never bypass validation. */
    protected String sessionToken(com.securepay.entity.User user) {
        return authSessions.login(com.securepay.mapper.UserMapper.toResponse(user),null).auth().accessToken();
    }

    private static String generateJwtSecret() {

        byte[] key = new byte[32];

        new SecureRandom().nextBytes(key);

        return Base64.getEncoder().encodeToString(key);
    }
}

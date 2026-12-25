package com.securepay.config;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class AuthSessionPropertiesTest {
    private AuthSessionProperties properties(boolean secure, String origin) {
        return new AuthSessionProperties(Duration.ofDays(7), Duration.ofDays(1), secure, origin);
    }

    @Test void secureCookiesAndExactHttpsOriginAreAccepted() {
        assertTrue(properties(true, "https://securepay.example").secureCookie());
    }

    @Test void insecureCookiesAreRestrictedToExplicitLoopbackOrigins() {
        properties(false, "http://localhost:5173,http://127.0.0.1:5173");
        assertThrows(IllegalArgumentException.class, () -> properties(false, "https://securepay.example"));
        assertThrows(IllegalArgumentException.class, () -> properties(true, "http://securepay.example"));
    }

    @Test void wildcardOriginsAndCredentialOrPathBearingOriginsAreRejected() {
        for (String origin : new String[]{"*", "null", "https://user@example.test", "https://example.test/", "https://example.test?x=1"}) {
            assertThrows(IllegalArgumentException.class, () -> properties(true, origin));
        }
    }

    @Test void sessionLifetimesMustBePositiveBoundedAndOrdered() {
        assertThrows(IllegalArgumentException.class, () -> new AuthSessionProperties(Duration.ZERO, Duration.ZERO, true, "https://example.test"));
        assertThrows(IllegalArgumentException.class, () -> new AuthSessionProperties(Duration.ofDays(31), Duration.ofDays(1), true, "https://example.test"));
        assertThrows(IllegalArgumentException.class, () -> new AuthSessionProperties(Duration.ofDays(1), Duration.ofDays(2), true, "https://example.test"));
    }
    @Test void documentedLifetimeEnvironmentVariablesOverrideTheApplicationDefaults() throws Exception {
        var settings = org.springframework.core.io.support.PropertiesLoaderUtils.loadAllProperties("application.properties");
        var environment = new org.springframework.mock.env.MockEnvironment()
                .withProperty("AUTH_SESSION_ABSOLUTE_TTL", "P2D")
                .withProperty("AUTH_SESSION_IDLE_TTL", "PT6H")
                .withProperty("absolute", settings.getProperty("securepay.sessions.absolute-ttl"))
                .withProperty("idle", settings.getProperty("securepay.sessions.idle-ttl"));
        org.junit.jupiter.api.Assertions.assertEquals("P2D", environment.getProperty("absolute"));
        org.junit.jupiter.api.Assertions.assertEquals("PT6H", environment.getProperty("idle"));
    }

}

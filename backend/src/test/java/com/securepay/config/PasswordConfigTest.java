package com.securepay.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class PasswordConfigTest {

    private final PasswordEncoder passwordEncoder =
            new PasswordConfig().passwordEncoder();

    @Test
    void shouldHashPassword() {

        String password = "SecurePay@12345";
        String hash = passwordEncoder.encode(password);

        assertNotEquals(password, hash);
        assertTrue(passwordEncoder.matches(password, hash));
    }

    @Test
    void shouldRejectIncorrectPassword() {

        String hash = passwordEncoder.encode("SecurePay@12345");

        assertFalse(passwordEncoder.matches("WrongPassword", hash));
    }

    @Test
    void shouldGenerateDifferentHashesForSamePassword() {

        String password = "SecurePay@12345";

        String firstHash = passwordEncoder.encode(password);
        String secondHash = passwordEncoder.encode(password);

        assertNotEquals(firstHash, secondHash);
        assertTrue(passwordEncoder.matches(password, firstHash));
        assertTrue(passwordEncoder.matches(password, secondHash));
    }
}
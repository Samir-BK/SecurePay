package com.securepay.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.UUID;
import com.securepay.entity.LedgerMoney;

record FundingRequest(UUID destination, BigDecimal amount, String key) {
    FundingRequest {
        Objects.requireNonNull(destination, "Destination account is required");
        amount = LedgerMoney.positive(amount);
        if (key == null || key.isBlank() || key.length() > 128) {
            throw new IllegalArgumentException("A nonblank idempotency key of at most 128 characters is required");
        }
    }

    byte[] hash(UUID actorId) {
        String canonical = "SIMULATED_FUNDING\n" + actorId + "\n" + destination + "\n" + amount.toPlainString() + "\nEUR";
        try {
            return MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}

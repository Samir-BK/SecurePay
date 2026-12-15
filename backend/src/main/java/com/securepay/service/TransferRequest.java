package com.securepay.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.UUID;
import com.securepay.entity.LedgerMoney;

record TransferRequest(UUID source, UUID destination, BigDecimal amount, String key) {
    TransferRequest {
        Objects.requireNonNull(source, "Source account is required");
        Objects.requireNonNull(destination, "Destination account is required");
        if (source.equals(destination)) throw new IllegalArgumentException("Transfer accounts must be distinct");
        amount = LedgerMoney.positive(amount);
        if (key == null || key.isBlank() || key.length() > 128) {
            throw new IllegalArgumentException("A nonblank idempotency key of at most 128 characters is required");
        }
    }

    byte[] hash(UUID actorId) {
        String canonical = "TRANSFER\n" + actorId + "\n" + source + "\n" + destination + "\n" + amount.toPlainString() + "\nEUR";
        try {
            return MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}

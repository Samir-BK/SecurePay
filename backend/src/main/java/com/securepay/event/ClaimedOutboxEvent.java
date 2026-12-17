package com.securepay.event;

import java.util.UUID;
import java.time.Instant;

/** A delivery snapshot, not an instruction to execute a payment. */
public record ClaimedOutboxEvent(UUID id, UUID paymentId, UUID token, String topic,
        byte[] bytes, byte[] sha256, int attempts, boolean diagnostic, Instant createdAt) {
    public ClaimedOutboxEvent {
        bytes = bytes.clone();
        sha256 = sha256.clone();
    }
    @Override public byte[] bytes() { return bytes.clone(); }
    @Override public byte[] sha256() { return sha256.clone(); }
}

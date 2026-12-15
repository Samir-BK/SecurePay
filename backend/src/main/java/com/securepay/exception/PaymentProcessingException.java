package com.securepay.exception;

import java.util.UUID;

public class PaymentProcessingException extends RuntimeException {
    private final UUID paymentId;
    private final boolean created;

    public PaymentProcessingException(UUID paymentId, boolean created, Throwable cause) {
        super("Payment processing is unavailable; retry the same request with the same Idempotency-Key", cause);
        this.paymentId = paymentId;
        this.created = created;
    }

    public UUID getPaymentId() { return paymentId; }
    public boolean isCreated() { return created; }
}

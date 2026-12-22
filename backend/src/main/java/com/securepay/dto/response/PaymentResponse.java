package com.securepay.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import com.securepay.enums.PaymentStatus;
import com.securepay.enums.PaymentType;
import com.securepay.enums.PaymentLifecycleStatus;

public record PaymentResponse(UUID id, PaymentType type, UUID sourceAccountId, UUID destinationAccountId,
        BigDecimal amount, String currency, PaymentStatus status, String failureCode,
        Instant createdAt, Instant completedAt, PaymentLifecycleStatus lifecycleStatus) {
    /** Keep existing Java producers source-compatible; response queries enrich pending review state. */
    public PaymentResponse(UUID id, PaymentType type, UUID sourceAccountId, UUID destinationAccountId,
            BigDecimal amount, String currency, PaymentStatus status, String failureCode,
            Instant createdAt, Instant completedAt) {
        this(id, type, sourceAccountId, destinationAccountId, amount, currency, status, failureCode,
                createdAt, completedAt, PaymentLifecycleStatus.from(status, false));
    }
}

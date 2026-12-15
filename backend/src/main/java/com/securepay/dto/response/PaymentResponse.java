package com.securepay.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import com.securepay.enums.PaymentStatus;
import com.securepay.enums.PaymentType;

public record PaymentResponse(UUID id, PaymentType type, UUID sourceAccountId, UUID destinationAccountId,
        BigDecimal amount, String currency, PaymentStatus status, String failureCode,
        Instant createdAt, Instant completedAt) {}

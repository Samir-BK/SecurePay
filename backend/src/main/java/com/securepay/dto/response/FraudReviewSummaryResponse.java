package com.securepay.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import com.securepay.enums.*;

public record FraudReviewSummaryResponse(UUID id, UUID paymentId, UUID assessmentId,
        FraudReviewStatus status, FraudReviewOrigin origin, UUID reviewerId,
        Instant createdAt, Instant decidedAt, BigDecimal amount, String currency,
        PaymentStatus paymentStatus, TransferStage workflowStage, String executionStage) {}

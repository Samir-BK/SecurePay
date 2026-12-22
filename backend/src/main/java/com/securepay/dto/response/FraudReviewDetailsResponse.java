package com.securepay.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import com.securepay.enums.AssessmentOutcome;

public record FraudReviewDetailsResponse(FraudReviewSummaryResponse review, String justification,
        PaymentResponse payment, Assessment assessment, Execution execution) {
    public record Assessment(UUID id, UUID requestEventId, UUID resultEventId, int generation,
            int requestSchemaVersion, String policyVersion, String modelVersion,
            AssessmentOutcome outcome, BigDecimal riskProbability, BigDecimal threshold,
            BigDecimal senderBalanceSnapshot, BigDecimal recipientBalanceSnapshot,
            Instant receivedAt, Instant deadline) {}
    /** Null when no V10 execution intent exists, including historical metadata-only decisions. */
    public record Execution(String stage, int attempts, Instant nextAttemptAt, Instant appliedAt) {}
}

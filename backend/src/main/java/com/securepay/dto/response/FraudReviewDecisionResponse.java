package com.securepay.dto.response;
import java.util.UUID;
import com.securepay.enums.FraudReviewStatus;
import com.securepay.enums.PaymentStatus;
public record FraudReviewDecisionResponse(UUID reviewId,UUID paymentId,FraudReviewStatus status,PaymentStatus paymentStatus,boolean replayed) {}

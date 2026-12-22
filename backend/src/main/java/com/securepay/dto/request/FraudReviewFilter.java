package com.securepay.dto.request;

import java.time.Instant;
import java.util.UUID;
import com.securepay.enums.FraudReviewStatus;

public record FraudReviewFilter(FraudReviewStatus status, UUID paymentId, UUID reviewerId,
        Instant createdFrom, Instant createdTo) {
    public FraudReviewFilter {
        validateDate(createdFrom);validateDate(createdTo);
        if (createdFrom != null && createdTo != null && !createdFrom.isBefore(createdTo))
            throw new IllegalArgumentException("Invalid date range");
    }
    private static void validateDate(Instant value) {
        if (value != null && (value.isBefore(Instant.parse("0001-01-01T00:00:00Z"))
                || !value.isBefore(Instant.parse("+10000-01-01T00:00:00Z"))))
            throw new IllegalArgumentException("Date outside supported range");
    }
}

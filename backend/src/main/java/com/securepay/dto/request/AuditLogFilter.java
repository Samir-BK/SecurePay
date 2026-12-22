package com.securepay.dto.request;

import java.time.Instant;
import java.util.UUID;
import com.securepay.enums.AuditAction;

public record AuditLogFilter(UUID reviewId, UUID paymentId, UUID actorId, AuditAction action,
        Instant recordedFrom, Instant recordedTo) {
    public AuditLogFilter {
        validateDate(recordedFrom);validateDate(recordedTo);
        if (recordedFrom != null && recordedTo != null && !recordedFrom.isBefore(recordedTo))
            throw new IllegalArgumentException("Invalid date range");
    }
    private static void validateDate(Instant value) {
        if (value != null && (value.isBefore(Instant.parse("0001-01-01T00:00:00Z"))
                || !value.isBefore(Instant.parse("+10000-01-01T00:00:00Z"))))
            throw new IllegalArgumentException("Date outside supported range");
    }
}

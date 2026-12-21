package com.securepay.dto.response;

import java.time.Instant;
import java.util.UUID;
import com.securepay.enums.*;

/** Explicit public administration projection: excludes the database role and raw event data. */
public record AuditLogResponse(UUID id, UUID reviewId, UUID paymentId, UUID assessmentId,
        UUID sourceEventId, AuditAction action, AuditActorType actorType, UUID actorId,
        Role actorRole, FraudReviewStatus previousStatus, FraudReviewStatus newStatus,
        String justification, Instant recordedAt) {}

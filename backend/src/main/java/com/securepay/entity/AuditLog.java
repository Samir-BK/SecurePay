package com.securepay.entity;

import java.time.Instant;
import java.util.UUID;
import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;
import com.securepay.enums.*;

/** Canonical append-only history; no arbitrary request payloads or sensitive DTO snapshots. */
@Entity
@Table(name="audit_logs")
@Immutable
public class AuditLog {
    @Id private UUID id;
    @Column(name="review_id",nullable=false,updatable=false) private UUID reviewId;
    @Column(name="payment_id",nullable=false,updatable=false) private UUID paymentId;
    @Column(name="assessment_id",nullable=false,updatable=false) private UUID assessmentId;
    @Column(name="source_event_id",nullable=false,updatable=false) private UUID sourceEventId;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=30,updatable=false) private AuditAction action;
    @Enumerated(EnumType.STRING) @Column(name="actor_type",nullable=false,length=20,updatable=false) private AuditActorType actorType;
    @Column(name="actor_id",updatable=false) private UUID actorId;
    @Enumerated(EnumType.STRING) @Column(name="actor_role",length=20,updatable=false) private Role actorRole;
    @Enumerated(EnumType.STRING) @Column(name="previous_status",length=20,updatable=false) private FraudReviewStatus previousStatus;
    @Enumerated(EnumType.STRING) @Column(name="new_status",nullable=false,length=20,updatable=false) private FraudReviewStatus newStatus;
    @Column(length=2000,updatable=false) private String justification;
    @Column(name="recorded_at",nullable=false,updatable=false) private Instant recordedAt;
    @Column(name="database_role",nullable=false,length=63,updatable=false) private String databaseRole;
    @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="review_id",insertable=false,updatable=false) private FraudReview review;
    @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="actor_id",insertable=false,updatable=false) private User actor;
    protected AuditLog() {}
    public UUID getId() { return id; }
    public UUID getReviewId() { return reviewId; }
    public UUID getPaymentId() { return paymentId; }
    public UUID getAssessmentId() { return assessmentId; }
    public UUID getSourceEventId() { return sourceEventId; }
    public AuditAction getAction() { return action; }
    public AuditActorType getActorType() { return actorType; }
    public UUID getActorId() { return actorId; }
    public Role getActorRole() { return actorRole; }
    public FraudReviewStatus getPreviousStatus() { return previousStatus; }
    public FraudReviewStatus getNewStatus() { return newStatus; }
    public String getJustification() { return justification; }
    public Instant getRecordedAt() { return recordedAt; }
    public String getDatabaseRole() { return databaseRole; }
    public FraudReview getReview() { return review; }
    public User getActor() { return actor; }
}

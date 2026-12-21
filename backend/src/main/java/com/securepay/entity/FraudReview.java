package com.securepay.entity;

import java.time.Instant;
import java.util.UUID;
import jakarta.persistence.*;
import com.securepay.enums.FraudReviewOrigin;
import com.securepay.enums.FraudReviewStatus;

/** DB-created review metadata; final decisions use the guarded FraudReviewService command path. */
@Entity
@Table(name="fraud_reviews")
public class FraudReview {
    @Id private UUID id;
    @Column(name="payment_id",nullable=false,updatable=false) private UUID paymentId;
    @Column(name="assessment_id",nullable=false,updatable=false) private UUID assessmentId;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=20) private FraudReviewStatus status;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=20,updatable=false) private FraudReviewOrigin origin;
    @Column(name="reviewer_id") private UUID reviewerId;
    @Column(length=2000) private String justification;
    @Column(name="decided_at") private Instant decidedAt;
    @Column(name="created_at",nullable=false,updatable=false) private Instant createdAt;
    @Column(name="updated_at",nullable=false) private Instant updatedAt;
    @Version private Long version;
    @OneToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="payment_id",insertable=false,updatable=false) private Payment payment;
    @OneToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="assessment_id",insertable=false,updatable=false) private FraudAssessment assessment;
    @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="reviewer_id",insertable=false,updatable=false) private User reviewer;
    protected FraudReview() {}
    public UUID getId() { return id; }
    public UUID getPaymentId() { return paymentId; }
    public UUID getAssessmentId() { return assessmentId; }
    public FraudReviewStatus getStatus() { return status; }
    public FraudReviewOrigin getOrigin() { return origin; }
    public UUID getReviewerId() { return reviewerId; }
    public String getJustification() { return justification; }
    public Instant getDecidedAt() { return decidedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
    public Payment getPayment() { return payment; }
    public FraudAssessment getAssessment() { return assessment; }
    public User getReviewer() { return reviewer; }
}

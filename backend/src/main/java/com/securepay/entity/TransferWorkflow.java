package com.securepay.entity;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.UUID;
import jakarta.persistence.*;

@Entity
@Table(name="transfer_workflows")
public class TransferWorkflow {
    @Id
    @Column(name="payment_id")
    private UUID paymentId;
    @Column(name="current_assessment_id")
    private UUID currentAssessmentId;
    @Column(name="generation")
    private int generation;
    @Enumerated(EnumType.STRING)
    @Column(name="stage")
    private com.securepay.enums.TransferStage stage;
    @Column(name="policy_version")
    private String policyVersion;
    @Column(name="model_version")
    private String modelVersion;
    @Column(name="model_digest")
    private byte[] modelDigest;
    @Column(name="request_hash")
    private byte[] requestHash;
    @Column(name="accepted_payment_version")
    private long acceptedPaymentVersion;
    @Column(name="assessment_deadline")
    private Instant assessmentDeadline;
    @Column(name="applied_assessment_id")
    private UUID appliedAssessmentId;
    @Column(name="retry_count")
    private int retryCount;
    @Column(name="next_attempt_at")
    private Instant nextAttemptAt;
    @Column(name="last_error_code")
    private String lastErrorCode;
    @Column(name="created_at")
    private Instant createdAt;
    @Column(name="updated_at")
    private Instant updatedAt;
    @Version
    @Column(name="version")
    private Long version;
    protected TransferWorkflow() {}
    public UUID getPaymentId() { return paymentId; }
    public UUID getCurrentAssessmentId() { return currentAssessmentId; }
    public int getGeneration() { return generation; }
    public com.securepay.enums.TransferStage getStage() { return stage; }
    public String getPolicyVersion() { return policyVersion; }
    public String getModelVersion() { return modelVersion; }
    public byte[] getModelDigest() { return modelDigest==null ? null : modelDigest.clone(); }
    public byte[] getRequestHash() { return requestHash==null ? null : requestHash.clone(); }
    public long getAcceptedPaymentVersion() { return acceptedPaymentVersion; }
    public Instant getAssessmentDeadline() { return assessmentDeadline; }
    public UUID getAppliedAssessmentId() { return appliedAssessmentId; }
    public int getRetryCount() { return retryCount; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public String getLastErrorCode() { return lastErrorCode; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name="payment_id",insertable=false,updatable=false)
    private Payment payment;
    public Payment getPayment() { return payment; }
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name="current_assessment_id",insertable=false,updatable=false)
    private FraudAssessment currentAssessment;
    public FraudAssessment getCurrentAssessment() { return currentAssessment; }
}

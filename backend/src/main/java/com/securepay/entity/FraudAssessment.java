package com.securepay.entity;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.UUID;
import jakarta.persistence.*;

@Entity
@Table(name="transfer_assessments")
public class FraudAssessment {
    @Id
    @Column(name="id")
    private UUID id;
    @Column(name="payment_id")
    private UUID paymentId;
    @Column(name="generation")
    private int generation;
    @Column(name="request_event_id")
    private UUID requestEventId;
    @Column(name="request_hash")
    private byte[] requestHash;
    @Column(name="accepted_payment_version")
    private long acceptedPaymentVersion;
    @Column(name="policy_version")
    private String policyVersion;
    @Column(name="model_version")
    private String modelVersion;
    @Column(name="model_digest")
    private byte[] modelDigest;
    @Column(name="deadline")
    private Instant deadline;
    @Column(name="created_at")
    private Instant createdAt;
    @Column(name="result_event_id")
    private UUID resultEventId;
    @Column(name="result_model_version")
    private String resultModelVersion;
    @Column(name="result_model_digest")
    private byte[] resultModelDigest;
    @Column(name="result_hash")
    private byte[] resultHash;
    @Enumerated(EnumType.STRING)
    @Column(name="outcome")
    private com.securepay.enums.AssessmentOutcome outcome;
    @Column(name="risk_score")
    private BigDecimal riskScore;
    @Column(name="error_code")
    private String errorCode;
    @Column(name="received_at")
    private Instant receivedAt;
    @Column(name="consumed_at")
    private Instant consumedAt;
    protected FraudAssessment() {}
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.ARRAY)
    @Column(name="reason_codes",columnDefinition="varchar(64)[]")
    private String[] reasonCodes;
    public String[] getReasonCodes() { return reasonCodes==null ? null : reasonCodes.clone(); }
    public UUID getId() { return id; }
    public UUID getPaymentId() { return paymentId; }
    public int getGeneration() { return generation; }
    public UUID getRequestEventId() { return requestEventId; }
    public byte[] getRequestHash() { return requestHash==null ? null : requestHash.clone(); }
    public long getAcceptedPaymentVersion() { return acceptedPaymentVersion; }
    public String getPolicyVersion() { return policyVersion; }
    public String getModelVersion() { return modelVersion; }
    public byte[] getModelDigest() { return modelDigest==null ? null : modelDigest.clone(); }
    public Instant getDeadline() { return deadline; }
    public Instant getCreatedAt() { return createdAt; }
    public UUID getResultEventId() { return resultEventId; }
    public String getResultModelVersion() { return resultModelVersion; }
    public byte[] getResultModelDigest() { return resultModelDigest==null ? null : resultModelDigest.clone(); }
    public byte[] getResultHash() { return resultHash==null ? null : resultHash.clone(); }
    public com.securepay.enums.AssessmentOutcome getOutcome() { return outcome; }
    public BigDecimal getRiskScore() { return riskScore; }
    public String getErrorCode() { return errorCode; }
    public Instant getReceivedAt() { return receivedAt; }
    public Instant getConsumedAt() { return consumedAt; }
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name="payment_id",insertable=false,updatable=false)
    private Payment payment;
    public Payment getPayment() { return payment; }
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name="policy_version",insertable=false,updatable=false)
    private FraudPolicy policy;
    public FraudPolicy getPolicy() { return policy; }
}

package com.securepay.entity;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.UUID;
import jakarta.persistence.*;

@Entity
@Table(name="fraud_policies")
public class FraudPolicy {
    @Id
    @Column(name="policy_version")
    private String policyVersion;
    @Column(name="model_version")
    private String modelVersion;
    @Column(name="model_digest")
    private byte[] modelDigest;
    @Column(name="low_risk_threshold")
    private BigDecimal lowRiskThreshold;
    @Column(name="approved_at")
    private Instant approvedAt;
    @Column(name="enabled")
    private boolean enabled;
    @Column(name="revoked_at")
    private Instant revokedAt;
    @Column(name="created_at")
    private Instant createdAt;
    @Column(name="updated_at")
    private Instant updatedAt;
    @Version
    @Column(name="version")
    private Long version;
    protected FraudPolicy() {}
    public String getPolicyVersion() { return policyVersion; }
    public String getModelVersion() { return modelVersion; }
    public byte[] getModelDigest() { return modelDigest==null ? null : modelDigest.clone(); }
    public BigDecimal getLowRiskThreshold() { return lowRiskThreshold; }
    public Instant getApprovedAt() { return approvedAt; }
    public boolean getEnabled() { return enabled; }
    public Instant getRevokedAt() { return revokedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }

}

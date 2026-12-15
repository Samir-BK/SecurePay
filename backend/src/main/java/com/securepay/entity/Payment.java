package com.securepay.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Version;
import com.securepay.enums.PaymentStatus;
import com.securepay.enums.PaymentType;

@Entity
@Table(name = "payments")
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "initiated_by", nullable = false, updatable = false)
    private User initiatedBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 20, updatable = false)
    private PaymentType type;

    @ManyToOne(fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "source_account_id", nullable = true, updatable = false)
    private BankAccount sourceAccount;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "destination_account_id", nullable = false, updatable = false)
    private BankAccount destinationAccount;

    @Column(name = "amount", nullable = false, precision = 19, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 3, updatable = false)
    private String currency = "EUR";

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private PaymentStatus status = PaymentStatus.PENDING;

    @Column(name = "failure_code", length = 50)
    private String failureCode;

    @Column(name = "idempotency_key", nullable = false, length = 128, updatable = false)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, updatable = false)
    private byte[] requestHash;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = createdAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected Payment() {}

    public Payment(User initiatedBy, PaymentType type, BankAccount sourceAccount,
            BankAccount destinationAccount, BigDecimal amount, String idempotencyKey, byte[] requestHash) {
        this.initiatedBy = Objects.requireNonNull(initiatedBy);
        this.type = Objects.requireNonNull(type);
        if ((type == PaymentType.TRANSFER && (sourceAccount == null ||
                Objects.equals(sourceAccount.getId(), destinationAccount.getId()))) ||
                (type == PaymentType.SIMULATED_FUNDING && sourceAccount != null)) {
            throw new IllegalArgumentException("Invalid payment accounts");
        }
        this.sourceAccount = sourceAccount;
        this.destinationAccount = Objects.requireNonNull(destinationAccount);
        this.amount = LedgerMoney.positive(amount);
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128 ||
                requestHash == null || requestHash.length != 32) {
            throw new IllegalArgumentException("Valid idempotency key and SHA-256 hash are required");
        }
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash.clone();
    }

    public void complete() {
        requirePending();
        status = PaymentStatus.COMPLETED;
        completedAt = Instant.now();
        updatedAt = completedAt;
    }

    public void reject(String code) {
        requirePending();
        if (code == null || code.isBlank() || code.length() > 50) {
            throw new IllegalArgumentException("Failure code is required");
        }
        status = PaymentStatus.REJECTED;
        failureCode = code;
        updatedAt = Instant.now();
    }

    private void requirePending() {
        if (status != PaymentStatus.PENDING) throw new IllegalStateException("Payment is terminal");
    }

    @PreUpdate
    protected void onUpdate() { updatedAt = Instant.now(); }

    public UUID getId() { return id; }
    public User getInitiatedBy() { return initiatedBy; }
    public PaymentType getType() { return type; }
    public BankAccount getSourceAccount() { return sourceAccount; }
    public BankAccount getDestinationAccount() { return destinationAccount; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public PaymentStatus getStatus() { return status; }
    public String getFailureCode() { return failureCode; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public byte[] getRequestHash() { return requestHash.clone(); }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public Long getVersion() { return version; }
}

package com.securepay.entity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.securepay.enums.AccountStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "bank_accounts")
public class BankAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    private User user;

    @Column(name = "account_number", nullable = false, unique = true,
            length = 20, updatable = false)
    private String accountNumber;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency = "EUR";

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal balance = new BigDecimal("0.00");

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private AccountStatus status = AccountStatus.ACTIVE;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private Long version;

    protected BankAccount() {
    }

    public BankAccount(User user, String accountNumber) {
        this.user = Objects.requireNonNull(user, "User is required");
        if (accountNumber == null || !accountNumber.matches("[0-9]{20}")) {
            throw new IllegalArgumentException("Account number must contain exactly 20 digits");
        }
        this.accountNumber = accountNumber;
    }

    public void setBalance(BigDecimal balance) {
        BigDecimal value = Objects.requireNonNull(balance, "Balance is required")
                .setScale(2, RoundingMode.UNNECESSARY);
        if (value.signum() < 0 || value.precision() > 19) {
            throw new IllegalArgumentException("Balance must fit NUMERIC(19, 2) and be nonnegative");
        }
        this.balance = value;
    }

    public void setStatus(AccountStatus status) {
        this.status = Objects.requireNonNull(status, "Status is required");
    }

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public User getUser() { return user; }
    public String getAccountNumber() { return accountNumber; }
    public String getCurrency() { return currency; }
    public BigDecimal getBalance() { return balance; }
    public AccountStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}

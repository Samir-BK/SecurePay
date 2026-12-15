package com.securepay.entity;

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
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import com.securepay.enums.LedgerAccountKind;
import org.hibernate.annotations.Immutable;

@Entity
@Table(name = "ledger_accounts")
@Immutable
public class LedgerAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "code", nullable = false, unique = true, length = 100, updatable = false)
    private String code;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bank_account_id", unique = true, updatable = false)
    private BankAccount bankAccount;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 30, updatable = false)
    private LedgerAccountKind kind;

    @Column(name = "currency", nullable = false, length = 3, updatable = false)
    private String currency = "EUR";

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected LedgerAccount() {}

    public static LedgerAccount forCustomer(BankAccount account) {
        Objects.requireNonNull(account, "Account is required");
        LedgerAccount ledger = new LedgerAccount();
        ledger.bankAccount = account;
        ledger.code = "CUSTOMER_" + Objects.requireNonNull(account.getId(), "Account must be persisted");
        ledger.kind = LedgerAccountKind.CUSTOMER_LIABILITY;
        return ledger;
    }

    public UUID getId() { return id; }
    public String getCode() { return code; }
    public BankAccount getBankAccount() { return bankAccount; }
    public LedgerAccountKind getKind() { return kind; }
    public String getCurrency() { return currency; }
    public Instant getCreatedAt() { return createdAt; }
}

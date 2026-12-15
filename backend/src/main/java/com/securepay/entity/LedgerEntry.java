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
import com.securepay.enums.EntrySide;
import org.hibernate.annotations.Immutable;

@Entity
@Table(name = "ledger_entries")
@Immutable
public class LedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "journal_id", nullable = false, updatable = false)
    private LedgerJournal journal;

    @Column(name = "line_number", nullable = false, updatable = false)
    private short lineNumber;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "ledger_account_id", nullable = false, updatable = false)
    private LedgerAccount ledgerAccount;

    @Enumerated(EnumType.STRING)
    @Column(name = "side", nullable = false, length = 6, updatable = false)
    private EntrySide side;

    @Column(name = "amount", nullable = false, precision = 19, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected LedgerEntry() {}

    public LedgerEntry(LedgerJournal journal, short lineNumber, LedgerAccount ledgerAccount,
            EntrySide side, BigDecimal amount) {
        if (lineNumber <= 0) throw new IllegalArgumentException("Line number must be positive");
        this.journal = Objects.requireNonNull(journal);
        this.lineNumber = lineNumber;
        this.ledgerAccount = Objects.requireNonNull(ledgerAccount);
        this.side = Objects.requireNonNull(side);
        this.amount = LedgerMoney.positive(amount);
    }

    public UUID getId() { return id; }
    public LedgerJournal getJournal() { return journal; }
    public short getLineNumber() { return lineNumber; }
    public LedgerAccount getLedgerAccount() { return ledgerAccount; }
    public EntrySide getSide() { return side; }
    public BigDecimal getAmount() { return amount; }
    public Instant getCreatedAt() { return createdAt; }
}

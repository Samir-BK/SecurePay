package com.securepay.integration;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.securepay.entity.*;
import com.securepay.enums.*;
import com.securepay.repository.*;
import com.securepay.service.AccountService;

class LedgerPersistenceIntegrationTest extends AbstractIntegrationTest {
    @Autowired private UserRepository users;
    @Autowired private BankAccountRepository accounts;
    @Autowired private LedgerAccountRepository ledgerAccounts;
    @Autowired private PaymentRepository payments;
    @Autowired private LedgerJournalRepository journals;
    @Autowired private LedgerEntryRepository entries;
    @Autowired private OutboxEventRepository events;
    @Autowired private AccountService accountService;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;

    private User user;
    private BankAccount account;
    private LedgerAccount customer;
    private LedgerAccount clearing;
    private TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        user = users.saveAndFlush(new User("Ledger", "Test", UUID.randomUUID() + "@example.com", "test-hash"));
        account = accounts.findById(accountService.createAccount(user.getId()).id()).orElseThrow();
        customer = ledgerAccounts.findByBankAccountId(account.getId()).orElseThrow();
        clearing = ledgerAccounts.findByCode("SIMULATED_CLEARING_EUR").orElseThrow();
    }

    private Payment pending() {
        return payments.saveAndFlush(new Payment(user, PaymentType.SIMULATED_FUNDING, null,
                account, new BigDecimal("10.00"), UUID.randomUUID().toString(), new byte[32]));
    }

    private UUID postFunding() {
        return tx.execute(status -> {
            Payment payment = pending();
            LedgerJournal journal = journals.saveAndFlush(new LedgerJournal(payment));
            entries.saveAllAndFlush(List.of(
                    new LedgerEntry(journal, (short) 1, clearing, EntrySide.DEBIT, new BigDecimal("10.00")),
                    new LedgerEntry(journal, (short) 2, customer, EntrySide.CREDIT, new BigDecimal("10.00"))));
            BankAccount balance = accounts.findById(account.getId()).orElseThrow();
            balance.setBalance(balance.getBalance().add(new BigDecimal("10.00")));
            accounts.saveAndFlush(balance);
            payment.complete();
            payments.saveAndFlush(payment);
            events.saveAndFlush(new OutboxEvent(payment, 1, "PaymentCompleted.v1", Map.of("paymentId", payment.getId().toString())));
            return payment.getId();
        });
    }

    @Test
    void shouldPersistEntitiesAndQueriesWithBalancedCompletedJournal() {
        UUID id = postFunding();
        var payment = payments.findByIdAndInitiatedById(id, user.getId()).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(payment.getAmount()).isEqualByComparingTo("10.00");
        assertThat(payment.getCompletedAt()).isNotNull();
        assertThat(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(
                user.getId(), payment.getType(), payment.getIdempotencyKey())).isPresent();
        assertThat(payments.findByIdAndInitiatedById(id, UUID.randomUUID())).isEmpty();
        var journal = journals.findByPaymentId(id).orElseThrow();
        assertThat(entries.findAllByJournalIdOrderByLineNumber(journal.getId())).extracting(LedgerEntry::getSide)
                .containsExactly(EntrySide.DEBIT, EntrySide.CREDIT);
        assertThat(entries.findAllByLedgerAccountIdOrderByCreatedAtAscIdAsc(customer.getId())).hasSize(1);
        var event = events.findByPublishedAtIsNullOrderByCreatedAtAscIdAsc(PageRequest.of(0, 1000))
                .stream().filter(e -> e.getPayment().getId().equals(id)).findFirst().orElseThrow();
        assertThat(event.getPayload()).containsEntry("paymentId", id.toString());
        assertThat(event.getAttempts()).isZero();
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version = '3'", Boolean.class)).isTrue();
    }

    @Test
    void shouldPersistTransferPattern() {
        postFunding();
        BankAccount destination = accounts.findById(accountService.createAccount(user.getId()).id()).orElseThrow();
        LedgerAccount destinationLedger = ledgerAccounts.findByBankAccountId(destination.getId()).orElseThrow();
        tx.executeWithoutResult(status -> {
            Payment payment = payments.saveAndFlush(new Payment(user, PaymentType.TRANSFER, account,
                    destination, new BigDecimal("1.23"), UUID.randomUUID().toString(), new byte[32]));
            LedgerJournal journal = journals.saveAndFlush(new LedgerJournal(payment));
            entries.saveAllAndFlush(List.of(
                    new LedgerEntry(journal, (short) 1, customer, EntrySide.DEBIT, new BigDecimal("1.23")),
                    new LedgerEntry(journal, (short) 2, destinationLedger, EntrySide.CREDIT, new BigDecimal("1.23"))));
            BankAccount sourceBalance = accounts.findById(account.getId()).orElseThrow();
            BankAccount destinationBalance = accounts.findById(destination.getId()).orElseThrow();
            sourceBalance.setBalance(sourceBalance.getBalance().subtract(new BigDecimal("1.23")));
            destinationBalance.setBalance(new BigDecimal("1.23"));
            accounts.saveAndFlush(sourceBalance);
            accounts.saveAndFlush(destinationBalance);
            payment.complete();
            payments.saveAndFlush(payment);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"NO_JOURNAL", "PENDING_JOURNAL", "EMPTY", "ONE_LINE", "UNBALANCED", "WRONG_AMOUNT", "WRONG_ACCOUNT", "EXTRA_LINE"})
    void shouldRejectInvalidAccountingAtCommit(String scenario) {
        long before = payments.count();
        assertThrows(RuntimeException.class, () -> tx.executeWithoutResult(status -> {
            Payment payment = pending();
            if (!scenario.equals("PENDING_JOURNAL")) {
                payment.complete();
                payments.saveAndFlush(payment);
            }
            if (scenario.equals("NO_JOURNAL")) return;
            LedgerJournal journal = journals.saveAndFlush(new LedgerJournal(payment));
            if (scenario.equals("EMPTY")) return;
            BigDecimal debit = new BigDecimal(scenario.equals("WRONG_AMOUNT") ? "9.00" : "10.00");
            entries.saveAndFlush(new LedgerEntry(journal, (short) 1, clearing, EntrySide.DEBIT, debit));
            if (scenario.equals("ONE_LINE")) return;
            entries.saveAndFlush(new LedgerEntry(journal, (short) 2,
                    scenario.equals("WRONG_ACCOUNT") ? clearing : customer,
                    EntrySide.CREDIT, scenario.equals("UNBALANCED") ? new BigDecimal("9.00") : debit));
            if (scenario.equals("EXTRA_LINE")) {
                entries.saveAndFlush(new LedgerEntry(journal, (short) 3, customer, EntrySide.CREDIT, new BigDecimal("1.00")));
            }
            // Make the projection consistent so journal validation is the reason for rejection.
            jdbc.update("""
                    UPDATE bank_accounts SET balance = (
                        SELECT coalesce(sum(CASE WHEN side='CREDIT' THEN amount ELSE -amount END),0)
                        FROM ledger_entries WHERE ledger_account_id = ?)
                    WHERE id = ?
                    """, customer.getId(), account.getId());
        }));
        assertThat(payments.count()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-0.01", "1.001", "100000000000000000.00", "NaN", "Infinity", "-Infinity"})
    void shouldRejectInvalidMoneyFromDirectSql(String amount) {
        UUID id = pending().getId();
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE payments SET amount = ?::numeric WHERE id = ?", amount, id));
        // Also test insertion independently of the payment identity immutability trigger.
        assertThrows(DataAccessException.class, () -> jdbc.update("""
                INSERT INTO payments(initiated_by,type,destination_account_id,amount,idempotency_key,request_hash)
                VALUES (?, 'SIMULATED_FUNDING', ?, ?::numeric, ?, ?)
                """, user.getId(), account.getId(), amount, UUID.randomUUID().toString(), new byte[32]));
        tx.executeWithoutResult(status -> {
            Payment payment = pending();
            LedgerJournal journal = journals.saveAndFlush(new LedgerJournal(payment));
            assertThrows(DataAccessException.class, () -> jdbc.update(
                    "INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount) VALUES (?,1,?,'DEBIT',?::numeric)",
                    journal.getId(), clearing.getId(), amount));
            status.setRollbackOnly();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE_JOURNAL", "DELETE_JOURNAL", "UPDATE_ENTRY", "DELETE_ENTRY", "APPEND", "TRUNCATE", "CHANGE_STATUS", "CHANGE_ACCOUNT"})
    void shouldProtectCommittedHistory(String operation) {
        UUID payment = postFunding();
        UUID journal = journals.findByPaymentId(payment).orElseThrow().getId();
        String sql = switch (operation) {
            case "UPDATE_JOURNAL" -> "UPDATE ledger_journals SET created_xid = pg_current_xact_id() WHERE id = '" + journal + "'";
            case "DELETE_JOURNAL" -> "DELETE FROM ledger_journals WHERE id = '" + journal + "'";
            case "UPDATE_ENTRY" -> "UPDATE ledger_entries SET amount = 11 WHERE journal_id = '" + journal + "'";
            case "DELETE_ENTRY" -> "DELETE FROM ledger_entries WHERE journal_id = '" + journal + "'";
            case "APPEND" -> "INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount) VALUES ('" + journal + "',3,'" + customer.getId() + "','CREDIT',1)";
            case "TRUNCATE" -> "TRUNCATE ledger_entries";
            case "CHANGE_STATUS" -> "UPDATE payments SET status = 'PENDING', completed_at = NULL WHERE id = '" + payment + "'";
            default -> "UPDATE ledger_accounts SET code = 'changed' WHERE id = '" + customer.getId() + "'";
        };
        DataAccessException failure = assertThrows(DataAccessException.class, () -> jdbc.execute(sql));
        if (operation.equals("APPEND")) {
            assertThat(failure.getMostSpecificCause().getMessage()).contains("Cannot add entries to a committed journal");
        }
        assertThat(entries.findAllByJournalIdOrderByLineNumber(journal)).hasSize(2);
    }

    @Test
    void shouldProtectSeedAndIdempotencyAndRejectedState() {
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM ledger_accounts WHERE id = ?", clearing.getId()));
        Payment payment = pending();
        assertThrows(DataAccessException.class, () -> jdbc.update("""
                INSERT INTO payments(initiated_by,type,destination_account_id,amount,idempotency_key,request_hash)
                VALUES (?, 'SIMULATED_FUNDING', ?, 10, ?, ?)
                """, user.getId(), account.getId(), payment.getIdempotencyKey(), new byte[32]));
        tx.executeWithoutResult(status -> {
            Payment p = payments.findById(payment.getId()).orElseThrow();
            p.reject("TEST_REJECTION");
            payments.saveAndFlush(p);
        });
        assertThat(journals.findByPaymentId(payment.getId())).isEmpty();
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE payments SET status='PENDING', failure_code=NULL WHERE id=?", payment.getId()));
    }

    @Test
    void shouldRejectUnjournaledBalanceChangesAndFractionalCents() {
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE bank_accounts SET balance=1 WHERE id=?", account.getId()));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE bank_accounts SET balance=0.001 WHERE id=?", account.getId()));
        assertThat(accounts.findById(account.getId()).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
    }

    @Test
    void shouldRejectBalancedJournalWithoutMatchingBalanceProjection() {
        assertThrows(RuntimeException.class, () -> tx.executeWithoutResult(status -> {
            Payment payment = pending();
            LedgerJournal journal = journals.saveAndFlush(new LedgerJournal(payment));
            entries.saveAllAndFlush(List.of(
                    new LedgerEntry(journal, (short) 1, clearing, EntrySide.DEBIT, new BigDecimal("10.00")),
                    new LedgerEntry(journal, (short) 2, customer, EntrySide.CREDIT, new BigDecimal("10.00"))));
            payment.complete();
            payments.saveAndFlush(payment);
        }));
    }

    @Test
    void shouldRejectMutationOfOutboxContentAndUnfencedDeliveryMetadata() {
        UUID payment = postFunding();
        UUID event = jdbc.queryForObject("SELECT id FROM outbox_events WHERE payment_id=?", UUID.class, payment);
        assertThrows(DataAccessException.class, () ->
                jdbc.update("UPDATE outbox_events SET attempts=1, published_at=CURRENT_TIMESTAMP WHERE id=?", event));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE outbox_events SET payload='{}'::jsonb WHERE id=?", event));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE outbox_events SET attempts=-1 WHERE id=?", event));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE outbox_events SET aggregate_version=-1 WHERE id=?", event));
    }
}

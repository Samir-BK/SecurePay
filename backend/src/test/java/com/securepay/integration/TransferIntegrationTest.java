package com.securepay.integration;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;

import com.securepay.dto.response.PaymentResponse;
import com.securepay.entity.*;
import com.securepay.enums.*;
import com.securepay.exception.*;
import com.securepay.repository.*;
import com.securepay.service.*;

class TransferIntegrationTest extends AbstractIntegrationTest {
    @Autowired private TransferService transfers;
    @Autowired private SimulatedFundingService funding;
    @Autowired private com.securepay.service.TransferWorkflowService workflows;
    @Autowired private LedgerPostingService posting;
    @Autowired private AccountService accountService;
    @Autowired private UserRepository users;
    @Autowired private BankAccountRepository accounts;
    @Autowired private PaymentRepository payments;
    @Autowired private LedgerAccountRepository ledgerAccounts;
    @Autowired private LedgerJournalRepository journals;
    @Autowired private LedgerEntryRepository entries;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private javax.sql.DataSource dataSource;
    private User sender;
    private User recipient;
    private User admin;
    private UUID source;
    private UUID destination;

    private User user() {
        return users.saveAndFlush(new User("Transfer", "Test", UUID.randomUUID() + "@example.com", "test-hash"));
    }

    private void authenticate(UUID actorId, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                actorId.toString(), "unused", List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    @BeforeEach
    void setUp() {
        admin = user();
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", admin.getId());
        sender = user();
        recipient = user();
        source = accountService.createAccount(sender.getId()).id();
        destination = accountService.createAccount(recipient.getId()).id();
        seed(source, "20.00");
    }

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    private void seed(UUID accountId, String amount) {
        authenticate(admin.getId(), "ADMIN");
        try { funding.fund(admin.getId(), accountId, new BigDecimal(amount), UUID.randomUUID().toString()); }
        finally { authenticate(sender.getId(), "CUSTOMER"); }
    }

    private PaymentResponse transfer(String amount, String key) {
        return transfers.transfer(sender.getId(), source, destination, new BigDecimal(amount), key);
    }

    private Payment payment(String key) {
        return payments.findByInitiatedByIdAndTypeAndIdempotencyKey(sender.getId(), PaymentType.TRANSFER, key).orElseThrow();
    }

    private long journalCount(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_journals WHERE payment_id=?", Long.class, id);
    }

    private long eventCount(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE payment_id=?", Long.class, id);
    }

    private void assertBalances(String sourceBalance, String destinationBalance) {
        assertThat(accounts.findById(source).orElseThrow().getBalance()).isEqualByComparingTo(sourceBalance);
        assertThat(accounts.findById(destination).orElseThrow().getBalance()).isEqualByComparingTo(destinationBalance);
        for (UUID id : List.of(source, destination)) {
            BigDecimal ledger = jdbc.queryForObject("""
                    SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0)
                    FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id WHERE a.bank_account_id=?
                    """, BigDecimal.class, id);
            assertThat(accounts.findById(id).orElseThrow().getBalance()).isEqualByComparingTo(ledger);
        }
    }

    @Test
    void shouldTransferAtomicallyWithBalancedLedgerAndOutbox() {
        var result = transfer("7.25", "success");
        assertThat(result.status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(result.sourceAccountId()).isEqualTo(source);
        assertThat(result.destinationAccountId()).isEqualTo(destination);
        assertBalances("12.75", "7.25");
        var lines = entries.findAllByJournalIdOrderByLineNumber(journals.findByPaymentId(result.id()).orElseThrow().getId());
        assertThat(lines).extracting(LedgerEntry::getSide).containsExactly(EntrySide.DEBIT, EntrySide.CREDIT);
        assertThat(lines.getFirst().getLedgerAccount().getId()).isEqualTo(ledgerAccounts.findByBankAccountId(source).orElseThrow().getId());
        assertThat(lines.getLast().getLedgerAccount().getId()).isEqualTo(ledgerAccounts.findByBankAccountId(destination).orElseThrow().getId());
        assertThat(eventCount(result.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT payload->>'sourceAccountId' FROM outbox_events WHERE payment_id=?", String.class, result.id())).isEqualTo(source.toString());
    }

    @Test
    void shouldReplayEquivalentRequestAndRejectChangedAmountOrAccounts() {
        var first = transfer("1", "same");
        assertThat(transfer("1.00", "same").id()).isEqualTo(first.id());
        assertThrows(IdempotencyConflictException.class, () -> transfer("2", "same"));
        UUID other = accountService.createAccount(sender.getId()).id();
        assertThrows(IdempotencyConflictException.class,
                () -> transfers.transfer(sender.getId(), source, other, BigDecimal.ONE, "same"));
        assertThrows(IdempotencyConflictException.class,
                () -> transfers.transfer(sender.getId(), other, destination, BigDecimal.ONE, "same"));
        assertBalances("19.00", "1.00");
        assertThat(journalCount(first.id())).isEqualTo(1);
        assertThat(eventCount(first.id())).isEqualTo(1);
    }

    @Test
    void shouldAllowDistinctAccountsOfSameCustomer() {
        UUID other = accountService.createAccount(sender.getId()).id();
        var result = transfers.transfer(sender.getId(), source, other, BigDecimal.ONE, "own-accounts");
        assertThat(result.status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(accounts.findById(other).orElseThrow().getBalance()).isEqualByComparingTo("1.00");
    }

    @Test
    void shouldHideUnownedAndMissingSourcesAndBlockSpoofedActor() {
        assertThrows(AccountNotFoundException.class,
                () -> transfers.transfer(sender.getId(), destination, source, BigDecimal.ONE, "unowned"));
        assertThrows(AccountNotFoundException.class,
                () -> transfers.transfer(sender.getId(), UUID.randomUUID(), destination, BigDecimal.ONE, "missing-source"));
        assertThrows(AccountNotFoundException.class,
                () -> transfers.transfer(sender.getId(), source, UUID.randomUUID(), BigDecimal.ONE, "missing-destination"));
        assertThrows(AccessDeniedException.class,
                () -> transfers.transfer(recipient.getId(), destination, source, BigDecimal.ONE, "spoof"));
        assertBalances("20.00", "0.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NO_AUTH", "ADMIN_AUTH", "ADMIN_DB", "SUSPENDED", "DISABLED"})
    void shouldRejectIneligibleOrUnauthenticatedSender(String scenario) {
        switch (scenario) {
            case "NO_AUTH" -> SecurityContextHolder.clearContext();
            case "ADMIN_AUTH" -> authenticate(sender.getId(), "ADMIN");
            case "ADMIN_DB" -> jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", sender.getId());
            default -> jdbc.update("UPDATE users SET status=? WHERE id=?", scenario, sender.getId());
        }
        assertThrows(AccessDeniedException.class, () -> transfer("1", "denied"));
        assertThat(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(sender.getId(), PaymentType.TRANSFER, "denied")).isEmpty();
        assertBalances("20.00", "0.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"SOURCE_FROZEN", "SOURCE_CLOSED", "DESTINATION_FROZEN", "DESTINATION_CLOSED", "OWNER_SUSPENDED", "OWNER_DISABLED", "OWNER_ADMIN"})
    void shouldDurablyRejectBlockedAccountsOrRecipient(String scenario) {
        if (scenario.startsWith("OWNER_")) {
            String value = scenario.substring(6);
            if (value.equals("ADMIN")) jdbc.update("UPDATE users SET role=? WHERE id=?", value, recipient.getId());
            else jdbc.update("UPDATE users SET status=? WHERE id=?", value, recipient.getId());
        } else {
            jdbc.update("UPDATE bank_accounts SET status=? WHERE id=?", scenario.substring(scenario.indexOf('_') + 1),
                    scenario.startsWith("SOURCE") ? source : destination);
        }
        var result = transfer("1", "blocked");
        assertThat(result.status()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(result.failureCode()).isEqualTo(scenario.startsWith("OWNER_") ? "OWNER_NOT_ELIGIBLE" : "ACCOUNT_NOT_ACTIVE");
        assertThat(journalCount(result.id())).isZero();
        assertThat(eventCount(result.id())).isEqualTo(1);
        assertBalances("20.00", "0.00");
    }

    @Test
    void shouldPersistInsufficientFundsRejectionAndNotRetryItAfterFunding() {
        var result = transfer("30", "insufficient");
        assertThat(result.failureCode()).isEqualTo("INSUFFICIENT_FUNDS");
        seed(source, "20");
        assertThat(transfer("30", "insufficient").status()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(journalCount(result.id())).isZero();
        assertThat(eventCount(result.id())).isEqualTo(1);
        assertBalances("40.00", "0.00");
    }

    @Test
    void shouldRejectOverflowAndInvalidRequests() {
        seed(destination, "99999999999999999.99");
        var result = transfer("1", "overflow");
        assertThat(result.failureCode()).isEqualTo("BALANCE_OVERFLOW");
        assertThat(journalCount(result.id())).isZero();
        assertThrows(IllegalArgumentException.class,
                () -> transfers.transfer(sender.getId(), source, source, BigDecimal.ONE, "self"));
        assertThrows(ArithmeticException.class, () -> transfer("0.001", "precision"));
        assertThrows(IllegalArgumentException.class, () -> transfer("0", "zero"));
        assertThrows(IllegalArgumentException.class, () -> transfer("1", null));
        assertBalances("20.00", "99999999999999999.99");
    }

    private TransferService brokenTransfers() {
        OutboxEventRepository broken = mock(OutboxEventRepository.class);
        when(broken.saveAndFlush(any())).thenThrow(new DataAccessResourceFailureException("injected outbox failure"));
        LedgerPostingService failing = new LedgerPostingService(users, accounts, payments, ledgerAccounts,
                journals, entries, broken, transactions, workflows);
        return new TransferService(users, accounts, payments, failing, transactions, workflows);
    }

    @Test
    void shouldRollbackBothBalancesAndResumeSamePendingPayment() {
        assertThrows(DataAccessResourceFailureException.class, () -> brokenTransfers()
                .transfer(sender.getId(), source, destination, BigDecimal.ONE, "recover"));
        Payment pending = payment("recover");
        assertThat(pending.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(pending.getVersion()).isZero();
        assertThat(journalCount(pending.getId())).isZero();
        assertThat(eventCount(pending.getId())).isZero();
        assertBalances("20.00", "0.00");
        var resumed = transfer("1", "recover");
        assertThat(resumed.id()).isEqualTo(pending.getId());
        assertThat(journalCount(resumed.id())).isEqualTo(1);
        assertThat(eventCount(resumed.id())).isEqualTo(1);
        assertBalances("19.00", "1.00");
    }

    @Test
    void shouldRollbackCommitFailureAndRecheckSenderBeforeRecovery() {
        jdbc.execute("CREATE FUNCTION reject_transfer_event() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'injected commit failure' USING ERRCODE='23514'; END $$");
        jdbc.execute("CREATE CONSTRAINT TRIGGER reject_transfer_event AFTER INSERT ON outbox_events DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION reject_transfer_event()");
        try { assertThrows(RuntimeException.class, () -> transfer("1", "commit-failure")); }
        finally {
            jdbc.execute("DROP TRIGGER reject_transfer_event ON outbox_events");
            jdbc.execute("DROP FUNCTION reject_transfer_event()");
        }
        UUID id = payment("commit-failure").getId();
        assertBalances("20.00", "0.00");
        assertThat(journalCount(id)).isZero();
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", sender.getId());
        assertThrows(AccessDeniedException.class, () -> transfer("1", "commit-failure"));
        jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?", sender.getId());
        assertThat(transfer("1", "commit-failure").id()).isEqualTo(id);
        assertBalances("19.00", "1.00");
    }

    @Test
    void shouldRecheckRecipientWhenResumingPendingTransfer() {
        assertThrows(DataAccessResourceFailureException.class, () -> brokenTransfers()
                .transfer(sender.getId(), source, destination, BigDecimal.ONE, "recipient-changed"));
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", recipient.getId());
        var result = transfer("1", "recipient-changed");
        assertThat(result.status()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(journalCount(result.id())).isZero();
        assertBalances("20.00", "0.00");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldHandleConcurrentDuplicatesOrCompetingSpending(boolean duplicates) throws Exception {
        var executor = Executors.newFixedThreadPool(4);
        var ready = new CountDownLatch(4);
        var start = new CountDownLatch(1);
        try {
            List<Future<PaymentResponse>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String key = duplicates ? "duplicate" : "spend-" + i;
                futures.add(executor.submit(() -> {
                    authenticate(sender.getId(), "CUSTOMER");
                    try {
                        ready.countDown();
                        if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start timeout");
                        return transfer(duplicates ? "1" : "7", key);
                    } finally { SecurityContextHolder.clearContext(); }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<PaymentResponse> results = new ArrayList<>();
            for (var future : futures) results.add(future.get(30, TimeUnit.SECONDS));
            if (duplicates) {
                assertThat(results.stream().map(PaymentResponse::id).distinct().count()).isEqualTo(1);
                assertBalances("19.00", "1.00");
            } else {
                assertThat(results.stream().filter(r -> r.status() == PaymentStatus.COMPLETED).count()).isEqualTo(2);
                assertThat(results.stream().filter(r -> r.status() == PaymentStatus.REJECTED).count()).isEqualTo(2);
                assertBalances("6.00", "14.00");
            }
            for (var result : results) {
                assertThat(eventCount(result.id())).isEqualTo(1);
                assertThat(journalCount(result.id())).isEqualTo(result.status() == PaymentStatus.COMPLETED ? 1 : 0);
            }
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void shouldCompleteOppositeDirectionTransfersWithoutDeadlockOrLostMoney() throws Exception {
        seed(destination, "20");
        var executor = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            var first = executor.submit(() -> {
                authenticate(sender.getId(), "CUSTOMER");
                try { start.await(10, TimeUnit.SECONDS); return transfer("7", "forward"); }
                finally { SecurityContextHolder.clearContext(); }
            });
            var second = executor.submit(() -> {
                authenticate(recipient.getId(), "CUSTOMER");
                try {
                    start.await(10, TimeUnit.SECONDS);
                    return transfers.transfer(recipient.getId(), destination, source, new BigDecimal("11"), "backward");
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(first.get(30, TimeUnit.SECONDS).status()).isEqualTo(PaymentStatus.COMPLETED);
            assertThat(second.get(30, TimeUnit.SECONDS).status()).isEqualTo(PaymentStatus.COMPLETED);
            assertBalances("24.00", "16.00");
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void shouldWaitForConcurrentDestinationFreeze() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (var update = connection.prepareStatement("UPDATE bank_accounts SET status='FROZEN' WHERE id=?")) {
                    update.setObject(1, destination);
                    update.executeUpdate();
                }
                var result = executor.submit(() -> {
                    authenticate(sender.getId(), "CUSTOMER");
                    try { started.countDown(); return transfer("1", "freeze"); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThrows(TimeoutException.class, () -> result.get(500, TimeUnit.MILLISECONDS));
                connection.commit();
                assertThat(result.get(10, TimeUnit.SECONDS).failureCode()).isEqualTo("ACCOUNT_NOT_ACTIVE");
                assertBalances("20.00", "0.00");
            } finally { connection.rollback(); }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}

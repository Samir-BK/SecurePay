package com.securepay.integration;

import java.math.BigDecimal;
import java.sql.Connection;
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

class SimulatedFundingIntegrationTest extends AbstractIntegrationTest {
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
    @Autowired private OutboxEventRepository events;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private javax.sql.DataSource dataSource;

    private User admin;
    private User owner;
    private UUID accountId;

    private User createUser() {
        return users.saveAndFlush(new User("Funding", "Test", UUID.randomUUID() + "@example.com", "test-hash"));
    }

    private void authenticate(UUID actorId, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                actorId.toString(), "unused", List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    @BeforeEach
    void setUp() {
        admin = createUser();
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", admin.getId());
        owner = createUser();
        accountId = accountService.createAccount(owner.getId()).id();
        authenticate(admin.getId(), "ADMIN");
    }

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    private PaymentResponse fund(String amount, String key) {
        return funding.fund(admin.getId(), accountId, new BigDecimal(amount), key);
    }

    private Payment payment(String key) {
        return payments.findByInitiatedByIdAndTypeAndIdempotencyKey(admin.getId(), PaymentType.SIMULATED_FUNDING, key).orElseThrow();
    }

    private long journalCount(UUID paymentId) {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_journals WHERE payment_id=?", Long.class, paymentId);
    }

    private long eventCount(UUID paymentId) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE payment_id=?", Long.class, paymentId);
    }

    @Test
    void shouldFundWithBalancedJournalAndReconciledBalanceAndEvent() {
        var response = fund("12.34", "fund");
        assertThat(response.status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(response.completedAt()).isNotNull();
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("12.34");
        UUID journal = journals.findByPaymentId(response.id()).orElseThrow().getId();
        var lines = entries.findAllByJournalIdOrderByLineNumber(journal);
        assertThat(lines).extracting(LedgerEntry::getSide).containsExactly(EntrySide.DEBIT, EntrySide.CREDIT);
        assertThat(lines).allSatisfy(line -> assertThat(line.getAmount()).isEqualByComparingTo("12.34"));
        assertThat(lines.getFirst().getLedgerAccount().getId()).isEqualTo(ledgerAccounts.findByCode("SIMULATED_CLEARING_EUR").orElseThrow().getId());
        assertThat(lines.getLast().getLedgerAccount().getId()).isEqualTo(ledgerAccounts.findByBankAccountId(accountId).orElseThrow().getId());
        assertThat(eventCount(response.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT aggregate_version FROM outbox_events WHERE payment_id=?", Long.class, response.id()))
                .isEqualTo(payment("fund").getVersion());
        assertThat(jdbc.queryForObject("SELECT payload->>'amount' FROM outbox_events WHERE payment_id=?", String.class, response.id())).isEqualTo("12.34");
    }

    @Test
    void shouldReplayCanonicalRequestWithoutDuplicatePosting() {
        var first = fund("1", "same");
        var replay = fund("1.00", "same");
        assertThat(replay.id()).isEqualTo(first.id());
        assertThat(journalCount(first.id())).isEqualTo(1);
        assertThat(eventCount(first.id())).isEqualTo(1);
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("1.00");
    }

    @Test
    void shouldRejectKeyReuseWithDifferentAmountOrDestination() {
        var first = fund("1", "same");
        assertThrows(IdempotencyConflictException.class, () -> fund("2", "same"));
        UUID other = accountService.createAccount(owner.getId()).id();
        assertThrows(IdempotencyConflictException.class,
                () -> funding.fund(admin.getId(), other, BigDecimal.ONE, "same"));
        assertThat(journalCount(first.id())).isEqualTo(1);
        assertThat(accounts.findById(other).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"MISSING_AUTH", "CUSTOMER_AUTH", "WRONG_PRINCIPAL", "CUSTOMER_DB", "SUSPENDED", "DISABLED", "MISSING_ACTOR"})
    void shouldRejectUnauthorizedOrIneligibleActor(String scenario) {
        UUID actorId = admin.getId();
        switch (scenario) {
            case "MISSING_AUTH" -> SecurityContextHolder.clearContext();
            case "CUSTOMER_AUTH" -> authenticate(admin.getId(), "CUSTOMER");
            case "WRONG_PRINCIPAL" -> authenticate(owner.getId(), "ADMIN");
            case "CUSTOMER_DB" -> jdbc.update("UPDATE users SET role='CUSTOMER' WHERE id=?", admin.getId());
            case "SUSPENDED", "DISABLED" -> jdbc.update("UPDATE users SET status=? WHERE id=?", scenario, admin.getId());
            case "MISSING_ACTOR" -> { actorId = UUID.randomUUID(); authenticate(actorId, "ADMIN"); }
            default -> throw new IllegalArgumentException();
        }
        UUID finalActor = actorId;
        assertThrows(AccessDeniedException.class,
                () -> funding.fund(finalActor, accountId, BigDecimal.ONE, "unauthorized"));
        assertThat(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(admin.getId(), PaymentType.SIMULATED_FUNDING, "unauthorized")).isEmpty();
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FROZEN", "CLOSED"})
    void shouldPersistAccountRejectionWithoutFinancialEffects(String status) {
        jdbc.update("UPDATE bank_accounts SET status=? WHERE id=?", status, accountId);
        var result = fund("1", "blocked");
        assertThat(result.status()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(result.failureCode()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(journalCount(result.id())).isZero();
        assertThat(eventCount(result.id())).isEqualTo(1);
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
        jdbc.update("UPDATE bank_accounts SET status='ACTIVE' WHERE id=?", accountId);
        assertThat(fund("1", "blocked").status()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(eventCount(result.id())).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "DISABLED", "ADMIN"})
    void shouldRejectIneligibleOwner(String value) {
        if (value.equals("ADMIN")) jdbc.update("UPDATE users SET role=? WHERE id=?", value, owner.getId());
        else jdbc.update("UPDATE users SET status=? WHERE id=?", value, owner.getId());
        var result = fund("1", "owner");
        assertThat(result.failureCode()).isEqualTo("OWNER_NOT_ELIGIBLE");
        assertThat(journalCount(result.id())).isZero();
    }

    @Test
    void shouldRejectOverflowAndInvalidInputs() {
        fund("99999999999999999.99", "max");
        var rejected = fund("0.01", "overflow");
        assertThat(rejected.failureCode()).isEqualTo("BALANCE_OVERFLOW");
        assertThat(journalCount(rejected.id())).isZero();
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("99999999999999999.99");
        assertThrows(IllegalArgumentException.class, () -> fund("1", null));
        assertThrows(IllegalArgumentException.class, () -> fund("0", "invalid"));
        assertThrows(ArithmeticException.class, () -> fund("0.001", "invalid"));
        assertThrows(AccountNotFoundException.class, () -> funding.fund(admin.getId(), UUID.randomUUID(), BigDecimal.ONE, "missing"));
        assertThat(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(admin.getId(), PaymentType.SIMULATED_FUNDING, "invalid")).isEmpty();
    }

    @Test
    void shouldIsolateIdempotencyByAdminAndPreventCrossActorPosting() {
        var first = fund("1", "key");
        User other = createUser();
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", other.getId());
        authenticate(other.getId(), "ADMIN");
        var second = funding.fund(other.getId(), accountId, BigDecimal.ONE, "key");
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThrows(PaymentNotFoundException.class, () -> posting.postFunding(other.getId(), first.id()));
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("2.00");
    }

    @Test
    void shouldRollbackAfterOutboxFailureAndResumeSamePendingPayment() {
        OutboxEventRepository brokenEvents = mock(OutboxEventRepository.class);
        when(brokenEvents.saveAndFlush(any())).thenThrow(new DataAccessResourceFailureException("injected outbox failure"));
        LedgerPostingService brokenPosting = new LedgerPostingService(users, accounts, payments, ledgerAccounts,
                journals, entries, brokenEvents, transactions, workflows);
        SimulatedFundingService brokenFunding = new SimulatedFundingService(users, accounts, payments, brokenPosting, transactions);
        assertThrows(DataAccessResourceFailureException.class,
                () -> brokenFunding.fund(admin.getId(), accountId, BigDecimal.ONE, "recover"));
        var pending = payment("recover");
        assertPendingWithoutEffects(pending);
        var resumed = fund("1", "recover");
        assertThat(resumed.id()).isEqualTo(pending.getId());
        assertThat(resumed.status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(journalCount(resumed.id())).isEqualTo(1);
        assertThat(eventCount(resumed.id())).isEqualTo(1);
    }

    private void assertPendingWithoutEffects(Payment pending) {
        assertThat(pending.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(pending.getVersion()).isZero();
        assertThat(journalCount(pending.getId())).isZero();
        assertThat(eventCount(pending.getId())).isZero();
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
    }

    @Test
    void shouldRollbackCommitTimeFailureAndRecheckRevokedActorBeforeRecovery() {
        jdbc.execute("CREATE FUNCTION reject_test_event() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'injected commit failure' USING ERRCODE='23514'; END $$");
        jdbc.execute("CREATE CONSTRAINT TRIGGER reject_test_event AFTER INSERT ON outbox_events DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION reject_test_event()");
        try {
            assertThrows(RuntimeException.class, () -> fund("1", "commit-failure"));
        } finally {
            jdbc.execute("DROP TRIGGER reject_test_event ON outbox_events");
            jdbc.execute("DROP FUNCTION reject_test_event()");
        }
        var pending = payment("commit-failure");
        assertPendingWithoutEffects(pending);
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", admin.getId());
        assertThrows(AccessDeniedException.class, () -> fund("1", "commit-failure"));
        jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?", admin.getId());
        assertThat(fund("1", "commit-failure").id()).isEqualTo(pending.getId());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldHandleConcurrentDuplicatesAndDistinctPayments(boolean duplicate) throws Exception {
        var executor = Executors.newFixedThreadPool(4);
        var ready = new CountDownLatch(4);
        var start = new CountDownLatch(1);
        try {
            List<Future<PaymentResponse>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String key = duplicate ? "concurrent" : "concurrent-" + i;
                results.add(executor.submit(() -> {
                    authenticate(admin.getId(), "ADMIN");
                    try {
                        ready.countDown();
                        if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start timeout");
                        return fund("0.10", key);
                    } finally { SecurityContextHolder.clearContext(); }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<UUID> ids = new ArrayList<>();
            for (var result : results) ids.add(result.get(30, TimeUnit.SECONDS).id());
            assertThat(ids.stream().distinct().count()).isEqualTo(duplicate ? 1 : 4);
            for (UUID id : ids) {
                assertThat(journalCount(id)).isEqualTo(1);
                assertThat(eventCount(id)).isEqualTo(1);
            }
            assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo(duplicate ? "0.10" : "0.40");
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTOR", "OWNER", "ACCOUNT"})
    void shouldWaitForConcurrentEligibilityOrAccountChange(String scenario) throws Exception {
        boolean actor = scenario.equals("ACTOR");
        var executor = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                String sql = scenario.equals("ACCOUNT") ? "UPDATE bank_accounts SET status='FROZEN' WHERE id=?"
                        : "UPDATE users SET status='SUSPENDED' WHERE id=?";
                try (var update = connection.prepareStatement(sql)) {
                    update.setObject(1, scenario.equals("ACCOUNT") ? accountId : actor ? admin.getId() : owner.getId());
                    update.executeUpdate();
                }
                var result = executor.submit(() -> {
                    authenticate(admin.getId(), "ADMIN");
                    try { started.countDown(); return fund("1", "suspended"); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThrows(TimeoutException.class, () -> result.get(500, TimeUnit.MILLISECONDS));
                connection.commit();
                if (actor) {
                    var failure = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS));
                    assertThat(failure.getCause()).isInstanceOf(AccessDeniedException.class);
                } else {
                    assertThat(result.get(10, TimeUnit.SECONDS).failureCode())
                            .isEqualTo(scenario.equals("ACCOUNT") ? "ACCOUNT_NOT_ACTIVE" : "OWNER_NOT_ELIGIBLE");
                }
                assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
            } finally { connection.rollback(); }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}

package com.securepay.integration;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;

import com.securepay.dto.response.PaymentResponse;
import com.securepay.entity.Payment;
import com.securepay.entity.User;
import com.securepay.enums.PaymentStatus;
import com.securepay.enums.PaymentType;
import com.securepay.exception.IdempotencyConflictException;
import com.securepay.exception.PaymentNotFoundException;
import com.securepay.repository.*;
import com.securepay.service.*;

class PaymentLifecycleIntegrationTest extends AbstractIntegrationTest {
    @Autowired private UserRepository users;
    @Autowired private BankAccountRepository accounts;
    @Autowired private PaymentRepository payments;
    @Autowired private LedgerAccountRepository ledgerAccounts;
    @Autowired private LedgerJournalRepository journals;
    @Autowired private LedgerEntryRepository entries;
    @Autowired private AccountService accountService;
    @Autowired private SimulatedFundingService funding;
    @Autowired private TransferService transfers;
    @Autowired private com.securepay.service.TransferWorkflowService workflows;
    @Autowired private LedgerPostingService posting;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;

    private User admin;
    private User sender;
    private User recipient;
    private UUID source;
    private UUID destination;

    private User user() {
        return users.saveAndFlush(new User("Lifecycle", "Test", UUID.randomUUID() + "@example.com", "test-hash"));
    }

    private void authenticate(UUID actorId, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                actorId.toString(), "unused", List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private UUID actor(boolean fund) { return fund ? admin.getId() : sender.getId(); }
    private String role(boolean fund) { return fund ? "ADMIN" : "CUSTOMER"; }
    private void authenticate(boolean fund) { authenticate(actor(fund), role(fund)); }

    @BeforeEach
    void setUp() {
        admin = user();
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", admin.getId());
        sender = user();
        recipient = user();
        source = accountService.createAccount(sender.getId()).id();
        destination = accountService.createAccount(recipient.getId()).id();
        authenticate(true);
        funding.fund(admin.getId(), source, new BigDecimal("20.00"), "seed");
    }

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    private PaymentResponse request(boolean fund, String amount, String key) {
        return fund ? funding.fund(actor(true), destination, new BigDecimal(amount), key)
                : transfers.transfer(actor(false), source, destination, new BigDecimal(amount), key);
    }

    private PaymentResponse post(boolean fund, UUID id) {
        return fund ? posting.postFunding(actor(true), id) : posting.postTransfer(actor(false), id);
    }

    private Payment find(boolean fund, String key) {
        return payments.findByInitiatedByIdAndTypeAndIdempotencyKey(actor(fund),
                fund ? PaymentType.SIMULATED_FUNDING : PaymentType.TRANSFER, key).orElseThrow();
    }

    private void failPosting(boolean fund, String key) {
        OutboxEventRepository brokenEvents = mock(OutboxEventRepository.class);
        when(brokenEvents.saveAndFlush(any())).thenThrow(new DataAccessResourceFailureException("injected posting failure"));
        LedgerPostingService broken = new LedgerPostingService(users, accounts, payments, ledgerAccounts,
                journals, entries, brokenEvents, transactions, workflows);
        assertThrows(DataAccessResourceFailureException.class, () -> {
            if (fund) new SimulatedFundingService(users, accounts, payments, broken, transactions)
                    .fund(actor(true), destination, BigDecimal.ONE, key);
            else new TransferService(users, accounts, payments, broken, transactions, workflows)
                    .transfer(actor(false), source, destination, BigDecimal.ONE, key);
        });
    }

    private UUID prepare(boolean fund, PaymentStatus state, String key) {
        authenticate(fund);
        if (state == PaymentStatus.PENDING) failPosting(fund, key);
        else {
            if (state == PaymentStatus.REJECTED) jdbc.update("UPDATE bank_accounts SET status='FROZEN' WHERE id=?", destination);
            try { request(fund, "1", key); }
            finally {
                if (state == PaymentStatus.REJECTED) jdbc.update("UPDATE bank_accounts SET status='ACTIVE' WHERE id=?", destination);
            }
        }
        Payment payment = find(fund, key);
        assertThat(payment.getStatus()).isEqualTo(state);
        return payment.getId();
    }

    private Map<String, Object> snapshot(UUID id) {
        return jdbc.queryForMap("""
                SELECT id,initiated_by,type,source_account_id,destination_account_id,amount,currency,status,
                       failure_code,idempotency_key,encode(request_hash,'hex') AS fingerprint,
                       created_at,updated_at,completed_at,version FROM payments WHERE id=?
                """, id);
    }

    private long journalCount(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_journals WHERE payment_id=?", Long.class, id);
    }

    private long eventCount(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE payment_id=?", Long.class, id);
    }

    private void assertBalances(String expectedSource, String expectedDestination) {
        assertThat(accounts.findById(source).orElseThrow().getBalance()).isEqualByComparingTo(expectedSource);
        assertThat(accounts.findById(destination).orElseThrow().getBalance()).isEqualByComparingTo(expectedDestination);
        for (UUID id : List.of(source, destination)) {
            BigDecimal ledger = jdbc.queryForObject("""
                    SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0)
                    FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id WHERE a.bank_account_id=?
                    """, BigDecimal.class, id);
            assertThat(accounts.findById(id).orElseThrow().getBalance()).isEqualByComparingTo(ledger);
        }
    }

    @ParameterizedTest
    @CsvSource({"true,PENDING", "true,COMPLETED", "true,REJECTED", "false,PENDING", "false,COMPLETED", "false,REJECTED"})
    void shouldAuthorizeEveryServiceAndDirectReplayWithoutMutatingPayment(boolean fund, PaymentStatus state) {
        UUID id = prepare(fund, state, "auth-replay");
        Map<String, Object> original = snapshot(id);
        long journalsBefore = journalCount(id), eventsBefore = eventCount(id);
        Runnable denyBoth = () -> {
            assertThrows(AccessDeniedException.class, () -> request(fund, "1", "auth-replay"));
            assertThrows(AccessDeniedException.class, () -> post(fund, id));
        };
        SecurityContextHolder.clearContext();
        denyBoth.run();
        authenticate(UUID.randomUUID(), role(fund));
        denyBoth.run();
        authenticate(actor(fund), fund ? "CUSTOMER" : "ADMIN");
        denyBoth.run();
        authenticate(fund);
        for (String status : List.of("SUSPENDED", "DISABLED")) {
            jdbc.update("UPDATE users SET status=? WHERE id=?", status, actor(fund));
            denyBoth.run();
        }
        jdbc.update("UPDATE users SET status='ACTIVE',role=? WHERE id=?", fund ? "CUSTOMER" : "ADMIN", actor(fund));
        denyBoth.run();
        jdbc.update("UPDATE users SET role=? WHERE id=?", role(fund), actor(fund));
        assertThat(snapshot(id)).isEqualTo(original);
        assertThat(journalCount(id)).isEqualTo(journalsBefore);
        assertThat(eventCount(id)).isEqualTo(eventsBefore);
        PaymentResponse replay = request(fund, "1.00", "auth-replay");
        assertThat(replay.id()).isEqualTo(id);
        assertThat(post(fund, id).id()).isEqualTo(id);
        if (state != PaymentStatus.PENDING) assertThat(snapshot(id)).isEqualTo(original);
        assertThat(journalCount(id)).isEqualTo(state == PaymentStatus.REJECTED ? 0 : 1);
        assertThat(eventCount(id)).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({"true,COMPLETED", "true,REJECTED", "false,COMPLETED", "false,REJECTED"})
    void shouldKeepTerminalOutcomeWhenRecipientBecomesIneligible(boolean fund, PaymentStatus state) {
        UUID id = prepare(fund, state, "terminal");
        var original = snapshot(id);
        jdbc.update("UPDATE bank_accounts SET status='CLOSED' WHERE id=?", destination);
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", recipient.getId());
        assertThat(request(fund, "1", "terminal").status()).isEqualTo(state);
        assertThat(post(fund, id).status()).isEqualTo(state);
        assertThat(snapshot(id)).isEqualTo(original);
        assertThat(eventCount(id)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "COMPLETED", "REJECTED"})
    void shouldProtectIdentityAndTerminalRowsAgainstDirectSql(PaymentStatus state) {
        UUID id = prepare(true, state, "database-guard");
        var original = snapshot(id);
        List<String> assignments = new ArrayList<>(List.of(
                "amount=amount+1", "idempotency_key='changed'", "request_hash=decode(repeat('00',32),'hex')",
                "initiated_by=gen_random_uuid()", "destination_account_id=gen_random_uuid()",
                "source_account_id=gen_random_uuid()", "currency='USD'", "created_at=created_at-interval '1 second'"));
        if (state != PaymentStatus.PENDING) assignments.addAll(List.of(
                "status='PENDING',completed_at=NULL,failure_code=NULL", "version=version+1",
                "updated_at=updated_at+interval '1 second'", "completed_at=created_at+interval '1 second'",
                "failure_code='changed'", "type=type"));
        for (String assignment : assignments) {
            var failure = assertThrows(DataAccessException.class,
                    () -> jdbc.update("UPDATE payments SET " + assignment + " WHERE id=?", id));
            assertThat(failure.getMostSpecificCause()).isInstanceOf(SQLException.class);
            assertThat(((SQLException) failure.getMostSpecificCause()).getSQLState()).isEqualTo("23514");
        }
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM payments WHERE id=?", id));
        assertThat(snapshot(id)).isEqualTo(original);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldResolveConcurrentConflictingKeyReuseToOneWinner(boolean fund) throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            List<Future<Object>> results = new ArrayList<>();
            for (String amount : List.of("3", "5")) {
                results.add(executor.submit(() -> {
                    authenticate(fund);
                    try {
                        start.await(10, TimeUnit.SECONDS);
                        try { return request(fund, amount, "conflict"); }
                        catch (IdempotencyConflictException ex) { return ex; }
                    } finally { SecurityContextHolder.clearContext(); }
                }));
            }
            List<Object> outcomes = new ArrayList<>();
            for (var result : results) outcomes.add(result.get(30, TimeUnit.SECONDS));
            assertThat(outcomes.stream().filter(PaymentResponse.class::isInstance).count()).isEqualTo(1);
            assertThat(outcomes.stream().filter(IdempotencyConflictException.class::isInstance).count()).isEqualTo(1);
            var winner = outcomes.stream().filter(PaymentResponse.class::isInstance).map(PaymentResponse.class::cast).findFirst().orElseThrow();
            assertThat(winner.status()).isEqualTo(PaymentStatus.COMPLETED);
            assertThat(journalCount(winner.id())).isEqualTo(1);
            assertThat(eventCount(winner.id())).isEqualTo(1);
            assertBalances(fund ? "20.00" : new BigDecimal("20.00").subtract(winner.amount()).toPlainString(), winner.amount().toPlainString());
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource({"true,false", "false,false", "true,true", "false,true"})
    void shouldRecoverExistingPendingPaymentConcurrentlyWithoutDuplicatePosting(boolean fund, boolean reject) throws Exception {
        UUID id = prepare(fund, PaymentStatus.PENDING, "pending-recovery");
        if (reject) jdbc.update("UPDATE bank_accounts SET status='FROZEN' WHERE id=?", destination);
        var executor = Executors.newFixedThreadPool(4);
        var start = new CyclicBarrier(4);
        try {
            List<Future<PaymentResponse>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                boolean direct = i % 2 == 0;
                results.add(executor.submit(() -> {
                    authenticate(fund);
                    try {
                        start.await(10, TimeUnit.SECONDS);
                        return direct ? post(fund, id) : request(fund, "1.000", "pending-recovery");
                    } finally { SecurityContextHolder.clearContext(); }
                }));
            }
            for (var result : results) {
                var recovered = result.get(30, TimeUnit.SECONDS);
                assertThat(recovered.id()).isEqualTo(id);
                assertThat(recovered.status()).isEqualTo(reject ? PaymentStatus.REJECTED : PaymentStatus.COMPLETED);
            }
            assertThat(journalCount(id)).isEqualTo(reject ? 0 : 1);
            assertThat(eventCount(id)).isEqualTo(1);
            assertThat(find(fund, "pending-recovery").getVersion()).isEqualTo(1);
            assertBalances(fund || reject ? "20.00" : "19.00", reject ? "0.00" : "1.00");
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource({"true,PENDING", "true,COMPLETED", "true,REJECTED", "false,PENDING", "false,COMPLETED", "false,REJECTED"})
    void shouldRejectConflictingRequestsInEveryLifecycleStateWithoutPosting(boolean fund, PaymentStatus state) {
        UUID id = prepare(fund, state, "conflict-state");
        Map<String, Object> original = snapshot(id);
        long journalsBefore = journalCount(id), eventsBefore = eventCount(id);
        assertThrows(IdempotencyConflictException.class, () -> request(fund, "2", "conflict-state"));
        UUID other = accountService.createAccount(sender.getId()).id();
        if (fund) {
            assertThrows(IdempotencyConflictException.class,
                    () -> funding.fund(actor(true), other, BigDecimal.ONE, "conflict-state"));
        } else {
            assertThrows(IdempotencyConflictException.class,
                    () -> transfers.transfer(actor(false), source, other, BigDecimal.ONE, "conflict-state"));
            assertThrows(IdempotencyConflictException.class,
                    () -> transfers.transfer(actor(false), other, destination, BigDecimal.ONE, "conflict-state"));
        }
        assertThat(snapshot(id)).isEqualTo(original);
        assertThat(journalCount(id)).isEqualTo(journalsBefore);
        assertThat(eventCount(id)).isEqualTo(eventsBefore);
        assertBalances(fund || state != PaymentStatus.COMPLETED ? "20.00" : "19.00",
                state == PaymentStatus.COMPLETED ? "1.00" : "0.00");
    }

    @Test
    void shouldScopeIdenticalKeysByActorAndPreserveOperationIsolation() {
        authenticate(false);
        var first = transfers.transfer(sender.getId(), source, destination, BigDecimal.ONE, "shared-key");
        authenticate(recipient.getId(), "CUSTOMER");
        var second = transfers.transfer(recipient.getId(), destination, source, BigDecimal.ONE, "shared-key");
        assertThat(first.id()).isNotEqualTo(second.id());
        authenticate(false);
        assertThrows(PaymentNotFoundException.class, () -> posting.postTransfer(sender.getId(), second.id()));
        assertBalances("20.00", "0.00");
        // A role change allows the same actor to exercise the other operation's key scope.
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", sender.getId());
        authenticate(sender.getId(), "ADMIN");
        var fundingPayment = funding.fund(sender.getId(), destination, BigDecimal.ONE, "shared-key");
        assertThat(fundingPayment.id()).isNotEqualTo(first.id());
        assertThrows(AccessDeniedException.class,
                () -> transfers.transfer(sender.getId(), source, destination, BigDecimal.ONE, "shared-key"));
        jdbc.update("UPDATE users SET role='CUSTOMER' WHERE id=?", sender.getId());
        authenticate(false);
        assertThat(transfers.transfer(sender.getId(), source, destination, BigDecimal.ONE, "shared-key").id()).isEqualTo(first.id());
        assertThrows(AccessDeniedException.class, () -> funding.fund(sender.getId(), destination, BigDecimal.ONE, "shared-key"));
        assertBalances("20.00", "1.00");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldTreatKeysAsOpaqueAndPreserveDistinctPayments(boolean fund) {
        authenticate(fund);
        List<UUID> ids = new ArrayList<>();
        for (String key : List.of("Opaque-Key", "opaque-key", " Opaque-Key ")) {
            var result = request(fund, "1", key);
            ids.add(result.id());
            assertThat(request(fund, "1.00", key).id()).isEqualTo(result.id());
            assertThat(journalCount(result.id())).isEqualTo(1);
            assertThat(eventCount(result.id())).isEqualTo(1);
        }
        assertThat(ids.stream().distinct().count()).isEqualTo(3);
        assertBalances(fund ? "20.00" : "17.00", "3.00");
    }
}

package com.securepay.integration;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.securepay.entity.BankAccount;
import com.securepay.entity.User;
import com.securepay.exception.AccountCreationException;
import com.securepay.exception.AccountNotFoundException;
import com.securepay.exception.UserNotFoundException;
import com.securepay.repository.BankAccountRepository;
import com.securepay.repository.UserRepository;
import com.securepay.repository.LedgerAccountRepository;
import com.securepay.service.AccountNumberGenerator;
import com.securepay.service.AccountService;

class AccountServiceIntegrationTest extends AbstractIntegrationTest {
    @Autowired private LedgerAccountRepository ledgerAccounts;
    @Autowired private AccountService service;
    @Autowired private BankAccountRepository accounts;
    @Autowired private UserRepository users;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    private User owner;
    private static final String NUMBER = "00000000000000000001";

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM ledger_accounts WHERE bank_account_id IS NOT NULL");
        accounts.deleteAll();
        users.deleteAll();
        owner = users.saveAndFlush(new User("Test", "Owner", "owner@example.com", "hash"));
    }

    @Autowired private javax.sql.DataSource dataSource;

    @ParameterizedTest
    @ValueSource(strings = {"status = 'SUSPENDED'", "role = 'ADMIN'"})
    void shouldWaitForConcurrentEligibilityChangeBeforeCreating(String change) throws Exception {
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        var started = new java.util.concurrent.CountDownLatch(1);
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (var update = connection.prepareStatement("UPDATE users SET " + change + " WHERE id = ?")) {
                    update.setObject(1, owner.getId());
                    update.executeUpdate();
                }
                var result = executor.submit(() -> {
                    started.countDown();
                    return service.createAccount(owner.getId());
                });
                assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThrows(java.util.concurrent.TimeoutException.class,
                        () -> result.get(500, java.util.concurrent.TimeUnit.MILLISECONDS));
                connection.commit();
                var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> result.get(10, java.util.concurrent.TimeUnit.SECONDS));
                assertThat(failure.getCause()).isInstanceOf(AccessDeniedException.class);
                assertThat(accounts.count()).isZero();
            } finally {
                connection.rollback();
            }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void shouldRecoverFromConcurrentAccountNumberCollision() throws Exception {
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        var ready = new java.util.concurrent.CyclicBarrier(2);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        AccountNumberGenerator generator = mock(AccountNumberGenerator.class);
        when(generator.generate()).thenAnswer(call -> {
            if (calls.incrementAndGet() <= 2) {
                ready.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return NUMBER;
            }
            return "00000000000000000002";
        });
        AccountService concurrentService = new AccountService(accounts, users, generator, transactions, ledgerAccounts);
        try {
            var first = executor.submit(() -> concurrentService.createAccount(owner.getId()));
            var second = executor.submit(() -> concurrentService.createAccount(owner.getId()));
            var a = first.get(15, java.util.concurrent.TimeUnit.SECONDS);
            var b = second.get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(a.id()).isNotEqualTo(b.id());
            assertThat(a.accountNumber()).isNotEqualTo(b.accountNumber());
            assertThat(accounts.count()).isEqualTo(2);
            assertThat(calls.get()).isEqualTo(3);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void shouldAtomicallyRollbackFailedLedgerProvisioning() {
        long before = accounts.count();
        LedgerAccountRepository failing = mock(LedgerAccountRepository.class);
        when(failing.saveAndFlush(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("ledger failure"));
        AccountService failingService = new AccountService(accounts, users, new AccountNumberGenerator(), transactions, failing);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> failingService.createAccount(owner.getId()));
        assertThat(accounts.count()).isEqualTo(before);
        assertThat(ledgerAccounts.findAll()).noneMatch(a -> a.getBankAccount() != null);
    }

    @Test
    void shouldPersistAndReturnOnlyOwnedAccounts() {
        var first = service.createAccount(owner.getId());
        var second = service.createAccount(owner.getId());
        User other = users.saveAndFlush(new User("Other", "Owner", "other@example.com", "hash"));
        var theirs = service.createAccount(other.getId());
        assertThat(first.id()).isNotNull();
        assertThat(first.accountNumber()).matches("[0-9]{20}");
        assertThat(first.currency()).isEqualTo("EUR");
        assertThat(first.balance()).isEqualByComparingTo("0.00");
        assertThat(first.status().name()).isEqualTo("ACTIVE");
        assertThat(first.createdAt()).isNotNull();
        assertThat(first.updatedAt()).isEqualTo(first.createdAt());
        assertThat(service.listAccounts(owner.getId())).extracting(a -> a.id())
                .containsExactlyInAnyOrder(first.id(), second.id());
        assertThat(service.getAccount(owner.getId(), first.id()).accountNumber()).isEqualTo(first.accountNumber());
        assertThrows(AccountNotFoundException.class, () -> service.getAccount(owner.getId(), theirs.id()));
        assertThrows(AccountNotFoundException.class, () -> service.getAccount(owner.getId(), UUID.randomUUID()));
    }

    @Test
    void shouldReturnEmptyListAndRejectMissingUser() {
        assertThat(service.listAccounts(owner.getId())).isEmpty();
        assertThrows(UserNotFoundException.class, () -> service.createAccount(UUID.randomUUID()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "DISABLED", "ADMIN"})
    void shouldEnforceCurrentOwnerEligibility(String value) {
        var account = service.createAccount(owner.getId());
        if (value.equals("ADMIN")) {
            jdbc.update("UPDATE users SET role = ? WHERE id = ?", value, owner.getId());
        } else {
            jdbc.update("UPDATE users SET status = ? WHERE id = ?", value, owner.getId());
        }
        assertThrows(AccessDeniedException.class, () -> service.createAccount(owner.getId()));
        assertThrows(AccessDeniedException.class, () -> service.listAccounts(owner.getId()));
        assertThrows(AccessDeniedException.class, () -> service.getAccount(owner.getId(), account.id()));
        assertThat(accounts.count()).isEqualTo(1);
    }

    @Test
    void shouldRetryRealUniqueViolationInFreshTransaction() {
        accounts.saveAndFlush(new BankAccount(owner, NUMBER));
        AccountNumberGenerator generator = mock(AccountNumberGenerator.class);
        when(generator.generate()).thenReturn(NUMBER, "00000000000000000002");
        AccountService retryService = new AccountService(accounts, users, generator, transactions, ledgerAccounts);
        var created = retryService.createAccount(owner.getId());
        assertThat(created.accountNumber()).isEqualTo("00000000000000000002");
        assertThat(accounts.count()).isEqualTo(2);
        verify(generator, times(2)).generate();
    }

    @Test
    void shouldBoundRealCollisionsAndLeaveNoPartialAccounts() {
        accounts.saveAndFlush(new BankAccount(owner, NUMBER));
        AccountNumberGenerator generator = mock(AccountNumberGenerator.class);
        when(generator.generate()).thenReturn(NUMBER);
        AccountService retryService = new AccountService(accounts, users, generator, transactions, ledgerAccounts);
        assertThrows(AccountCreationException.class, () -> retryService.createAccount(owner.getId()));
        verify(generator, times(5)).generate();
        assertThat(accounts.count()).isEqualTo(1);
        assertThat(service.createAccount(owner.getId())).isNotNull();
    }

    @Test
    void shouldKeepCallerTransactionUsableAfterCollision() {
        accounts.saveAndFlush(new BankAccount(owner, NUMBER));
        AccountNumberGenerator generator = mock(AccountNumberGenerator.class);
        when(generator.generate()).thenReturn(NUMBER, "00000000000000000002");
        AccountService retryService = new AccountService(accounts, users, generator, transactions, ledgerAccounts);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            retryService.createAccount(owner.getId());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM bank_accounts", Long.class)).isEqualTo(2);
            assertThat(tx.isRollbackOnly()).isFalse();
        });
    }
}

package com.securepay.integration;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.securepay.entity.BankAccount;
import com.securepay.entity.User;
import com.securepay.enums.AccountStatus;
import com.securepay.repository.BankAccountRepository;
import com.securepay.repository.UserRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.OptimisticLockException;

class BankAccountIntegrationTest extends AbstractIntegrationTest {

    @Autowired private BankAccountRepository accounts;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private PlatformTransactionManager transactionManager;

    private User owner;
    private String number;

    @BeforeEach
    void setUp() {
        number = new com.securepay.service.AccountNumberGenerator().generate();
        owner = users.saveAndFlush(new User("Test", "Owner", UUID.randomUUID() + "@example.com", "test-hash"));
    }

    @Test
    void shouldApplyV2AndPersistDefaultsWithLazyOwner() {
        assertThat(jdbc.queryForObject(
                "SELECT success FROM flyway_schema_history WHERE version = '2'", Boolean.class)).isTrue();
        BankAccount saved = accounts.saveAndFlush(new BankAccount(owner, number));
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            BankAccount loaded = accounts.findById(saved.getId()).orElseThrow();
            assertThat(loaded.getAccountNumber()).isEqualTo(number);
            assertThat(loaded.getCurrency()).isEqualTo("EUR");
            assertThat(loaded.getBalance()).isEqualByComparingTo("0.00");
            assertThat(loaded.getStatus()).isEqualTo(AccountStatus.ACTIVE);
            assertThat(loaded.getVersion()).isZero();
            assertThat(loaded.getCreatedAt()).isNotNull();
            assertThat(loaded.getUpdatedAt()).isEqualTo(loaded.getCreatedAt());
            assertThat(Hibernate.isInitialized(loaded.getUser())).isFalse();
            assertThat(loaded.getUser().getId()).isEqualTo(owner.getId());
        });
    }

    @Test
    void shouldRoundTripPreciseBalanceAndUpdateVersionAndTimestamp() {
        BankAccount saved = accounts.saveAndFlush(new BankAccount(owner, number));
        Instant createdAt = accounts.findById(saved.getId()).orElseThrow().getCreatedAt();
        EntityManager em = entityManagerFactory.createEntityManager();
        try {
            em.getTransaction().begin();
            BankAccount managed = em.find(BankAccount.class, saved.getId());
            LedgerTestSupport.fund(em, managed, new BigDecimal("12345678901234567.89"));
            managed.setStatus(AccountStatus.FROZEN);
            em.getTransaction().commit();
        } finally {
            if (em.getTransaction().isActive()) em.getTransaction().rollback();
            em.close();
        }
        BankAccount updated = accounts.findById(saved.getId()).orElseThrow();
        BankAccount loaded = accounts.findById(saved.getId()).orElseThrow();
        assertThat(loaded.getBalance()).isEqualByComparingTo("12345678901234567.89");
        assertThat(loaded.getStatus()).isEqualTo(AccountStatus.FROZEN);
        assertThat(loaded.getVersion()).isEqualTo(1L);
        assertThat(loaded.getCreatedAt()).isEqualTo(createdAt);
        assertThat(updated.getUpdatedAt()).isAfterOrEqualTo(createdAt);
        assertThrows(ArithmeticException.class, () -> loaded.setBalance(new BigDecimal("1.001")));
        assertThrows(IllegalArgumentException.class, () -> loaded.setBalance(new BigDecimal("-0.01")));
    }

    @Test
    void shouldScopeQueriesToOwnerAndAllowMultipleAccounts() {
        User other = users.saveAndFlush(new User("Other", "Owner", "other@example.com", "test-hash"));
        BankAccount first = accounts.saveAndFlush(new BankAccount(owner, number));
        BankAccount second = accounts.saveAndFlush(new BankAccount(owner, "00000000000000000002"));
        BankAccount theirs = accounts.saveAndFlush(new BankAccount(other, "00000000000000000003"));
        assertThat(accounts.findAllByUserId(owner.getId())).extracting(BankAccount::getId)
                .containsExactlyInAnyOrder(first.getId(), second.getId());
        assertThat(accounts.findByIdAndUserId(first.getId(), owner.getId())).isPresent();
        assertThat(accounts.findByIdAndUserId(theirs.getId(), owner.getId())).isEmpty();
        assertThat(accounts.findByAccountNumberAndUserId(number, owner.getId())).isPresent();
        assertThat(accounts.findByAccountNumberAndUserId(number, other.getId())).isEmpty();
        assertThat(accounts.findAllByUserId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void shouldEnforceUniqueNumbersAndRetainOwner() {
        accounts.saveAndFlush(new BankAccount(owner, number));
        assertThrows(DataIntegrityViolationException.class,
                () -> accounts.saveAndFlush(new BankAccount(owner, number)));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("DELETE FROM users WHERE id = ?", owner.getId()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "user_id = NULL", "user_id = gen_random_uuid()",
            "account_number = NULL", "account_number = '123'",
            "account_number = 'ABCDEFGHIJKLMNOPQRST'",
            "currency = 'USD'", "currency = NULL",
            "balance = -0.01", "balance = 'NaN'::numeric", "balance = NULL",
            "balance = 100000000000000000.00",
            "status = 'INVALID'", "status = NULL",
            "version = -1", "version = NULL",
            "created_at = NULL", "updated_at = NULL",
            "updated_at = created_at - INTERVAL '1 second'"
    })
    void shouldEnforceDatabaseConstraints(String assignment) {
        BankAccount saved = accounts.saveAndFlush(new BankAccount(owner, number));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE bank_accounts SET " + assignment + " WHERE id = ?", saved.getId()));
    }

    @Test
    void shouldRejectStaleUpdateWithoutLosingCommittedBalance() {
        BankAccount saved = accounts.saveAndFlush(new BankAccount(owner, number));
        EntityManager first = entityManagerFactory.createEntityManager();
        EntityManager second = entityManagerFactory.createEntityManager();
        try {
            first.getTransaction().begin();
            second.getTransaction().begin();
            BankAccount firstCopy = first.find(BankAccount.class, saved.getId());
            BankAccount staleCopy = second.find(BankAccount.class, saved.getId());
            LedgerTestSupport.fund(first, firstCopy, new BigDecimal("100.00"));
            first.getTransaction().commit();
            staleCopy.setBalance(new BigDecimal("200.00"));
            assertThrows(OptimisticLockException.class, second::flush);
            second.getTransaction().rollback();
            BankAccount loaded = accounts.findById(saved.getId()).orElseThrow();
            assertThat(loaded.getBalance()).isEqualByComparingTo("100.00");
            assertThat(loaded.getVersion()).isEqualTo(1L);
        } finally {
            if (first.getTransaction().isActive()) first.getTransaction().rollback();
            if (second.getTransaction().isActive()) second.getTransaction().rollback();
            first.close();
            second.close();
        }
    }
}

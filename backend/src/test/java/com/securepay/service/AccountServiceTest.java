package com.securepay.service;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import com.securepay.entity.BankAccount;
import com.securepay.entity.User;
import com.securepay.enums.Role;
import com.securepay.enums.UserStatus;
import com.securepay.exception.*;
import com.securepay.repository.BankAccountRepository;
import com.securepay.repository.UserRepository;
import com.securepay.repository.LedgerAccountRepository;

class AccountServiceTest {
    private final BankAccountRepository accounts = mock(BankAccountRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AccountNumberGenerator numbers = mock(AccountNumberGenerator.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final UUID userId = UUID.randomUUID();
    private final LedgerAccountRepository ledgerAccounts = mock(LedgerAccountRepository.class);
    private AccountService service;

    @BeforeEach
    void setUp() {
        User user = mock(User.class);
        when(user.getRole()).thenReturn(Role.CUSTOMER);
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(users.findByIdForAccountCreation(userId)).thenReturn(Optional.of(user));
        when(transactions.getTransaction(any())).thenAnswer(call -> {
            TransactionDefinition definition = call.getArgument(0);
            assertThat(definition.getPropagationBehavior())
                    .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            return mock(TransactionStatus.class);
        });
        service = new AccountService(accounts, users, numbers, transactions, ledgerAccounts);
    }

    @Test
    void shouldCreateWithSafeDefaultsAndMapResponse() {
        when(numbers.generate()).thenReturn("00000000000000000001");
        when(accounts.saveAndFlush(any())).thenAnswer(call -> {
            BankAccount account = call.getArgument(0);
            org.springframework.test.util.ReflectionTestUtils.setField(account, "id", UUID.randomUUID());
            return account;
        });
        var response = service.createAccount(userId);
        assertThat(response.accountNumber()).isEqualTo("00000000000000000001");
        assertThat(response.balance()).isEqualByComparingTo("0.00");
        assertThat(response.currency()).isEqualTo("EUR");
        assertThat(response.status().name()).isEqualTo("ACTIVE");
        verify(transactions).commit(any());
    }

    @Test
    void shouldRollbackBankAccountWhenLedgerProvisioningFails() {
        when(numbers.generate()).thenReturn("00000000000000000001");
        when(accounts.saveAndFlush(any())).thenAnswer(call -> {
            BankAccount account = call.getArgument(0);
            org.springframework.test.util.ReflectionTestUtils.setField(account, "id", UUID.randomUUID());
            return account;
        });
        when(ledgerAccounts.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("ledger failure"));
        assertThrows(DataIntegrityViolationException.class, () -> service.createAccount(userId));
        verify(transactions).rollback(any());
        verify(transactions, never()).commit(any());
        verify(numbers).generate();
    }

    @Test
    void shouldBoundCollisionRetriesAndRollBackEveryAttempt() {
        when(numbers.generate()).thenReturn("00000000000000000001");
        when(accounts.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("collision",
                new ConstraintViolationException("collision", new SQLException("duplicate", "23505"),
                        "uk_bank_accounts_account_number")));
        assertThrows(AccountCreationException.class, () -> service.createAccount(userId));
        verify(numbers, times(5)).generate();
        verify(transactions, times(5)).rollback(any());
        verify(transactions, never()).commit(any());
    }

    @Test
    void shouldNotRetryOtherIntegrityFailures() {
        when(numbers.generate()).thenReturn("00000000000000000001");
        when(accounts.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("other failure"));
        assertThrows(DataIntegrityViolationException.class, () -> service.createAccount(userId));
        verify(numbers).generate();
    }

    @Test
    void shouldNotRetryDifferentConstraintsOrSqlStates() {
        when(numbers.generate()).thenReturn("00000000000000000001");
        for (String[] failure : new String[][] {
                {"23505", "other_unique_constraint"}, {"23514", "uk_bank_accounts_account_number"}}) {
            reset(accounts);
            when(accounts.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("failure",
                    new ConstraintViolationException("failure", new SQLException("failure", failure[0]), failure[1])));
            assertThrows(DataIntegrityViolationException.class, () -> service.createAccount(userId));
            verify(accounts).saveAndFlush(any());
        }
    }

    @Test
    void shouldUseOwnershipQueriesAndHideMissingAccounts() {
        UUID accountId = UUID.randomUUID();
        when(accounts.findAllByUserId(userId)).thenReturn(List.of());
        when(accounts.findByIdAndUserId(accountId, userId)).thenReturn(Optional.empty());
        assertThat(service.listAccounts(userId)).isEmpty();
        assertThrows(AccountNotFoundException.class, () -> service.getAccount(userId, accountId));
        verify(accounts, never()).findById(any());
    }

    @Test
    void shouldRejectMissingOwner() {
        when(users.findByIdForAccountCreation(userId)).thenReturn(Optional.empty());
        assertThrows(UserNotFoundException.class, () -> service.createAccount(userId));
        verifyNoInteractions(accounts, numbers);
    }

    @Test
    void shouldRejectIneligibleOwnerAcrossAllOperations() {
        User user = mock(User.class);
        when(user.getRole()).thenReturn(Role.ADMIN);
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(users.findByIdForAccountCreation(userId)).thenReturn(Optional.of(user));
        assertThrows(AccessDeniedException.class, () -> service.createAccount(userId));
        assertThrows(AccessDeniedException.class, () -> service.listAccounts(userId));
        assertThrows(AccessDeniedException.class, () -> service.getAccount(userId, UUID.randomUUID()));
        verifyNoInteractions(accounts, numbers);
    }

    @Test
    void shouldTranslateMissingAccountTo404() {
        var response = new GlobalExceptionHandler().handleAccountNotFound(
                new AccountNotFoundException(), new MockHttpServletRequest("GET", "/test"));
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody().message()).isEqualTo("Account not found");
    }

    @Test
    void shouldGenerateTwentyDecimalDigits() {
        AccountNumberGenerator generator = new AccountNumberGenerator();
        for (int i = 0; i < 100; i++) {
            assertThat(generator.generate()).matches("[0-9]{20}");
        }
    }
}

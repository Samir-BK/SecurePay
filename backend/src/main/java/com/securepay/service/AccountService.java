package com.securepay.service;

import java.util.List;
import java.util.UUID;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.securepay.dto.response.AccountResponse;
import com.securepay.entity.BankAccount;
import com.securepay.entity.LedgerAccount;
import com.securepay.repository.LedgerAccountRepository;
import com.securepay.entity.User;
import com.securepay.enums.Role;
import com.securepay.enums.UserStatus;
import com.securepay.exception.AccountCreationException;
import com.securepay.exception.AccountNotFoundException;
import com.securepay.exception.UserNotFoundException;
import com.securepay.mapper.AccountMapper;
import com.securepay.repository.BankAccountRepository;
import com.securepay.repository.UserRepository;

@Service
public class AccountService {

    private static final int MAX_CREATION_ATTEMPTS = 5;
    private static final String NUMBER_CONSTRAINT = "uk_bank_accounts_account_number";

    private final BankAccountRepository accounts;
    private final UserRepository users;
    private final LedgerAccountRepository ledgerAccounts;
    private final AccountNumberGenerator numbers;
    private final TransactionTemplate creationTransaction;

    public AccountService(BankAccountRepository accounts, UserRepository users,
            AccountNumberGenerator numbers, PlatformTransactionManager transactionManager,
            LedgerAccountRepository ledgerAccounts) {
        this.accounts = accounts;
        this.ledgerAccounts = ledgerAccounts;
        this.users = users;
        this.numbers = numbers;
        this.creationTransaction = new TransactionTemplate(transactionManager);
        this.creationTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // Each attempt commits or rolls back before the next attempt starts.
    // Account creation commits independently of any transaction in the caller.
    public AccountResponse createAccount(UUID userId) {
        for (int attempt = 0; attempt < MAX_CREATION_ATTEMPTS; attempt++) {
            try {
                return creationTransaction.execute(tx -> {
                    // Hold eligibility stable until this attempt commits or rolls back.
                    User owner = requireActiveCustomer(users.findByIdForAccountCreation(userId)
                            .orElseThrow(UserNotFoundException::new));
                    BankAccount account = new BankAccount(owner, numbers.generate());
                    BankAccount saved = accounts.saveAndFlush(account);
                    ledgerAccounts.saveAndFlush(LedgerAccount.forCustomer(saved));
                    return AccountMapper.toResponse(saved);
                });
            } catch (DataIntegrityViolationException ex) {
                if (!isAccountNumberCollision(ex)) {
                    throw ex;
                }
            }
        }
        throw new AccountCreationException();
    }

    @Transactional(readOnly = true)
    public List<AccountResponse> listAccounts(UUID userId) {
        requireActiveCustomer(userId);
        return accounts.findAllByUserId(userId).stream()
                .map(AccountMapper::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public AccountResponse getAccount(UUID userId, UUID accountId) {
        requireActiveCustomer(userId);
        return accounts.findByIdAndUserId(accountId, userId)
                .map(AccountMapper::toResponse)
                .orElseThrow(AccountNotFoundException::new);
    }

    private User requireActiveCustomer(UUID userId) {
        return requireActiveCustomer(users.findById(userId).orElseThrow(UserNotFoundException::new));
    }

    private User requireActiveCustomer(User user) {
        if (user.getRole() != Role.CUSTOMER || user.getStatus() != UserStatus.ACTIVE) {
            throw new AccessDeniedException("An active CUSTOMER account is required");
        }
        return user;
    }

    private boolean isAccountNumberCollision(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation) {
                return "23505".equals(violation.getSQLState())
                        && NUMBER_CONSTRAINT.equals(violation.getConstraintName());
            }
        }
        return false;
    }
}

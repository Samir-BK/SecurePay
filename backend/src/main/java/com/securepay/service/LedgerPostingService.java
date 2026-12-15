package com.securepay.service;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.securepay.dto.response.PaymentResponse;
import com.securepay.entity.BankAccount;
import com.securepay.entity.LedgerAccount;
import com.securepay.entity.LedgerEntry;
import com.securepay.entity.LedgerJournal;
import com.securepay.entity.LedgerMoney;
import com.securepay.entity.OutboxEvent;
import com.securepay.entity.Payment;
import com.securepay.entity.User;
import com.securepay.enums.AccountStatus;
import com.securepay.enums.EntrySide;
import com.securepay.enums.PaymentStatus;
import com.securepay.enums.PaymentType;
import com.securepay.enums.Role;
import com.securepay.enums.UserStatus;
import com.securepay.exception.PaymentNotFoundException;
import com.securepay.exception.AccountNotFoundException;
import com.securepay.mapper.PaymentMapper;
import com.securepay.repository.BankAccountRepository;
import com.securepay.repository.LedgerAccountRepository;
import com.securepay.repository.LedgerEntryRepository;
import com.securepay.repository.LedgerJournalRepository;
import com.securepay.repository.OutboxEventRepository;
import com.securepay.repository.PaymentRepository;
import com.securepay.repository.UserRepository;

@Service
public class LedgerPostingService {
    private static final BigDecimal MAX_BALANCE = new BigDecimal("99999999999999999.99");
    private static final int MAX_ATTEMPTS = 3;
    private final UserRepository users;
    private final BankAccountRepository accounts;
    private final PaymentRepository payments;
    private final LedgerAccountRepository ledgerAccounts;
    private final LedgerJournalRepository journals;
    private final LedgerEntryRepository entries;
    private final OutboxEventRepository events;
    private final TransactionTemplate postingTransaction;

    public LedgerPostingService(UserRepository users, BankAccountRepository accounts,
            PaymentRepository payments, LedgerAccountRepository ledgerAccounts,
            LedgerJournalRepository journals, LedgerEntryRepository entries, OutboxEventRepository events,
            PlatformTransactionManager transactions) {
        this.users = users;
        this.accounts = accounts;
        this.payments = payments;
        this.ledgerAccounts = ledgerAccounts;
        this.journals = journals;
        this.entries = entries;
        this.events = events;
        postingTransaction = new TransactionTemplate(transactions);
        postingTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        postingTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PaymentResponse postFunding(UUID actorId, UUID paymentId) {
        FundingAuthorization.requirePrincipal(actorId);
        return postWithRetries(actorId, paymentId, PaymentType.SIMULATED_FUNDING);
    }

    public PaymentResponse postTransfer(UUID actorId, UUID paymentId) {
        CustomerPaymentAuthorization.requirePrincipal(actorId);
        return postWithRetries(actorId, paymentId, PaymentType.TRANSFER);
    }

    private PaymentResponse postWithRetries(UUID actorId, UUID paymentId, PaymentType type) {
        for (int attempt = 1; ; attempt++) {
            try {
                return postingTransaction.execute(tx -> post(actorId, paymentId, type));
            } catch (RuntimeException ex) {
                if (attempt >= MAX_ATTEMPTS || !isRetryable(ex)) throw ex;
            }
        }
    }

    private PaymentResponse post(UUID actorId, UUID paymentId, PaymentType type) {
        // Global hierarchy: payment -> users in PostgreSQL UUID order -> bank accounts in UUID order.
        Payment payment = payments.findByIdForUpdate(paymentId).orElseThrow(PaymentNotFoundException::new);
        if (!payment.getInitiatedBy().getId().equals(actorId) || payment.getType() != type) {
            throw new PaymentNotFoundException();
        }
        UUID destinationId = payment.getDestinationAccount().getId();
        UUID sourceId = type == PaymentType.TRANSFER ? payment.getSourceAccount().getId() : null;
        List<UUID> accountIds = (sourceId == null ? List.of(destinationId) : List.of(sourceId, destinationId))
                .stream().distinct().sorted(Comparator.comparing(UUID::toString)).toList();
        // Scalar lookups avoid initializing stale entities before write locks are acquired.
        Map<UUID, UUID> ownerIds = new HashMap<>();
        for (UUID id : accountIds) {
            ownerIds.put(id, accounts.findOwnerIdById(id)
                    .orElseThrow(() -> new IllegalStateException("Payment account is missing")));
        }
        Map<UUID, User> lockedUsers = new HashMap<>();
        var userIds = new java.util.ArrayList<>(ownerIds.values());
        userIds.add(actorId);
        userIds.stream().distinct().sorted(Comparator.comparing(UUID::toString)).forEach(id ->
                lockedUsers.put(id, users.findByIdForPaymentPosting(id)
                        .orElseThrow(() -> new AccessDeniedException("Payment user is unavailable"))));
        if (type == PaymentType.SIMULATED_FUNDING) FundingAuthorization.requireEligibleAdmin(lockedUsers.get(actorId));
        else {
            CustomerPaymentAuthorization.requireEligibleCustomer(lockedUsers.get(actorId));
            if (!actorId.equals(ownerIds.get(sourceId))) throw new AccountNotFoundException();
        }
        if (payment.getStatus() != PaymentStatus.PENDING) return PaymentMapper.toResponse(payment);

        Map<UUID, BankAccount> lockedAccounts = new HashMap<>();
        for (UUID id : accountIds) {
            BankAccount account = accounts.findByIdForUpdate(id)
                    .orElseThrow(() -> new IllegalStateException("Payment account is missing"));
            if (!account.getUser().getId().equals(ownerIds.get(id))) {
                throw new IllegalStateException("Account ownership changed during posting; retry the request");
            }
            lockedAccounts.put(id, account);
        }
        for (UUID id : accountIds) {
            User owner = lockedUsers.get(ownerIds.get(id));
            if (owner.getRole() != Role.CUSTOMER || owner.getStatus() != UserStatus.ACTIVE) {
                return reject(payment, "OWNER_NOT_ELIGIBLE");
            }
            if (lockedAccounts.get(id).getStatus() != AccountStatus.ACTIVE) return reject(payment, "ACCOUNT_NOT_ACTIVE");
            if (!"EUR".equals(lockedAccounts.get(id).getCurrency())) throw new IllegalStateException("Unsupported payment currency");
        }
        if (!"EUR".equals(payment.getCurrency())) throw new IllegalStateException("Unsupported payment currency");
        BigDecimal amount = LedgerMoney.positive(payment.getAmount());
        BankAccount destination = lockedAccounts.get(destinationId);
        BankAccount source = sourceId == null ? null : lockedAccounts.get(sourceId);
        if (source != null && source.getBalance().compareTo(amount) < 0) return reject(payment, "INSUFFICIENT_FUNDS");
        BigDecimal newBalance = destination.getBalance().add(amount);
        if (newBalance.compareTo(MAX_BALANCE) > 0) return reject(payment, "BALANCE_OVERFLOW");
        LedgerAccount debit = source == null
                ? ledgerAccounts.findByCode("SIMULATED_CLEARING_EUR")
                    .orElseThrow(() -> new IllegalStateException("Simulated clearing account is missing"))
                : ledgerAccounts.findByBankAccountId(sourceId)
                    .orElseThrow(() -> new IllegalStateException("Source ledger account is missing"));
        LedgerAccount credit = ledgerAccounts.findByBankAccountId(destinationId)
                .orElseThrow(() -> new IllegalStateException("Destination ledger account is missing"));
        Map<UUID, BigDecimal> balances = new HashMap<>();
        balances.put(destinationId, newBalance);
        if (source != null) balances.put(sourceId, source.getBalance().subtract(amount));
        return postJournal(payment, accountIds, lockedAccounts, balances, debit, credit);
    }

    private PaymentResponse postJournal(Payment payment, List<UUID> accountIds,
            Map<UUID, BankAccount> lockedAccounts, Map<UUID, BigDecimal> balances,
            LedgerAccount debit, LedgerAccount credit) {
        LedgerJournal journal = journals.saveAndFlush(new LedgerJournal(payment));
        entries.saveAllAndFlush(List.of(
                new LedgerEntry(journal, (short) 1, debit, EntrySide.DEBIT, payment.getAmount()),
                new LedgerEntry(journal, (short) 2, credit, EntrySide.CREDIT, payment.getAmount())));
        for (UUID id : accountIds) {
            BankAccount account = lockedAccounts.get(id);
            account.setBalance(balances.get(id));
            accounts.saveAndFlush(account);
        }
        payment.complete();
        payments.saveAndFlush(payment);
        saveEvent(payment, "PaymentCompleted.v1");
        return PaymentMapper.toResponse(payment);
    }

    private PaymentResponse reject(Payment payment, String reason) {
        payment.reject(reason);
        payments.saveAndFlush(payment);
        saveEvent(payment, "PaymentRejected.v1");
        return PaymentMapper.toResponse(payment);
    }

    private void saveEvent(Payment payment, String type) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("paymentId", payment.getId().toString());
        payload.put("type", payment.getType().name());
        payload.put("status", payment.getStatus().name());
        if (payment.getSourceAccount() != null) payload.put("sourceAccountId", payment.getSourceAccount().getId().toString());
        payload.put("destinationAccountId", payment.getDestinationAccount().getId().toString());
        payload.put("amount", payment.getAmount().toPlainString());
        payload.put("currency", payment.getCurrency());
        if (payment.getFailureCode() != null) payload.put("failureCode", payment.getFailureCode());
        events.saveAndFlush(new OutboxEvent(payment, payment.getVersion(), type, payload));
    }

    private boolean isRetryable(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && ("40P01".equals(sql.getSQLState()) || "40001".equals(sql.getSQLState()))) {
                return true;
            }
        }
        return false;
    }
}

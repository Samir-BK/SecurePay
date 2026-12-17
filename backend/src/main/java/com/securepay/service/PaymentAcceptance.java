package com.securepay.service;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.securepay.entity.BankAccount;
import com.securepay.entity.Payment;
import com.securepay.enums.PaymentType;
import com.securepay.exception.AccountNotFoundException;
import com.securepay.exception.IdempotencyConflictException;
import com.securepay.repository.BankAccountRepository;
import com.securepay.repository.PaymentRepository;
import com.securepay.repository.UserRepository;
import com.securepay.dto.response.PaymentResponse;
import com.securepay.mapper.PaymentMapper;

/** Shared durable intent boundary; financial posting always uses a separate transaction. */
final class PaymentAcceptance {
    private final UserRepository users;
    private final BankAccountRepository accounts;
    private final PaymentRepository payments;
    private final TransactionTemplate transaction;
    private final TransferWorkflowService workflows;

    PaymentAcceptance(UserRepository users, BankAccountRepository accounts,
            PaymentRepository payments, PlatformTransactionManager transactions) {
        this(users,accounts,payments,transactions,null);
    }

    PaymentAcceptance(UserRepository users, BankAccountRepository accounts,
            PaymentRepository payments, PlatformTransactionManager transactions, TransferWorkflowService workflows) {
        this.workflows=workflows;
        this.users = users;
        this.accounts = accounts;
        this.payments = payments;
        transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    record Accepted(UUID id, boolean created, PaymentResponse response, boolean asynchronous) {}

    Accepted accept(UUID actorId, PaymentType type, UUID source, UUID destination,
            BigDecimal amount, String key, byte[] hash) {
        try {
            return transaction.execute(tx -> save(actorId, type, source, destination, amount, key, hash));
        } catch (DataIntegrityViolationException ex) {
            if (!isIdempotencyCollision(ex)) throw ex;
            // Retry lookup only after the losing insert transaction has rolled back.
            return transaction.execute(tx -> save(actorId, type, source, destination, amount, key, hash));
        }
    }

    private Accepted save(UUID actorId, PaymentType type, UUID sourceId, UUID destinationId,
            BigDecimal amount, String key, byte[] hash) {
        var actor = users.findByIdForPaymentPosting(actorId)
                .orElseThrow(() -> new AccessDeniedException("Eligible payment actor is required"));
        if (type == PaymentType.SIMULATED_FUNDING) FundingAuthorization.requireEligibleAdmin(actor);
        else CustomerPaymentAuthorization.requireEligibleCustomer(actor);
        if (type == PaymentType.TRANSFER &&
                !accounts.findOwnerIdById(sourceId).filter(actorId::equals).isPresent()) {
            throw new AccountNotFoundException();
        }
        var existing = payments.findByInitiatedByIdAndTypeAndIdempotencyKey(actorId, type, key);
        if (existing.isPresent()) {
            if (!MessageDigest.isEqual(existing.get().getRequestHash(), hash)) throw new IdempotencyConflictException();
            Payment payment=existing.orElseThrow();
            boolean asynchronous=type==PaymentType.TRANSFER && workflows.gated(payment.getId());
            return new Accepted(payment.getId(),false,PaymentMapper.toResponse(payment),asynchronous);
        }
        boolean asynchronous=type==PaymentType.TRANSFER && workflows.requireAcceptanceMode();
        BankAccount source = null;
        BankAccount destination;
        if (type == PaymentType.TRANSFER) {
            // FK checks also lock account rows: acquire shared locks in UUID order first.
            Map<UUID, BankAccount> locked = new HashMap<>();
            List.of(sourceId, destinationId).stream().sorted(Comparator.comparing(UUID::toString))
                    .forEach(id -> locked.put(id, accounts.findByIdForAcceptance(id).orElseThrow(AccountNotFoundException::new)));
            source = locked.get(sourceId);
            if (!source.getUser().getId().equals(actorId)) throw new AccountNotFoundException();
            destination = locked.get(destinationId);
        } else {
            destination = accounts.findById(destinationId).orElseThrow(AccountNotFoundException::new);
        }
        Payment payment=payments.saveAndFlush(new Payment(actor,type,source,destination,amount,key,hash));
        if (asynchronous) workflows.create(payment.getId());
        return new Accepted(payment.getId(),true,PaymentMapper.toResponse(payment),asynchronous);
    }

    private boolean isIdempotencyCollision(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation) {
                return "23505".equals(violation.getSQLState()) &&
                        "uk_payments_idempotency".equals(violation.getConstraintName());
            }
        }
        return false;
    }
}

package com.securepay.service;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import com.securepay.dto.response.PaymentResponse;
import com.securepay.dto.response.PaymentSubmission;
import com.securepay.exception.PaymentProcessingException;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import com.securepay.enums.PaymentType;
import com.securepay.repository.BankAccountRepository;
import com.securepay.repository.PaymentRepository;
import com.securepay.repository.UserRepository;

@Service
public class TransferService {
    private final PaymentAcceptance acceptance;
    private final LedgerPostingService posting;

    public TransferService(UserRepository users, BankAccountRepository accounts,
            PaymentRepository payments, LedgerPostingService posting, PlatformTransactionManager transactions, TransferWorkflowService workflows) {
        acceptance = new PaymentAcceptance(users, accounts, payments, transactions, workflows);
        this.posting = posting;
    }

    public PaymentResponse transfer(UUID actorId, UUID sourceAccountId, UUID destinationAccountId,
            BigDecimal amount, String idempotencyKey) {
        var accepted = accept(actorId, sourceAccountId, destinationAccountId, amount, idempotencyKey);
        return accepted.asynchronous() ? accepted.response() : posting.postTransfer(actorId, accepted.id());
    }

    public PaymentSubmission submitTransfer(UUID actorId, UUID sourceAccountId, UUID destinationAccountId,
            BigDecimal amount, String idempotencyKey) {
        var accepted = accept(actorId, sourceAccountId, destinationAccountId, amount, idempotencyKey);
        try {
            return new PaymentSubmission(accepted.asynchronous() ? accepted.response() : posting.postTransfer(actorId, accepted.id()), accepted.created());
        } catch (DataAccessException | TransactionException | IllegalStateException ex) {
            throw new PaymentProcessingException(accepted.id(), accepted.created(), ex);
        }
    }

    private PaymentAcceptance.Accepted accept(UUID actorId, UUID sourceAccountId, UUID destinationAccountId,
            BigDecimal amount, String idempotencyKey) {
        CustomerPaymentAuthorization.requirePrincipal(actorId);
        TransferRequest request = new TransferRequest(sourceAccountId, destinationAccountId, amount, idempotencyKey);
        return acceptance.accept(actorId, PaymentType.TRANSFER, request.source(), request.destination(),
                request.amount(), request.key(), request.hash(actorId));
    }
}

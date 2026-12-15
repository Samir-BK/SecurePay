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
public class SimulatedFundingService {
    private final PaymentAcceptance acceptance;
    private final LedgerPostingService posting;

    public SimulatedFundingService(UserRepository users, BankAccountRepository accounts,
            PaymentRepository payments, LedgerPostingService posting, PlatformTransactionManager transactions) {
        acceptance = new PaymentAcceptance(users, accounts, payments, transactions);
        this.posting = posting;
    }

    public PaymentResponse fund(UUID actorId, UUID destinationAccountId, BigDecimal amount, String idempotencyKey) {
        var accepted = accept(actorId, destinationAccountId, amount, idempotencyKey);
        return posting.postFunding(actorId, accepted.id());
    }

    public PaymentSubmission submitFunding(UUID actorId, UUID destinationAccountId, BigDecimal amount, String idempotencyKey) {
        var accepted = accept(actorId, destinationAccountId, amount, idempotencyKey);
        try {
            return new PaymentSubmission(posting.postFunding(actorId, accepted.id()), accepted.created());
        } catch (DataAccessException | TransactionException | IllegalStateException ex) {
            throw new PaymentProcessingException(accepted.id(), accepted.created(), ex);
        }
    }

    private PaymentAcceptance.Accepted accept(UUID actorId, UUID destinationAccountId, BigDecimal amount, String idempotencyKey) {
        FundingAuthorization.requirePrincipal(actorId);
        FundingRequest request = new FundingRequest(destinationAccountId, amount, idempotencyKey);
        return acceptance.accept(actorId, PaymentType.SIMULATED_FUNDING, null, request.destination(),
                request.amount(), request.key(), request.hash(actorId));
    }
}

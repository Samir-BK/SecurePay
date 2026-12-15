package com.securepay.service;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import com.securepay.dto.response.PaymentResponse;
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
        FundingAuthorization.requirePrincipal(actorId);
        FundingRequest request = new FundingRequest(destinationAccountId, amount, idempotencyKey);
        UUID paymentId = acceptance.accept(actorId, PaymentType.SIMULATED_FUNDING, null, request.destination(),
                request.amount(), request.key(), request.hash(actorId));
        return posting.postFunding(actorId, paymentId);
    }
}

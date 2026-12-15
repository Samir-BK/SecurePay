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
public class TransferService {
    private final PaymentAcceptance acceptance;
    private final LedgerPostingService posting;

    public TransferService(UserRepository users, BankAccountRepository accounts,
            PaymentRepository payments, LedgerPostingService posting, PlatformTransactionManager transactions) {
        acceptance = new PaymentAcceptance(users, accounts, payments, transactions);
        this.posting = posting;
    }

    public PaymentResponse transfer(UUID actorId, UUID sourceAccountId, UUID destinationAccountId,
            BigDecimal amount, String idempotencyKey) {
        CustomerPaymentAuthorization.requirePrincipal(actorId);
        TransferRequest request = new TransferRequest(sourceAccountId, destinationAccountId, amount, idempotencyKey);
        UUID id = acceptance.accept(actorId, PaymentType.TRANSFER, request.source(), request.destination(),
                request.amount(), request.key(), request.hash(actorId));
        return posting.postTransfer(actorId, id);
    }
}

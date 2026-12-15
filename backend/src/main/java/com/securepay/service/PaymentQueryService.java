package com.securepay.service;

import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.securepay.dto.response.PageResponse;
import com.securepay.dto.response.PaymentResponse;
import com.securepay.dto.response.TransactionResponse;
import com.securepay.exception.AccountNotFoundException;
import com.securepay.exception.PaymentNotFoundException;
import com.securepay.mapper.PaymentMapper;
import com.securepay.mapper.TransactionMapper;
import com.securepay.repository.BankAccountRepository;
import com.securepay.repository.LedgerEntryRepository;
import com.securepay.repository.PaymentRepository;
import com.securepay.repository.UserRepository;

@Service
@Transactional(readOnly = true)
public class PaymentQueryService {
    private final UserRepository users;
    private final BankAccountRepository accounts;
    private final PaymentRepository payments;
    private final LedgerEntryRepository entries;

    public PaymentQueryService(UserRepository users, BankAccountRepository accounts,
            PaymentRepository payments, LedgerEntryRepository entries) {
        this.users = users;
        this.accounts = accounts;
        this.payments = payments;
        this.entries = entries;
    }

    public PaymentResponse getCustomerPayment(UUID actorId, UUID paymentId) {
        requireCustomer(actorId);
        return payments.findVisibleById(paymentId, actorId).map(PaymentMapper::toResponse).orElseThrow(PaymentNotFoundException::new);
    }

    public PageResponse<PaymentResponse> listCustomerPayments(UUID actorId, int page, int size) {
        requireCustomer(actorId);
        return PageResponse.from(payments.findVisibleTo(actorId, pageRequest(page, size)).map(PaymentMapper::toResponse));
    }

    public PageResponse<TransactionResponse> transactions(UUID actorId, UUID accountId, int page, int size) {
        requireCustomer(actorId);
        accounts.findByIdAndUserId(accountId, actorId).orElseThrow(AccountNotFoundException::new);
        return PageResponse.from(entries.findTransactions(accountId, actorId, pageRequest(page, size)).map(TransactionMapper::toResponse));
    }

    public PaymentResponse getAdminPayment(UUID actorId, UUID paymentId) {
        FundingAuthorization.requirePrincipal(actorId);
        FundingAuthorization.requireEligibleAdmin(users.findById(actorId)
                .orElseThrow(() -> new AccessDeniedException("Eligible payment actor is required")));
        return payments.findById(paymentId).map(PaymentMapper::toResponse).orElseThrow(PaymentNotFoundException::new);
    }

    private void requireCustomer(UUID actorId) {
        CustomerPaymentAuthorization.requirePrincipal(actorId);
        CustomerPaymentAuthorization.requireEligibleCustomer(users.findById(actorId)
                .orElseThrow(() -> new AccessDeniedException("Eligible payment actor is required")));
    }

    private PageRequest pageRequest(int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid pagination");
        }
        return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
    }
}

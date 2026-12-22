package com.securepay.service;

import java.util.UUID;
import java.util.List;
import org.springframework.transaction.annotation.Isolation;
import com.securepay.enums.PaymentStatus;
import com.securepay.enums.PaymentLifecycleStatus;
import com.securepay.repository.PaymentLifecycleRepository;
import com.securepay.entity.Payment;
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
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PaymentQueryService {
    private final UserRepository users;
    private final PaymentLifecycleRepository lifecycles;
    private final BankAccountRepository accounts;
    private final PaymentRepository payments;
    private final LedgerEntryRepository entries;

    public PaymentQueryService(UserRepository users, BankAccountRepository accounts,
            PaymentRepository payments, LedgerEntryRepository entries, PaymentLifecycleRepository lifecycles) {
        this.users = users;
        this.accounts = accounts;
        this.payments = payments;
        this.entries = entries;
        this.lifecycles = lifecycles;
    }

    public PaymentResponse getCustomerPayment(UUID actorId, UUID paymentId) {
        requireCustomer(actorId);
        Payment payment = payments.findVisibleById(paymentId, actorId).orElseThrow(PaymentNotFoundException::new);
        return project(payment);
    }

    public PageResponse<PaymentResponse> listCustomerPayments(UUID actorId, int page, int size) {
        requireCustomer(actorId);
        var visible = payments.findVisibleTo(actorId, pageRequest(page, size));
        var pendingReviews = lifecycles.pendingReviewPayments(visible.getContent().stream()
                .filter(p -> p.getStatus() == PaymentStatus.PENDING).map(Payment::getId).toList());
        return PageResponse.from(visible.map(p -> PaymentMapper.toResponse(p,
                PaymentLifecycleStatus.from(p.getStatus(), pendingReviews.contains(p.getId())))));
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
        return project(payments.findById(paymentId).orElseThrow(PaymentNotFoundException::new));
    }

    private PaymentResponse project(Payment payment) {
        var pending = lifecycles.pendingReviewPayments(payment.getStatus() == PaymentStatus.PENDING
                ? List.of(payment.getId()) : List.of());
        return PaymentMapper.toResponse(payment, PaymentLifecycleStatus.from(payment.getStatus(), pending.contains(payment.getId())));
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

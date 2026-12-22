package com.securepay.controller;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import com.securepay.dto.request.TransferPaymentRequest;
import com.securepay.dto.response.PageResponse;
import com.securepay.dto.response.PaymentResponse;
import com.securepay.dto.response.PaymentSubmission;
import com.securepay.exception.PaymentProcessingException;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import com.securepay.service.PaymentQueryService;
import com.securepay.service.TransferService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/payments")
@PreAuthorize("hasRole('CUSTOMER')")
public class PaymentController {
    private final TransferService transfers;
    private final PaymentQueryService queries;

    public PaymentController(TransferService transfers, PaymentQueryService queries) {
        this.transfers = transfers;
        this.queries = queries;
    }

    @PostMapping("/transfers")
    public ResponseEntity<PaymentResponse> transfer(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody TransferPaymentRequest body, HttpServletRequest request) {
        UUID actor = UUID.fromString(jwt.getSubject());
        var submission = transfers.submitTransfer(actor, body.sourceAccountId(), body.destinationAccountId(),
                body.amount(), PaymentApiSupport.key(request));
        try {
            // Read the committed, owner-scoped presentation snapshot; never alter posting behavior.
            var current = queries.getCustomerPayment(actor, submission.payment().id());
            return PaymentApiSupport.response(new PaymentSubmission(current, submission.created()), false);
        } catch (DataAccessException | TransactionException | IllegalStateException unavailable) {
            // A response projection can fail after acceptance/posting committed. Preserve recovery metadata.
            throw new PaymentProcessingException(submission.payment().id(), submission.created(), unavailable);
        }
    }

    @GetMapping("/{id}")
    public ResponseEntity<PaymentResponse> get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return ResponseEntity.ok(queries.getCustomerPayment(UUID.fromString(jwt.getSubject()), id));
    }

    @GetMapping
    public ResponseEntity<PageResponse<PaymentResponse>> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(queries.listCustomerPayments(UUID.fromString(jwt.getSubject()), page, size));
    }
}

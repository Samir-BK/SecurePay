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
        return PaymentApiSupport.response(transfers.submitTransfer(UUID.fromString(jwt.getSubject()),
                body.sourceAccountId(), body.destinationAccountId(), body.amount(), PaymentApiSupport.key(request)), false);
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

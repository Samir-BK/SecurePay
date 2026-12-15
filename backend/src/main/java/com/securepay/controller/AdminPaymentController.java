package com.securepay.controller;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import com.securepay.dto.request.FundingPaymentRequest;
import com.securepay.dto.response.PaymentResponse;
import com.securepay.service.PaymentQueryService;
import com.securepay.service.SimulatedFundingService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/admin/payments")
@PreAuthorize("hasRole('ADMIN')")
public class AdminPaymentController {
    private final SimulatedFundingService funding;
    private final PaymentQueryService queries;

    public AdminPaymentController(SimulatedFundingService funding, PaymentQueryService queries) {
        this.funding = funding;
        this.queries = queries;
    }

    @PostMapping("/funding")
    public ResponseEntity<PaymentResponse> fund(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody FundingPaymentRequest body, HttpServletRequest request) {
        return PaymentApiSupport.response(funding.submitFunding(UUID.fromString(jwt.getSubject()),
                body.destinationAccountId(), body.amount(), PaymentApiSupport.key(request)), true);
    }

    @GetMapping("/{id}")
    public ResponseEntity<PaymentResponse> get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return ResponseEntity.ok(queries.getAdminPayment(UUID.fromString(jwt.getSubject()), id));
    }
}

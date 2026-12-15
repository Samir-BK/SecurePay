package com.securepay.controller;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import com.securepay.dto.response.PageResponse;
import com.securepay.dto.response.TransactionResponse;
import com.securepay.service.PaymentQueryService;

@RestController
@RequestMapping("/api/accounts/{id}/transactions")
@PreAuthorize("hasRole('CUSTOMER')")
public class AccountTransactionController {
    private final PaymentQueryService queries;

    public AccountTransactionController(PaymentQueryService queries) { this.queries = queries; }

    @GetMapping
    public ResponseEntity<PageResponse<TransactionResponse>> transactions(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID id, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(queries.transactions(UUID.fromString(jwt.getSubject()), id, page, size));
    }
}

package com.securepay.controller;

import java.net.URI;
import java.util.Collections;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import com.securepay.dto.response.PaymentResponse;
import com.securepay.dto.response.PaymentSubmission;
import jakarta.servlet.http.HttpServletRequest;

final class PaymentApiSupport {
    private PaymentApiSupport() {}

    static String key(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders("Idempotency-Key"));
        if (values.size() != 1 || values.getFirst().isBlank() || values.getFirst().length() > 128) {
            throw new IllegalArgumentException("Exactly one valid Idempotency-Key is required");
        }
        return values.getFirst();
    }

    static ResponseEntity<PaymentResponse> response(PaymentSubmission submission, boolean admin) {
        URI location = ServletUriComponentsBuilder.fromCurrentContextPath()
                .path(admin ? "/api/admin/payments/{id}" : "/api/payments/{id}")
                .buildAndExpand(submission.payment().id()).toUri();
        return ResponseEntity.status(submission.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .location(location).header("Idempotent-Replay", Boolean.toString(!submission.created()))
                .body(submission.payment());
    }
}

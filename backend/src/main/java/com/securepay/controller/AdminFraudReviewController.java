package com.securepay.controller;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import com.securepay.dto.request.*;
import com.securepay.dto.response.*;
import com.securepay.enums.*;
import com.securepay.service.FraudReviewQueryService;
import com.securepay.service.FraudReviewService;

@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminFraudReviewController {
    private final FraudReviewQueryService queries;
    private final FraudReviewService decisions;
    public AdminFraudReviewController(FraudReviewQueryService queries,FraudReviewService decisions) {
        this.queries=queries;this.decisions=decisions;
    }
    @GetMapping("/fraud-reviews")
    public ResponseEntity<PageResponse<FraudReviewSummaryResponse>> list(
            @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size,
            @RequestParam(required=false) FraudReviewStatus status, @RequestParam(required=false) UUID paymentId,
            @RequestParam(required=false) UUID reviewerId, @RequestParam(required=false) Instant createdFrom,
            @RequestParam(required=false) Instant createdTo, @RequestParam MultiValueMap<String,String> params) {
        validate(params,Set.of("page","size","status","paymentId","reviewerId","createdFrom","createdTo"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(queries.list(new FraudReviewFilter(status,paymentId,reviewerId,createdFrom,createdTo),page,size));
    }
    @GetMapping("/fraud-reviews/{id}")
    public ResponseEntity<FraudReviewDetailsResponse> details(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(queries.details(id));
    }
    @PostMapping("/fraud-reviews/{id}/approve")
    public ResponseEntity<FraudReviewDecisionResponse> approve(@PathVariable UUID id,@Valid @RequestBody FraudReviewDecisionRequest body) {
        return response(decisions.approve(id,body.justification()));
    }
    @PostMapping("/fraud-reviews/{id}/reject")
    public ResponseEntity<FraudReviewDecisionResponse> reject(@PathVariable UUID id,@Valid @RequestBody FraudReviewDecisionRequest body) {
        return response(decisions.reject(id,body.justification()));
    }
    @GetMapping("/audit-logs")
    public ResponseEntity<PageResponse<AuditLogResponse>> audits(
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size,
            @RequestParam(required=false) UUID reviewId,@RequestParam(required=false) UUID paymentId,
            @RequestParam(required=false) UUID actorId,@RequestParam(required=false) AuditAction action,
            @RequestParam(required=false) Instant recordedFrom,@RequestParam(required=false) Instant recordedTo,
            @RequestParam MultiValueMap<String,String> params) {
        validate(params,Set.of("page","size","reviewId","paymentId","actorId","action","recordedFrom","recordedTo"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(queries.audits(new AuditLogFilter(reviewId,paymentId,actorId,action,recordedFrom,recordedTo),page,size));
    }
    private ResponseEntity<FraudReviewDecisionResponse> response(FraudReviewDecisionResponse result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Idempotent-Replay",Boolean.toString(result.replayed())).body(result);
    }
    private void validate(MultiValueMap<String,String> params,Set<String> allowed) {
        if(params.entrySet().stream().anyMatch(e -> !allowed.contains(e.getKey()) || e.getValue().size()!=1 || e.getValue().getFirst().isBlank()))
            throw new IllegalArgumentException("Invalid query parameters");
    }
}

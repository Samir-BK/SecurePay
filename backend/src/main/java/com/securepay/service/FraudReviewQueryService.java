package com.securepay.service;

import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import com.securepay.dto.request.*;
import com.securepay.dto.response.*;
import com.securepay.exception.FraudReviewNotFoundException;
import com.securepay.repository.FraudReviewExecutionRepository;
import com.securepay.repository.FraudReviewQueryRepository;

@Service
@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
public class FraudReviewQueryService {
    private final FraudReviewQueryRepository queries;
    private final FraudReviewExecutionRepository eligibility;
    public FraudReviewQueryService(FraudReviewQueryRepository queries,FraudReviewExecutionRepository eligibility) {
        this.queries=queries;this.eligibility=eligibility;
    }
    public PageResponse<FraudReviewSummaryResponse> list(FraudReviewFilter filter,int page,int size) {
        requireAdmin();validatePage(page,size);return queries.reviews(filter,page,size);
    }
    public FraudReviewDetailsResponse details(UUID id) {
        requireAdmin();return queries.details(id).orElseThrow(FraudReviewNotFoundException::new);
    }
    public PageResponse<AuditLogResponse> audits(AuditLogFilter filter,int page,int size) {
        requireAdmin();validatePage(page,size);return queries.audits(filter,page,size);
    }
    private void requireAdmin() {
        UUID actor;
        try { actor=UUID.fromString(SecurityContextHolder.getContext().getAuthentication().getName()); }
        catch(RuntimeException invalid) { throw new AccessDeniedException("Authenticated administrator identity is required"); }
        FundingAuthorization.requirePrincipal(actor);
        if(!eligibility.eligibleAdmin(actor)) throw new AccessDeniedException("An active administrator is required");
    }
    private void validatePage(int page,int size) {
        if(page<0 || size<1 || size>100 || (long)page*size>Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid pagination");
    }
}

package com.securepay.service;

import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import com.securepay.dto.response.FraudReviewDecisionResponse;
import com.securepay.enums.FraudReviewStatus;
import com.securepay.exception.*;
import com.securepay.repository.FraudReviewExecutionRepository;

@Service
public class FraudReviewService {
    private final FraudReviewExecutionRepository reviews;
    private final LedgerPostingService posting;
    private final AuditPersistenceService audit;
    private final FraudReviewExecutionService execution;
    private final TransactionTemplate tx;
    private final PipelineTelemetry telemetry;
    private record Decision(UUID review,UUID payment,FraudReviewStatus status,boolean replayed) {}
    public FraudReviewService(FraudReviewExecutionRepository reviews,LedgerPostingService posting,AuditPersistenceService audit,
            FraudReviewExecutionService execution,PlatformTransactionManager transactions,PipelineTelemetry telemetry) {
        this.reviews=reviews;this.posting=posting;this.audit=audit;this.execution=execution;this.telemetry=telemetry;
        tx=new TransactionTemplate(transactions);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);
    }
    public FraudReviewDecisionResponse approve(UUID reviewId,String justification) { return decide(reviewId,justification,FraudReviewStatus.APPROVED); }
    public FraudReviewDecisionResponse reject(UUID reviewId,String justification) { return decide(reviewId,justification,FraudReviewStatus.REJECTED); }
    private FraudReviewDecisionResponse decide(UUID id,String justification,FraudReviewStatus desired) {
        UUID actor=principal();
        if(id==null || justification==null || justification.isBlank() || justification.strip().length()>2000)
            throw new IllegalArgumentException("Review and a nonblank justification of at most 2000 characters are required");
        String reason=justification.strip();Decision result;
        for(int attempt=1;;attempt++) {
            try {
                result=tx.execute(status -> decideJoined(id,actor,reason,desired));break;
            } catch(RuntimeException failure) {
                if(attempt>=3 || !LedgerPostingService.isRetryable(failure)) throw failure;
            }
        }
        if(desired==FraudReviewStatus.APPROVED) {
            // execute() above has committed. A later financial failure cannot undo the decision/intent.
            try { execution.attemptPayment(result.payment()); }
            catch(DataAccessException | TransactionException | IllegalStateException unavailable) {
                telemetry.signal(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.FAILED);
            }
        }
        Decision committed=result;
        return tx.execute(status -> new FraudReviewDecisionResponse(committed.review(),committed.payment(),committed.status(),reviews.paymentStatus(committed.payment()),committed.replayed()));
    }
    private Decision decideJoined(UUID id,UUID actor,String reason,FraudReviewStatus desired) {
        if(!reviews.eligibleAdmin(actor)) throw new AccessDeniedException("An active administrator is required");
        UUID payment=reviews.payment(id).orElseThrow(FraudReviewNotFoundException::new);
        var context=posting.lockAssessedTransferForRedrive(payment,actor);
        var review=reviews.lock(id,payment);
        if(review.status()!=FraudReviewStatus.PENDING) {
            if(review.status()!=desired || !actor.equals(review.reviewer()) || !reason.equals(review.reason()) || !reviews.hasIntent(id,desired))
                throw new FraudReviewConflictException();
            return new Decision(id,payment,desired,true);
        }
        if(!reviews.readyForDecision(payment) || (desired==FraudReviewStatus.APPROVED && !context.actorEligible())) throw new FraudReviewConflictException();
        reviews.decide(id,desired,actor,reason);
        UUID auditId=audit.recordReviewState(id);reviews.enqueue(review,desired,auditId);
        if(!reviews.canStart(payment,desired.name())) throw new FraudReviewConflictException();
        if(desired==FraudReviewStatus.REJECTED) posting.rejectReviewedTransfer(payment);
        return new Decision(id,payment,desired,false);
    }
    private UUID principal() {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        UUID actor;
        try { actor=UUID.fromString(Objects.requireNonNull(auth).getName()); }
        catch(RuntimeException invalid) { throw new AccessDeniedException("Authenticated administrator identity is required"); }
        FundingAuthorization.requirePrincipal(actor);return actor;
    }
}

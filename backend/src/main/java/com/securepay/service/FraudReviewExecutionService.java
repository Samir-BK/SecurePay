package com.securepay.service;

import java.sql.SQLException;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import com.securepay.enums.PaymentStatus;
import com.securepay.repository.FraudReviewExecutionRepository;
import com.securepay.repository.FraudReviewExecutionRepository.Claim;

/** Existing posting engine and bounded retry-worker host; never fabricates authentication. */
@Service
public class FraudReviewExecutionService {
    private final FraudReviewExecutionRepository executions;
    private final LedgerPostingService posting;
    private final TransactionTemplate tx;
    private final PipelineTelemetry telemetry;
    public FraudReviewExecutionService(FraudReviewExecutionRepository executions,LedgerPostingService posting,
            PlatformTransactionManager transactions,PipelineTelemetry telemetry) {
        this.executions=executions;this.posting=posting;this.telemetry=telemetry;
        tx=new TransactionTemplate(transactions);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);
    }
    public boolean recoverOne() { return attemptPayment(null); }
    public boolean attemptPayment(UUID payment) {
        var claim=tx.execute(status -> executions.claim(payment));
        if(claim.isEmpty()) return false;
        Claim work=claim.orElseThrow();
        telemetry.signal(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.ATTEMPT);
        try {
            for(int attempt=1;;attempt++) {
                try {
                    tx.executeWithoutResult(status -> {
                        posting.lockAssessedTransfer(work.payment());executions.lock(work.review(),work.payment());
                        if(!executions.own(work)) return;
                        if(work.exhausted()) { executions.fail(work,false,false);return; }
                        var result=posting.postAssessedTransfer(work.payment());
                        if(result.status()==PaymentStatus.PENDING) executions.fail(work,false,true);
                    });break;
                } catch(RuntimeException failure) {
                    if(attempt<3 && LedgerPostingService.isRetryable(failure)) continue;
                    throw failure;
                }
            }
        } catch(RuntimeException failure) {
            boolean invariant=false;
            for(Throwable cause=failure;cause!=null;cause=cause.getCause())
                if(cause instanceof SQLException sql && sql.getSQLState()!=null && sql.getSQLState().startsWith("23")) invariant=true;
            final boolean permanent=invariant;
            // Failure to store the disposition leaves the committed lease for bounded recovery, never a reset.
            tx.executeWithoutResult(status -> {
                posting.lockAssessedTransfer(work.payment());executions.lock(work.review(),work.payment());
                if(executions.own(work)) executions.fail(work,permanent,false);
            });
            telemetry.signal(PipelineTelemetry.Path.RETRY,permanent ? PipelineTelemetry.Outcome.HELD : PipelineTelemetry.Outcome.SCHEDULED);
        }
        return true;
    }
}

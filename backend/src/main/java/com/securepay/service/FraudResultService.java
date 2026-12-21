package com.securepay.service;

import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Duration;
import com.securepay.enums.*;
import com.securepay.event.*;
import com.securepay.repository.FraudInboxRepository;
import com.securepay.repository.FraudInboxRepository.*;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

/** A database transaction, not a Kafka transaction, owns each complete business attempt. */
@Service
public class FraudResultService {
    private final FraudInboxRepository inbox;
    private final LedgerPostingService posting;
    private final FraudResultValidator validator;
    private final TransactionTemplate tx;
    private PipelineTelemetry telemetry=PipelineTelemetry.noop();
    public FraudResultService(FraudInboxRepository inbox,LedgerPostingService posting,FraudResultValidator validator,
            PlatformTransactionManager transactions) {
        this.inbox=inbox;this.posting=posting;this.validator=validator;
        tx=new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public FraudResultService(FraudInboxRepository inbox,LedgerPostingService posting,FraudResultValidator validator,
            PlatformTransactionManager transactions,PipelineTelemetry telemetry) {
        this(inbox,posting,validator,transactions);this.telemetry=telemetry;
    }
    public String processOnce(ConsumerRecord<String,byte[]> record) {
        byte[] hash=hash(record.value());
        FraudResultEvent event;
        try { event=validator.validate(record.topic(),record.key(),record.value()); }
        catch (InvalidFraudEventException invalid) { return quarantineInvalid(record,hash,invalid.code()); }
        return tx.execute(status -> apply(record,event,hash,null,false,false));
    }
    public String handle(ConsumerRecord<String,byte[]> record) {
        long start=System.nanoTime();telemetry.signal(PipelineTelemetry.Path.CONSUMER,PipelineTelemetry.Outcome.ATTEMPT);
        try {
            String outcome=handleInternal(record);telemetry.consumerOutcome(outcome);return outcome;
        } catch(RuntimeException failure) {
            telemetry.signal(PipelineTelemetry.Path.CONSUMER,PipelineTelemetry.Outcome.FAILED);throw failure;
        } finally { telemetry.latency(PipelineTelemetry.Path.CONSUMER,start); }
    }
    private String handleInternal(ConsumerRecord<String,byte[]> record) {
        byte[] hash=hash(record.value());
        FraudResultEvent event;
        try { event=validator.validate(record.topic(),record.key(),record.value()); }
        catch (InvalidFraudEventException invalid) { return quarantineInvalid(record,hash,invalid.code()); }
        for (int attempt=1;;attempt++) {
            try { return tx.execute(status -> apply(record,event,hash,null,false,false)); }
            catch (DataAccessException | TransactionException | IllegalStateException failure) {
                if (attempt<3 && retryable(failure)) {
                    telemetry.signal(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.ATTEMPT);continue;
                }
                // The failed business transaction is already rolled back. If this also fails, do NOT acknowledge Kafka.
                return tx.execute(status -> apply(record,event,hash,null,true,invariant(failure)));
            }
        }
    }
    private String quarantineInvalid(ConsumerRecord<String,byte[]> record,byte[] hash,String code) {
        return tx.execute(status -> { inbox.quarantine(record,hash,null,code);return "QUARANTINED"; });
    }
    private String apply(ConsumerRecord<String,byte[]> record,FraudResultEvent event,byte[] hash,Retry retry,boolean deferred,boolean held) {
        boolean known=inbox.knownTransfer(event.paymentId());
        LedgerPostingService.AssessedTransfer context=known ? posting.lockAssessedTransfer(event.paymentId()) : null;
        var snapshot=known ? inbox.lockSnapshot(event.paymentId(),event.assessmentId()) : java.util.Optional.<Snapshot>empty();
        Receipt receipt=inbox.reserve(event,hash,record,known ? event.paymentId() : null);
        if (!MessageDigest.isEqual(receipt.hash(),hash)) {
            inbox.quarantine(record,hash,event,"CONFLICTING_EVENT");return "QUARANTINED";
        }
        if (retry!=null) {
            if (!inbox.ownRetry(retry)) return receipt.outcome();
            if (receipt.outcome().equals("DEFERRED")) inbox.resume(event.eventId());
            else { inbox.completeRetry(retry);return receipt.outcome(); }
            if (retry.exhausted()) {
                inbox.failRetry(retry,false);inbox.finish(event.eventId(),"DEFERRED");return "DEFERRED";
            }
        } else if (!receipt.outcome().equals("PROCESSING")) {
            telemetry.committed(PipelineTelemetry.Path.CONSUMER,PipelineTelemetry.Outcome.DUPLICATE);return receipt.outcome();
        }
        if (!known || snapshot.isEmpty()) return reject(record,event,hash,retry,"CORRELATION_MISMATCH");
        Snapshot s=snapshot.orElseThrow();
        if (event.schemaVersion()!=s.requestSchema()
                || (event.schemaVersion()==2 && event.threshold().compareTo(s.threshold())!=0)
                || event.generation()!=s.generation() || !event.requestEventId().equals(s.request())
                || event.acceptedVersion()!=s.version() || !MessageDigest.isEqual(event.fingerprint(),s.fingerprint())
                || !event.policyVersion().equals(s.policy())
                || (event.modelVersion()!=null && (!event.modelVersion().equals(s.model()) || !MessageDigest.isEqual(event.modelDigest(),s.digest()))))
            return reject(record,event,hash,retry,"CORRELATION_MISMATCH");
        // A genuine obsolete generation is ignored; fabricated/mismatched IDs above never hold a healthy saga.
        if (!event.assessmentId().equals(s.currentAssessment()) || event.generation()!=s.currentGeneration())
            return finish(event,"IGNORED",retry);
        if (inbox.resultEventUsedElsewhere(event)) return reject(record,event,hash,retry,"CONFLICTING_EVENT");
        if (s.resultId()!=null) {
            if (!s.resultId().equals(event.eventId()) || !MessageDigest.isEqual(s.resultHash(),hash))
                return reject(record,event,hash,retry,"CONFLICTING_EVENT");
            return finish(event,"IGNORED",retry);
        }
        if (context.payment().getStatus()!=PaymentStatus.PENDING) return finish(event,"IGNORED",retry);
        if (event.outcome()==AssessmentOutcome.LOW_RISK && (!s.modelEligible() || event.riskScore().compareTo(s.threshold())>=0))
            return reject(record,event,hash,retry,"CONFLICTING_EVENT");
        if (s.expired() || context.payment().getVersion()!=s.version()) {
            inbox.stage(event.paymentId(),"TECHNICAL_HOLD","ASSESSMENT_EXPIRED_OR_STALE");return finish(event,"IGNORED",retry);
        }
        if (!inbox.bind(event,hash)) return reject(record,event,hash,retry,"CONFLICTING_EVENT");
        // A recovery transaction must not clear an existing hold or turn a review/error into posting work.
        if (deferred && event.outcome()==AssessmentOutcome.LOW_RISK && s.policyActive() && context.actorEligible()
                && java.util.Set.of("AWAITING_ASSESSMENT","POST_RETRY_WAIT").contains(s.stage())) {
            inbox.defer(event,record.value(),held);
            inbox.stage(event.paymentId(),held ? "TECHNICAL_HOLD" : "POST_RETRY_WAIT",held ? "POSTING_INVARIANT" : "POSTING_UNAVAILABLE");
            return finish(event,"DEFERRED",null);
        }
        inbox.recordResult(event,hash);
        String outcome="RECORDED";
        if (!s.policyActive()) inbox.stage(event.paymentId(),"TECHNICAL_HOLD","POLICY_UNAVAILABLE");
        else if (event.outcome()==AssessmentOutcome.ERROR) inbox.stage(event.paymentId(),"TECHNICAL_HOLD",event.errorCode());
        else if (event.outcome()==AssessmentOutcome.REVIEW_REQUIRED) inbox.stage(event.paymentId(),"REVIEW_REQUIRED",null);
        else if (!context.actorEligible()) inbox.stage(event.paymentId(),"ELIGIBILITY_HOLD","ACTOR_NOT_ELIGIBLE");
        else if (java.util.Set.of("AWAITING_ASSESSMENT","POST_RETRY_WAIT").contains(s.stage())) {
            var payment=posting.postAssessedTransfer(event.paymentId());
            if (payment.status()==PaymentStatus.PENDING) inbox.stage(event.paymentId(),"TECHNICAL_HOLD","ASSESSMENT_NOT_POSTABLE");
            else outcome="APPLIED";
        }
        return finish(event,outcome,retry);
    }
    /** Joins the audited redrive transaction; normal validation, correlation and DB fraud gate still apply. */
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public String processRedrive(ConsumerRecord<String,byte[]> record) {
        var event=validator.validate(record.topic(),record.key(),record.value());
        return apply(record,event,hash(record.value()),null,false,false);
    }
    private String reject(ConsumerRecord<String,byte[]> record,FraudResultEvent event,byte[] hash,Retry retry,String reason) {
        inbox.quarantine(record,hash,event,reason);return finish(event,"QUARANTINED",retry);
    }
    private String finish(FraudResultEvent event,String outcome,Retry retry) {
        inbox.finish(event.eventId(),outcome);
        if (retry!=null) {
            inbox.completeRetry(retry);telemetry.committed(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.valueOf(outcome));
        }
        return outcome;
    }
    public boolean retryOne() {
        long start=System.nanoTime();
        try { return retryOneInternal(); }
        finally { telemetry.latency(PipelineTelemetry.Path.RETRY,start); }
    }
    private boolean retryOneInternal() {
        var claim=tx.execute(status -> inbox.claimRetry(Duration.ofSeconds(30)));
        if (claim.isEmpty()) return false;
        Retry retry=claim.orElseThrow();
        telemetry.signal(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.ATTEMPT);
        // Quarantine must retain the original Kafka coordinates, not synthetic retry-topic offsets.
        final var source=inbox.retrySource(retry);
        try {
            var event=validator.validate(source.topic(),source.key(),source.value());byte[] hash=hash(source.value());
            for (int attempt=1;;attempt++) {
                try { tx.execute(status -> apply(source,event,hash,retry,false,false));break; }
                catch (DataAccessException | TransactionException | IllegalStateException failure) {
                    if (attempt<3 && retryable(failure)) {
                        telemetry.signal(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.ATTEMPT);continue;
                    }
                    tx.execute(status -> { posting.lockAssessedTransfer(retry.paymentId());
                        if (inbox.ownRetry(retry)) inbox.failRetry(retry,invariant(failure));return null; });break;
                }
            }
        } catch (InvalidFraudEventException invalid) {
            tx.execute(status -> {
                posting.lockAssessedTransfer(retry.paymentId());
                if (inbox.ownRetry(retry)) {
                    inbox.resume(retry.eventId());inbox.quarantine(source,hash(source.value()),null,invalid.code());
                    inbox.finish(retry.eventId(),"QUARANTINED");inbox.completeRetry(retry);
                }
                return null;
            });
        }
        return true;
    }
    private boolean retryable(Throwable failure) { return state(failure,"40P01") || state(failure,"40001"); }
    private boolean invariant(Throwable failure) {
        for (Throwable cause=failure;cause!=null;cause=cause.getCause())
            if (cause instanceof SQLException sql && sql.getSQLState()!=null && sql.getSQLState().startsWith("23")) return true;
        return false;
    }
    private boolean state(Throwable failure,String state) {
        for (Throwable cause=failure;cause!=null;cause=cause.getCause())
            if (cause instanceof SQLException sql && state.equals(sql.getSQLState())) return true;
        return false;
    }
    private byte[] hash(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes==null ? new byte[0] : bytes); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}

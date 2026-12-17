package com.securepay.service;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import com.securepay.enums.PaymentStatus;
import com.securepay.event.*;
import com.securepay.repository.*;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

/** Controlled application operation, deliberately not exposed through a public HTTP endpoint.
 * Consumer evidence must be the retained original bytes, never a corrected payload or a DLQ envelope.
 */
@Service
public class EventRedriveService {
    public enum Target { OUTBOX, CONSUMER }
    public enum Reason { INFRASTRUCTURE_REPAIRED, CONFIGURATION_REPAIRED }
    public record Result(UUID auditId,Instant acceptedAt) {}
    private final EventRedriveRepository repository;
    private final UserRepository users;
    private final LedgerPostingService posting;
    private final FraudInboxRepository inbox;
    private final FraudResultValidator validator;
    private final FraudResultService results;
    private final PipelineTelemetry telemetry;
    private final TransactionTemplate tx;
    public EventRedriveService(EventRedriveRepository repository,UserRepository users,LedgerPostingService posting,
            FraudInboxRepository inbox,FraudResultValidator validator,FraudResultService results,
            PipelineTelemetry telemetry,PlatformTransactionManager transactions) {
        this.repository=repository;this.users=users;this.posting=posting;this.inbox=inbox;this.validator=validator;
        this.results=results;this.telemetry=telemetry;
        tx=new TransactionTemplate(transactions);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);
    }
    public Result redrive(UUID requestId,Target target,UUID eventId,byte[] expectedHash,Reason reason,byte[] originalBytes) {
        try {
            var auth=SecurityContextHolder.getContext().getAuthentication();
            UUID actor;
            try { actor=UUID.fromString(auth==null ? "" : auth.getName()); }
            catch(IllegalArgumentException invalid) { throw new AccessDeniedException("Authenticated administrator is required"); }
            FundingAuthorization.requirePrincipal(actor);
            if(requestId==null || target==null || eventId==null || reason==null || expectedHash==null || expectedHash.length!=32)
                throw new IllegalArgumentException("A request identity, target, reason and SHA-256 are required");
            byte[] hash=expectedHash.clone(),bytes=originalBytes==null ? null : originalBytes.clone();
            // Serialize only identical operator requests, without an unbounded in-memory lock map.
            return tx.execute(status -> {
                repository.lockRequest(actor,requestId);
                var previous=repository.previous(actor,requestId);
                if(!previous.isEmpty()) {
                    FundingAuthorization.requireEligibleAdmin(users.findByIdForPaymentPosting(actor).orElseThrow(() -> new AccessDeniedException("Administrator unavailable")));
                    var a=previous.orElseThrow();
                    if(!target.name().equals(a.target()) || !eventId.equals(a.eventId())
                            || !reason.name().equals(a.reason()) || !MessageDigest.isEqual(hash,a.hash()))
                        throw new IllegalStateException("Redrive request identity conflicts with the original operation");
                    return result(a.id());
                }
                return target==Target.OUTBOX ? outbox(actor,requestId,eventId,hash,reason) : consumer(actor,requestId,eventId,hash,reason,bytes);
            });
        } catch(RuntimeException failure) {
            telemetry.signal(PipelineTelemetry.Path.REDRIVE,PipelineTelemetry.Outcome.REJECTED);throw failure;
        }
    }
    private Result outbox(UUID actor,UUID request,UUID id,byte[] hash,Reason reason) {
        eligible(actor);
        UUID payment=repository.outboxPayment(id).orElseThrow(EventRedriveService::refused);
        if(!repository.lockIdleStream(payment)) throw refused();
        var outbox=repository.lockOutbox(id);String state=outbox.state();
        if(!Set.of("PUBLISHED","QUARANTINED").contains(state) || !MessageDigest.isEqual(hash,outbox.event().sha256())) throw refused();
        new TerminalEventValidator().validate(outbox.event());
        UUID audit=audit(actor,request,Target.OUTBOX,id,payment,hash,reason,state);
        repository.reopenOutbox(audit,id);
        accepted();return result(audit);
    }
    private Result consumer(UUID actor,UUID request,UUID id,byte[] hash,Reason reason,byte[] bytes) {
        if(bytes==null || bytes.length>65536) throw refused();
        FraudResultEvent event;
        // The canonical key must agree with the validated original body; the body hash is checked below.
        try {
            var tree=tools.jackson.databind.json.JsonMapper.builder().build().readTree(bytes);
            event=validator.validate("securepay.fraud-assessments.v1",tree.path("paymentId").asString(),bytes);
        } catch(RuntimeException invalid) { throw refused(); }
        if(!event.eventId().equals(id)) throw refused();
        var context=posting.lockAssessedTransferForRedrive(event.paymentId(),actor);
        var s=inbox.lockSnapshot(event.paymentId(),event.assessmentId()).orElseThrow(EventRedriveService::refused);
        if(context.payment().getStatus()!=PaymentStatus.PENDING || !context.actorEligible() || s.expired() || !s.policyActive()
                || !Set.of("AWAITING_ASSESSMENT","POST_RETRY_WAIT").contains(s.stage()) || s.resultId()!=null
                || context.payment().getVersion()!=s.version() || !s.currentAssessment().equals(event.assessmentId())
                || s.currentGeneration()!=event.generation()) throw refused();
        var r=repository.lockReceipt(id).orElseThrow(EventRedriveService::refused);
        if(!"QUARANTINED".equals(r.outcome()) || !event.paymentId().equals(r.paymentId())
                || !MessageDigest.isEqual(hash,r.hash()) || !MessageDigest.isEqual(hash,sha256(bytes))) throw refused();
        // Never reset an existing delayed-work budget or reopen an exhausted/invariant hold.
        if(repository.hasRetry(id)) throw refused();
        UUID audit=audit(actor,request,Target.CONSUMER,id,event.paymentId(),hash,reason,"QUARANTINED");
        repository.reopenReceipt(audit,id);
        String outcome=results.processRedrive(new ConsumerRecord<>(r.topic(),r.partition(),r.offset(),event.paymentId().toString(),bytes));
        if("QUARANTINED".equals(outcome) || "IGNORED".equals(outcome)) throw refused();
        telemetry.committed(PipelineTelemetry.Path.CONSUMER,PipelineTelemetry.Outcome.valueOf(outcome));accepted();return result(audit);
    }
    private void eligible(UUID actor) {
        FundingAuthorization.requireEligibleAdmin(users.findByIdForPaymentPosting(actor).orElseThrow(() -> new AccessDeniedException("Administrator unavailable")));
    }
    private UUID audit(UUID actor,UUID request,Target target,UUID event,UUID payment,byte[] hash,Reason reason,String state) {
        return repository.audit(actor,request,target.name(),event,payment,hash,reason.name(),state);
    }
    private Result result(UUID audit) {
        return new Result(audit,repository.acceptedAt(audit));
    }
    private void accepted() { telemetry.committed(PipelineTelemetry.Path.REDRIVE,PipelineTelemetry.Outcome.ACCEPTED); }
    private static IllegalStateException refused() { return new IllegalStateException("Event is not eligible for safe redrive"); }
    private byte[] sha256(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch(java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}

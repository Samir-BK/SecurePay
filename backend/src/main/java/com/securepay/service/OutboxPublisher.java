package com.securepay.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ThreadLocalRandom;

import com.securepay.config.OutboxPublisherProperties;
import com.securepay.event.ClaimedOutboxEvent;
import com.securepay.event.InvalidOutboxEventException;
import com.securepay.event.OutboxEventSender;
import com.securepay.event.TerminalEventValidator;
import com.securepay.repository.OutboxRelayRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class OutboxPublisher {
    private static final Logger log=LoggerFactory.getLogger(OutboxPublisher.class);
    private final OutboxRelayRepository repository;
    private final OutboxEventSender sender;
    private final TerminalEventValidator validator;
    private final OutboxPublisherProperties settings;
    private final ScheduledExecutorService heartbeats;
    private final Clock clock;
    private PipelineTelemetry telemetry=PipelineTelemetry.noop();
    private final AtomicBoolean running=new AtomicBoolean();
    private volatile Instant circuitOpenUntil=Instant.MIN;
    private boolean preferDiagnostic;

    public OutboxPublisher(OutboxRelayRepository repository, OutboxEventSender sender,
            TerminalEventValidator validator, OutboxPublisherProperties settings,
            ScheduledExecutorService heartbeats, Clock clock) {
        this.repository=repository; this.sender=sender; this.validator=validator;
        this.settings=settings; this.heartbeats=heartbeats; this.clock=clock;
    }

    public OutboxPublisher(OutboxRelayRepository repository, OutboxEventSender sender,
            TerminalEventValidator validator, OutboxPublisherProperties settings,
            ScheduledExecutorService heartbeats, Clock clock, PipelineTelemetry telemetry) {
        this(repository,sender,validator,settings,heartbeats,clock);this.telemetry=telemetry;
    }

    @Scheduled(fixedDelayString="${securepay.outbox.publisher.poll-interval:1s}",
            initialDelayString="${securepay.outbox.publisher.initial-delay:5s}")
    public int publishBatch() {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Outbox publication must run outside a caller transaction");
        if (clock.instant().isBefore(circuitOpenUntil) || !running.compareAndSet(false,true)) return 0;
        int processed=0;
        try {
            // Claim just before sending: queued items must not spend their lease waiting for earlier sends.
            while (processed<settings.batchSize()) {
                var next=repository.claimNext(settings.leaseDuration(),preferDiagnostic);
                preferDiagnostic=!preferDiagnostic;
                if (next.isEmpty()) break;
                ClaimedOutboxEvent event=next.orElseThrow();
                processed++;
                var path=event.diagnostic() ? PipelineTelemetry.Path.DIAGNOSTIC : PipelineTelemetry.Path.OUTBOX;
                telemetry.signal(path,PipelineTelemetry.Outcome.ATTEMPT);
                long started=System.nanoTime();
                var heartbeat=heartbeats.scheduleAtFixedRate(() -> renew(event),
                        settings.heartbeatInterval().toMillis(),settings.heartbeatInterval().toMillis(),TimeUnit.MILLISECONDS);
                var correlation=PaymentLogContext.open(event.paymentId());
                try {
                    validator.validate(event);
                    if (event.attempts()>=10 || event.createdAt().plus(Duration.ofMinutes(5)).isBefore(clock.instant()))
                        log.warn("Outbox delivery backlog eventId={} attempts={}",event.id(),event.attempts());
                    sender.send(event);
                    boolean acknowledged=repository.acknowledge(event);
                    telemetry.signal(path,acknowledged ? PipelineTelemetry.Outcome.ACKNOWLEDGED : PipelineTelemetry.Outcome.FENCED);
                } catch (InvalidOutboxEventException poison) {
                    quarantine(event);
                } catch (Exception failure) {
                    if (isPoison(failure)) {
                        quarantine(event);
                        continue;
                    }
                    if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                    // A send or DB acknowledgement failure can be ambiguous: never assume no broker commit.
                    try { telemetry.signal(path,repository.retry(event,"ACK_UNCERTAIN",retryDelay(event.attempts())) ? PipelineTelemetry.Outcome.DEFERRED : PipelineTelemetry.Outcome.FENCED); }
                    catch (RuntimeException databaseUnavailable) { /* Lease expiry is the durable fallback. */ }
                    circuitOpenUntil=clock.instant().plus(settings.circuitCooldown());
                    log.warn("Outbox delivery deferred eventId={} code=ACK_UNCERTAIN",event.id());
                    break;
                } finally { heartbeat.cancel(false);telemetry.latency(path,started);correlation.close(); }
            }
        } catch (RuntimeException databaseUnavailable) {
            telemetry.signal(PipelineTelemetry.Path.OUTBOX,PipelineTelemetry.Outcome.FAILED);
        } finally { running.set(false); }
        return processed;
    }

    private boolean isPoison(Throwable failure) {
        for (Throwable cause=failure;cause!=null;cause=cause.getCause()) {
            if (cause instanceof org.apache.kafka.common.errors.SerializationException
                    || cause instanceof org.apache.kafka.common.errors.RecordTooLargeException) return true;
        }
        return false;
    }

    private void quarantine(ClaimedOutboxEvent event) {
        telemetry.signal(event.diagnostic() ? PipelineTelemetry.Path.DIAGNOSTIC : PipelineTelemetry.Path.OUTBOX,
            repository.quarantine(event) ? PipelineTelemetry.Outcome.QUARANTINED : PipelineTelemetry.Outcome.FENCED);
    }

    private void renew(ClaimedOutboxEvent event) {
        try {
            if (!repository.renew(event,settings.leaseDuration()))
                log.warn("Outbox lease no longer owned eventId={}",event.id());
        } catch (RuntimeException failure) {
            log.warn("Outbox lease renewal deferred eventId={}",event.id());
        }
    }

    Duration retryDelay(int attempts) {
        int exponent=Math.min(Math.max(0,attempts-1),30);
        long base=settings.retryBase().toMillis();
        long max=settings.retryMax().toMillis();
        long cap=base>max/(1L<<exponent) ? max : Math.min(max,base*(1L<<exponent));
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(cap)+1);
    }
}

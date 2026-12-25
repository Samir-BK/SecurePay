package com.securepay.service;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.*;

/** Fixed vocabularies only: never put event/user IDs, keys, exceptions or bodies in tags/logs. */
@Service
public class PipelineTelemetry {
    public enum Path { OUTBOX, DIAGNOSTIC, CONSUMER, RETRY, REDRIVE, QUARANTINE }
    public enum Outcome { ATTEMPT, ACKNOWLEDGED, FENCED, DEFERRED, QUARANTINED, APPLIED,
        RECORDED, IGNORED, DUPLICATE, FAILED, SCHEDULED, HELD, ACCEPTED, REJECTED }
    private final MeterRegistry meters;
    private final JdbcTemplate jdbc;
    private final AtomicReference<Map<String,Double>> snapshot=new AtomicReference<>(Map.of());
    public PipelineTelemetry(MeterRegistry meters,JdbcTemplate jdbc) {
        this.meters=meters;this.jdbc=jdbc;
        for (String state:List.of("READY","CLAIMED","QUARANTINED")) gauge("securepay.outbox.backlog","outbox",state);
        for (String state:List.of("APPLIED","RECORDED","IGNORED","QUARANTINED","DEFERRED")) gauge("securepay.consumer.inbox.records","inbox",state);
        for (String state:List.of("READY","RUNNING","HELD")) gauge("securepay.consumer.retry.backlog","retry",state);
        for (String state:List.of("READY","CLAIMED","PUBLISHED","QUARANTINED")) gauge("securepay.quarantine.records","quarantine",state);
        for(String type:List.of("TRANSFER","SIMULATED_FUNDING")) for(String state:List.of("PENDING","COMPLETED","REJECTED"))
            Gauge.builder("securepay.payments.records",snapshot,v -> v.get().getOrDefault("payment"+type+":"+state,0d))
                .tag("type",type.toLowerCase(Locale.ROOT)).tag("state",state.toLowerCase(Locale.ROOT)).register(meters);
        for(String state:List.of("PENDING","APPROVED","REJECTED")) gauge("securepay.fraud.reviews.records","review",state);
        Gauge.builder("securepay.outbox.oldest.age",snapshot,r -> r.get().getOrDefault("age",0d)).baseUnit("seconds").register(meters);
        Gauge.builder("securepay.pipeline.snapshot.available",snapshot,r -> r.get().getOrDefault("available",0d)).register(meters);
    }
    static PipelineTelemetry noop() { return new PipelineTelemetry(new SimpleMeterRegistry(),null); }
    private void gauge(String name,String group,String state) {
        Gauge.builder(name,snapshot,r -> r.get().getOrDefault(group+state,0d)).tag("state",state.toLowerCase(Locale.ROOT)).register(meters);
    }
    public void signal(Path path,Outcome outcome) {
        meters.counter("securepay.pipeline.events","path",path.name().toLowerCase(Locale.ROOT),"outcome",outcome.name().toLowerCase(Locale.ROOT)).increment();
        if (Set.of(Outcome.FAILED,Outcome.QUARANTINED,Outcome.HELD,Outcome.REJECTED).contains(outcome))
            LoggerFactory.getLogger(PipelineTelemetry.class).atWarn().addKeyValue("operation",path.name())
                .addKeyValue("outcome",outcome.name()).log("Payment pipeline operation");
    }
    public void committed(Path path,Outcome outcome) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { signal(path,outcome); }
            });
        } else signal(path,outcome);
    }
    public void latency(Path path,long start) {
        meters.timer("securepay.pipeline.processing","path",path.name().toLowerCase(Locale.ROOT))
            .record(System.nanoTime()-start,TimeUnit.NANOSECONDS);
    }
    // handle() returns only after its REQUIRES_NEW transaction commits, even if a caller has an outer transaction.
    public void consumerOutcome(String outcome) { signal(Path.CONSUMER,Outcome.valueOf(outcome)); }
    @Scheduled(fixedDelayString="${securepay.observability.snapshot-interval:15s}",initialDelayString="${securepay.observability.snapshot-initial-delay:5s}")
    public void refresh() {
        if (jdbc==null) return;
        try {
            Map<String,Double> values=new HashMap<>();
            counts(values,"outbox","SELECT delivery_state,count(*) FROM outbox_events WHERE delivery_state<>'PUBLISHED' GROUP BY delivery_state");
            counts(values,"inbox","SELECT outcome,count(*) FROM consumer_inbox GROUP BY outcome");
            counts(values,"retry","SELECT stage,count(*) FROM consumer_retry_tasks WHERE stage<>'DONE' GROUP BY stage");
            counts(values,"quarantine","SELECT delivery_state,count(*) FROM message_quarantine GROUP BY delivery_state");
            counts(values,"payment","SELECT type||':'||status,count(*) FROM payments GROUP BY type,status");
            counts(values,"review","SELECT status,count(*) FROM fraud_reviews GROUP BY status");
            values.put("age",jdbc.queryForObject("SELECT coalesce(greatest(0,extract(epoch FROM clock_timestamp()-min(created_at))),0) FROM outbox_events WHERE delivery_state<>'PUBLISHED'",Double.class));
            values.put("available",1d);snapshot.set(Map.copyOf(values));
        } catch (RuntimeException unavailable) {
            var values=new HashMap<>(snapshot.get());values.put("available",0d);snapshot.set(Map.copyOf(values));
            signal(Path.OUTBOX,Outcome.FAILED);
        }
    }
    private void counts(Map<String,Double> values,String prefix,String sql) {
        jdbc.query(sql,rs -> { while(rs.next()) values.put(prefix+rs.getString(1),rs.getDouble(2));return null; });
    }
}

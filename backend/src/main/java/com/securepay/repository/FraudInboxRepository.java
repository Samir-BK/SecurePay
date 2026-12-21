package com.securepay.repository;

import java.time.*;
import java.util.*;
import com.securepay.event.*;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
public class FraudInboxRepository {
    public static final String CONSUMER="securepay-fraud-results-v1";
    private final JdbcTemplate jdbc;
    private com.securepay.service.PipelineTelemetry telemetry;
    public FraudInboxRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @org.springframework.beans.factory.annotation.Autowired
    public FraudInboxRepository(JdbcTemplate jdbc,com.securepay.service.PipelineTelemetry telemetry) { this(jdbc);this.telemetry=telemetry; }
    private void observed(com.securepay.service.PipelineTelemetry.Outcome outcome) {
        if(telemetry!=null) telemetry.committed(com.securepay.service.PipelineTelemetry.Path.RETRY,outcome);
    }
    public record Receipt(byte[] hash,String outcome) {}
    public record Snapshot(UUID currentAssessment,int currentGeneration,String stage,UUID assessment,UUID request,
            int generation,byte[] fingerprint,long version,String policy,String model,byte[] digest,boolean expired,
            boolean policyActive,java.math.BigDecimal threshold,UUID resultId,byte[] resultHash,int requestSchema,boolean modelEligible) {}
    public record Retry(UUID id,UUID eventId,UUID paymentId,UUID token,byte[] bytes,int attempts,boolean exhausted) {}

    public boolean knownTransfer(UUID payment) {
        return jdbc.queryForObject("SELECT count(*) FROM payments WHERE id=? AND type='TRANSFER'",Integer.class,payment)==1;
    }
    public Optional<Snapshot> lockSnapshot(UUID payment,UUID assessment) {
        requireTransaction();
        return jdbc.query("""
                SELECT w.current_assessment_id,w.generation AS current_generation,w.stage,a.*,
                    clock_timestamp()>a.deadline AS expired,
                    c.enabled AND c.approved_at IS NOT NULL AND c.approved_at<=clock_timestamp() AND c.revoked_at IS NULL AS policy_active,
                    c.low_risk_threshold,
                    a.request_schema_version=2 AND (SELECT p.amount<=a.sender_balance_snapshot FROM payments p WHERE p.id=w.payment_id) AS model_eligible
                FROM transfer_workflows w JOIN transfer_assessments a ON a.payment_id=w.payment_id AND a.id=?
                    JOIN fraud_policies c ON c.policy_version=a.policy_version
                WHERE w.payment_id=? FOR UPDATE OF w,a FOR SHARE OF c
                """,(rs,row) -> new Snapshot(rs.getObject("current_assessment_id",UUID.class),rs.getInt("current_generation"),rs.getString("stage"),
                    rs.getObject("id",UUID.class),rs.getObject("request_event_id",UUID.class),rs.getInt("generation"),rs.getBytes("request_hash"),
                    rs.getLong("accepted_payment_version"),rs.getString("policy_version"),rs.getString("model_version"),rs.getBytes("model_digest"),
                    rs.getBoolean("expired"),rs.getBoolean("policy_active"),rs.getBigDecimal("low_risk_threshold"),
                    rs.getObject("result_event_id",UUID.class),rs.getBytes("result_hash"),rs.getInt("request_schema_version"),rs.getBoolean("model_eligible")),assessment,payment).stream().findFirst();
    }
    public Receipt reserve(FraudResultEvent event,byte[] hash,ConsumerRecord<String,byte[]> source,UUID knownPayment) {
        requireTransaction();
        jdbc.update("""
                INSERT INTO consumer_inbox(consumer_name,event_id,body_hash,payment_id,source_topic,source_partition,source_offset,outcome)
                VALUES (?,?,?,?,?,?,?,'PROCESSING') ON CONFLICT DO NOTHING
                """,CONSUMER,event.eventId(),hash,knownPayment,source.topic(),source.partition(),source.offset());
        return jdbc.queryForObject("SELECT body_hash,outcome FROM consumer_inbox WHERE consumer_name=? AND event_id=? FOR UPDATE",
                (rs,row) -> new Receipt(rs.getBytes(1),rs.getString(2)),CONSUMER,event.eventId());
    }
    public boolean resultEventUsedElsewhere(FraudResultEvent event) {
        return jdbc.queryForObject("SELECT count(*) FROM transfer_assessments WHERE result_event_id=? AND id<>?",Integer.class,
                event.eventId(),event.assessmentId())>0;
    }
    public boolean bind(FraudResultEvent event,byte[] hash) {
        jdbc.update("INSERT INTO fraud_result_bindings(assessment_id,consumer_name,event_id,body_hash) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",
                event.assessmentId(),CONSUMER,event.eventId(),hash);
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT event_id=? AND body_hash=? FROM fraud_result_bindings WHERE assessment_id=?",
                Boolean.class,event.eventId(),hash,event.assessmentId()));
    }
    public void finish(UUID event,String outcome) {
        requireTransaction();
        jdbc.update("UPDATE consumer_inbox SET outcome=?,processed_at=clock_timestamp() WHERE consumer_name=? AND event_id=?",outcome,CONSUMER,event);
    }
    public void resume(UUID event) {
        jdbc.update("UPDATE consumer_inbox SET outcome='PROCESSING',processed_at=NULL WHERE consumer_name=? AND event_id=? AND outcome='DEFERRED'",CONSUMER,event);
    }
    public void recordResult(FraudResultEvent event,byte[] hash) {
        jdbc.update(connection -> {
            var statement=connection.prepareStatement("""
                    UPDATE transfer_assessments SET result_event_id=?,result_hash=?,outcome=?,risk_score=?,reason_codes=?,
                        result_model_version=?,result_model_digest=?,error_code=?,result_threshold=?,received_at=clock_timestamp()
                    WHERE id=? AND result_event_id IS NULL
                    """);
            statement.setObject(1,event.eventId());statement.setBytes(2,hash);statement.setString(3,event.outcome().name());
            statement.setBigDecimal(4,event.riskScore());statement.setArray(5,connection.createArrayOf("varchar",event.reasonCodes().toArray(String[]::new)));
            statement.setString(6,event.modelVersion());statement.setBytes(7,event.modelDigest());statement.setString(8,event.errorCode());
            statement.setBigDecimal(9,event.threshold());statement.setObject(10,event.assessmentId());return statement;
        });
    }
    public void stage(UUID payment,String stage,String code) {
        jdbc.update("UPDATE transfer_workflows SET stage=?,last_error_code=?,updated_at=clock_timestamp(),version=version+1 WHERE payment_id=? AND stage NOT IN ('COMPLETED','REJECTED')",
                stage,code,payment);
    }
    public void quarantine(ConsumerRecord<String,byte[]> record,byte[] hash,FraudResultEvent event,String code) {
        requireTransaction();
        // Channel is fixed; untrusted keys/headers/raw malformed bytes never enter storage or diagnostics.
        int inserted=jdbc.update("""
                WITH diagnostic AS (SELECT gen_random_uuid() AS id,clock_timestamp() AS observed_at)
                INSERT INTO message_quarantine(id,original_outbox_id,payment_id,body_sha256,reason_code,observed_at,original_topic,
                    source,source_partition,source_offset,original_event_id,transport_bytes)
                SELECT d.id,NULL,?::uuid,?,?,d.observed_at,'securepay.fraud-assessments.v1','KAFKA',?,?,?::uuid,
                    convert_to(jsonb_build_object('eventId',d.id,'eventType','MessageQuarantined.v1','schemaVersion',1,
                        'observedAt',to_char(d.observed_at AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                        'source','KAFKA','originalTopic','securepay.fraud-assessments.v1','originalPartition',?,
                        'originalOffset',?::text,'originalEventId',?::uuid,'paymentId',?::uuid,'bodySha256',encode(?::bytea,'hex'),
                        'reasonCode',?)::text,'UTF8') FROM diagnostic d
                ON CONFLICT DO NOTHING
                """,event==null ? null : event.paymentId(),hash,code,record.partition(),record.offset(),event==null ? null : event.eventId(),
                record.partition(),Long.toString(record.offset()),event==null ? null : event.eventId(),event==null ? null : event.paymentId(),hash,code);
        if(inserted>0 && telemetry!=null) telemetry.committed(com.securepay.service.PipelineTelemetry.Path.QUARANTINE,
            com.securepay.service.PipelineTelemetry.Outcome.ACCEPTED);
    }
    public void defer(FraudResultEvent event,byte[] bytes,boolean held) {
        observed(held ? com.securepay.service.PipelineTelemetry.Outcome.HELD : com.securepay.service.PipelineTelemetry.Outcome.SCHEDULED);
        jdbc.update("""
                INSERT INTO consumer_retry_tasks(consumer_name,event_id,payment_id,transport_bytes,stage,due_at,last_error_code)
                VALUES (?,?,?,?,?,clock_timestamp()+interval '1 second',?) ON CONFLICT(consumer_name,event_id) DO NOTHING
                """,CONSUMER,event.eventId(),event.paymentId(),bytes,held ? "HELD" : "READY",held ? "POSTING_INVARIANT" : "POSTING_UNAVAILABLE");
    }
    /** Must be called in a short, isolated transaction, before acquiring any financial locks. */
    public Optional<Retry> claimRetry(Duration lease) {
        requireTransaction();UUID token=UUID.randomUUID();
        return jdbc.query("""
                WITH candidate AS (
                    SELECT id,attempts AS prior_attempts FROM consumer_retry_tasks
                    WHERE stage IN ('READY','RUNNING') AND due_at<=clock_timestamp()
                        AND (lease_until IS NULL OR lease_until<=clock_timestamp())
                    ORDER BY due_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE consumer_retry_tasks t SET stage='RUNNING',lease_token=?,
                    lease_until=clock_timestamp()+(? * interval '1 millisecond'),attempts=least(t.attempts+1,5)
                FROM candidate c WHERE t.id=c.id
                RETURNING t.id,t.event_id,t.payment_id,t.transport_bytes,t.attempts,c.prior_attempts>=5 AS exhausted
                """,(rs,row) -> new Retry(rs.getObject("id",UUID.class),rs.getObject("event_id",UUID.class),rs.getObject("payment_id",UUID.class),
                    token,rs.getBytes("transport_bytes"),rs.getInt("attempts"),rs.getBoolean("exhausted")),token,lease.toMillis()).stream().findFirst();
    }
    public ConsumerRecord<String,byte[]> retrySource(Retry retry) {
        return jdbc.queryForObject("SELECT source_topic,source_partition,source_offset FROM consumer_inbox WHERE consumer_name=? AND event_id=?",
                (rs,row) -> new ConsumerRecord<>(rs.getString(1),rs.getInt(2),rs.getLong(3),retry.paymentId().toString(),retry.bytes()),CONSUMER,retry.eventId());
    }
    public boolean ownRetry(Retry retry) {
        return !jdbc.queryForList("SELECT id FROM consumer_retry_tasks WHERE id=? AND lease_token=? AND stage='RUNNING' AND lease_until>clock_timestamp() FOR UPDATE",
                UUID.class,retry.id(),retry.token()).isEmpty();
    }
    public void completeRetry(Retry retry) {
        jdbc.update("UPDATE consumer_retry_tasks SET stage='DONE',lease_token=NULL,lease_until=NULL WHERE id=? AND lease_token=? AND stage='RUNNING'",retry.id(),retry.token());
    }
    public void failRetry(Retry retry,boolean permanent) {
        boolean held=permanent || retry.attempts()>=5;
        long[] delays={1,5,30,120,300};long seconds=delays[Math.min(retry.attempts(),4)];
        String code=permanent ? "POSTING_INVARIANT" : held ? "RETRY_EXHAUSTED" : "POSTING_UNAVAILABLE";
        jdbc.update("UPDATE consumer_retry_tasks SET stage=?,lease_token=NULL,lease_until=NULL,due_at=clock_timestamp()+(? * interval '1 second'),last_error_code=? WHERE id=? AND lease_token=? AND stage='RUNNING'",
                held ? "HELD" : "READY",seconds,code,retry.id(),retry.token());
        observed(held ? com.securepay.service.PipelineTelemetry.Outcome.HELD : com.securepay.service.PipelineTelemetry.Outcome.SCHEDULED);
        if (held) stage(retry.paymentId(),"TECHNICAL_HOLD",code);
    }
    private void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Inbox work requires caller transaction");
    }
}

package com.securepay.repository;

import java.time.Instant;
import java.util.*;
import com.securepay.event.ClaimedOutboxEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;

/** Joins the operation transaction; no independent commits or Kafka I/O. */
@Repository
@Transactional(propagation=Propagation.MANDATORY)
public class EventRedriveRepository {
    private final JdbcTemplate jdbc;
    public EventRedriveRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public record Audit(UUID id,Instant createdAt,String target,UUID eventId,byte[] hash,String reason) {}
    public record Outbox(String state,ClaimedOutboxEvent event) {}
    public record Receipt(String outcome,UUID paymentId,byte[] hash,String topic,int partition,long offset) {}
    public void lockRequest(UUID actor,UUID request) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,actor+":"+request);
    }
    public Optional<Audit> previous(UUID actor,UUID request) {
        return jdbc.query("SELECT id,created_at,target,event_id,body_hash,reason FROM event_redrive_audit WHERE actor_id=? AND request_id=?",
            (rs,row) -> new Audit(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),rs.getString(3),rs.getObject(4,UUID.class),rs.getBytes(5),rs.getString(6)),actor,request).stream().findFirst();
    }
    public Optional<UUID> outboxPayment(UUID event) {
        return jdbc.queryForList("SELECT payment_id FROM outbox_events WHERE id=?",UUID.class,event).stream().findFirst();
    }
    public boolean lockIdleStream(UUID payment) {
        return jdbc.query("SELECT relay_claim_until IS NULL OR relay_claim_until<=clock_timestamp() FROM payment_event_streams WHERE payment_id=? FOR UPDATE",
            (rs,row) -> rs.getBoolean(1),payment).stream().findFirst().orElse(false);
    }
    public Outbox lockOutbox(UUID event) {
        return jdbc.queryForObject("SELECT * FROM outbox_events WHERE id=? FOR UPDATE",(rs,row) -> new Outbox(rs.getString("delivery_state"),
            new ClaimedOutboxEvent(event,rs.getObject("payment_id",UUID.class),UUID.randomUUID(),rs.getString("transport_topic"),rs.getBytes("transport_bytes"),
                rs.getBytes("transport_sha256"),rs.getInt("attempts"),false,rs.getTimestamp("created_at").toInstant())),event);
    }
    public Optional<Receipt> lockReceipt(UUID event) {
        return jdbc.query("SELECT * FROM consumer_inbox WHERE consumer_name=? AND event_id=? FOR UPDATE",(rs,row) ->
            new Receipt(rs.getString("outcome"),rs.getObject("payment_id",UUID.class),rs.getBytes("body_hash"),rs.getString("source_topic"),rs.getInt("source_partition"),rs.getLong("source_offset")),
            FraudInboxRepository.CONSUMER,event).stream().findFirst();
    }
    public boolean hasRetry(UUID event) {
        return !jdbc.queryForList("SELECT id FROM consumer_retry_tasks WHERE consumer_name=? AND event_id=?",UUID.class,FraudInboxRepository.CONSUMER,event).isEmpty();
    }
    public UUID audit(UUID actor,UUID request,String target,UUID event,UUID payment,byte[] hash,String reason,String state) {
        return jdbc.queryForObject("INSERT INTO event_redrive_audit(request_id,actor_id,target,event_id,payment_id,body_hash,reason,prior_state) VALUES (?,?,?,?,?,?,?,?) RETURNING id",
            UUID.class,request,actor,target,event,payment,hash,reason,state);
    }
    public Instant acceptedAt(UUID audit) {
        return jdbc.queryForObject("SELECT created_at FROM event_redrive_audit WHERE id=?",(rs,row) -> rs.getTimestamp(1).toInstant(),audit);
    }
    public void reopenOutbox(UUID audit,UUID event) {
        jdbc.update("UPDATE outbox_events SET delivery_state='READY',redrive_id=?,next_attempt_at=clock_timestamp(),last_error_code=NULL WHERE id=?",audit,event);
    }
    public void reopenReceipt(UUID audit,UUID event) {
        jdbc.update("UPDATE consumer_inbox SET outcome='PROCESSING',processed_at=NULL,redrive_id=? WHERE consumer_name=? AND event_id=?",audit,FraudInboxRepository.CONSUMER,event);
    }
}

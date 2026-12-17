package com.securepay.repository;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.securepay.event.ClaimedOutboxEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Short metadata-only transactions; Kafka I/O must never run inside these callbacks. */
@Repository
public class OutboxRelayRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public OutboxRelayRepository(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        tx = new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(5);
    }

    public Optional<ClaimedOutboxEvent> claimNext(Duration lease) {
        return claimNext(lease,false);
    }

    public Optional<ClaimedOutboxEvent> claimNext(Duration lease, boolean preferDiagnostic) {
        return tx.execute(status -> {
            if (preferDiagnostic) {
                var diagnostic=claimDiagnostic(lease,UUID.randomUUID());
                if (diagnostic.isPresent()) return diagnostic;
            }
            List<UUID> streams = jdbc.queryForList("""
                    SELECT s.payment_id FROM payment_event_streams s
                    JOIN LATERAL (
                        SELECT delivery_state,next_attempt_at,created_at FROM outbox_events
                        WHERE payment_id=s.payment_id AND delivery_state<>'PUBLISHED'
                        ORDER BY event_sequence LIMIT 1
                    ) head ON true
                    WHERE (s.relay_claim_until IS NULL OR s.relay_claim_until<=clock_timestamp())
                        AND head.delivery_state IN ('READY','CLAIMED')
                        AND head.next_attempt_at<=clock_timestamp()
                    ORDER BY head.created_at,s.payment_id LIMIT 1 FOR UPDATE OF s SKIP LOCKED
                    """, UUID.class);
            UUID token = UUID.randomUUID();
            if (!streams.isEmpty()) {
                UUID payment = streams.getFirst();
                jdbc.update("""
                        UPDATE payment_event_streams SET relay_claim_token=?,
                            relay_claim_until=clock_timestamp()+(? * interval '1 millisecond')
                        WHERE payment_id=?
                        """, token, lease.toMillis(), payment);
                return Optional.of(jdbc.queryForObject("""
                        UPDATE outbox_events SET delivery_state='CLAIMED',claim_token=?,
                            attempts=attempts+1,last_attempt_at=clock_timestamp()
                        WHERE id=(SELECT id FROM outbox_events WHERE payment_id=? AND delivery_state<>'PUBLISHED'
                            ORDER BY event_sequence LIMIT 1)
                        RETURNING id,payment_id,transport_topic,transport_bytes,transport_sha256,attempts,created_at
                        """, (rs, row) -> new ClaimedOutboxEvent(rs.getObject("id",UUID.class), payment, token,
                            rs.getString("transport_topic"),rs.getBytes("transport_bytes"),
                            rs.getBytes("transport_sha256"),rs.getInt("attempts"),false,
                            rs.getTimestamp("created_at").toInstant()), token, payment));
            }
            return claimDiagnostic(lease,token);
        });
    }

    // Called only within a short transaction. Diagnostic leases do not unblock business streams.
    private Optional<ClaimedOutboxEvent> claimDiagnostic(Duration lease, UUID token) {
        return jdbc.query("""
                    WITH candidate AS (
                        SELECT id FROM message_quarantine
                        WHERE delivery_state IN ('READY','CLAIMED') AND next_attempt_at<=clock_timestamp()
                            AND (claim_until IS NULL OR claim_until<=clock_timestamp())
                        ORDER BY next_attempt_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                    )
                    UPDATE message_quarantine q SET delivery_state='CLAIMED',claim_token=?,
                        claim_until=clock_timestamp()+(? * interval '1 millisecond'),
                        attempts=q.attempts+1,last_attempt_at=clock_timestamp()
                    FROM candidate c WHERE q.id=c.id
                    RETURNING q.id,q.payment_id,q.transport_bytes,sha256(q.transport_bytes) AS transport_sha256,q.attempts,q.observed_at,q.original_topic
                    """, (rs,row) -> new ClaimedOutboxEvent(rs.getObject("id",UUID.class),
                        rs.getObject("payment_id",UUID.class),token,rs.getString("original_topic")+".dlq",
                        rs.getBytes("transport_bytes"),rs.getBytes("transport_sha256"),rs.getInt("attempts"),true,
                        rs.getTimestamp("observed_at").toInstant()),
                    token,lease.toMillis()).stream().findFirst();
    }

    public boolean renew(ClaimedOutboxEvent event, Duration lease) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            if (event.diagnostic()) {
                return jdbc.update("""
                        UPDATE message_quarantine SET claim_until=clock_timestamp()+(? * interval '1 millisecond')
                        WHERE id=? AND claim_token=? AND delivery_state='CLAIMED' AND claim_until>clock_timestamp()
                        """,lease.toMillis(),event.id(),event.token())==1;
            }
            return jdbc.update("""
                    UPDATE payment_event_streams SET relay_claim_until=clock_timestamp()+(? * interval '1 millisecond')
                    WHERE payment_id=? AND relay_claim_token=? AND relay_claim_until>clock_timestamp()
                    """,lease.toMillis(),event.paymentId(),event.token())==1;
        }));
    }

    public boolean acknowledge(ClaimedOutboxEvent event) {
        return finish(event,"PUBLISHED",null,Duration.ZERO);
    }

    public boolean retry(ClaimedOutboxEvent event, String code, Duration delay) {
        if (!List.of("ACK_UNCERTAIN","BROKER_UNAVAILABLE").contains(code)) throw new IllegalArgumentException();
        return finish(event,"READY",code,delay);
    }

    public boolean quarantine(ClaimedOutboxEvent event) {
        return finish(event,"QUARANTINED","PUBLISH_POISON",Duration.ZERO);
    }

    private boolean finish(ClaimedOutboxEvent event, String state, String code, Duration delay) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            if (event.diagnostic()) {
                return jdbc.update("""
                        UPDATE message_quarantine SET delivery_state=?,claim_token=NULL,claim_until=NULL,
                            published_at=CASE WHEN ?='PUBLISHED' THEN clock_timestamp() ELSE NULL END,
                            next_attempt_at=clock_timestamp()+(? * interval '1 millisecond'),last_error_code=?
                        WHERE id=? AND claim_token=? AND delivery_state='CLAIMED' AND claim_until>clock_timestamp()
                        """,state,state,delay.toMillis(),code,event.id(),event.token())==1;
            }
            var owned = jdbc.queryForList("""
                    SELECT payment_id FROM payment_event_streams WHERE payment_id=?
                        AND relay_claim_token=? AND relay_claim_until>clock_timestamp() FOR UPDATE
                    """,UUID.class,event.paymentId(),event.token());
            if (owned.isEmpty()) return false;
            int changed = jdbc.update("""
                    UPDATE outbox_events SET delivery_state=?,claim_token=NULL,
                        published_at=CASE WHEN ?='PUBLISHED' THEN coalesce(published_at,clock_timestamp()) ELSE published_at END,
                        last_delivery_at=CASE WHEN ?='PUBLISHED' THEN clock_timestamp() ELSE last_delivery_at END,
                        next_attempt_at=clock_timestamp()+(? * interval '1 millisecond'),last_error_code=?
                    WHERE id=? AND claim_token=? AND delivery_state='CLAIMED'
                    """,state,state,state,delay.toMillis(),code,event.id(),event.token());
            if (changed!=1) return false;
            if (state.equals("QUARANTINED")) {
                jdbc.update("""
                        WITH diagnostic AS (
                            SELECT gen_random_uuid() AS id,clock_timestamp() AS observed_at
                        )
                        INSERT INTO message_quarantine(id,original_outbox_id,payment_id,body_sha256,
                            reason_code,observed_at,original_topic,transport_bytes)
                        SELECT d.id,e.id,e.payment_id,e.transport_sha256,'PUBLISH_POISON',d.observed_at,e.transport_topic,
                            convert_to(jsonb_build_object('eventId',d.id,'eventType','MessageQuarantined.v1',
                                'schemaVersion',1,'observedAt',to_char(d.observed_at AT TIME ZONE 'UTC',
                                    'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                                'source','OUTBOX','originalTopic',e.transport_topic,
                                'originalPartition',NULL,'originalOffset',NULL,'originalEventId',e.id,
                                'paymentId',e.payment_id,'bodySha256',encode(e.transport_sha256,'hex'),
                                'reasonCode','PUBLISH_POISON')::text,'UTF8')
                        FROM outbox_events e CROSS JOIN diagnostic d WHERE e.id=?
                        ON CONFLICT(original_outbox_id) DO NOTHING
                        """,event.id());
            }
            jdbc.update("""
                    UPDATE payment_event_streams SET relay_claim_token=NULL,relay_claim_until=NULL
                    WHERE payment_id=? AND relay_claim_token=?
                    """,event.paymentId(),event.token());
            return true;
        }));
    }
}

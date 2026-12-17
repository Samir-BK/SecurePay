-- No scorer, policy, verdict or asynchronous cutover is seeded by this migration.
CREATE TABLE consumer_inbox (
    consumer_name VARCHAR(100) NOT NULL,
    event_id UUID NOT NULL,
    body_hash BYTEA NOT NULL CHECK(octet_length(body_hash)=32),
    payment_id UUID REFERENCES payments(id) ON DELETE RESTRICT,
    source_topic VARCHAR(100) NOT NULL,
    source_partition INTEGER NOT NULL CHECK(source_partition>=0),
    source_offset BIGINT NOT NULL CHECK(source_offset>=0),
    outcome VARCHAR(20) NOT NULL CHECK(outcome IN ('PROCESSING','APPLIED','RECORDED','IGNORED','QUARANTINED','DEFERRED')),
    received_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    processed_at TIMESTAMPTZ,
    PRIMARY KEY(consumer_name,event_id)
);
CREATE INDEX idx_consumer_inbox_payment ON consumer_inbox(payment_id,event_id);
-- Reserve the first validated assessment decision even while its posting is deferred.
CREATE TABLE fraud_result_bindings (
    assessment_id UUID PRIMARY KEY REFERENCES transfer_assessments(id) ON DELETE RESTRICT,
    consumer_name VARCHAR(100) NOT NULL,
    event_id UUID NOT NULL,
    body_hash BYTEA NOT NULL CHECK(octet_length(body_hash)=32),
    UNIQUE(consumer_name,event_id),
    FOREIGN KEY(consumer_name,event_id) REFERENCES consumer_inbox(consumer_name,event_id) ON DELETE RESTRICT
);
CREATE TRIGGER immutable_fraud_binding BEFORE UPDATE OR DELETE OR TRUNCATE ON fraud_result_bindings
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();
CREATE TABLE consumer_retry_tasks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    consumer_name VARCHAR(100) NOT NULL,
    event_id UUID NOT NULL,
    payment_id UUID NOT NULL REFERENCES payments(id) ON DELETE RESTRICT,
    transport_bytes BYTEA NOT NULL CHECK(octet_length(transport_bytes)<=65536),
    stage VARCHAR(10) NOT NULL DEFAULT 'READY' CHECK(stage IN ('READY','RUNNING','HELD','DONE')),
    due_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK(attempts BETWEEN 0 AND 5),
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    last_error_code VARCHAR(40) CHECK(last_error_code IN ('POSTING_UNAVAILABLE','POSTING_INVARIANT','RETRY_EXHAUSTED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    UNIQUE(consumer_name,event_id),
    FOREIGN KEY(consumer_name,event_id) REFERENCES consumer_inbox(consumer_name,event_id) ON DELETE RESTRICT,
    CHECK((stage='RUNNING')=(lease_token IS NOT NULL)),
    CHECK((lease_token IS NULL)=(lease_until IS NULL))
);
CREATE INDEX idx_consumer_retry_due ON consumer_retry_tasks(due_at,id) WHERE stage IN ('READY','RUNNING');
CREATE FUNCTION guard_consumer_inbox() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW IS NOT DISTINCT FROM OLD THEN RETURN NEW; END IF;
    IF ROW(NEW.consumer_name,NEW.event_id,NEW.body_hash,NEW.payment_id,NEW.source_topic,NEW.source_partition,NEW.source_offset,NEW.received_at)
       IS DISTINCT FROM ROW(OLD.consumer_name,OLD.event_id,OLD.body_hash,OLD.payment_id,OLD.source_topic,OLD.source_partition,OLD.source_offset,OLD.received_at)
       OR OLD.outcome NOT IN ('PROCESSING','DEFERRED') THEN
        RAISE EXCEPTION 'Inbox identity and committed terminal receipts are immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_consumer_receipt BEFORE UPDATE ON consumer_inbox FOR EACH ROW EXECUTE FUNCTION guard_consumer_inbox();
CREATE FUNCTION guard_consumer_retry() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.id,NEW.consumer_name,NEW.event_id,NEW.payment_id,NEW.transport_bytes,NEW.created_at)
       IS DISTINCT FROM ROW(OLD.id,OLD.consumer_name,OLD.event_id,OLD.payment_id,OLD.transport_bytes,OLD.created_at)
       OR NEW.attempts<OLD.attempts OR OLD.stage IN ('DONE','HELD') THEN
        RAISE EXCEPTION 'Retry identity and exhausted work are immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_consumer_retry BEFORE UPDATE ON consumer_retry_tasks FOR EACH ROW EXECUTE FUNCTION guard_consumer_retry();
CREATE FUNCTION check_consumer_receipt() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE receipt consumer_inbox;
BEGIN
    SELECT * INTO receipt FROM consumer_inbox WHERE consumer_name=NEW.consumer_name AND event_id=NEW.event_id;
    IF receipt.outcome='PROCESSING' OR receipt.processed_at IS NULL THEN
        RAISE EXCEPTION 'Inbox cannot commit an unfinished receipt' USING ERRCODE='23514';
    END IF;
    IF receipt.consumer_name='securepay-fraud-results-v1' AND receipt.outcome='APPLIED' AND NOT EXISTS(
        SELECT 1 FROM payments p JOIN transfer_assessments a ON a.payment_id=p.id
        JOIN fraud_result_bindings b ON b.assessment_id=a.id AND b.consumer_name=receipt.consumer_name
            AND b.event_id=receipt.event_id AND b.body_hash=receipt.body_hash
        WHERE p.id=receipt.payment_id AND p.status IN ('COMPLETED','REJECTED')
            AND a.result_event_id=receipt.event_id AND a.result_hash=receipt.body_hash AND a.consumed_at IS NOT NULL) THEN
        RAISE EXCEPTION 'Applied fraud receipt requires the atomic terminal effect' USING ERRCODE='23514';
    END IF;
    IF receipt.consumer_name='securepay-fraud-results-v1' AND receipt.outcome='RECORDED' AND NOT EXISTS(
        SELECT 1 FROM transfer_assessments a JOIN fraud_result_bindings b ON b.assessment_id=a.id
        WHERE a.payment_id=receipt.payment_id AND a.result_event_id=receipt.event_id AND a.result_hash=receipt.body_hash
            AND b.consumer_name=receipt.consumer_name AND b.event_id=receipt.event_id AND b.body_hash=receipt.body_hash) THEN
        RAISE EXCEPTION 'Recorded fraud receipt requires the durable assessment decision' USING ERRCODE='23514';
    END IF;
    IF receipt.outcome='DEFERRED' AND NOT EXISTS(SELECT 1 FROM consumer_retry_tasks t
        WHERE t.consumer_name=receipt.consumer_name AND t.event_id=receipt.event_id
            AND t.stage<>'DONE' AND sha256(t.transport_bytes)=receipt.body_hash
            AND EXISTS(SELECT 1 FROM fraud_result_bindings b WHERE b.consumer_name=receipt.consumer_name
                AND b.event_id=receipt.event_id AND b.body_hash=receipt.body_hash)) THEN
        RAISE EXCEPTION 'Deferred receipt requires durable matching work' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER consumer_receipt_effect AFTER INSERT OR UPDATE ON consumer_inbox
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_consumer_receipt();
CREATE CONSTRAINT TRIGGER consumer_retry_receipt AFTER INSERT OR UPDATE ON consumer_retry_tasks
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_consumer_receipt();
CREATE TRIGGER retain_consumer_inbox BEFORE DELETE OR TRUNCATE ON consumer_inbox FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();
CREATE TRIGGER retain_consumer_retry BEFORE DELETE OR TRUNCATE ON consumer_retry_tasks FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

-- Expand the diagnostic outbox, not the business outbox/payment FK. Never store invalid raw bodies.
ALTER TABLE message_quarantine ALTER COLUMN original_outbox_id DROP NOT NULL, ALTER COLUMN payment_id DROP NOT NULL,
    ADD COLUMN source VARCHAR(10) NOT NULL DEFAULT 'OUTBOX' CHECK(source IN ('OUTBOX','KAFKA')),
    ADD COLUMN source_partition INTEGER,
    ADD COLUMN source_offset BIGINT,
    ADD COLUMN original_event_id UUID,
    DROP CONSTRAINT message_quarantine_original_topic_check,
    DROP CONSTRAINT message_quarantine_reason_code_check,
    ADD CHECK(original_topic IN ('securepay.payment-events.v1','securepay.payment-requests.v1','securepay.fraud-assessments.v1')),
    ADD CHECK(reason_code IN ('INVALID_JSON','UNSUPPORTED_SCHEMA','CORRELATION_MISMATCH','CONFLICTING_EVENT','PUBLISH_POISON','RETRY_EXHAUSTED')),
    ADD CHECK((source='OUTBOX' AND original_outbox_id IS NOT NULL AND payment_id IS NOT NULL
            AND source_partition IS NULL AND source_offset IS NULL)
        OR (source='KAFKA' AND original_outbox_id IS NULL AND source_partition>=0 AND source_partition IS NOT NULL
            AND source_offset>=0 AND source_offset IS NOT NULL));
CREATE UNIQUE INDEX uq_consumer_quarantine_source ON message_quarantine(original_topic,source_partition,source_offset)
    WHERE source='KAFKA';
CREATE FUNCTION guard_quarantine_source() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.source,NEW.source_partition,NEW.source_offset,NEW.original_event_id)
        IS DISTINCT FROM ROW(OLD.source,OLD.source_partition,OLD.source_offset,OLD.original_event_id) THEN
        RAISE EXCEPTION 'Diagnostic source is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_quarantine_source BEFORE UPDATE ON message_quarantine FOR EACH ROW EXECUTE FUNCTION guard_quarantine_source();

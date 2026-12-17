-- Audited operational replay only. No policy, verdict or mode change is seeded.
CREATE TABLE event_redrive_audit (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    request_id UUID NOT NULL,
    actor_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    target VARCHAR(10) NOT NULL CHECK(target IN ('OUTBOX','CONSUMER')),
    event_id UUID NOT NULL,
    payment_id UUID NOT NULL REFERENCES payments(id) ON DELETE RESTRICT,
    body_hash BYTEA NOT NULL CHECK(octet_length(body_hash)=32),
    reason VARCHAR(30) NOT NULL CHECK(reason IN ('INFRASTRUCTURE_REPAIRED','CONFIGURATION_REPAIRED')),
    prior_state VARCHAR(20) NOT NULL CHECK(prior_state IN ('PUBLISHED','QUARANTINED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    transaction_id BIGINT NOT NULL DEFAULT txid_current(),
    UNIQUE(actor_id,request_id)
);
CREATE INDEX idx_redrive_event ON event_redrive_audit(target,event_id,created_at);
CREATE FUNCTION authorize_event_redrive() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM users WHERE id=NEW.actor_id AND role='ADMIN' AND status='ACTIVE' FOR SHARE;
    IF NOT FOUND OR NEW.transaction_id<>txid_current() THEN
        RAISE EXCEPTION 'Redrive requires an active administrator' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER authorize_event_redrive BEFORE INSERT ON event_redrive_audit FOR EACH ROW EXECUTE FUNCTION authorize_event_redrive();
CREATE TRIGGER retain_event_redrive BEFORE UPDATE OR DELETE OR TRUNCATE ON event_redrive_audit FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();
ALTER TABLE outbox_events ADD COLUMN redrive_id UUID REFERENCES event_redrive_audit(id) ON DELETE RESTRICT,
    ADD COLUMN last_delivery_at TIMESTAMPTZ;
ALTER TABLE outbox_events DROP CONSTRAINT chk_outbox_delivery,
    ADD CONSTRAINT chk_outbox_delivery CHECK(
        delivery_state IN ('READY','CLAIMED','PUBLISHED','QUARANTINED')
        AND (delivery_state<>'PUBLISHED' OR published_at IS NOT NULL)
        AND (published_at IS NULL OR delivery_state='PUBLISHED' OR redrive_id IS NOT NULL)
        AND (delivery_state='CLAIMED')=(claim_token IS NOT NULL));
-- Include acknowledged records queued for audited replay in stream-head lookups.
DROP INDEX idx_outbox_stream_head;
CREATE INDEX idx_outbox_stream_head ON outbox_events(payment_id,event_sequence) WHERE delivery_state<>'PUBLISHED';
ALTER TABLE consumer_inbox ADD COLUMN redrive_id UUID REFERENCES event_redrive_audit(id) ON DELETE RESTRICT;
CREATE OR REPLACE FUNCTION guard_outbox_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE stream_token UUID; stream_until TIMESTAMPTZ;
BEGIN
    IF ROW(NEW.id,NEW.payment_id,NEW.aggregate_version,NEW.event_type,NEW.payload,NEW.created_at,
           NEW.event_sequence,NEW.schema_version,NEW.transport_topic,NEW.transport_envelope,
           NEW.transport_bytes,NEW.transport_sha256)
       IS DISTINCT FROM
       ROW(OLD.id,OLD.payment_id,OLD.aggregate_version,OLD.event_type,OLD.payload,OLD.created_at,
           OLD.event_sequence,OLD.schema_version,OLD.transport_topic,OLD.transport_envelope,
           OLD.transport_bytes,OLD.transport_sha256) THEN
        RAISE EXCEPTION 'Outbox event content is immutable' USING ERRCODE='23514';
    END IF;
    IF NEW IS NOT DISTINCT FROM OLD THEN RETURN NEW; END IF;
    SELECT relay_claim_token,relay_claim_until INTO stream_token,stream_until
        FROM payment_event_streams WHERE payment_id=OLD.payment_id;
    IF OLD.delivery_state IN ('PUBLISHED','QUARANTINED') AND NEW.delivery_state='READY'
       AND NEW.redrive_id IS DISTINCT FROM OLD.redrive_id
       AND NEW.claim_token IS NULL AND NEW.attempts=OLD.attempts
       AND NEW.published_at IS NOT DISTINCT FROM OLD.published_at
       AND NEW.last_delivery_at IS NOT DISTINCT FROM OLD.last_delivery_at
       AND EXISTS(SELECT 1 FROM event_redrive_audit a WHERE a.id=NEW.redrive_id
           AND a.target='OUTBOX' AND a.event_id=OLD.id AND a.body_hash=OLD.transport_sha256
           AND a.payment_id=OLD.payment_id AND a.prior_state=OLD.delivery_state
           AND a.transaction_id=txid_current())
       AND (stream_token IS NULL OR stream_until<=clock_timestamp()) THEN
        RETURN NEW;
    END IF;
    IF NEW.published_at IS DISTINCT FROM OLD.published_at
       AND NOT (OLD.published_at IS NULL AND OLD.delivery_state='CLAIMED' AND NEW.delivery_state='PUBLISHED') THEN
        RAISE EXCEPTION 'Only a fenced acknowledgement can establish first publication' USING ERRCODE='23514';
    END IF;
    IF NEW.redrive_id IS DISTINCT FROM OLD.redrive_id
       OR (OLD.published_at IS NOT NULL AND NEW.published_at IS DISTINCT FROM OLD.published_at)
       OR (NEW.last_delivery_at IS DISTINCT FROM OLD.last_delivery_at AND NEW.delivery_state<>'PUBLISHED') THEN
        RAISE EXCEPTION 'Redrive metadata and first acknowledgement are protected' USING ERRCODE='23514';
    END IF;
    IF stream_token IS NULL OR stream_until <= clock_timestamp()
       OR OLD.delivery_state IN ('PUBLISHED','QUARANTINED') THEN
        RAISE EXCEPTION 'Outbox delivery requires a live fenced claim' USING ERRCODE='23514';
    END IF;
    IF NEW.delivery_state='CLAIMED' THEN
        IF NEW.claim_token IS DISTINCT FROM stream_token
           OR NEW.claim_token IS NOT DISTINCT FROM OLD.claim_token
           OR NEW.attempts <> OLD.attempts+1 OR NEW.last_attempt_at IS NULL THEN
            RAISE EXCEPTION 'Invalid outbox claim' USING ERRCODE='23514';
        END IF;
    ELSIF OLD.delivery_state <> 'CLAIMED' OR OLD.claim_token IS DISTINCT FROM stream_token
          OR NEW.claim_token IS NOT NULL OR NEW.attempts <> OLD.attempts THEN
        RAISE EXCEPTION 'Stale outbox acknowledgement' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE OR REPLACE FUNCTION guard_consumer_inbox() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW IS NOT DISTINCT FROM OLD THEN RETURN NEW; END IF;
    IF ROW(NEW.consumer_name,NEW.event_id,NEW.body_hash,NEW.payment_id,NEW.source_topic,NEW.source_partition,NEW.source_offset,NEW.received_at)
       IS DISTINCT FROM ROW(OLD.consumer_name,OLD.event_id,OLD.body_hash,OLD.payment_id,OLD.source_topic,OLD.source_partition,OLD.source_offset,OLD.received_at) THEN
        RAISE EXCEPTION 'Inbox identity is immutable' USING ERRCODE='23514';
    END IF;
    IF OLD.outcome='QUARANTINED' AND NEW.outcome='PROCESSING' AND NEW.processed_at IS NULL
       AND NEW.redrive_id IS DISTINCT FROM OLD.redrive_id
       AND EXISTS(SELECT 1 FROM event_redrive_audit a WHERE a.id=NEW.redrive_id
           AND a.target='CONSUMER' AND a.event_id=OLD.event_id AND a.body_hash=OLD.body_hash
           AND a.payment_id=OLD.payment_id AND a.prior_state='QUARANTINED' AND a.transaction_id=txid_current()) THEN
        RETURN NEW;
    END IF;
    IF OLD.outcome NOT IN ('PROCESSING','DEFERRED') OR NEW.redrive_id IS DISTINCT FROM OLD.redrive_id THEN
        RAISE EXCEPTION 'Committed terminal receipt is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;

-- A short, coordinated migration window is required. V1/V2/V3 are unchanged.
-- Database-owned transport metadata keeps existing synchronous terminal-event writers compatible.
LOCK TABLE outbox_events IN ACCESS EXCLUSIVE MODE;

CREATE TABLE payment_event_streams (
    payment_id UUID PRIMARY KEY REFERENCES payments(id) ON DELETE RESTRICT,
    last_sequence BIGINT NOT NULL CHECK (last_sequence >= 0),
    relay_claim_token UUID,
    relay_claim_until TIMESTAMPTZ,
    CHECK ((relay_claim_token IS NULL) = (relay_claim_until IS NULL))
);

ALTER TABLE outbox_events
    ADD COLUMN event_sequence BIGINT,
    ADD COLUMN schema_version INTEGER NOT NULL DEFAULT 1 CHECK (schema_version = 1),
    ADD COLUMN transport_topic VARCHAR(100) NOT NULL DEFAULT 'securepay.payment-events.v1'
        CHECK (transport_topic = 'securepay.payment-events.v1'),
    ADD COLUMN transport_envelope JSONB,
    ADD COLUMN transport_bytes BYTEA,
    ADD COLUMN transport_sha256 BYTEA,
    ADD COLUMN delivery_state VARCHAR(20) NOT NULL DEFAULT 'READY',
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN last_error_code VARCHAR(40),
    ADD COLUMN claim_token UUID,
    ADD COLUMN last_attempt_at TIMESTAMPTZ;

CREATE FUNCTION terminal_event_envelope(event_id UUID, payment UUID, aggregate_version BIGINT,
    event_type TEXT, occurred_at TIMESTAMPTZ, sequence BIGINT, payload JSONB)
RETURNS JSONB LANGUAGE sql STABLE AS $$
    SELECT jsonb_build_object(
        'eventId', event_id, 'eventType', event_type, 'schemaVersion', 1,
        'producer', 'securepay-backend',
        'occurredAt', to_char(occurred_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
        'paymentId', payment, 'correlationId', payment, 'causationId', NULL,
        'aggregateType', 'PAYMENT', 'aggregateId', payment,
        'aggregateVersion', aggregate_version, 'sequence', sequence, 'payload', payload)
$$;

-- Preserve all original event IDs, payloads, occurrence times and existing acknowledgements.
-- No historical row is routed onto the request or assessment topics.
WITH ordered AS (
    SELECT id, row_number() OVER (PARTITION BY payment_id ORDER BY created_at, id) AS sequence
    FROM outbox_events
)
UPDATE outbox_events e SET event_sequence=o.sequence,
    transport_envelope=terminal_event_envelope(e.id,e.payment_id,e.aggregate_version,
        e.event_type,e.created_at,o.sequence,e.payload),
    delivery_state=CASE WHEN e.published_at IS NULL THEN 'READY' ELSE 'PUBLISHED' END
FROM ordered o WHERE e.id=o.id;
UPDATE outbox_events SET transport_bytes=convert_to(transport_envelope::text, 'UTF8');
UPDATE outbox_events SET transport_sha256=sha256(transport_bytes);
INSERT INTO payment_event_streams(payment_id,last_sequence)
    SELECT payment_id,max(event_sequence) FROM outbox_events GROUP BY payment_id;

ALTER TABLE outbox_events
    ALTER COLUMN event_sequence SET NOT NULL,
    ALTER COLUMN transport_envelope SET NOT NULL,
    ALTER COLUMN transport_bytes SET NOT NULL,
    ALTER COLUMN transport_sha256 SET NOT NULL,
    DROP CONSTRAINT outbox_events_payment_id_aggregate_version_key,
    ADD CONSTRAINT uq_outbox_identity_payment UNIQUE(id,payment_id),
    ADD CONSTRAINT uq_outbox_stream_sequence UNIQUE(payment_id,event_sequence),
    ADD CONSTRAINT chk_outbox_transport CHECK (
        event_sequence > 0 AND octet_length(transport_sha256)=32
        AND transport_sha256=sha256(transport_bytes)
        AND convert_from(transport_bytes,'UTF8')::jsonb=transport_envelope),
    ADD CONSTRAINT chk_outbox_delivery CHECK (
        delivery_state IN ('READY','CLAIMED','PUBLISHED','QUARANTINED')
        AND (delivery_state='PUBLISHED')=(published_at IS NOT NULL)
        AND (delivery_state='CLAIMED')=(claim_token IS NOT NULL)),
    ADD CONSTRAINT chk_outbox_error CHECK (last_error_code IS NULL OR last_error_code IN
        ('BROKER_UNAVAILABLE','ACK_UNCERTAIN','PUBLISH_POISON'));
CREATE UNIQUE INDEX uq_outbox_terminal_payment ON outbox_events(payment_id)
    WHERE event_type IN ('PaymentCompleted.v1','PaymentRejected.v1');
CREATE INDEX idx_outbox_stream_head ON outbox_events(payment_id,event_sequence)
    WHERE published_at IS NULL;
CREATE INDEX idx_outbox_due ON outbox_events(next_attempt_at,created_at,id)
    WHERE delivery_state IN ('READY','CLAIMED');

CREATE FUNCTION initialize_outbox_transport() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO payment_event_streams(payment_id,last_sequence) VALUES (NEW.payment_id,1)
    ON CONFLICT (payment_id) DO UPDATE
        SET last_sequence=payment_event_streams.last_sequence+1
    RETURNING last_sequence INTO NEW.event_sequence;
    NEW.schema_version:=1;
    NEW.transport_topic:='securepay.payment-events.v1';
    NEW.transport_envelope:=terminal_event_envelope(NEW.id,NEW.payment_id,NEW.aggregate_version,
        NEW.event_type,NEW.created_at,NEW.event_sequence,NEW.payload);
    NEW.transport_bytes:=convert_to(NEW.transport_envelope::text,'UTF8');
    NEW.transport_sha256:=sha256(NEW.transport_bytes);
    NEW.delivery_state:='READY';
    NEW.published_at:=NULL;
    NEW.attempts:=0;
    NEW.claim_token:=NULL;
    NEW.last_error_code:=NULL;
    NEW.last_attempt_at:=NULL;
    NEW.next_attempt_at:=clock_timestamp();
    RETURN NEW;
END $$;
CREATE TRIGGER initialize_outbox BEFORE INSERT ON outbox_events
    FOR EACH ROW EXECUTE FUNCTION initialize_outbox_transport();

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
CREATE TRIGGER retain_outbox_events BEFORE DELETE OR TRUNCATE ON outbox_events
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();
CREATE TRIGGER retain_event_streams BEFORE DELETE OR TRUNCATE ON payment_event_streams
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

-- A separate diagnostic outbox; never copy raw invalid payloads or exception text to Kafka.
CREATE TABLE message_quarantine (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    original_outbox_id UUID NOT NULL UNIQUE,
    payment_id UUID NOT NULL,
    body_sha256 BYTEA NOT NULL CHECK(octet_length(body_sha256)=32),
    reason_code VARCHAR(40) NOT NULL CHECK(reason_code='PUBLISH_POISON'),
    observed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    transport_bytes BYTEA NOT NULL,
    delivery_state VARCHAR(20) NOT NULL DEFAULT 'READY'
        CHECK(delivery_state IN ('READY','CLAIMED','PUBLISHED','QUARANTINED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK(attempts>=0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    last_error_code VARCHAR(40) CHECK(last_error_code IN ('BROKER_UNAVAILABLE','ACK_UNCERTAIN','PUBLISH_POISON')),
    last_attempt_at TIMESTAMPTZ,
    claim_token UUID,
    claim_until TIMESTAMPTZ,
    published_at TIMESTAMPTZ,
    CHECK ((delivery_state='CLAIMED')=(claim_token IS NOT NULL)),
    CHECK ((claim_token IS NULL)=(claim_until IS NULL)),
    CHECK ((delivery_state='PUBLISHED')=(published_at IS NOT NULL)),
    -- Metadata-only FK avoids acquiring a financial payment lock during quarantine.
    FOREIGN KEY(original_outbox_id,payment_id) REFERENCES outbox_events(id,payment_id) ON DELETE RESTRICT
);
CREATE INDEX idx_quarantine_delivery_due ON message_quarantine(next_attempt_at,id)
    WHERE delivery_state IN ('READY','CLAIMED');
CREATE FUNCTION guard_quarantine_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.id,NEW.original_outbox_id,NEW.payment_id,NEW.body_sha256,NEW.reason_code,
            NEW.observed_at,NEW.transport_bytes)
        IS DISTINCT FROM ROW(OLD.id,OLD.original_outbox_id,OLD.payment_id,OLD.body_sha256,
            OLD.reason_code,OLD.observed_at,OLD.transport_bytes)
        OR NEW.attempts<OLD.attempts OR OLD.delivery_state IN ('PUBLISHED','QUARANTINED') THEN
        RAISE EXCEPTION 'Quarantine history is immutable' USING ERRCODE='23514';
    END IF;
    IF NEW.delivery_state='CLAIMED' THEN
        IF NEW.claim_token IS NOT DISTINCT FROM OLD.claim_token THEN
            IF OLD.delivery_state<>'CLAIMED' OR OLD.claim_until<=clock_timestamp()
                OR NEW.attempts<>OLD.attempts OR NEW.claim_until<=OLD.claim_until THEN
                RAISE EXCEPTION 'Invalid diagnostic lease renewal' USING ERRCODE='23514';
            END IF;
        ELSIF (OLD.delivery_state='CLAIMED' AND OLD.claim_until>clock_timestamp())
                OR NEW.attempts<>OLD.attempts+1 OR NEW.claim_until<=clock_timestamp() THEN
            RAISE EXCEPTION 'Diagnostic claim is still owned' USING ERRCODE='23514';
        END IF;
    ELSIF OLD.delivery_state<>'CLAIMED' OR OLD.claim_until<=clock_timestamp()
            OR NEW.attempts<>OLD.attempts THEN
        RAISE EXCEPTION 'Diagnostic delivery requires a live claim' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_quarantine BEFORE UPDATE ON message_quarantine
    FOR EACH ROW EXECUTE FUNCTION guard_quarantine_change();
CREATE TRIGGER retain_quarantine BEFORE DELETE OR TRUNCATE ON message_quarantine
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

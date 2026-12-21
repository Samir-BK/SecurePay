CREATE SCHEMA risk;
REVOKE ALL ON SCHEMA risk FROM PUBLIC;
CREATE TABLE risk.service_identity (
    singleton BOOLEAN PRIMARY KEY DEFAULT true CHECK(singleton),
    service TEXT NOT NULL CHECK(service='securepay-risk-v1'),
    runtime_role NAME NOT NULL
);
CREATE TABLE risk.schema_migrations (
    version INTEGER PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    sha256 BYTEA NOT NULL CHECK(octet_length(sha256)=32),
    applied_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
-- Hash-only bindings include malformed first-seen events; raw invalid bytes are never stored.
CREATE TABLE risk.input_identities (
    event_id UUID PRIMARY KEY,
    body_sha256 BYTEA CHECK(body_sha256 IS NULL OR octet_length(body_sha256)=32),
    key_sha256 BYTEA CHECK(key_sha256 IS NULL OR octet_length(key_sha256)=32),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE risk.requests (
    request_id UUID PRIMARY KEY,
    assessment_id UUID NOT NULL UNIQUE,
    payment_id UUID NOT NULL,
    generation INTEGER NOT NULL CHECK(generation>0),
    source_topic TEXT NOT NULL CHECK(source_topic='securepay.payment-requests.v1'),
    source_partition INTEGER NOT NULL CHECK(source_partition>=0),
    source_offset BIGINT NOT NULL CHECK(source_offset>=0),
    request_key TEXT NOT NULL,
    body BYTEA NOT NULL CHECK(octet_length(body) BETWEEN 1 AND 65536),
    body_sha256 BYTEA NOT NULL CHECK(octet_length(body_sha256)=32 AND body_sha256=sha256(body)),
    key_sha256 BYTEA NOT NULL CHECK(octet_length(key_sha256)=32),
    deadline TIMESTAMPTZ NOT NULL,
    model_eligible BOOLEAN NOT NULL,
    state TEXT NOT NULL DEFAULT 'READY' CHECK(state IN ('READY','RETRY_WAIT','PREPARED','COMPLETE','DEAD_LETTERED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK(attempts>=0),
    max_attempts INTEGER NOT NULL CHECK(max_attempts BETWEEN 1 AND 100 AND attempts<=max_attempts),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    last_error TEXT CHECK(last_error IN ('INFERENCE_FAILED','MODEL_MISMATCH','EXPIRED_REQUEST','UNSUPPORTED_INPUT','RETRY_EXHAUSTED')),
    active_output UUID,
    processing_token UUID,
    processing_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    UNIQUE(payment_id,generation), UNIQUE(request_id,assessment_id,payment_id),
    CHECK((processing_token IS NULL)=(processing_until IS NULL)),
    CHECK(request_key=payment_id::text),
    CHECK((convert_from(body,'UTF8')::jsonb->>'eventId')::uuid=request_id)
);
CREATE TABLE risk.assessments (
    request_id UUID PRIMARY KEY,
    assessment_id UUID NOT NULL UNIQUE,
    payment_id UUID NOT NULL,
    event_id UUID NOT NULL UNIQUE,
    model_version TEXT NOT NULL CHECK(length(model_version) BETWEEN 1 AND 64),
    model_digest BYTEA NOT NULL CHECK(octet_length(model_digest)=32),
    probability NUMERIC NOT NULL CHECK(probability>=0 AND probability<=1 AND scale(probability)<=6),
    threshold NUMERIC NOT NULL CHECK(threshold>=0 AND threshold<=1 AND scale(threshold)<=6),
    outcome TEXT NOT NULL CHECK(outcome IN ('LOW_RISK','REVIEW_REQUIRED')),
    result_bytes BYTEA NOT NULL CHECK(octet_length(result_bytes) BETWEEN 1 AND 65536),
    result_sha256 BYTEA NOT NULL CHECK(octet_length(result_sha256)=32 AND result_sha256=sha256(result_bytes)),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY(request_id,assessment_id,payment_id) REFERENCES risk.requests(request_id,assessment_id,payment_id),
    UNIQUE(event_id,request_id),
    CHECK(outcome<>'LOW_RISK' OR probability<threshold),
    CHECK((convert_from(result_bytes,'UTF8')::jsonb->>'eventId')::uuid=event_id),
    CHECK((convert_from(result_bytes,'UTF8')::jsonb->>'causationId')::uuid=request_id),
    CHECK((convert_from(result_bytes,'UTF8')::jsonb#>>'{payload,assessmentId}')::uuid=assessment_id),
    CHECK(convert_from(result_bytes,'UTF8')::jsonb#>>'{payload,outcome}'=outcome),
    CHECK((convert_from(result_bytes,'UTF8')::jsonb#>>'{payload,riskScore}')::numeric=probability)
);
CREATE TABLE risk.outbox (
    id UUID PRIMARY KEY,
    request_id UUID REFERENCES risk.requests(request_id),
    assessment_request_id UUID,
    kind TEXT NOT NULL CHECK(kind IN ('ASSESSMENT','DEAD_LETTER')),
    topic TEXT NOT NULL,
    message_key TEXT NOT NULL,
    diagnostic_bytes BYTEA,
    diagnostic_sha256 BYTEA,
    canonical BOOLEAN NOT NULL,
    state TEXT NOT NULL DEFAULT 'READY' CHECK(state IN ('READY','CLAIMED','DELIVERED','HOLD')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK(attempts>=0),
    max_attempts INTEGER NOT NULL CHECK(max_attempts BETWEEN 1 AND 100 AND attempts<=max_attempts),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    first_delivered_at TIMESTAMPTZ,
    last_error TEXT CHECK(last_error IN ('PUBLICATION_FAILED','DELIVERY_UNCONFIRMED','RETRY_EXHAUSTED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY(id,assessment_request_id) REFERENCES risk.assessments(event_id,request_id),
    CHECK((kind='ASSESSMENT' AND request_id IS NOT NULL AND assessment_request_id IS NOT NULL AND topic='securepay.fraud-assessments.v1' AND assessment_request_id=request_id
            AND canonical AND diagnostic_bytes IS NULL AND diagnostic_sha256 IS NULL)
        OR (kind='DEAD_LETTER' AND topic='securepay.payment-requests.v1.dlq' AND assessment_request_id IS NULL
            AND diagnostic_bytes IS NOT NULL AND octet_length(diagnostic_bytes)<=65536
            AND diagnostic_sha256=sha256(diagnostic_bytes))),
    CHECK(NOT canonical OR request_id IS NOT NULL),
    CHECK((lease_token IS NULL)=(lease_until IS NULL)),
    CHECK((state='CLAIMED')=(lease_token IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK(state<>'DELIVERED' OR first_delivered_at IS NOT NULL)
);
ALTER TABLE risk.requests ADD FOREIGN KEY(active_output) REFERENCES risk.outbox(id) DEFERRABLE INITIALLY DEFERRED;
CREATE INDEX risk_outbox_due ON risk.outbox(next_attempt_at,created_at,id) WHERE state IN ('READY','CLAIMED');
CREATE INDEX risk_request_due ON risk.requests(next_attempt_at,created_at,request_id) WHERE state IN ('READY','RETRY_WAIT');
CREATE TABLE risk.interventions (
    operation_id UUID PRIMARY KEY,
    subject_id UUID NOT NULL,
    action TEXT NOT NULL CHECK(action IN ('RETRY_DELIVERY','RESUME_EVALUATION')),
    operator_label TEXT NOT NULL CHECK(length(trim(operator_label)) BETWEEN 1 AND 64),
    database_role NAME NOT NULL DEFAULT current_user,
    reason TEXT NOT NULL CHECK(reason IN ('BROKER_REPAIRED','DATABASE_REPAIRED','MODEL_RESTORED')),
    grant_attempts INTEGER NOT NULL CHECK(grant_attempts BETWEEN 1 AND 5),
    previous_limit INTEGER NOT NULL,
    new_limit INTEGER NOT NULL CHECK(new_limit>previous_limit AND new_limit<=100),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE FUNCTION risk.deny_mutation() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog AS $$
BEGIN RAISE EXCEPTION 'Immutable risk history' USING ERRCODE='23514'; END $$;
CREATE TRIGGER immutable_input_identity BEFORE UPDATE OR DELETE OR TRUNCATE ON risk.input_identities
    FOR EACH STATEMENT EXECUTE FUNCTION risk.deny_mutation();
CREATE TRIGGER immutable_assessments BEFORE UPDATE OR DELETE OR TRUNCATE ON risk.assessments
    FOR EACH STATEMENT EXECUTE FUNCTION risk.deny_mutation();
CREATE TRIGGER immutable_interventions BEFORE UPDATE OR DELETE OR TRUNCATE ON risk.interventions
    FOR EACH STATEMENT EXECUTE FUNCTION risk.deny_mutation();
CREATE TRIGGER immutable_identity BEFORE UPDATE OR DELETE OR TRUNCATE ON risk.service_identity
    FOR EACH STATEMENT EXECUTE FUNCTION risk.deny_mutation();
CREATE TRIGGER immutable_migration_history BEFORE UPDATE OR DELETE OR TRUNCATE ON risk.schema_migrations
    FOR EACH STATEMENT EXECUTE FUNCTION risk.deny_mutation();
CREATE TRIGGER retain_requests BEFORE DELETE OR TRUNCATE ON risk.requests
    FOR EACH STATEMENT EXECUTE FUNCTION risk.deny_mutation();
CREATE TRIGGER retain_outbox BEFORE DELETE OR TRUNCATE ON risk.outbox
    FOR EACH STATEMENT EXECUTE FUNCTION risk.deny_mutation();
CREATE FUNCTION risk.guard_request() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog AS $$
BEGIN
    IF ROW(NEW.request_id,NEW.assessment_id,NEW.payment_id,NEW.generation,NEW.source_topic,NEW.source_partition,
        NEW.source_offset,NEW.request_key,NEW.body,NEW.body_sha256,NEW.key_sha256,NEW.deadline,NEW.model_eligible,NEW.created_at)
        IS DISTINCT FROM ROW(OLD.request_id,OLD.assessment_id,OLD.payment_id,OLD.generation,OLD.source_topic,OLD.source_partition,
        OLD.source_offset,OLD.request_key,OLD.body,OLD.body_sha256,OLD.key_sha256,OLD.deadline,OLD.model_eligible,OLD.created_at)
        OR NEW.attempts<OLD.attempts OR NEW.max_attempts<OLD.max_attempts THEN
        RAISE EXCEPTION 'Risk request identity/counters are immutable' USING ERRCODE='23514';
    END IF;
    IF (NEW.max_attempts<>OLD.max_attempts OR (OLD.active_output IS NOT NULL AND NEW.active_output IS DISTINCT FROM OLD.active_output))
        AND current_user<>(SELECT pg_get_userbyid(nspowner) FROM pg_namespace WHERE nspname='risk') THEN
        RAISE EXCEPTION 'Controlled intervention required' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guarded_request BEFORE UPDATE ON risk.requests FOR EACH ROW EXECUTE FUNCTION risk.guard_request();
CREATE FUNCTION risk.guard_outbox() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog AS $$
BEGIN
    IF ROW(NEW.id,NEW.request_id,NEW.assessment_request_id,NEW.kind,NEW.topic,NEW.message_key,NEW.diagnostic_bytes,
        NEW.diagnostic_sha256,NEW.canonical,NEW.created_at) IS DISTINCT FROM ROW(OLD.id,OLD.request_id,OLD.assessment_request_id,
        OLD.kind,OLD.topic,OLD.message_key,OLD.diagnostic_bytes,OLD.diagnostic_sha256,OLD.canonical,OLD.created_at)
        OR NEW.attempts<OLD.attempts OR NEW.max_attempts<OLD.max_attempts
        OR (OLD.first_delivered_at IS NOT NULL AND NEW.first_delivered_at IS DISTINCT FROM OLD.first_delivered_at) THEN
        RAISE EXCEPTION 'Risk output identity/history is immutable' USING ERRCODE='23514';
    END IF;
    IF NEW.max_attempts<>OLD.max_attempts AND current_user<>(SELECT pg_get_userbyid(nspowner) FROM pg_namespace WHERE nspname='risk') THEN
        RAISE EXCEPTION 'Controlled retry budget required' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guarded_outbox BEFORE UPDATE ON risk.outbox FOR EACH ROW EXECUTE FUNCTION risk.guard_outbox();

-- Foundation only: no policy is seeded and no asynchronous cutover is performed.
-- Coordinate a maintenance window; do not edit V1/V2/V3/V4.
LOCK TABLE payments,outbox_events IN ACCESS EXCLUSIVE MODE;

CREATE TABLE fraud_policies (
    policy_version VARCHAR(64) PRIMARY KEY CHECK(length(trim(policy_version))>0),
    model_version VARCHAR(64) NOT NULL CHECK(length(trim(model_version))>0),
    model_digest BYTEA NOT NULL CHECK(octet_length(model_digest)=32),
    low_risk_threshold NUMERIC NOT NULL CHECK(low_risk_threshold>=0 AND low_risk_threshold<=1 AND scale(low_risk_threshold)<=6),
    approved_at TIMESTAMPTZ,
    enabled BOOLEAN NOT NULL DEFAULT false,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    version BIGINT NOT NULL DEFAULT 0 CHECK(version>=0),
    CHECK(NOT enabled OR (approved_at IS NOT NULL AND revoked_at IS NULL))
);
CREATE FUNCTION guard_fraud_policy() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.policy_version,NEW.model_version,NEW.model_digest,NEW.low_risk_threshold,NEW.created_at)
       IS DISTINCT FROM ROW(OLD.policy_version,OLD.model_version,OLD.model_digest,OLD.low_risk_threshold,OLD.created_at)
       OR (OLD.approved_at IS NOT NULL AND NEW.approved_at IS DISTINCT FROM OLD.approved_at)
       OR (OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at) THEN
        RAISE EXCEPTION 'Fraud policy content and approval history are immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_fraud_policy BEFORE UPDATE ON fraud_policies
    FOR EACH ROW EXECUTE FUNCTION guard_fraud_policy();
CREATE TRIGGER retain_fraud_policies BEFORE DELETE OR TRUNCATE ON fraud_policies
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

CREATE TABLE transfer_execution_control (
    singleton BOOLEAN PRIMARY KEY DEFAULT true CHECK(singleton),
    mode VARCHAR(20) NOT NULL DEFAULT 'SYNCHRONOUS' CHECK(mode IN ('SYNCHRONOUS','ASYNCHRONOUS')),
    policy_version VARCHAR(64) REFERENCES fraud_policies(policy_version) ON DELETE RESTRICT,
    activated_at TIMESTAMPTZ,
    CHECK((mode='SYNCHRONOUS' AND policy_version IS NULL AND activated_at IS NULL)
        OR (mode='ASYNCHRONOUS' AND policy_version IS NOT NULL AND activated_at IS NOT NULL))
);
INSERT INTO transfer_execution_control(singleton) VALUES(true);
CREATE TRIGGER retain_transfer_control BEFORE DELETE OR TRUNCATE ON transfer_execution_control
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

CREATE TABLE transfer_workflows (
    payment_id UUID PRIMARY KEY REFERENCES payments(id) ON DELETE RESTRICT,
    current_assessment_id UUID NOT NULL,
    generation INTEGER NOT NULL CHECK(generation>0),
    stage VARCHAR(30) NOT NULL CHECK(stage IN ('AWAITING_ASSESSMENT','ASSESSMENT_RETRY_WAIT','REVIEW_REQUIRED',
        'TECHNICAL_HOLD','ELIGIBILITY_HOLD','POST_RETRY_WAIT','COMPLETED','REJECTED')),
    policy_version VARCHAR(64) NOT NULL REFERENCES fraud_policies(policy_version) ON DELETE RESTRICT,
    model_version VARCHAR(64) NOT NULL,
    model_digest BYTEA NOT NULL CHECK(octet_length(model_digest)=32),
    request_hash BYTEA NOT NULL CHECK(octet_length(request_hash)=32),
    accepted_payment_version BIGINT NOT NULL CHECK(accepted_payment_version>=0),
    assessment_deadline TIMESTAMPTZ NOT NULL,
    applied_assessment_id UUID,
    retry_count INTEGER NOT NULL DEFAULT 0 CHECK(retry_count>=0),
    next_attempt_at TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    version BIGINT NOT NULL DEFAULT 0 CHECK(version>=0)
);
CREATE INDEX idx_workflow_due ON transfer_workflows(next_attempt_at,payment_id)
    WHERE stage IN ('ASSESSMENT_RETRY_WAIT','TECHNICAL_HOLD','ELIGIBILITY_HOLD','POST_RETRY_WAIT');
CREATE TABLE transfer_assessments (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payments(id) ON DELETE RESTRICT,
    generation INTEGER NOT NULL CHECK(generation>0),
    request_event_id UUID NOT NULL UNIQUE,
    request_hash BYTEA NOT NULL CHECK(octet_length(request_hash)=32),
    accepted_payment_version BIGINT NOT NULL CHECK(accepted_payment_version>=0),
    policy_version VARCHAR(64) NOT NULL REFERENCES fraud_policies(policy_version) ON DELETE RESTRICT,
    model_version VARCHAR(64) NOT NULL,
    model_digest BYTEA NOT NULL CHECK(octet_length(model_digest)=32),
    deadline TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    result_event_id UUID UNIQUE,
    result_model_version VARCHAR(64),
    result_model_digest BYTEA CHECK(result_model_digest IS NULL OR octet_length(result_model_digest)=32),
    result_hash BYTEA CHECK(result_hash IS NULL OR octet_length(result_hash)=32),
    outcome VARCHAR(20) CHECK(outcome IN ('LOW_RISK','REVIEW_REQUIRED','ERROR')),
    risk_score NUMERIC CHECK(risk_score>=0 AND risk_score<=1 AND scale(risk_score)<=6),
    reason_codes VARCHAR(64)[] NOT NULL DEFAULT '{}'
        CHECK(cardinality(reason_codes)<=10 AND array_position(reason_codes,NULL) IS NULL
            AND array_to_string(reason_codes,',') ~ '^[A-Z0-9_,]*$'),
    error_code VARCHAR(40) CHECK(error_code IN ('MODEL_UNAVAILABLE','FEATURE_UNAVAILABLE','EVALUATION_FAILED')),
    received_at TIMESTAMPTZ,
    consumed_at TIMESTAMPTZ,
    UNIQUE(payment_id,generation), UNIQUE(id,payment_id),
    CHECK(deadline>created_at),
    CHECK((outcome IS NULL AND result_event_id IS NULL AND result_model_version IS NULL
        AND result_model_digest IS NULL AND result_hash IS NULL AND risk_score IS NULL
        AND error_code IS NULL AND received_at IS NULL AND consumed_at IS NULL AND cardinality(reason_codes)=0)
        OR (outcome IS NOT NULL AND result_event_id IS NOT NULL AND result_hash IS NOT NULL AND received_at IS NOT NULL AND received_at>=created_at
            AND ((outcome='ERROR' AND error_code IS NOT NULL AND risk_score IS NULL AND consumed_at IS NULL)
                OR (outcome IN ('LOW_RISK','REVIEW_REQUIRED') AND error_code IS NULL AND risk_score IS NOT NULL
                    AND result_model_version IS NOT NULL AND result_model_digest IS NOT NULL)))),
    CHECK(consumed_at IS NULL OR (outcome='LOW_RISK' AND consumed_at>=received_at AND consumed_at<=deadline))
);
ALTER TABLE transfer_workflows
    ADD FOREIGN KEY(current_assessment_id,payment_id) REFERENCES transfer_assessments(id,payment_id) DEFERRABLE INITIALLY DEFERRED,
    ADD FOREIGN KEY(applied_assessment_id,payment_id) REFERENCES transfer_assessments(id,payment_id) DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE transfer_assessments ADD FOREIGN KEY(request_event_id,payment_id)
    REFERENCES outbox_events(id,payment_id) DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE outbox_events ADD COLUMN assessment_id UUID,
    ADD FOREIGN KEY(assessment_id,payment_id) REFERENCES transfer_assessments(id,payment_id) DEFERRABLE INITIALLY DEFERRED,
    DROP CONSTRAINT outbox_events_transport_topic_check,
    ADD CONSTRAINT chk_outbox_topic_route CHECK(
        (event_type='PaymentRequested.v1' AND transport_topic='securepay.payment-requests.v1' AND assessment_id IS NOT NULL)
        OR (event_type<>'PaymentRequested.v1' AND transport_topic='securepay.payment-events.v1'));
CREATE UNIQUE INDEX uq_assessment_request_event ON outbox_events(assessment_id) WHERE event_type='PaymentRequested.v1';

CREATE FUNCTION assessment_request_payload(assessment UUID) RETURNS JSONB LANGUAGE sql STABLE AS $$
    SELECT jsonb_build_object('paymentType','TRANSFER','sourceAccountId',p.source_account_id,
        'destinationAccountId',p.destination_account_id,'amount',to_char(p.amount,'FM99999999999999990.00'),
        'currency',p.currency,'requestFingerprint',encode(a.request_hash,'hex'),
        'acceptedPaymentVersion',a.accepted_payment_version,'assessmentId',a.id,'assessmentGeneration',a.generation,
        'policyVersion',a.policy_version,'expectedModelVersion',a.model_version,'expectedModelDigest',encode(a.model_digest,'hex'),
        'assessmentDeadline',to_char(a.deadline AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"'))
    FROM transfer_assessments a JOIN payments p ON p.id=a.payment_id WHERE a.id=assessment
$$;
CREATE OR REPLACE FUNCTION initialize_outbox_transport() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE expected_payload JSONB; causal UUID;
BEGIN
    INSERT INTO payment_event_streams(payment_id,last_sequence) VALUES(NEW.payment_id,1)
    ON CONFLICT(payment_id) DO UPDATE SET last_sequence=payment_event_streams.last_sequence+1
    RETURNING last_sequence INTO NEW.event_sequence;
    NEW.schema_version:=1;
    IF NEW.event_type='PaymentRequested.v1' THEN
        SELECT assessment_request_payload(a.id) INTO expected_payload FROM transfer_assessments a
            WHERE a.id=NEW.assessment_id AND a.payment_id=NEW.payment_id AND a.request_event_id=NEW.id
                AND a.accepted_payment_version=NEW.aggregate_version;
        IF expected_payload IS NULL OR NEW.payload IS DISTINCT FROM expected_payload THEN
            RAISE EXCEPTION 'Assessment request bindings are invalid' USING ERRCODE='23514';
        END IF;
        NEW.transport_topic:='securepay.payment-requests.v1';
    ELSE
        NEW.transport_topic:='securepay.payment-events.v1';
        IF NEW.event_type IN ('PaymentCompleted.v1','PaymentRejected.v1') THEN
            SELECT a.id,a.result_event_id INTO NEW.assessment_id,causal FROM transfer_workflows w
                JOIN transfer_assessments a ON a.id=w.applied_assessment_id WHERE w.payment_id=NEW.payment_id;
        END IF;
    END IF;
    NEW.transport_envelope:=terminal_event_envelope(NEW.id,NEW.payment_id,NEW.aggregate_version,
        NEW.event_type,NEW.created_at,NEW.event_sequence,NEW.payload);
    IF causal IS NOT NULL THEN NEW.transport_envelope:=jsonb_set(NEW.transport_envelope,'{causationId}',to_jsonb(causal)); END IF;
    NEW.transport_bytes:=convert_to(NEW.transport_envelope::text,'UTF8');
    NEW.transport_sha256:=sha256(NEW.transport_bytes);
    NEW.delivery_state:='READY'; NEW.published_at:=NULL; NEW.attempts:=0; NEW.claim_token:=NULL;
    NEW.last_error_code:=NULL; NEW.last_attempt_at:=NULL; NEW.next_attempt_at:=clock_timestamp();
    RETURN NEW;
END $$;
CREATE FUNCTION guard_outbox_assessment_link() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.assessment_id IS DISTINCT FROM OLD.assessment_id THEN
        RAISE EXCEPTION 'Outbox assessment link is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_outbox_assessment BEFORE UPDATE ON outbox_events
    FOR EACH ROW EXECUTE FUNCTION guard_outbox_assessment_link();

CREATE FUNCTION transfer_requires_assessment(payment UUID) RETURNS BOOLEAN LANGUAGE sql STABLE AS $$
    SELECT mode='ASYNCHRONOUS' OR EXISTS(SELECT 1 FROM transfer_workflows WHERE payment_id=payment)
        FROM transfer_execution_control WHERE singleton
$$;

-- Explicit preparation is also usable for approved, offline conversion of legacy PENDING work.
CREATE FUNCTION prepare_transfer_workflow(payment UUID, policy TEXT, timeout_ms BIGINT) RETURNS UUID LANGUAGE plpgsql AS $$
DECLARE p payments; catalog fraud_policies; assessment UUID:=gen_random_uuid(); request UUID:=gen_random_uuid(); until_at TIMESTAMPTZ;
BEGIN
    SELECT * INTO p FROM payments WHERE id=payment FOR UPDATE;
    IF p.id IS NULL OR p.type<>'TRANSFER' OR p.status<>'PENDING' OR timeout_ms<1 OR timeout_ms>300000 THEN
        RAISE EXCEPTION 'Pending transfer and bounded assessment deadline required' USING ERRCODE='23514';
    END IF;
    IF EXISTS(SELECT 1 FROM transfer_workflows WHERE payment_id=payment) THEN
        RAISE EXCEPTION 'Transfer workflow already exists' USING ERRCODE='23514';
    END IF;
    SELECT * INTO catalog FROM fraud_policies WHERE policy_version=policy FOR SHARE;
    IF catalog.policy_version IS NULL OR NOT catalog.enabled OR catalog.approved_at IS NULL OR catalog.approved_at>clock_timestamp() OR catalog.revoked_at IS NOT NULL THEN
        RAISE EXCEPTION 'Approved enabled fraud policy required' USING ERRCODE='23514';
    END IF;
    IF EXISTS(SELECT 1 FROM transfer_execution_control WHERE mode='ASYNCHRONOUS' AND policy_version<>policy) THEN
        RAISE EXCEPTION 'Assessment policy does not match admission policy' USING ERRCODE='23514';
    END IF;
    until_at:=clock_timestamp()+(timeout_ms*interval '1 millisecond');
    INSERT INTO transfer_workflows(payment_id,current_assessment_id,generation,stage,policy_version,model_version,
        model_digest,request_hash,accepted_payment_version,assessment_deadline)
        VALUES(payment,assessment,1,'AWAITING_ASSESSMENT',policy,catalog.model_version,catalog.model_digest,p.request_hash,p.version,until_at);
    INSERT INTO transfer_assessments(id,payment_id,generation,request_event_id,request_hash,accepted_payment_version,
        policy_version,model_version,model_digest,deadline)
        VALUES(assessment,payment,1,request,p.request_hash,p.version,policy,catalog.model_version,catalog.model_digest,until_at);
    INSERT INTO outbox_events(id,payment_id,aggregate_version,event_type,payload,assessment_id)
        VALUES(request,payment,p.version,'PaymentRequested.v1',assessment_request_payload(assessment),assessment);
    RETURN assessment;
END $$;

CREATE FUNCTION guard_transfer_control() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.mode='ASYNCHRONOUS' AND (NEW.mode<>'ASYNCHRONOUS' OR NEW.activated_at IS DISTINCT FROM OLD.activated_at) THEN
        RAISE EXCEPTION 'Asynchronous transfer cutover cannot be reversed' USING ERRCODE='23514';
    END IF;
    IF NEW.mode='ASYNCHRONOUS' THEN
        IF NOT EXISTS(SELECT 1 FROM fraud_policies WHERE policy_version=NEW.policy_version
                AND enabled AND approved_at IS NOT NULL AND approved_at<=clock_timestamp() AND revoked_at IS NULL) THEN
            RAISE EXCEPTION 'Approved policy required for cutover' USING ERRCODE='23514';
        END IF;
        IF OLD.mode='SYNCHRONOUS' THEN
            LOCK TABLE payments,ledger_journals IN ACCESS EXCLUSIVE MODE;
            IF EXISTS(SELECT 1 FROM payments p WHERE p.type='TRANSFER' AND p.status='PENDING'
                AND NOT EXISTS(SELECT 1 FROM transfer_workflows w WHERE w.payment_id=p.id)) THEN
                RAISE EXCEPTION 'Convert all legacy pending transfers before cutover' USING ERRCODE='23514';
            END IF;
            NEW.activated_at:=clock_timestamp();
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guarded_transfer_cutover BEFORE UPDATE ON transfer_execution_control
    FOR EACH ROW EXECUTE FUNCTION guard_transfer_control();

CREATE FUNCTION guard_assessment_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.id,NEW.payment_id,NEW.generation,NEW.request_event_id,NEW.request_hash,NEW.accepted_payment_version,
        NEW.policy_version,NEW.model_version,NEW.model_digest,NEW.deadline,NEW.created_at)
        IS DISTINCT FROM ROW(OLD.id,OLD.payment_id,OLD.generation,OLD.request_event_id,OLD.request_hash,OLD.accepted_payment_version,
        OLD.policy_version,OLD.model_version,OLD.model_digest,OLD.deadline,OLD.created_at)
        OR (OLD.outcome IS NOT NULL AND ROW(NEW.result_event_id,NEW.result_model_version,NEW.result_model_digest,NEW.result_hash,
            NEW.outcome,NEW.risk_score,NEW.reason_codes,NEW.error_code,NEW.received_at)
        IS DISTINCT FROM ROW(OLD.result_event_id,OLD.result_model_version,OLD.result_model_digest,OLD.result_hash,
            OLD.outcome,OLD.risk_score,OLD.reason_codes,OLD.error_code,OLD.received_at))
        OR (OLD.consumed_at IS NOT NULL AND NEW.consumed_at IS DISTINCT FROM OLD.consumed_at) THEN
        RAISE EXCEPTION 'Assessment request/result history is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_assessment BEFORE UPDATE ON transfer_assessments FOR EACH ROW EXECUTE FUNCTION guard_assessment_change();
CREATE FUNCTION guard_workflow_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.payment_id,NEW.current_assessment_id,NEW.generation,NEW.policy_version,NEW.model_version,
            NEW.model_digest,NEW.request_hash,NEW.accepted_payment_version,NEW.assessment_deadline,NEW.created_at)
        IS DISTINCT FROM ROW(OLD.payment_id,OLD.current_assessment_id,OLD.generation,OLD.policy_version,OLD.model_version,
            OLD.model_digest,OLD.request_hash,OLD.accepted_payment_version,OLD.assessment_deadline,OLD.created_at)
        OR OLD.stage IN ('COMPLETED','REJECTED') OR NEW.retry_count<OLD.retry_count OR NEW.version<>OLD.version+1 THEN
        RAISE EXCEPTION 'Workflow identity and terminal history are immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_workflow BEFORE UPDATE ON transfer_workflows FOR EACH ROW EXECUTE FUNCTION guard_workflow_change();
CREATE TRIGGER retain_workflows BEFORE DELETE OR TRUNCATE ON transfer_workflows FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();
CREATE TRIGGER retain_assessments BEFORE DELETE OR TRUNCATE ON transfer_assessments FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

CREATE FUNCTION valid_transfer_assessment(payment UUID, fresh BOOLEAN) RETURNS BOOLEAN LANGUAGE plpgsql AS $$
DECLARE p payments; w transfer_workflows; a transfer_assessments; catalog fraud_policies;
BEGIN
    SELECT * INTO p FROM payments WHERE id=payment;
    SELECT * INTO w FROM transfer_workflows WHERE payment_id=payment;
    SELECT * INTO a FROM transfer_assessments WHERE id=w.current_assessment_id;
    SELECT * INTO catalog FROM fraud_policies WHERE policy_version=w.policy_version;
    IF w.payment_id IS NULL OR a.id IS NULL OR catalog.policy_version IS NULL THEN RETURN false; END IF;
    RETURN COALESCE(p.type='TRANSFER' AND a.payment_id=p.id AND a.generation=w.generation
        AND a.request_hash=p.request_hash AND w.request_hash=p.request_hash
        AND a.accepted_payment_version=w.accepted_payment_version
        AND a.policy_version=w.policy_version AND a.model_version=w.model_version AND a.model_digest=w.model_digest
        AND a.model_version=catalog.model_version AND a.model_digest=catalog.model_digest
        AND a.deadline=w.assessment_deadline AND a.outcome='LOW_RISK'
        AND a.result_model_version=a.model_version AND a.result_model_digest=a.model_digest
        AND a.risk_score<=catalog.low_risk_threshold AND a.error_code IS NULL
        AND a.received_at<=a.deadline AND a.result_event_id IS NOT NULL AND a.result_hash IS NOT NULL
        AND (NOT fresh OR (catalog.enabled AND catalog.approved_at IS NOT NULL AND catalog.revoked_at IS NULL
            AND catalog.approved_at<=clock_timestamp() AND a.received_at<=clock_timestamp()
            AND w.stage IN ('AWAITING_ASSESSMENT','POST_RETRY_WAIT')
            AND clock_timestamp()<=a.deadline AND p.version=a.accepted_payment_version)) ,false);
END $$;
CREATE FUNCTION consume_transfer_assessment(payment UUID) RETURNS BOOLEAN LANGUAGE plpgsql AS $$
DECLARE w transfer_workflows;
BEGIN
    SELECT * INTO w FROM transfer_workflows WHERE payment_id=payment FOR UPDATE;
    IF w.payment_id IS NULL THEN RETURN false; END IF;
    PERFORM 1 FROM transfer_assessments WHERE id=w.current_assessment_id FOR UPDATE;
    PERFORM 1 FROM fraud_policies WHERE policy_version=w.policy_version FOR SHARE;
    IF NOT valid_transfer_assessment(payment,true) THEN RETURN false; END IF;
    UPDATE transfer_assessments SET consumed_at=clock_timestamp() WHERE id=w.current_assessment_id AND consumed_at IS NULL;
    UPDATE transfer_workflows SET applied_assessment_id=current_assessment_id,stage='POST_RETRY_WAIT',
        updated_at=clock_timestamp(),version=version+1 WHERE payment_id=payment;
    RETURN true;
END $$;

CREATE FUNCTION assert_transfer_workflow(payment UUID, fresh BOOLEAN) RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE p payments; w transfer_workflows; a transfer_assessments; request outbox_events;
BEGIN
    SELECT * INTO p FROM payments WHERE id=payment;
    IF p.type<>'TRANSFER' THEN
        IF EXISTS(SELECT 1 FROM transfer_workflows WHERE payment_id=payment)
            OR EXISTS(SELECT 1 FROM transfer_assessments WHERE payment_id=payment) THEN
            RAISE EXCEPTION 'Only transfers may own fraud workflows' USING ERRCODE='23514';
        END IF;
        RETURN;
    END IF;
    SELECT * INTO w FROM transfer_workflows WHERE payment_id=payment;
    IF w.payment_id IS NULL THEN
        IF EXISTS(SELECT 1 FROM transfer_assessments WHERE payment_id=payment) THEN
            RAISE EXCEPTION 'Assessment requires its transfer workflow' USING ERRCODE='23514';
        END IF;
        IF p.status='PENDING' AND transfer_requires_assessment(payment) THEN
            RAISE EXCEPTION 'Asynchronous transfer requires an atomic workflow' USING ERRCODE='23514';
        END IF;
        IF fresh AND transfer_requires_assessment(payment) THEN
            RAISE EXCEPTION 'Transfer journal requires successful assessment' USING ERRCODE='23514';
        END IF;
        RETURN;
    END IF;
    SELECT * INTO a FROM transfer_assessments WHERE id=w.current_assessment_id;
    SELECT * INTO request FROM outbox_events WHERE id=a.request_event_id;
    IF a.id IS NULL OR a.payment_id<>p.id OR a.generation<>w.generation OR a.request_hash<>p.request_hash
        OR w.request_hash<>p.request_hash OR a.accepted_payment_version<>w.accepted_payment_version
        OR a.policy_version<>w.policy_version OR a.model_version<>w.model_version OR a.model_digest<>w.model_digest
        OR a.deadline<>w.assessment_deadline OR request.id IS NULL OR request.assessment_id<>a.id
        OR request.payment_id<>p.id OR request.event_type<>'PaymentRequested.v1'
        OR request.payload IS DISTINCT FROM assessment_request_payload(a.id) THEN
        RAISE EXCEPTION 'Workflow/request/assessment bindings do not match' USING ERRCODE='23514';
    END IF;
    IF NOT EXISTS(SELECT 1 FROM fraud_policies c WHERE c.policy_version=w.policy_version
        AND c.model_version=w.model_version AND c.model_digest=w.model_digest AND c.approved_at IS NOT NULL) THEN
        RAISE EXCEPTION 'Workflow must retain its approved catalog snapshot' USING ERRCODE='23514';
    END IF;
    IF p.status='PENDING' THEN
        IF w.stage IN ('COMPLETED','REJECTED') OR w.applied_assessment_id IS NOT NULL OR a.consumed_at IS NOT NULL THEN
            RAISE EXCEPTION 'Pending transfer cannot persist consumed approval' USING ERRCODE='23514';
        END IF;
    ELSE
        IF w.stage<>p.status OR w.applied_assessment_id IS DISTINCT FROM a.id OR a.consumed_at IS NULL
            OR NOT valid_transfer_assessment(payment,false) OR p.version<>a.accepted_payment_version+1 THEN
            RAISE EXCEPTION 'Terminal workflow requires matching consumed low-risk assessment' USING ERRCODE='23514';
        END IF;
        IF fresh THEN
            PERFORM 1 FROM fraud_policies WHERE policy_version=w.policy_version FOR SHARE;
            IF clock_timestamp()>a.deadline OR NOT EXISTS(SELECT 1 FROM fraud_policies WHERE policy_version=w.policy_version
                AND enabled AND approved_at IS NOT NULL AND approved_at<=clock_timestamp() AND revoked_at IS NULL) THEN
                RAISE EXCEPTION 'Assessment expired or policy revoked before commit' USING ERRCODE='23514';
            END IF;
        END IF;
    END IF;
END $$;
CREATE FUNCTION enforce_transfer_workflow() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE payment UUID; fresh BOOLEAN:=false;
BEGIN
    IF TG_TABLE_NAME='payments' THEN
        payment:=NEW.id;
        fresh:=NEW.status IN ('COMPLETED','REJECTED') AND (TG_OP='INSERT' OR OLD.status='PENDING');
    ELSE
        payment:=NEW.payment_id;
        fresh:=TG_TABLE_NAME='ledger_journals';
    END IF;
    PERFORM assert_transfer_workflow(payment,fresh);
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER transfer_acceptance_gate AFTER INSERT OR UPDATE ON payments
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION enforce_transfer_workflow();
CREATE CONSTRAINT TRIGGER transfer_journal_gate AFTER INSERT ON ledger_journals
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION enforce_transfer_workflow();
CREATE CONSTRAINT TRIGGER workflow_consistency AFTER INSERT OR UPDATE ON transfer_workflows
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION enforce_transfer_workflow();
CREATE CONSTRAINT TRIGGER assessment_consistency AFTER INSERT OR UPDATE ON transfer_assessments
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION enforce_transfer_workflow();
CREATE CONSTRAINT TRIGGER assessment_request_consistency AFTER INSERT ON outbox_events
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION enforce_transfer_workflow();

ALTER TABLE message_quarantine ADD COLUMN original_topic VARCHAR(100) NOT NULL DEFAULT 'securepay.payment-events.v1'
    CHECK(original_topic IN ('securepay.payment-events.v1','securepay.payment-requests.v1'));
CREATE FUNCTION guard_quarantine_topic() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.original_topic IS DISTINCT FROM OLD.original_topic THEN
        RAISE EXCEPTION 'Quarantine origin is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_quarantine_origin BEFORE UPDATE ON message_quarantine
    FOR EACH ROW EXECUTE FUNCTION guard_quarantine_topic();

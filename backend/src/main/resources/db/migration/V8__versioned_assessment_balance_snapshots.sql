-- Versioned pre-execution features. Historical events/IDs/bytes are never rewritten.
LOCK TABLE payments,bank_accounts,transfer_assessments,outbox_events IN ACCESS EXCLUSIVE MODE;
ALTER TABLE transfer_assessments
    ADD COLUMN request_schema_version SMALLINT NOT NULL DEFAULT 1 CHECK(request_schema_version IN (1,2)),
    ADD COLUMN sender_balance_snapshot NUMERIC,
    ADD COLUMN recipient_balance_snapshot NUMERIC,
    ADD COLUMN result_threshold NUMERIC,
    ADD CONSTRAINT assessment_snapshot_contract CHECK(
        (request_schema_version=1 AND sender_balance_snapshot IS NULL AND recipient_balance_snapshot IS NULL)
        OR (request_schema_version=2 AND sender_balance_snapshot IS NOT NULL AND recipient_balance_snapshot IS NOT NULL
            AND sender_balance_snapshot BETWEEN 0 AND 99999999999999999.99 AND scale(sender_balance_snapshot)<=2
            AND recipient_balance_snapshot BETWEEN 0 AND 99999999999999999.99 AND scale(recipient_balance_snapshot)<=2)),
    ADD CONSTRAINT assessment_result_threshold CHECK(result_threshold IS NULL OR
        (result_threshold>=0 AND result_threshold<=1 AND scale(result_threshold)<=6));
ALTER TABLE outbox_events DROP CONSTRAINT outbox_events_schema_version_check,
    ADD CONSTRAINT outbox_schema_version CHECK(schema_version IN (1,2)),
    DROP CONSTRAINT chk_outbox_topic_route,
    ADD CONSTRAINT chk_outbox_topic_route CHECK(
        (event_type IN ('PaymentRequested.v1','PaymentRequested.v2') AND transport_topic='securepay.payment-requests.v1' AND assessment_id IS NOT NULL
            AND schema_version=CASE event_type WHEN 'PaymentRequested.v2' THEN 2 ELSE 1 END)
        OR (event_type NOT IN ('PaymentRequested.v1','PaymentRequested.v2') AND transport_topic='securepay.payment-events.v1' AND schema_version=1));
DROP INDEX uq_assessment_request_event;
CREATE UNIQUE INDEX uq_assessment_request_event ON outbox_events(assessment_id)
    WHERE event_type IN ('PaymentRequested.v1','PaymentRequested.v2');

-- All participating accounts are share-locked in PostgreSQL UUID order before either
-- balance is read. Posting requires exclusive locks, so the pair is a consistent snapshot.
CREATE FUNCTION capture_assessment_balances() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE p payments;
BEGIN
    SELECT * INTO STRICT p FROM payments WHERE id=NEW.payment_id;
    PERFORM id FROM bank_accounts WHERE id IN (p.source_account_id,p.destination_account_id) ORDER BY id FOR SHARE;
    NEW.request_schema_version:=2;
    SELECT balance INTO STRICT NEW.sender_balance_snapshot FROM bank_accounts WHERE id=p.source_account_id;
    SELECT balance INTO STRICT NEW.recipient_balance_snapshot FROM bank_accounts WHERE id=p.destination_account_id;
    RETURN NEW;
END $$;
CREATE TRIGGER capture_assessment_balances BEFORE INSERT ON transfer_assessments
    FOR EACH ROW EXECUTE FUNCTION capture_assessment_balances();
CREATE FUNCTION guard_assessment_snapshots() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.request_schema_version,NEW.sender_balance_snapshot,NEW.recipient_balance_snapshot)
        IS DISTINCT FROM ROW(OLD.request_schema_version,OLD.sender_balance_snapshot,OLD.recipient_balance_snapshot)
        OR (OLD.outcome IS NOT NULL AND NEW.result_threshold IS DISTINCT FROM OLD.result_threshold) THEN
        RAISE EXCEPTION 'Assessment snapshot and threshold history is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_assessment_snapshots BEFORE UPDATE ON transfer_assessments
    FOR EACH ROW EXECUTE FUNCTION guard_assessment_snapshots();

CREATE OR REPLACE FUNCTION assessment_request_payload(assessment UUID) RETURNS JSONB LANGUAGE sql STABLE AS $$
    SELECT jsonb_build_object('paymentType','TRANSFER','sourceAccountId',p.source_account_id,
        'destinationAccountId',p.destination_account_id,'amount',to_char(p.amount,'FM99999999999999990.00'),
        'currency',p.currency,'requestFingerprint',encode(a.request_hash,'hex'),
        'acceptedPaymentVersion',a.accepted_payment_version,'assessmentId',a.id,'assessmentGeneration',a.generation,
        'policyVersion',a.policy_version,'expectedModelVersion',a.model_version,'expectedModelDigest',encode(a.model_digest,'hex'),
        'assessmentDeadline',to_char(a.deadline AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"'))
    || CASE WHEN a.request_schema_version=2 THEN jsonb_build_object(
        'senderBalance',to_char(a.sender_balance_snapshot,'FM99999999999999990.00'),
        'recipientBalance',to_char(a.recipient_balance_snapshot,'FM99999999999999990.00'),
        'threshold',to_char(c.low_risk_threshold,'FM0.000000')) ELSE '{}'::jsonb END
    FROM transfer_assessments a JOIN payments p ON p.id=a.payment_id JOIN fraud_policies c ON c.policy_version=a.policy_version WHERE a.id=assessment
$$;

CREATE OR REPLACE FUNCTION initialize_outbox_transport() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE expected_payload JSONB; causal UUID;
BEGIN
    INSERT INTO payment_event_streams(payment_id,last_sequence) VALUES(NEW.payment_id,1)
    ON CONFLICT(payment_id) DO UPDATE SET last_sequence=payment_event_streams.last_sequence+1
    RETURNING last_sequence INTO NEW.event_sequence;
    NEW.schema_version:=1;
    IF NEW.event_type IN ('PaymentRequested.v1','PaymentRequested.v2') THEN
        NEW.schema_version:=CASE NEW.event_type WHEN 'PaymentRequested.v2' THEN 2 ELSE 1 END;
        SELECT assessment_request_payload(a.id) INTO expected_payload FROM transfer_assessments a
            WHERE a.id=NEW.assessment_id AND a.payment_id=NEW.payment_id AND a.request_event_id=NEW.id
                AND a.accepted_payment_version=NEW.aggregate_version AND a.request_schema_version=NEW.schema_version;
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
    NEW.transport_envelope:=jsonb_set(NEW.transport_envelope,'{schemaVersion}',to_jsonb(NEW.schema_version));
    IF causal IS NOT NULL THEN NEW.transport_envelope:=jsonb_set(NEW.transport_envelope,'{causationId}',to_jsonb(causal)); END IF;
    NEW.transport_bytes:=convert_to(NEW.transport_envelope::text,'UTF8');
    NEW.transport_sha256:=sha256(NEW.transport_bytes);
    NEW.delivery_state:='READY'; NEW.published_at:=NULL; NEW.attempts:=0; NEW.claim_token:=NULL;
    NEW.last_error_code:=NULL; NEW.last_attempt_at:=NULL; NEW.next_attempt_at:=clock_timestamp();
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION prepare_transfer_workflow(payment UUID, policy TEXT, timeout_ms BIGINT) RETURNS UUID LANGUAGE plpgsql AS $$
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
        VALUES(request,payment,p.version,'PaymentRequested.v2',assessment_request_payload(assessment),assessment);
    RETURN assessment;
END $$;

CREATE OR REPLACE FUNCTION assert_transfer_workflow(payment UUID, fresh BOOLEAN) RETURNS VOID LANGUAGE plpgsql AS $$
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
        OR request.payment_id<>p.id OR request.event_type<>(CASE a.request_schema_version WHEN 2 THEN 'PaymentRequested.v2' ELSE 'PaymentRequested.v1' END)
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

-- Retain historical completed v1 history, but never consume a snapshot-less
-- approval or an out-of-training-domain request for new financial execution.
CREATE FUNCTION valid_transfer_assessment_legacy_v1(payment UUID, fresh BOOLEAN) RETURNS BOOLEAN LANGUAGE plpgsql AS $$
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
-- Replace in place so every existing caller retains the strengthened function OID.
CREATE OR REPLACE FUNCTION valid_transfer_assessment(payment UUID, fresh BOOLEAN) RETURNS BOOLEAN LANGUAGE sql AS $$
    SELECT COALESCE((SELECT valid_transfer_assessment_legacy_v1(payment,fresh) AND COALESCE(
        (a.request_schema_version=1 AND NOT fresh AND p.status IN ('COMPLETED','REJECTED'))
        OR (a.request_schema_version=2 AND p.amount<=a.sender_balance_snapshot
            AND a.result_threshold=c.low_risk_threshold AND a.risk_score<c.low_risk_threshold),false)
    FROM payments p JOIN transfer_workflows w ON w.payment_id=p.id
        JOIN transfer_assessments a ON a.id=w.current_assessment_id
        JOIN fraud_policies c ON c.policy_version=a.policy_version WHERE p.id=payment),false)
$$;

-- No review/policy/decision backfill and no asynchronous cutover.
LOCK TABLE payments,transfer_workflows,transfer_assessments,fraud_reviews,audit_logs IN ACCESS EXCLUSIVE MODE;
CREATE TABLE fraud_review_executions (
    review_id UUID PRIMARY KEY REFERENCES fraud_reviews(id) ON DELETE RESTRICT,
    payment_id UUID NOT NULL UNIQUE REFERENCES payments(id) ON DELETE RESTRICT,
    audit_id UUID NOT NULL UNIQUE REFERENCES audit_logs(id) ON DELETE RESTRICT,
    decision VARCHAR(20) NOT NULL CHECK(decision IN ('APPROVED','REJECTED')),
    stage VARCHAR(10) NOT NULL DEFAULT 'READY' CHECK(stage IN ('READY','RUNNING','HELD','DONE')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK(attempts BETWEEN 0 AND 5),
    due_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    applied_at TIMESTAMPTZ,
    last_error_code VARCHAR(40) CHECK(last_error_code IN ('POSTING_UNAVAILABLE','POSTING_INVARIANT','RETRY_EXHAUSTED','REVIEW_NOT_POSTABLE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CHECK((lease_token IS NULL)=(lease_until IS NULL)),
    CHECK((stage='RUNNING')=(lease_token IS NOT NULL))
);
CREATE INDEX idx_review_execution_due ON fraud_review_executions(due_at,review_id) WHERE stage IN ('READY','RUNNING');
CREATE FUNCTION guard_review_execution() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='INSERT' THEN
        IF NEW.stage<>'READY' OR NEW.attempts<>0 OR NEW.applied_at IS NOT NULL OR NEW.last_error_code IS NOT NULL
            OR NOT EXISTS(SELECT 1 FROM fraud_reviews r JOIN audit_logs l ON l.review_id=r.id AND l.new_status=r.status
                WHERE r.id=NEW.review_id AND r.payment_id=NEW.payment_id AND r.status=NEW.decision AND l.id=NEW.audit_id
                    AND l.actor_id=r.reviewer_id AND l.justification=r.justification AND l.actor_type='USER'
                    AND l.action=CASE r.status WHEN 'APPROVED' THEN 'REVIEW_APPROVED' ELSE 'REVIEW_REJECTED' END) THEN
            RAISE EXCEPTION 'Execution intent requires the canonical final review audit' USING ERRCODE='23514';
        END IF;
        NEW.created_at:=clock_timestamp();NEW.due_at:=NEW.created_at;
    ELSE
        IF ROW(NEW.review_id,NEW.payment_id,NEW.audit_id,NEW.decision,NEW.created_at)
            IS DISTINCT FROM ROW(OLD.review_id,OLD.payment_id,OLD.audit_id,OLD.decision,OLD.created_at)
            OR OLD.stage IN ('DONE','HELD') OR NEW.attempts<OLD.attempts OR NEW.attempts>OLD.attempts+1
            OR (OLD.applied_at IS NOT NULL AND NEW.applied_at IS DISTINCT FROM OLD.applied_at) THEN
            RAISE EXCEPTION 'Execution identity and finished/held work are immutable' USING ERRCODE='23514';
        END IF;
        IF NEW.applied_at IS NOT NULL AND OLD.applied_at IS NULL THEN NEW.applied_at:=clock_timestamp();END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER valid_review_execution BEFORE INSERT OR UPDATE ON fraud_review_executions FOR EACH ROW EXECUTE FUNCTION guard_review_execution();
CREATE TRIGGER retain_review_executions BEFORE DELETE OR TRUNCATE ON fraud_review_executions FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

-- Keep valid_transfer_assessment strictly LOW_RISK. Human authorization never changes the ML verdict.
CREATE FUNCTION valid_review_execution(payment UUID,fresh BOOLEAN) RETURNS BOOLEAN LANGUAGE sql VOLATILE AS $$
    SELECT COALESCE((SELECT p.type='TRANSFER' AND r.assessment_id=a.id AND e.decision=r.status
        AND l.review_id=r.id AND l.payment_id=p.id AND l.assessment_id=a.id AND l.new_status=r.status
        AND l.source_event_id=a.result_event_id AND l.actor_id=r.reviewer_id AND l.actor_role='ADMIN'
        AND l.justification=r.justification AND l.actor_type='USER'
        AND l.action=CASE r.status WHEN 'APPROVED' THEN 'REVIEW_APPROVED' ELSE 'REVIEW_REJECTED' END
        AND review_assessment_evidence(p.id,a.id,true) AND a.consumed_at IS NULL
        AND e.applied_at IS NOT NULL AND e.applied_at>=r.decided_at AND e.stage='DONE'
        AND ((r.status='REJECTED' AND p.status='REJECTED' AND p.failure_code='FRAUD_REVIEW_REJECTED')
            OR (r.status='APPROVED' AND (p.status='COMPLETED' OR (p.status='REJECTED' AND p.failure_code IN ('OWNER_NOT_ELIGIBLE','ACCOUNT_NOT_ACTIVE','INSUFFICIENT_FUNDS','BALANCE_OVERFLOW'))) AND a.request_schema_version=2 AND p.amount<=a.sender_balance_snapshot
                AND a.result_threshold=c.low_risk_threshold AND a.received_at<=a.deadline AND e.applied_at<=a.deadline))
        AND (NOT fresh OR (u.role='ADMIN' AND u.status='ACTIVE' AND
            (r.status='REJECTED' OR (clock_timestamp()<=a.deadline AND c.enabled AND c.approved_at<=clock_timestamp() AND c.revoked_at IS NULL))))
    FROM payments p JOIN transfer_workflows w ON w.payment_id=p.id
        JOIN transfer_assessments a ON a.id=w.current_assessment_id
        JOIN fraud_policies c ON c.policy_version=w.policy_version
        JOIN fraud_reviews r ON r.payment_id=p.id JOIN fraud_review_executions e ON e.review_id=r.id AND e.payment_id=p.id
        JOIN audit_logs l ON l.id=e.audit_id JOIN users u ON u.id=r.reviewer_id WHERE p.id=payment),false)
$$;

CREATE FUNCTION review_can_start(payment UUID,decision TEXT) RETURNS BOOLEAN LANGUAGE sql VOLATILE AS $$
    SELECT COALESCE((SELECT r.status=decision AND e.decision=r.status AND e.stage IN ('READY','RUNNING') AND e.applied_at IS NULL
        AND p.status='PENDING' AND p.version=a.accepted_payment_version AND r.assessment_id=w.current_assessment_id
        AND l.review_id=r.id AND l.new_status=r.status AND l.actor_id=r.reviewer_id AND l.justification=r.justification
        AND review_assessment_evidence(p.id,a.id,true) AND u.role='ADMIN' AND u.status='ACTIVE'
        AND w.stage='REVIEW_REQUIRED' AND a.consumed_at IS NULL
        AND (decision='REJECTED' OR (a.request_schema_version=2 AND p.amount<=a.sender_balance_snapshot
            AND a.result_threshold=c.low_risk_threshold AND a.received_at<=a.deadline
            AND clock_timestamp()<=a.deadline AND c.enabled AND c.approved_at<=clock_timestamp() AND c.revoked_at IS NULL))
    FROM payments p JOIN transfer_workflows w ON w.payment_id=p.id JOIN transfer_assessments a ON a.id=w.current_assessment_id
        JOIN fraud_policies c ON c.policy_version=w.policy_version JOIN fraud_reviews r ON r.payment_id=p.id
        JOIN fraud_review_executions e ON e.review_id=r.id AND e.payment_id=p.id JOIN audit_logs l ON l.id=e.audit_id
        JOIN users u ON u.id=r.reviewer_id WHERE p.id=payment),false)
$$;
CREATE FUNCTION consume_review_execution(payment UUID,decision TEXT) RETURNS BOOLEAN LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM transfer_workflows WHERE payment_id=payment FOR UPDATE;
    PERFORM 1 FROM transfer_assessments a JOIN transfer_workflows w ON w.current_assessment_id=a.id WHERE w.payment_id=payment FOR UPDATE OF a;
    PERFORM 1 FROM fraud_policies c JOIN transfer_workflows w ON w.policy_version=c.policy_version WHERE w.payment_id=payment FOR SHARE OF c;
    PERFORM 1 FROM fraud_reviews WHERE payment_id=payment FOR UPDATE;
    PERFORM 1 FROM fraud_review_executions WHERE payment_id=payment FOR UPDATE;
    IF NOT review_can_start(payment,decision) THEN RETURN false;END IF;
    UPDATE fraud_review_executions SET applied_at=clock_timestamp() WHERE payment_id=payment;
    UPDATE transfer_workflows SET applied_assessment_id=current_assessment_id,updated_at=clock_timestamp(),version=version+1 WHERE payment_id=payment;
    RETURN true;
END $$;
CREATE OR REPLACE FUNCTION consume_transfer_assessment(payment UUID) RETURNS BOOLEAN LANGUAGE plpgsql AS $$
DECLARE w transfer_workflows;
BEGIN
    SELECT * INTO w FROM transfer_workflows WHERE payment_id=payment FOR UPDATE;
    IF w.payment_id IS NULL THEN RETURN false; END IF;
    IF EXISTS(SELECT 1 FROM transfer_assessments WHERE id=w.current_assessment_id AND outcome='REVIEW_REQUIRED') THEN
        RETURN consume_review_execution(payment,'APPROVED');
    END IF;
    PERFORM 1 FROM transfer_assessments WHERE id=w.current_assessment_id FOR UPDATE;
    PERFORM 1 FROM fraud_policies WHERE policy_version=w.policy_version FOR SHARE;
    IF NOT valid_transfer_assessment(payment,true) THEN RETURN false; END IF;
    UPDATE transfer_assessments SET consumed_at=clock_timestamp() WHERE id=w.current_assessment_id AND consumed_at IS NULL;
    UPDATE transfer_workflows SET applied_assessment_id=current_assessment_id,stage='POST_RETRY_WAIT',updated_at=clock_timestamp(),version=version+1 WHERE payment_id=payment;
    RETURN true;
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
    -- Human authorization is separate from the immutable ML predicate/evidence.
    IF p.status<>'PENDING' AND EXISTS(SELECT 1 FROM fraud_review_executions WHERE payment_id=p.id) THEN
        IF w.stage<>p.status OR w.applied_assessment_id IS DISTINCT FROM a.id OR a.consumed_at IS NOT NULL
            OR p.version<>a.accepted_payment_version+1 OR NOT valid_review_execution(payment,false) THEN
            RAISE EXCEPTION 'Terminal reviewed transfer requires consumed audited authorization' USING ERRCODE='23514';
        END IF;
        IF fresh THEN
            PERFORM 1 FROM fraud_policies WHERE policy_version=w.policy_version FOR SHARE;
            PERFORM u.id FROM users u JOIN fraud_reviews r ON r.reviewer_id=u.id WHERE r.payment_id=payment FOR SHARE OF u;
            IF NOT valid_review_execution(payment,true) THEN
                RAISE EXCEPTION 'Review authorization is not fresh or eligible at commit' USING ERRCODE='23514';
            END IF;
        END IF;
        RETURN;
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


CREATE FUNCTION check_review_execution_effect() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE p payments;
BEGIN
    SELECT * INTO STRICT p FROM payments WHERE id=NEW.payment_id;
    IF p.status='PENDING' THEN
        IF EXISTS(SELECT 1 FROM fraud_review_executions WHERE payment_id=p.id AND (applied_at IS NOT NULL OR stage='DONE' OR decision='REJECTED')) THEN
            RAISE EXCEPTION 'Pending payment cannot retain a consumed/rejected review execution' USING ERRCODE='23514';
        END IF;
    ELSIF NOT valid_review_execution(p.id,true) THEN
        RAISE EXCEPTION 'Review execution must commit its matching terminal payment' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER review_execution_effect AFTER INSERT OR UPDATE ON fraud_review_executions
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_review_execution_effect();

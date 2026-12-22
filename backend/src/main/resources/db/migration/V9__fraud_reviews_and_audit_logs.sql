-- Review/audit foundation only: no decision execution, fraud-gate change or activation.
-- Coordinate consumer maintenance: backfill and trigger installation share one transaction.
LOCK TABLE payments,transfer_workflows,transfer_assessments,fraud_result_bindings,consumer_inbox IN ACCESS EXCLUSIVE MODE;

CREATE TABLE fraud_reviews (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL UNIQUE REFERENCES payments(id) ON DELETE RESTRICT,
    assessment_id UUID NOT NULL UNIQUE,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','APPROVED','REJECTED')),
    origin VARCHAR(20) NOT NULL DEFAULT 'LIVE' CHECK(origin IN ('LIVE','BACKFILL')),
    reviewer_id UUID REFERENCES users(id) ON DELETE RESTRICT,
    justification VARCHAR(2000),
    decided_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    version BIGINT NOT NULL DEFAULT 0 CHECK(version>=0),
    UNIQUE(id,payment_id,assessment_id),
    FOREIGN KEY(assessment_id,payment_id) REFERENCES transfer_assessments(id,payment_id) ON DELETE RESTRICT,
    CHECK(id=assessment_id),
    CHECK((status='PENDING' AND reviewer_id IS NULL AND justification IS NULL AND decided_at IS NULL)
        OR (status IN ('APPROVED','REJECTED') AND reviewer_id IS NOT NULL AND justification IS NOT NULL
            AND justification ~ '[^[:space:]]' AND decided_at IS NOT NULL AND decided_at>=created_at)),
    CHECK(updated_at>=created_at)
);
CREATE INDEX idx_fraud_review_queue ON fraud_reviews(status,created_at,id);
CREATE INDEX idx_fraud_review_reviewer ON fraud_reviews(reviewer_id,decided_at,id) WHERE reviewer_id IS NOT NULL;

CREATE TABLE audit_logs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    review_id UUID NOT NULL,
    payment_id UUID NOT NULL,
    assessment_id UUID NOT NULL,
    source_event_id UUID NOT NULL REFERENCES transfer_assessments(result_event_id) ON DELETE RESTRICT,
    action VARCHAR(30) NOT NULL CHECK(action IN ('REVIEW_CREATED','REVIEW_BACKFILLED','REVIEW_APPROVED','REVIEW_REJECTED')),
    actor_type VARCHAR(20) NOT NULL CHECK(actor_type IN ('SYSTEM','MIGRATION','USER')),
    actor_id UUID REFERENCES users(id) ON DELETE RESTRICT,
    actor_role VARCHAR(20),
    previous_status VARCHAR(20),
    new_status VARCHAR(20) NOT NULL CHECK(new_status IN ('PENDING','APPROVED','REJECTED')),
    justification VARCHAR(2000),
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    database_role VARCHAR(63) NOT NULL DEFAULT current_user,
    UNIQUE(review_id,new_status),
    FOREIGN KEY(review_id,payment_id,assessment_id) REFERENCES fraud_reviews(id,payment_id,assessment_id) ON DELETE RESTRICT,
    CHECK((new_status='PENDING' AND previous_status IS NULL AND actor_id IS NULL AND actor_role IS NULL AND justification IS NULL
            AND ((action='REVIEW_CREATED' AND actor_type='SYSTEM') OR (action='REVIEW_BACKFILLED' AND actor_type='MIGRATION')))
        OR (new_status IN ('APPROVED','REJECTED') AND previous_status='PENDING' AND actor_type='USER'
            AND actor_id IS NOT NULL AND actor_role='ADMIN' AND justification IS NOT NULL AND justification ~ '[^[:space:]]'
            AND action=CASE new_status WHEN 'APPROVED' THEN 'REVIEW_APPROVED' ELSE 'REVIEW_REJECTED' END))
);
CREATE INDEX idx_audit_payment_history ON audit_logs(payment_id,recorded_at,id);
CREATE INDEX idx_audit_actor_history ON audit_logs(actor_id,recorded_at,id) WHERE actor_id IS NOT NULL;

-- A result is accepted only with its original correlated logical inbox/binding.
CREATE FUNCTION review_assessment_evidence(payment UUID,assessment UUID,committed_receipt BOOLEAN) RETURNS BOOLEAN
LANGUAGE sql VOLATILE AS $$
    SELECT EXISTS(SELECT 1 FROM payments p JOIN transfer_workflows w ON w.payment_id=p.id
        JOIN transfer_assessments a ON a.id=w.current_assessment_id AND a.payment_id=p.id
        JOIN fraud_result_bindings b ON b.assessment_id=a.id AND b.event_id=a.result_event_id AND b.body_hash=a.result_hash
        JOIN consumer_inbox i ON i.consumer_name=b.consumer_name AND i.event_id=b.event_id AND i.body_hash=b.body_hash
        WHERE p.id=payment AND a.id=assessment AND p.type='TRANSFER' AND a.outcome='REVIEW_REQUIRED'
            AND a.error_code IS NULL AND a.result_model_version=a.model_version AND a.result_model_digest=a.model_digest
            AND i.payment_id=p.id AND i.consumer_name='securepay-fraud-results-v1'
            AND ((committed_receipt AND i.outcome='RECORDED' AND i.processed_at IS NOT NULL)
                OR (NOT committed_receipt AND i.outcome IN ('PROCESSING','RECORDED'))))
$$;

CREATE FUNCTION guard_review_audit_insert() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE r fraud_reviews; a transfer_assessments; expected_action TEXT; expected_actor TEXT;
BEGIN
    SELECT * INTO STRICT r FROM fraud_reviews WHERE id=NEW.review_id FOR SHARE;
    SELECT * INTO STRICT a FROM transfer_assessments WHERE id=r.assessment_id;
    expected_action:=CASE WHEN r.status='PENDING' THEN CASE r.origin WHEN 'BACKFILL' THEN 'REVIEW_BACKFILLED' ELSE 'REVIEW_CREATED' END
        WHEN r.status='APPROVED' THEN 'REVIEW_APPROVED' ELSE 'REVIEW_REJECTED' END;
    expected_actor:=CASE WHEN r.status<>'PENDING' THEN 'USER' WHEN r.origin='BACKFILL' THEN 'MIGRATION' ELSE 'SYSTEM' END;
    IF ROW(NEW.payment_id,NEW.assessment_id,NEW.source_event_id,NEW.action,NEW.actor_type,NEW.actor_id,NEW.actor_role,
            NEW.previous_status,NEW.new_status,NEW.justification)
        IS DISTINCT FROM ROW(r.payment_id,r.assessment_id,a.result_event_id,expected_action,expected_actor,r.reviewer_id,
            CASE WHEN r.status<>'PENDING' THEN 'ADMIN' END,CASE WHEN r.status<>'PENDING' THEN 'PENDING' END,r.status,r.justification) THEN
        RAISE EXCEPTION 'Audit event must match canonical review state' USING ERRCODE='23514';
    END IF;
    NEW.recorded_at:=clock_timestamp(); NEW.database_role:=current_user;
    RETURN NEW;
END $$;
CREATE TRIGGER canonical_review_audit BEFORE INSERT ON audit_logs FOR EACH ROW EXECUTE FUNCTION guard_review_audit_insert();
CREATE TRIGGER immutable_audit_logs BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_logs
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

-- Idempotent canonical persistence, also callable from a transaction-joining Java service.
-- Caller cannot supply an actor, verdict, payload or historical timestamp.
CREATE FUNCTION append_fraud_review_audit(review UUID) RETURNS UUID LANGUAGE plpgsql AS $$
DECLARE r fraud_reviews; result UUID;
BEGIN
    SELECT * INTO STRICT r FROM fraud_reviews WHERE id=review FOR SHARE;
    INSERT INTO audit_logs(review_id,payment_id,assessment_id,source_event_id,action,actor_type,actor_id,actor_role,
        previous_status,new_status,justification)
    SELECT r.id,r.payment_id,r.assessment_id,a.result_event_id,
        CASE WHEN r.status='PENDING' THEN CASE r.origin WHEN 'BACKFILL' THEN 'REVIEW_BACKFILLED' ELSE 'REVIEW_CREATED' END
             WHEN r.status='APPROVED' THEN 'REVIEW_APPROVED' ELSE 'REVIEW_REJECTED' END,
        CASE WHEN r.status<>'PENDING' THEN 'USER' WHEN r.origin='BACKFILL' THEN 'MIGRATION' ELSE 'SYSTEM' END,
        r.reviewer_id,CASE WHEN r.status<>'PENDING' THEN 'ADMIN' END,
        CASE WHEN r.status<>'PENDING' THEN 'PENDING' END,r.status,r.justification
    FROM transfer_assessments a WHERE a.id=r.assessment_id
    ON CONFLICT(review_id,new_status) DO NOTHING;
    SELECT id INTO STRICT result FROM audit_logs WHERE review_id=review AND new_status=r.status;
    RETURN result;
END $$;

-- Refuse ambiguous existing queues; never infer or fabricate a historical decision.
DO $$ BEGIN
    IF EXISTS(SELECT 1 FROM transfer_workflows w JOIN payments p ON p.id=w.payment_id
        WHERE p.status='PENDING' AND w.stage='REVIEW_REQUIRED'
            AND NOT review_assessment_evidence(p.id,w.current_assessment_id,true)) THEN
        RAISE EXCEPTION 'Review backfill requires accepted correlated assessment evidence' USING ERRCODE='23514';
    END IF;
END $$;
INSERT INTO fraud_reviews(id,payment_id,assessment_id,origin)
SELECT a.id,p.id,a.id,'BACKFILL' FROM payments p JOIN transfer_workflows w ON w.payment_id=p.id
    JOIN transfer_assessments a ON a.id=w.current_assessment_id
WHERE p.status='PENDING' AND review_assessment_evidence(p.id,a.id,true)
ORDER BY p.id;
SELECT append_fraud_review_audit(id) FROM fraud_reviews ORDER BY payment_id;

CREATE FUNCTION guard_fraud_review() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='INSERT' THEN
        IF NEW.origin<>'LIVE' OR NEW.status<>'PENDING' OR NEW.version<>0 OR
            NOT EXISTS(SELECT 1 FROM payments WHERE id=NEW.payment_id AND status='PENDING') OR
            NOT review_assessment_evidence(NEW.payment_id,NEW.assessment_id,false) THEN
            RAISE EXCEPTION 'Review requires a pending transfer and accepted review assessment' USING ERRCODE='23514';
        END IF;
        NEW.created_at:=clock_timestamp(); NEW.updated_at:=NEW.created_at;
    ELSE
        IF ROW(NEW.id,NEW.payment_id,NEW.assessment_id,NEW.origin,NEW.created_at)
            IS DISTINCT FROM ROW(OLD.id,OLD.payment_id,OLD.assessment_id,OLD.origin,OLD.created_at)
            OR OLD.status<>'PENDING' OR NEW.status NOT IN ('APPROVED','REJECTED') OR NEW.version<>OLD.version+1 THEN
            RAISE EXCEPTION 'Review identity and final decisions are immutable' USING ERRCODE='23514';
        END IF;
        -- Lock current eligibility; later role/status edits must not race the identity check.
        PERFORM id FROM users WHERE id=NEW.reviewer_id AND role='ADMIN' AND status='ACTIVE' FOR SHARE;
        IF NOT FOUND THEN RAISE EXCEPTION 'Active administrator reviewer is required' USING ERRCODE='23514'; END IF;
        NEW.decided_at:=clock_timestamp(); NEW.updated_at:=NEW.decided_at;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER valid_fraud_review BEFORE INSERT OR UPDATE ON fraud_reviews FOR EACH ROW EXECUTE FUNCTION guard_fraud_review();
CREATE TRIGGER retain_fraud_reviews BEFORE DELETE OR TRUNCATE ON fraud_reviews FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();
CREATE FUNCTION audit_fraud_review_state() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN PERFORM append_fraud_review_audit(NEW.id); RETURN NEW; END $$;
CREATE TRIGGER audit_fraud_review AFTER INSERT OR UPDATE ON fraud_reviews FOR EACH ROW EXECUTE FUNCTION audit_fraud_review_state();

CREATE FUNCTION verify_committed_review_evidence() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT review_assessment_evidence(NEW.payment_id,NEW.assessment_id,true) THEN
        RAISE EXCEPTION 'Review must commit with an accepted correlated inbox receipt' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER committed_review_evidence AFTER INSERT OR UPDATE ON fraud_reviews
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION verify_committed_review_evidence();

CREATE FUNCTION create_accepted_fraud_review() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.outcome='REVIEW_REQUIRED' AND OLD.outcome IS NULL
        AND review_assessment_evidence(NEW.payment_id,NEW.id,false) THEN
        IF NOT EXISTS(SELECT 1 FROM fraud_reviews WHERE payment_id=NEW.payment_id) THEN
            INSERT INTO fraud_reviews(id,payment_id,assessment_id) VALUES(NEW.id,NEW.payment_id,NEW.id)
                ON CONFLICT(payment_id) DO NOTHING;
        END IF;
        IF NOT EXISTS(SELECT 1 FROM fraud_reviews WHERE payment_id=NEW.payment_id AND assessment_id=NEW.id) THEN
            RAISE EXCEPTION 'Payment already has a review for another assessment' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER accepted_assessment_review AFTER UPDATE OF outcome ON transfer_assessments
    FOR EACH ROW EXECUTE FUNCTION create_accepted_fraud_review();

-- Accepted evidence can be written in either order by a future joining processor.
-- Recheck at commit so no correlated REVIEW_REQUIRED result can silently miss its review.
CREATE CONSTRAINT TRIGGER committed_assessment_review AFTER UPDATE OF outcome ON transfer_assessments
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION create_accepted_fraud_review();

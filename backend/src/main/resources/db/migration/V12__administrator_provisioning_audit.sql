-- Operational identity evidence is separate from assessment-correlated financial review audit.
CREATE TABLE administrator_provisioning_audit (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    database_role TEXT NOT NULL DEFAULT session_user,
    reason VARCHAR(500) NOT NULL CHECK (length(trim(reason)) >= 12),
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX administrator_provisioning_user ON administrator_provisioning_audit(user_id,recorded_at);
CREATE TRIGGER immutable_administrator_provisioning
    BEFORE UPDATE OR DELETE OR TRUNCATE ON administrator_provisioning_audit
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

CREATE FUNCTION guard_administrator_provisioning() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE owner_name TEXT;
BEGIN
    IF NEW.role='ADMIN' AND (TG_OP='INSERT' OR OLD.role IS DISTINCT FROM NEW.role) THEN
        SELECT pg_get_userbyid(relowner) INTO owner_name FROM pg_class WHERE oid=TG_RELID;
        IF current_user<>owner_name AND NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=current_user AND rolsuper) THEN
            RAISE EXCEPTION 'Administrator provisioning requires management authority' USING ERRCODE='42501';
        END IF;
        INSERT INTO administrator_provisioning_audit(user_id,reason)
        VALUES(NEW.id,coalesce(nullif(current_setting('securepay.provisioning_reason',true),''),'Direct privileged database action'));
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER administrator_provisioning_guard
    BEFORE INSERT OR UPDATE OF role ON users
    FOR EACH ROW EXECUTE FUNCTION guard_administrator_provisioning();

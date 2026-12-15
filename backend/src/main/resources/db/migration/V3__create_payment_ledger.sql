-- Fail safely rather than invent accounting history for existing money.
LOCK TABLE bank_accounts IN ACCESS EXCLUSIVE MODE;
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM bank_accounts WHERE balance <> 0) THEN
        RAISE EXCEPTION 'Cannot initialize ledger: existing accounts have nonzero balances';
    END IF;
END $$;

CREATE TABLE ledger_accounts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    code VARCHAR(100) NOT NULL UNIQUE,
    bank_account_id UUID UNIQUE REFERENCES bank_accounts(id) ON DELETE RESTRICT,
    kind VARCHAR(30) NOT NULL CHECK (kind IN ('CUSTOMER_LIABILITY', 'SYSTEM_ASSET')),
    currency VARCHAR(3) NOT NULL DEFAULT 'EUR' CHECK (currency = 'EUR'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (length(trim(code)) > 0),
    CHECK ((kind = 'CUSTOMER_LIABILITY' AND bank_account_id IS NOT NULL)
        OR (kind = 'SYSTEM_ASSET' AND bank_account_id IS NULL))
);
INSERT INTO ledger_accounts(code, kind) VALUES ('SIMULATED_CLEARING_EUR', 'SYSTEM_ASSET');
INSERT INTO ledger_accounts(code, bank_account_id, kind)
    SELECT 'CUSTOMER_' || id::text, id, 'CUSTOMER_LIABILITY' FROM bank_accounts;

CREATE TABLE payments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    initiated_by UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    type VARCHAR(20) NOT NULL CHECK (type IN ('TRANSFER', 'SIMULATED_FUNDING')),
    source_account_id UUID REFERENCES bank_accounts(id) ON DELETE RESTRICT,
    destination_account_id UUID NOT NULL REFERENCES bank_accounts(id) ON DELETE RESTRICT,
    -- Unconstrained NUMERIC plus checks rejects fractional cents instead of rounding.
    amount NUMERIC NOT NULL CHECK (amount > 0 AND amount <= 99999999999999999.99 AND scale(amount) <= 2),
    currency VARCHAR(3) NOT NULL DEFAULT 'EUR' CHECK (currency = 'EUR'),
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'COMPLETED', 'REJECTED')),
    failure_code VARCHAR(50),
    idempotency_key VARCHAR(128) NOT NULL CHECK (length(trim(idempotency_key)) > 0),
    request_hash BYTEA NOT NULL CHECK (octet_length(request_hash) = 32),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT uk_payments_idempotency UNIQUE (initiated_by, type, idempotency_key),
    CHECK ((type = 'TRANSFER' AND source_account_id IS NOT NULL AND source_account_id <> destination_account_id)
        OR (type = 'SIMULATED_FUNDING' AND source_account_id IS NULL)),
    CHECK ((status = 'PENDING' AND failure_code IS NULL AND completed_at IS NULL)
        OR (status = 'COMPLETED' AND failure_code IS NULL AND completed_at IS NOT NULL)
        OR (status = 'REJECTED' AND length(trim(failure_code)) > 0 AND failure_code IS NOT NULL AND completed_at IS NULL)),
    CHECK (updated_at >= created_at AND (completed_at IS NULL OR completed_at >= created_at))
);
CREATE INDEX idx_payments_source ON payments(source_account_id, created_at, id);
CREATE INDEX idx_payments_destination ON payments(destination_account_id, created_at, id);
CREATE INDEX idx_payments_pending ON payments(created_at, id) WHERE status = 'PENDING';

CREATE TABLE ledger_journals (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    payment_id UUID NOT NULL UNIQUE REFERENCES payments(id) ON DELETE RESTRICT,
    currency VARCHAR(3) NOT NULL DEFAULT 'EUR' CHECK (currency = 'EUR'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    -- Database-owned transaction identity seals the journal after its creating transaction.
    created_xid XID8 NOT NULL DEFAULT pg_current_xact_id()
);
CREATE TABLE ledger_entries (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    journal_id UUID NOT NULL REFERENCES ledger_journals(id) ON DELETE RESTRICT,
    line_number SMALLINT NOT NULL CHECK (line_number > 0),
    ledger_account_id UUID NOT NULL REFERENCES ledger_accounts(id) ON DELETE RESTRICT,
    side VARCHAR(6) NOT NULL CHECK (side IN ('DEBIT', 'CREDIT')),
    amount NUMERIC NOT NULL CHECK (amount > 0 AND amount <= 99999999999999999.99 AND scale(amount) <= 2),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (journal_id, line_number)
);
CREATE INDEX idx_ledger_entries_account ON ledger_entries(ledger_account_id, created_at, id);

CREATE TABLE outbox_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    payment_id UUID NOT NULL REFERENCES payments(id) ON DELETE RESTRICT,
    aggregate_version BIGINT NOT NULL CHECK (aggregate_version >= 0),
    event_type VARCHAR(100) NOT NULL CHECK (length(trim(event_type)) > 0),
    payload JSONB NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    UNIQUE (payment_id, aggregate_version),
    CHECK (published_at IS NULL OR published_at >= created_at)
);
CREATE INDEX idx_outbox_unpublished ON outbox_events(created_at, id) WHERE published_at IS NULL;

CREATE FUNCTION deny_ledger_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Ledger history is immutable' USING ERRCODE = '23514';
END $$;
CREATE TRIGGER immutable_journals BEFORE UPDATE OR DELETE ON ledger_journals
    FOR EACH ROW EXECUTE FUNCTION deny_ledger_mutation();
CREATE TRIGGER immutable_entries BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION deny_ledger_mutation();
CREATE TRIGGER no_truncate_journals BEFORE TRUNCATE ON ledger_journals
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();
CREATE TRIGGER no_truncate_entries BEFORE TRUNCATE ON ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();
CREATE TRIGGER immutable_ledger_account BEFORE UPDATE ON ledger_accounts
    FOR EACH ROW EXECUTE FUNCTION deny_ledger_mutation();
CREATE TRIGGER no_truncate_ledger_accounts BEFORE TRUNCATE ON ledger_accounts
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

CREATE FUNCTION guard_journal_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.created_xid := pg_current_xact_id();
    -- Serialize journal construction with payment state changes.
    PERFORM 1 FROM payments WHERE id = NEW.payment_id FOR UPDATE;
    -- All journal builders take customer balance locks in the same UUID order.
    PERFORM 1 FROM bank_accounts WHERE id IN (
        SELECT source_account_id FROM payments WHERE id = NEW.payment_id
        UNION SELECT destination_account_id FROM payments WHERE id = NEW.payment_id
    ) ORDER BY id FOR UPDATE;
    RETURN NEW;
END $$;
CREATE TRIGGER journal_transaction BEFORE INSERT ON ledger_journals
    FOR EACH ROW EXECUTE FUNCTION guard_journal_insert();

CREATE FUNCTION guard_entry_insert() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE owner_xid xid8;
BEGIN
    SELECT created_xid INTO owner_xid FROM ledger_journals WHERE id = NEW.journal_id;
    IF owner_xid IS DISTINCT FROM pg_current_xact_id() THEN
        RAISE EXCEPTION 'Cannot add entries to a committed journal' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER seal_journal BEFORE INSERT ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION guard_entry_insert();

CREATE FUNCTION guard_payment_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Payments cannot be deleted' USING ERRCODE = '23514';
    END IF;
    IF OLD.status <> 'PENDING' OR
       ROW(NEW.id, NEW.initiated_by, NEW.type, NEW.source_account_id, NEW.destination_account_id,
           NEW.amount, NEW.currency, NEW.idempotency_key, NEW.request_hash, NEW.created_at)
       IS DISTINCT FROM
       ROW(OLD.id, OLD.initiated_by, OLD.type, OLD.source_account_id, OLD.destination_account_id,
           OLD.amount, OLD.currency, OLD.idempotency_key, OLD.request_hash, OLD.created_at) THEN
        RAISE EXCEPTION 'Payment identity and terminal state are immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER payment_transitions BEFORE UPDATE OR DELETE ON payments
    FOR EACH ROW EXECUTE FUNCTION guard_payment_change();
CREATE TRIGGER no_truncate_payments BEFORE TRUNCATE ON payments
    FOR EACH STATEMENT EXECUTE FUNCTION deny_ledger_mutation();

CREATE FUNCTION validate_payment_journal() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE pid uuid; p payments%ROWTYPE; jid uuid; total_lines integer; debits numeric; credits numeric;
        matched integer;
BEGIN
    IF TG_TABLE_NAME = 'payments' THEN pid := NEW.id;
    ELSIF TG_TABLE_NAME = 'ledger_journals' THEN pid := NEW.payment_id;
    ELSE SELECT payment_id INTO pid FROM ledger_journals WHERE id = NEW.journal_id;
    END IF;
    SELECT * INTO p FROM payments WHERE id = pid;
    SELECT id INTO jid FROM ledger_journals WHERE payment_id = pid;
    IF p.status <> 'COMPLETED' THEN
        IF jid IS NOT NULL THEN
            RAISE EXCEPTION 'Only completed payments may have a journal' USING ERRCODE = '23514';
        END IF;
        RETURN NULL;
    END IF;
    IF jid IS NULL THEN
        RAISE EXCEPTION 'Completed payment requires a journal' USING ERRCODE = '23514';
    END IF;
    SELECT count(*), coalesce(sum(amount) FILTER (WHERE side = 'DEBIT'), 0),
           coalesce(sum(amount) FILTER (WHERE side = 'CREDIT'), 0)
        INTO total_lines, debits, credits FROM ledger_entries WHERE journal_id = jid;
    IF total_lines <> 2 OR debits <> p.amount OR credits <> p.amount THEN
        RAISE EXCEPTION 'Journal must contain matching debit and credit equal to payment amount' USING ERRCODE = '23514';
    END IF;
    SELECT count(*) INTO matched FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.ledger_account_id
        WHERE e.journal_id = jid AND a.currency = p.currency AND (
            (e.side = 'CREDIT' AND a.kind = 'CUSTOMER_LIABILITY' AND a.bank_account_id = p.destination_account_id)
            OR (e.side = 'DEBIT' AND p.type = 'TRANSFER' AND a.kind = 'CUSTOMER_LIABILITY'
                AND a.bank_account_id = p.source_account_id)
            OR (e.side = 'DEBIT' AND p.type = 'SIMULATED_FUNDING' AND a.kind = 'SYSTEM_ASSET'
                AND a.code = 'SIMULATED_CLEARING_EUR'));
    IF matched <> 2 THEN
        RAISE EXCEPTION 'Journal accounts do not match payment' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER payment_journal_consistency AFTER INSERT OR UPDATE ON payments
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION validate_payment_journal();
CREATE CONSTRAINT TRIGGER journal_payment_consistency AFTER INSERT ON ledger_journals
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION validate_payment_journal();
CREATE CONSTRAINT TRIGGER entry_payment_consistency AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION validate_payment_journal();

CREATE FUNCTION protect_system_ledger_account() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.kind = 'SYSTEM_ASSET' THEN
        RAISE EXCEPTION 'System ledger accounts cannot be deleted' USING ERRCODE = '23514';
    END IF;
    RETURN OLD;
END $$;
CREATE TRIGGER retain_system_accounts BEFORE DELETE ON ledger_accounts
    FOR EACH ROW EXECUTE FUNCTION protect_system_ledger_account();

CREATE FUNCTION guard_outbox_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.id, NEW.payment_id, NEW.aggregate_version, NEW.event_type, NEW.payload, NEW.created_at)
        IS DISTINCT FROM ROW(OLD.id, OLD.payment_id, OLD.aggregate_version, OLD.event_type, OLD.payload, OLD.created_at)
        OR NEW.attempts < OLD.attempts THEN
        RAISE EXCEPTION 'Outbox event content is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_outbox_content BEFORE UPDATE ON outbox_events
    FOR EACH ROW EXECUTE FUNCTION guard_outbox_change();

-- Preserve the existing balance column but reject rounding and unjournaled changes.
ALTER TABLE bank_accounts ALTER COLUMN balance TYPE NUMERIC;
ALTER TABLE bank_accounts ADD CONSTRAINT chk_bank_accounts_cent_precision
    CHECK (balance <= 99999999999999999.99 AND scale(balance) <= 2);

CREATE FUNCTION validate_customer_balance() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE account_id uuid; cached numeric; ledger_balance numeric;
BEGIN
    IF TG_TABLE_NAME = 'bank_accounts' THEN account_id := NEW.id;
    ELSE SELECT bank_account_id INTO account_id FROM ledger_accounts WHERE id = NEW.ledger_account_id;
    END IF;
    IF account_id IS NULL THEN RETURN NULL; END IF;
    SELECT balance INTO cached FROM bank_accounts WHERE id = account_id FOR UPDATE;
    SELECT coalesce(sum(CASE WHEN e.side = 'CREDIT' THEN e.amount ELSE -e.amount END), 0)
        INTO ledger_balance FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.ledger_account_id
        WHERE a.bank_account_id = account_id;
    IF cached IS DISTINCT FROM ledger_balance THEN
        RAISE EXCEPTION 'Customer balance must equal ledger credits minus debits' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER bank_balance_reconciliation AFTER INSERT OR UPDATE ON bank_accounts
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION validate_customer_balance();
CREATE CONSTRAINT TRIGGER entry_balance_reconciliation AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION validate_customer_balance();

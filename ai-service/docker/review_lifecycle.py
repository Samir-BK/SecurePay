"""Phase 8 disposable-test extension; never imported by the application runtime."""
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
from uuid import UUID, uuid4
import json


def ident(value):
    return str(UUID(value))


def verify_reviews(c):
    """Use authenticated HTTP decisions and genuine scorer results, never fabricated approvals."""
    def note(message):
        c.scenarios.append(message)
        print(json.dumps({"verified_review_scenario":message}),flush=True)

    def reviewed():
        sender, recipient = c.pair("1000.00", "0.00")
        payment, key, body, _ = c.transfer(sender, recipient, "1000.00")
        pid = ident(payment["id"])
        c.until(lambda: c.scalar(f"SELECT count(*) FROM fraud_reviews WHERE payment_id='{pid}'") == "1")
        rid = c.scalar(f"SELECT id FROM fraud_reviews WHERE payment_id='{pid}'")
        assert c.risk_result(pid)["payload"]["outcome"] == "REVIEW_REQUIRED"
        return sender, recipient, pid, ident(rid), key, body

    def decision(rid, action="approve", reason="Phase8 evidence reviewed", token=None, expected=200):
        code, result, headers = c.request("POST", f"/api/admin/fraud-reviews/{rid}/{action}",
            {"justification": reason}, token or c.admin_token)
        assert code == expected, ("review decision status", action, code, expected)
        return result, headers

    def creation_and_final(pid):
        assert c.scalar(f"SELECT count(*) FROM audit_logs WHERE payment_id='{pid}'") == "2"
        assert c.scalar(f"SELECT count(*) FROM fraud_review_executions WHERE payment_id='{pid}'") == "1"

    def bypass(pid):
        statement = f"""BEGIN; DO $$ DECLARE p payments; j UUID; d UUID; k UUID; BEGIN
            SELECT * INTO p FROM payments WHERE id='{pid}';
            INSERT INTO ledger_journals(payment_id) VALUES(p.id) RETURNING id INTO j;
            SELECT id INTO d FROM ledger_accounts WHERE bank_account_id=p.source_account_id;
            SELECT id INTO k FROM ledger_accounts WHERE bank_account_id=p.destination_account_id;
            INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount)
              VALUES(j,1,d,'DEBIT',p.amount),(j,2,k,'CREDIT',p.amount);
            UPDATE bank_accounts SET balance=balance-p.amount WHERE id=p.source_account_id;
            UPDATE bank_accounts SET balance=balance+p.amount WHERE id=p.destination_account_id;
            UPDATE payments SET status='COMPLETED',completed_at=clock_timestamp(),updated_at=clock_timestamp(),version=version+1 WHERE id=p.id;
            END $$; COMMIT;"""
        assert c.sql(statement, check=False).returncode != 0, "Unauthorized balanced SQL posting succeeded"
        assert c.scalar(f"SELECT count(*) FROM ledger_journals WHERE payment_id='{pid}'") == "0"

    sender, recipient, pid, rid, key, body = reviewed()
    safe = {"id", "type", "sourceAccountId", "destinationAccountId", "amount", "currency", "status",
            "failureCode", "createdAt", "completedAt", "lifecycleStatus"}
    for actor in (sender, recipient):
        code, value, _ = c.request("GET", "/api/payments/" + pid, token=actor["token"])
        assert code == 200 and set(value) == safe and value["lifecycleStatus"] == "UNDER_REVIEW"
        assert c.request("GET", "/api/admin/fraud-reviews/" + rid, token=actor["token"])[0] == 403
    stranger = c.customer()
    assert c.request("GET", "/api/payments/" + pid, token=stranger["token"])[0] == 404
    assert c.request("GET", "/api/admin/audit-logs")[0] == 401
    assert c.request("POST", f"/api/admin/fraud-reviews/{rid}/approve", {"justification": "No authority"}, sender["token"])[0] == 403
    assert c.request("POST", "/api/payments/transfers", body, sender["token"], key)[1]["status"] == "PENDING"
    bypass(pid)
    approved, _ = decision(rid)
    assert approved["status"] == "APPROVED"
    c.terminal(sender, pid)
    assert c.balance(sender["account"]) == 0 and c.balance(recipient["account"]) == Decimal("1000.00")
    replay, header = decision(rid)
    assert replay["replayed"] and header.get("Idempotent-Replay") == "true"
    decision(rid, "reject", expected=409)
    decision(rid, reason="Changed evidence", expected=409)
    wire=c.scalar(f"SELECT convert_from(result_bytes,'UTF8') FROM risk.assessments WHERE payment_id='{pid}'",risk=True)
    c.consumed('securepay.fraud-assessments.v1','securepay-fraud-results-v1',c.publish('securepay.fraud-assessments.v1',pid,wire))
    assert c.scalar(f"SELECT count(*) FROM ledger_journals WHERE payment_id='{pid}'")=="1"
    creation_and_final(pid)
    note("real high-risk approval and original assessment redelivery after final decision, identical replay/conflicts, owner/admin authorization and balanced SQL gate")

    rejected_from, rejected_to, rejected_pid, rejected_review, _, _ = reviewed()
    result, _ = decision(rejected_review, "reject", "Phase8 private rejection rationale")
    assert result["paymentStatus"] == "REJECTED"
    bypass(rejected_pid)
    code, response, _ = c.request("GET", "/api/payments/" + rejected_pid, token=rejected_from["token"])
    assert code == 200 and set(response) == safe and response["lifecycleStatus"] == "UNSUCCESSFUL"
    assert "Phase8 private rejection rationale" not in json.dumps(response, default=str)
    assert c.balance(rejected_from["account"]) == Decimal("1000.00") and c.balance(rejected_to["account"]) == 0
    creation_and_final(rejected_pid)
    note("real high-risk rejection, no ledger posting and sensitive decision evidence excluded from customer API")

    second = c.customer()
    c.sql(f"UPDATE users SET role='ADMIN' WHERE id='{ident(second['id'])}'")
    creds = second["credentials"]
    code, login, _ = c.request("POST", "/api/auth/login", {k: creds[k] for k in ("email", "password")})
    assert code == 200
    second_token = login["accessToken"]
    c.sql(f"UPDATE users SET status='SUSPENDED' WHERE id='{ident(second['id'])}'")
    assert c.request("GET", "/api/admin/fraud-reviews", token=second_token)[0] == 401
    c.sql(f"UPDATE users SET status='ACTIVE' WHERE id='{ident(second['id'])}'")
    for same in (True, False):
        actor, target, concurrent_pid, concurrent_review, _, _ = reviewed()
        with ThreadPoolExecutor(max_workers=2) as pool:
            jobs = [pool.submit(c.request, "POST", f"/api/admin/fraud-reviews/{concurrent_review}/approve",
                {"justification": "Concurrent same evidence"}, c.admin_token),
                pool.submit(c.request, "POST", f"/api/admin/fraud-reviews/{concurrent_review}/{'approve' if same else 'reject'}",
                {"justification": "Concurrent same evidence"}, c.admin_token if same else second_token)]
            responses = [job.result(timeout=40) for job in jobs]
        assert sorted(row[0] for row in responses) == ([200, 200] if same else [200, 409])
        creation_and_final(concurrent_pid)
        final = c.scalar(f"SELECT status FROM fraud_reviews WHERE id='{concurrent_review}'")
        c.terminal(actor, concurrent_pid, "COMPLETED" if final == "APPROVED" else "REJECTED")
        assert c.scalar(f"SELECT count(*) FROM ledger_journals WHERE payment_id='{concurrent_pid}'") == ("1" if final == "APPROVED" else "0")
    note("simultaneous identical/conflicting administrator decisions and current database eligibility")

    # Genuine stale snapshots: two full-balance requests both score REVIEW_REQUIRED before either decision.
    stale_from, stale_to = c.pair("1000.00", "0.00")
    stale = [c.transfer(stale_from, stale_to, "1000.00")[0]["id"] for _ in range(2)]
    for value in stale:
        c.until(lambda value=value: c.scalar(f"SELECT count(*) FROM fraud_reviews WHERE payment_id='{ident(value)}'") == "1")
        assert c.scalar(f"SELECT sender_balance_snapshot FROM transfer_assessments WHERE payment_id='{ident(value)}'") == "1000.00"
        assert c.risk_result(value)["payload"]["outcome"] == "REVIEW_REQUIRED"
    for value in stale:
        review = c.scalar(f"SELECT id FROM fraud_reviews WHERE payment_id='{ident(value)}'")
        decision(review)
    c.terminal(stale_from, stale[0]); c.terminal(stale_from, stale[1], "REJECTED")
    assert c.scalar(f"SELECT failure_code FROM payments WHERE id='{ident(stale[1])}'") == "INSUFFICIENT_FUNDS"
    assert c.scalar(f"SELECT status FROM fraud_reviews WHERE payment_id='{ident(stale[1])}'") == "APPROVED"
    assert c.balance(stale_from["account"]) == 0 and c.balance(stale_to["account"]) == Decimal("1000.00")
    note("real high-risk stale balance snapshots and fresh insufficient-funds rejection after final approval")

    # Canonical creation/final audits and decisions resist privileged DML without trigger/DDL bypass.
    original = c.scalar(f"SELECT jsonb_agg(to_jsonb(l) ORDER BY recorded_at,id) FROM audit_logs l WHERE payment_id='{pid}'")
    for mutation in (f"UPDATE audit_logs SET justification='tamper' WHERE payment_id='{pid}'",
                     f"DELETE FROM audit_logs WHERE payment_id='{pid}'", "TRUNCATE audit_logs",
                     f"UPDATE fraud_reviews SET justification='tamper',version=version+1 WHERE id='{rid}'"):
        assert c.sql(mutation, check=False).returncode != 0
    assert c.scalar(f"SELECT jsonb_agg(to_jsonb(l) ORDER BY recorded_at,id) FROM audit_logs l WHERE payment_id='{pid}'") == original
    note("append-only audit and irreversible final review DML protection")

    # Start the real, unmodified 1/5/30/120-second retry schedule while other scenarios run.
    retry_from, _, retry_pid, retry_review, _, _ = reviewed()
    c.sql(f"""CREATE FUNCTION phase8_retry_fault() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
        IF NEW.payment_id='{retry_pid}' THEN RAISE EXCEPTION 'test unavailable' USING ERRCODE='08006'; END IF;
        RETURN NEW; END $$;
        CREATE TRIGGER phase8_retry_fault BEFORE INSERT ON ledger_journals FOR EACH ROW EXECUTE FUNCTION phase8_retry_fault();""")
    decision(retry_review, reason="Bounded retry evidence")
    assert c.scalar(f"SELECT status FROM fraud_reviews WHERE id='{retry_review}'") == "APPROVED"
    assert c.scalar(f"SELECT stage FROM fraud_review_executions WHERE review_id='{retry_review}'") == "READY"

    # Kill this harness's Spring child after the approval/audit and leased claim committed,
    # while its financial transaction is sleeping inside a test-only journal trigger.
    crash_from, crash_to, crash_pid, crash_review, crash_key, crash_body = reviewed()
    c.sql(f"""CREATE SEQUENCE phase8_crash_signal;
        CREATE FUNCTION phase8_crash_fault() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
          IF NEW.payment_id='{crash_pid}' THEN PERFORM nextval('phase8_crash_signal');PERFORM pg_sleep(8);END IF;
          RETURN NEW; END $$;
        CREATE TRIGGER phase8_crash_fault BEFORE INSERT ON ledger_journals FOR EACH ROW EXECUTE FUNCTION phase8_crash_fault();""")
    with ThreadPoolExecutor(max_workers=1) as pool:
        pending = pool.submit(c.request, "POST", f"/api/admin/fraud-reviews/{crash_review}/approve",
            {"justification": "Crash recovery evidence"}, c.admin_token)
        c.until(lambda: c.scalar("SELECT is_called FROM phase8_crash_signal") == "t", 20)
        old_token = c.scalar(f"SELECT lease_token FROM fraud_review_executions WHERE review_id='{crash_review}'")
        assert old_token and c.scalar(f"SELECT status FROM fraud_reviews WHERE id='{crash_review}'") == "APPROVED"
        c.kill_backend()
        try: pending.result(timeout=15)
        except (OSError, TimeoutError): pass
    c.no_post(crash_pid)
    assert c.balance(crash_from["account"]) == Decimal("1000.00") and c.balance(crash_to["account"]) == 0
    assert c.scalar(f"SELECT stage FROM fraud_review_executions WHERE review_id='{crash_review}'") == "RUNNING"
    # A short second-attempt window permits observation of the reclaimed token, not fabricated claims.
    c.sql(f"""CREATE OR REPLACE FUNCTION phase8_crash_fault() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
        IF NEW.payment_id='{crash_pid}' THEN PERFORM pg_sleep(6);END IF;RETURN NEW;END $$;""")
    c.start_backend(False)
    replay = c.request("POST", "/api/payments/transfers", crash_body, crash_from["token"], crash_key)
    assert replay[0] == 200 and replay[1]["status"] == "PENDING"
    c.until(lambda: c.scalar(f"SELECT count(*) FROM fraud_review_executions WHERE review_id='{crash_review}' AND stage='RUNNING' AND attempts=2 AND lease_token<>'{ident(old_token)}'") == "1", 45)
    # The old token cannot disposition reclaimed work; record no state change at all.
    assert c.scalar(f"WITH attempted AS (UPDATE fraud_review_executions SET last_error_code='POSTING_UNAVAILABLE' WHERE review_id='{crash_review}' AND stage='RUNNING' AND lease_token='{ident(old_token)}' RETURNING 1) SELECT count(*) FROM attempted") == "0"
    c.terminal(crash_from, crash_pid)
    assert c.scalar(f"SELECT attempts FROM fraud_review_executions WHERE review_id='{crash_review}'") == "2"
    assert c.balance(crash_from["account"]) == 0 and c.balance(crash_to["account"]) == Decimal("1000.00")
    creation_and_final(crash_pid)
    c.sql("DROP TRIGGER phase8_crash_fault ON ledger_journals;DROP FUNCTION phase8_crash_fault();DROP SEQUENCE phase8_crash_signal")
    c.start_backend(True)
    note("actual backend process crash, posting rollback, durable approval/audit/claim, lease expiry fencing and single recovery posting with admission disabled")

    c.until(lambda: c.scalar(f"SELECT stage FROM fraud_review_executions WHERE review_id='{retry_review}'") == "HELD", 210)
    assert c.scalar(f"SELECT attempts FROM fraud_review_executions WHERE review_id='{retry_review}'") == "5"
    assert c.scalar(f"SELECT last_error_code FROM fraud_review_executions WHERE review_id='{retry_review}'") == "RETRY_EXHAUSTED"
    c.sql("DROP TRIGGER phase8_retry_fault ON ledger_journals;DROP FUNCTION phase8_retry_fault()")
    result, _ = decision(retry_review, reason="Bounded retry evidence")
    assert result["replayed"] and result["paymentStatus"] == "PENDING"
    c.no_post(retry_pid); bypass(retry_pid)
    assert c.scalar(f"SELECT attempts FROM fraud_review_executions WHERE review_id='{retry_review}'") == "5"
    note("real bounded retry/backoff exhaustion, immutable HELD intent and no bypass through authenticated replay or direct balanced posting")

    # Real-model queue rows for browser pagination, not fake review/assessment seed data.
    queued_from, queued_to = c.pair("1000.00", "0.00")
    queued = [c.transfer(queued_from, queued_to, "1000.00")[0]["id"] for _ in range(21)]
    c.until(lambda: c.scalar("SELECT count(*) FROM fraud_reviews WHERE payment_id IN (" + ",".join("'" + ident(value) + "'" for value in queued) + ")") == "21")
    return {"secondAdminEmail": creds["email"], "secondAdminPassword": creds["password"], "queuePaymentIds": queued}


def verify_model_evidence(scalar):
    """Cross-database comparison of first persisted risk results with unchanged backend evidence."""
    backend = json.loads(scalar("SELECT json_agg(json_build_object('payment',payment_id,'event',result_event_id,'hash',encode(result_hash,'hex'),'outcome',outcome,'model',result_model_version)) FROM transfer_assessments"))
    risk = json.loads(scalar("SELECT json_agg(json_build_object('payment',payment_id,'hash',encode(sha256(result_bytes),'hex'))) FROM risk.assessments", risk=True))
    by_payment = {row["payment"]: row for row in risk}
    assert len(backend) == len(by_payment)
    for row in backend:
        assert row["hash"] == by_payment[row["payment"]]["hash"] and row["event"] and row["model"] == "1.0.0"

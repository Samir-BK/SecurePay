package com.securepay.integration;

import java.util.LinkedHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;

/** Independent SQL reconciliation of durable financial state; no repair or mutation. */
final class EventDrivenIntegrityAssertions {
    private EventDrivenIntegrityAssertions() {}
    static void verify(JdbcTemplate jdbc) {
        var checks=new LinkedHashMap<String,String>();
        checks.put("liability balances","""
            SELECT count(*) FROM bank_accounts b WHERE b.balance<0 OR b.currency<>'EUR' OR b.balance<>(
              SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0)
              FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id WHERE a.bank_account_id=b.id)
            """);
        checks.put("system asset and funding reconciliation","""
            SELECT CASE WHEN
              (SELECT coalesce(sum(balance),0) FROM bank_accounts)=
              (SELECT coalesce(sum(amount),0) FROM payments WHERE type='SIMULATED_FUNDING' AND status='COMPLETED')
              AND (SELECT coalesce(sum(CASE WHEN e.side='DEBIT' THEN e.amount ELSE -e.amount END),0)
                 FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id WHERE a.code='SIMULATED_CLEARING_EUR')=
              (SELECT coalesce(sum(balance),0) FROM bank_accounts) THEN 0 ELSE 1 END
            """);
        checks.put("unique matched payment posting","""
            SELECT count(*) FROM payments p WHERE (SELECT count(*) FROM ledger_journals j WHERE j.payment_id=p.id)<>
                CASE WHEN p.status='COMPLETED' THEN 1 ELSE 0 END
            """);
        checks.put("balanced exact journal lines","""
            SELECT count(*) FROM (SELECT j.id FROM ledger_journals j JOIN payments p ON p.id=j.payment_id
                LEFT JOIN ledger_entries e ON e.journal_id=j.id GROUP BY j.id,p.amount
                HAVING count(e.id)<>2 OR coalesce(sum(e.amount) FILTER(WHERE e.side='DEBIT'),0)<>p.amount
                    OR coalesce(sum(e.amount) FILTER(WHERE e.side='CREDIT'),0)<>p.amount) bad
            """);
        checks.put("correct debit and credit accounts","""
            SELECT count(*) FROM ledger_entries e JOIN ledger_journals j ON j.id=e.journal_id JOIN payments p ON p.id=j.payment_id
                JOIN ledger_accounts a ON a.id=e.ledger_account_id
            WHERE (e.side='CREDIT' AND a.bank_account_id IS DISTINCT FROM p.destination_account_id)
              OR (e.side='DEBIT' AND p.type='TRANSFER' AND a.bank_account_id IS DISTINCT FROM p.source_account_id)
              OR (e.side='DEBIT' AND p.type='SIMULATED_FUNDING' AND a.code<>'SIMULATED_CLEARING_EUR')
              OR e.amount<>p.amount OR a.currency<>'EUR'
            """);
        checks.put("one terminal event per terminal payment","""
            SELECT count(*) FROM payments p WHERE (SELECT count(*) FROM outbox_events o WHERE o.payment_id=p.id
                AND o.event_type IN ('PaymentCompleted.v1','PaymentRejected.v1'))<>CASE WHEN p.status='PENDING' THEN 0 ELSE 1 END
            """);
        checks.put("terminal event payload consistency","""
            SELECT count(*) FROM outbox_events o JOIN payments p ON p.id=o.payment_id WHERE o.event_type<>'PaymentRequested.v2'
              AND (o.aggregate_version<>p.version OR o.payload->>'paymentId' IS DISTINCT FROM p.id::text
                OR o.payload->>'status' IS DISTINCT FROM p.status OR (o.payload->>'amount')::numeric IS DISTINCT FROM p.amount
                OR o.payload->>'currency' IS DISTINCT FROM p.currency OR o.payload->>'type' IS DISTINCT FROM p.type
                OR o.payload->>'sourceAccountId' IS DISTINCT FROM p.source_account_id::text
                OR o.payload->>'destinationAccountId' IS DISTINCT FROM p.destination_account_id::text
                OR o.payload->>'failureCode' IS DISTINCT FROM p.failure_code
                OR o.event_type<>CASE WHEN p.status='COMPLETED' THEN 'PaymentCompleted.v1' ELSE 'PaymentRejected.v1' END)
            """);
        checks.put("atomic async acceptance and request identity","""
            SELECT count(*) FROM payments p LEFT JOIN transfer_workflows w ON w.payment_id=p.id
                LEFT JOIN transfer_assessments a ON a.id=w.current_assessment_id
            WHERE p.type='TRANSFER' AND (w.payment_id IS NULL OR a.payment_id IS DISTINCT FROM p.id OR
                (SELECT count(*) FROM outbox_events o WHERE o.payment_id=p.id AND o.event_type='PaymentRequested.v2'
                   AND o.assessment_id=a.id AND o.id=a.request_event_id)<>1)
            """);
        checks.put("request financial snapshot consistency","""
            SELECT count(*) FROM outbox_events o JOIN payments p ON p.id=o.payment_id
                JOIN transfer_assessments a ON a.id=o.assessment_id WHERE o.event_type='PaymentRequested.v2' AND (
                  (o.payload->>'amount')::numeric IS DISTINCT FROM p.amount OR o.payload->>'currency' IS DISTINCT FROM p.currency
                  OR o.payload->>'sourceAccountId' IS DISTINCT FROM p.source_account_id::text
                  OR o.payload->>'destinationAccountId' IS DISTINCT FROM p.destination_account_id::text
                  OR o.payload->>'requestFingerprint' IS DISTINCT FROM encode(p.request_hash,'hex')
                  OR (o.payload->>'acceptedPaymentVersion')::bigint IS DISTINCT FROM a.accepted_payment_version
                  OR o.aggregate_version<>a.accepted_payment_version OR o.payload->>'assessmentId' IS DISTINCT FROM a.id::text)
            """);
        checks.put("fraud-gated terminal transfers","""
            SELECT count(*) FROM payments p WHERE p.type='TRANSFER' AND p.status<>'PENDING' AND NOT EXISTS(
                SELECT 1 FROM transfer_workflows w JOIN transfer_assessments a ON a.id=w.current_assessment_id
                JOIN fraud_result_bindings b ON b.assessment_id=a.id AND b.event_id=a.result_event_id AND b.body_hash=a.result_hash
                JOIN consumer_inbox i ON i.consumer_name=b.consumer_name AND i.event_id=b.event_id AND i.body_hash=b.body_hash
                JOIN fraud_policies policy ON policy.policy_version=a.policy_version
                WHERE w.payment_id=p.id AND a.outcome='LOW_RISK' AND a.risk_score<policy.low_risk_threshold
                  AND a.consumed_at IS NOT NULL AND a.consumed_at<=a.deadline AND i.outcome='APPLIED'
                  AND w.stage=p.status)
              AND NOT EXISTS(
                SELECT 1 FROM transfer_workflows w JOIN transfer_assessments a ON a.id=w.current_assessment_id
                JOIN fraud_reviews r ON r.payment_id=p.id AND r.assessment_id=a.id
                JOIN fraud_review_executions e ON e.review_id=r.id AND e.payment_id=p.id
                JOIN audit_logs l ON l.id=e.audit_id JOIN fraud_result_bindings b ON b.assessment_id=a.id
                JOIN consumer_inbox i ON i.consumer_name=b.consumer_name AND i.event_id=b.event_id
                JOIN fraud_policies policy ON policy.policy_version=a.policy_version
                WHERE w.payment_id=p.id AND w.stage=p.status AND w.applied_assessment_id=a.id
                  AND a.outcome='REVIEW_REQUIRED' AND a.consumed_at IS NULL
                  AND b.event_id=a.result_event_id AND b.body_hash=a.result_hash AND i.body_hash=a.result_hash AND i.outcome='RECORDED'
                  AND e.decision=r.status AND e.stage='DONE' AND e.applied_at IS NOT NULL AND e.applied_at>=r.decided_at
                  AND l.review_id=r.id AND l.payment_id=p.id AND l.assessment_id=a.id AND l.source_event_id=a.result_event_id
                  AND l.actor_id=r.reviewer_id AND l.actor_type='USER' AND l.actor_role='ADMIN'
                  AND l.previous_status='PENDING' AND l.new_status=r.status AND l.justification=r.justification
                  AND ((r.status='REJECTED' AND l.action='REVIEW_REJECTED' AND p.status='REJECTED' AND p.failure_code='FRAUD_REVIEW_REJECTED')
                    OR (r.status='APPROVED' AND l.action='REVIEW_APPROVED' AND a.request_schema_version=2
                        AND p.amount<=a.sender_balance_snapshot AND a.result_threshold=policy.low_risk_threshold
                        AND a.received_at<=a.deadline AND e.applied_at<=a.deadline
                        AND (p.status='COMPLETED' OR (p.status='REJECTED' AND p.failure_code IN ('OWNER_NOT_ELIGIBLE','ACCOUNT_NOT_ACTIVE','INSUFFICIENT_FUNDS','BALANCE_OVERFLOW'))))))
            """);
        checks.put("terminal causation","""
            SELECT count(*) FROM outbox_events o JOIN payments p ON p.id=o.payment_id
                JOIN transfer_workflows w ON w.payment_id=p.id JOIN transfer_assessments a ON a.id=w.current_assessment_id
            WHERE o.event_type<>'PaymentRequested.v2' AND o.transport_envelope->>'causationId' IS DISTINCT FROM a.result_event_id::text
            """);
        checks.put("immutable bytes and typed routing","""
            SELECT count(*) FROM outbox_events WHERE transport_sha256<>sha256(transport_bytes)
                OR convert_from(transport_bytes,'UTF8')::jsonb<>transport_envelope OR transport_topic<>
                CASE WHEN event_type='PaymentRequested.v2' THEN 'securepay.payment-requests.v1' ELSE 'securepay.payment-events.v1' END
            """);
        checks.put("contiguous payment streams","""
            SELECT count(*) FROM (SELECT event_sequence,row_number() OVER(PARTITION BY payment_id ORDER BY event_sequence) AS expected
                FROM outbox_events) o WHERE event_sequence<>expected
            """);
        checks.put("no unfinished or unsupported inbox effects","""
            SELECT count(*) FROM consumer_inbox i WHERE outcome='PROCESSING' OR processed_at IS NULL
                OR (outcome='APPLIED' AND NOT EXISTS(SELECT 1 FROM payments p WHERE p.id=i.payment_id AND p.status<>'PENDING'))
                OR (outcome='DEFERRED' AND NOT EXISTS(SELECT 1 FROM consumer_retry_tasks t
                    WHERE t.consumer_name=i.consumer_name AND t.event_id=i.event_id AND t.stage<>'DONE' AND sha256(t.transport_bytes)=i.body_hash))
            """);
        checks.put("funding remains outside fraud workflows","""
            SELECT count(*) FROM payments p WHERE p.type='SIMULATED_FUNDING' AND
                (EXISTS(SELECT 1 FROM transfer_workflows w WHERE w.payment_id=p.id)
                OR EXISTS(SELECT 1 FROM outbox_events o WHERE o.payment_id=p.id AND o.event_type='PaymentRequested.v2'))
            """);
        checks.put("accepted review discovery","""
            SELECT count(*) FROM transfer_assessments a JOIN fraud_result_bindings b ON b.assessment_id=a.id
                JOIN consumer_inbox i ON i.consumer_name=b.consumer_name AND i.event_id=b.event_id
            WHERE a.outcome='REVIEW_REQUIRED' AND i.outcome='RECORDED'
              AND NOT EXISTS(SELECT 1 FROM fraud_reviews r WHERE r.payment_id=a.payment_id AND r.assessment_id=a.id)
            """);
        checks.put("canonical review audit cardinality","""
            SELECT count(*) FROM fraud_reviews r WHERE
              (SELECT count(*) FROM audit_logs l WHERE l.review_id=r.id AND l.action IN ('REVIEW_CREATED','REVIEW_BACKFILLED'))<>1
              OR (SELECT count(*) FROM audit_logs l WHERE l.review_id=r.id AND l.action IN ('REVIEW_APPROVED','REVIEW_REJECTED'))<>
                CASE WHEN r.status='PENDING' THEN 0 ELSE 1 END
            """);
        checks.put("final review audit identity","""
            SELECT count(*) FROM fraud_reviews r JOIN transfer_assessments a ON a.id=r.assessment_id
            WHERE r.status<>'PENDING' AND NOT EXISTS(SELECT 1 FROM audit_logs l WHERE l.review_id=r.id
              AND l.payment_id=r.payment_id AND l.assessment_id=a.id AND l.source_event_id=a.result_event_id
              AND l.new_status=r.status AND l.previous_status='PENDING' AND l.actor_type='USER' AND l.actor_role='ADMIN'
              AND l.actor_id=r.reviewer_id AND l.justification=r.justification
              AND l.action=CASE r.status WHEN 'APPROVED' THEN 'REVIEW_APPROVED' ELSE 'REVIEW_REJECTED' END)
            """);
        checks.put("review execution canonical binding","""
            SELECT count(*) FROM fraud_review_executions e JOIN fraud_reviews r ON r.id=e.review_id
              JOIN audit_logs l ON l.id=e.audit_id WHERE e.payment_id<>r.payment_id OR e.decision<>r.status
              OR l.review_id<>r.id OR l.payment_id<>r.payment_id OR l.new_status<>r.status
              OR l.actor_id IS DISTINCT FROM r.reviewer_id OR l.justification IS DISTINCT FROM r.justification
            """);
        checks.put("review execution terminal correspondence","""
            SELECT count(*) FROM fraud_review_executions e JOIN payments p ON p.id=e.payment_id WHERE
              (e.stage='DONE') IS DISTINCT FROM (p.status<>'PENDING')
              OR (e.stage='DONE' AND e.applied_at IS NULL) OR (p.status='PENDING' AND e.applied_at IS NOT NULL)
            """);
        checks.put("pending reviews cannot post","""
            SELECT count(*) FROM fraud_reviews r JOIN payments p ON p.id=r.payment_id WHERE r.status='PENDING'
              AND (p.status<>'PENDING' OR EXISTS(SELECT 1 FROM ledger_journals j WHERE j.payment_id=p.id)
                OR EXISTS(SELECT 1 FROM fraud_review_executions e WHERE e.review_id=r.id))
            """);
        checks.put("review preserves original ML evidence","""
            SELECT count(*) FROM fraud_reviews r JOIN transfer_assessments a ON a.id=r.assessment_id
              LEFT JOIN fraud_result_bindings b ON b.assessment_id=a.id
              LEFT JOIN consumer_inbox i ON i.consumer_name=b.consumer_name AND i.event_id=b.event_id
            WHERE a.payment_id<>r.payment_id OR a.outcome IS DISTINCT FROM 'REVIEW_REQUIRED' OR a.consumed_at IS NOT NULL
              OR b.event_id IS DISTINCT FROM a.result_event_id OR b.body_hash IS DISTINCT FROM a.result_hash
              OR i.outcome IS DISTINCT FROM 'RECORDED' OR i.body_hash IS DISTINCT FROM a.result_hash
            """);
        checks.put("review execution lease and retry bounds","""
            SELECT count(*) FROM fraud_review_executions WHERE attempts NOT BETWEEN 0 AND 5
              OR (stage='RUNNING') IS DISTINCT FROM (lease_token IS NOT NULL AND lease_until IS NOT NULL)
              OR (stage<>'RUNNING' AND (lease_token IS NOT NULL OR lease_until IS NOT NULL))
            """);
        checks.forEach((name,sql) -> assertThat(jdbc.queryForObject(sql,Long.class)).as(name+" mismatches").isZero());
    }
}

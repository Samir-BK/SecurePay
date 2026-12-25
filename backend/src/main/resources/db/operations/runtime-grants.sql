-- Management command substitutes a validated, quoted runtime role. Public schema only.
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO ${runtime};
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM ${runtime};
-- Table REVOKE does not remove existing column grants. Clear those before the allowlist.
DO $$
DECLARE item RECORD;
BEGIN
    FOR item IN SELECT format('%I.%I',n.nspname,c.relname) AS table_name,
            string_agg(format('%I',a.attname),',' ORDER BY a.attnum) AS columns
        FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
        JOIN pg_attribute a ON a.attrelid=c.oid
        WHERE n.nspname='public' AND c.relkind='r' AND a.attnum>0 AND NOT a.attisdropped
        GROUP BY n.nspname,c.relname
    LOOP
        EXECUTE format('REVOKE SELECT (%1$s), INSERT (%1$s), UPDATE (%1$s), REFERENCES (%1$s) ON TABLE %2$s FROM %3$s',
            item.columns,item.table_name,'${runtime}');
    END LOOP;
END $$;
GRANT SELECT ON users,bank_accounts,ledger_accounts,ledger_journals,ledger_entries,
    payments,outbox_events,payment_event_streams,message_quarantine,transfer_workflows,
    transfer_assessments,consumer_inbox,fraud_result_bindings,consumer_retry_tasks,
    event_redrive_audit,fraud_reviews,audit_logs,fraud_review_executions,
    auth_sessions,auth_refresh_tokens,fraud_policies,transfer_execution_control TO ${runtime};
REVOKE ALL ON flyway_schema_history,administrator_provisioning_audit FROM ${runtime};
GRANT INSERT ON users,bank_accounts,ledger_accounts,ledger_journals,ledger_entries,
    payments,outbox_events,payment_event_streams,message_quarantine,transfer_workflows,
    transfer_assessments,consumer_inbox,fraud_result_bindings,consumer_retry_tasks,
    event_redrive_audit,fraud_reviews,audit_logs,fraud_review_executions,
    auth_sessions,auth_refresh_tokens TO ${runtime};
GRANT UPDATE ON payments,outbox_events,payment_event_streams,message_quarantine,
    transfer_workflows,transfer_assessments,consumer_inbox,fraud_result_bindings,
    consumer_retry_tasks,fraud_reviews,fraud_review_executions,auth_sessions,auth_refresh_tokens TO ${runtime};
-- Column privileges support SELECT FOR SHARE/UPDATE without granting identity/policy edits.
GRANT UPDATE(updated_at) ON users TO ${runtime};
GRANT UPDATE(balance,version,updated_at) ON bank_accounts TO ${runtime};
GRANT UPDATE(created_at) ON ledger_accounts TO ${runtime};
GRANT UPDATE(id) ON ledger_journals TO ${runtime};
GRANT UPDATE(version) ON fraud_policies TO ${runtime};
ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;
REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA public FROM PUBLIC;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO ${runtime};
-- No DELETE/TRUNCATE/TRIGGER/DDL or schema ownership. Existing immutable triggers remain active.

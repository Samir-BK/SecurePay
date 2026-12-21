package com.securepay.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
class FraudReviewMigrationIntegrationTest {
    @Container static final PostgreSQLContainer postgres=new PostgreSQLContainer("postgres:17");
    private record Fixture(DriverManagerDataSource ds,JdbcTemplate jdbc,UUID payment,UUID assessment,UUID event) {}
    private Fixture before(boolean legacy,boolean accepted) {
        var admin=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
        String schema="review_"+UUID.randomUUID().toString().replace("-","");new JdbcTemplate(admin).execute("CREATE SCHEMA "+schema);
        var ds=new DriverManagerDataSource(postgres.getJdbcUrl()+(postgres.getJdbcUrl().contains("?") ? "&" : "?")+"currentSchema="+schema,postgres.getUsername(),postgres.getPassword());
        Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).target(legacy ? "7" : "8").load().migrate();
        var jdbc=new JdbcTemplate(ds);UUID actor=UUID.randomUUID(),source=UUID.randomUUID(),destination=UUID.randomUUID(),payment=UUID.randomUUID(),event=UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,first_name,last_name,email,password_hash) VALUES (?,'Legacy','Review','legacy@example.test','test-only')",actor);
        jdbc.update("INSERT INTO bank_accounts(id,user_id,account_number) VALUES (?,?,'11111111111111111111'),(?,?,'22222222222222222222')",source,actor,destination,actor);
        jdbc.update("INSERT INTO fraud_policies(policy_version,model_version,model_digest,low_risk_threshold,approved_at,enabled) VALUES ('legacy','test-only',?,0.5,clock_timestamp(),true)",new byte[32]);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        tx.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO payments(id,initiated_by,type,source_account_id,destination_account_id,amount,idempotency_key,request_hash) VALUES (?,?,'TRANSFER',?,?,1,'legacy',?)",payment,actor,source,destination,new byte[32]);
            jdbc.queryForObject("SELECT prepare_transfer_workflow(?,'legacy',300000)",UUID.class,payment);
        });
        UUID assessment=jdbc.queryForObject("SELECT id FROM transfer_assessments",UUID.class);
        tx.executeWithoutResult(status -> {
            if (accepted) {
                jdbc.update("INSERT INTO consumer_inbox(consumer_name,event_id,body_hash,payment_id,source_topic,source_partition,source_offset,outcome,processed_at) VALUES ('securepay-fraud-results-v1',?,?,?,'securepay.fraud-assessments.v1',0,0,'RECORDED',clock_timestamp())",event,new byte[32],payment);
                jdbc.update("INSERT INTO fraud_result_bindings(assessment_id,consumer_name,event_id,body_hash) VALUES (?,'securepay-fraud-results-v1',?,?)",assessment,event,new byte[32]);
            }
            jdbc.update("UPDATE transfer_assessments SET result_event_id=?,result_hash=?,outcome='REVIEW_REQUIRED',risk_score=0.9,result_model_version='test-only',result_model_digest=?,received_at=clock_timestamp() WHERE id=?",event,new byte[32],new byte[32],assessment);
            jdbc.update("UPDATE transfer_workflows SET stage='REVIEW_REQUIRED',version=version+1 WHERE payment_id=?",payment);
        });
        return new Fixture(ds,jdbc,payment,assessment,event);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void backfillIsDeterministicPendingOnlyAndPreservesLegacyEvidence(boolean legacy) {
        var f=before(legacy,true);var jdbc=f.jdbc();
        var original=jdbc.queryForMap("SELECT id,result_event_id,result_hash,risk_score,received_at,outcome,model_digest FROM transfer_assessments");
        byte[] originalBytes=jdbc.queryForObject("SELECT transport_bytes FROM outbox_events",byte[].class);
        Instant started=jdbc.queryForObject("SELECT clock_timestamp()",java.sql.Timestamp.class).toInstant();
        var migration=Flyway.configure().dataSource(f.ds()).load();migration.migrate();migration.validate();
        var review=jdbc.queryForMap("SELECT * FROM fraud_reviews");
        assertThat(review.get("id")).isEqualTo(f.assessment());assertThat(review.get("payment_id")).isEqualTo(f.payment());
        assertThat(review.get("status")).isEqualTo("PENDING");assertThat(review.get("origin")).isEqualTo("BACKFILL");
        assertThat(review.get("reviewer_id")).isNull();assertThat(review.get("justification")).isNull();assertThat(review.get("decided_at")).isNull();
        assertThat(((java.sql.Timestamp)review.get("created_at")).toInstant()).isAfterOrEqualTo(started);
        var audit=jdbc.queryForMap("SELECT * FROM audit_logs");assertThat(audit.get("action")).isEqualTo("REVIEW_BACKFILLED");
        assertThat(audit.get("actor_type")).isEqualTo("MIGRATION");assertThat(audit.get("actor_id")).isNull();assertThat(audit.get("source_event_id")).isEqualTo(f.event());
        assertThat(jdbc.queryForObject("SELECT transport_bytes FROM outbox_events",byte[].class)).isEqualTo(originalBytes);
        var after=jdbc.queryForMap("SELECT id,result_event_id,result_hash,risk_score,received_at,outcome,model_digest FROM transfer_assessments");
        for (String column:original.keySet()) {
            if (original.get(column) instanceof byte[] bytes) assertThat((byte[])after.get(column)).isEqualTo(bytes);
            else assertThat(after.get(column)).isEqualTo(original.get(column));
        }
        assertThat(jdbc.queryForObject("SELECT request_schema_version FROM transfer_assessments",Integer.class)).isEqualTo(legacy ? 1 : 2);
        assertThat(jdbc.queryForObject("SELECT status FROM payments",String.class)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_journals",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT mode FROM transfer_execution_control",String.class)).isEqualTo("SYNCHRONOUS");
        assertThat(migration.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fraud_reviews",Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs",Long.class)).isEqualTo(1);
    }
    @Test void inconsistentExistingReviewQueueFailsMigrationWithoutPartialSchemaOrInventedHistory() {
        var f=before(false,false);byte[] original=f.jdbc().queryForObject("SELECT transport_bytes FROM outbox_events",byte[].class);
        assertThrows(FlywayException.class,() -> Flyway.configure().dataSource(f.ds()).load().migrate());
        assertThat(f.jdbc().queryForObject("SELECT to_regclass('fraud_reviews')::text",String.class)).isNull();
        assertThat(f.jdbc().queryForObject("SELECT to_regclass('audit_logs')::text",String.class)).isNull();
        assertThat(f.jdbc().queryForObject("SELECT transport_bytes FROM outbox_events",byte[].class)).isEqualTo(original);
        assertThat(f.jdbc().queryForObject("SELECT status FROM payments",String.class)).isEqualTo("PENDING");
        assertThat(Flyway.configure().dataSource(f.ds()).target("8").load().info().current().getVersion().getVersion()).isEqualTo("8");
    }
    @Test void v10NeverEnqueuesHistoricalMetadataOnlyApprovalsOrRewritesTheirAudit() {
        var f=before(false,true);var jdbc=f.jdbc();
        Flyway.configure().dataSource(f.ds()).target("9").load().migrate();
        UUID actor=jdbc.queryForObject("SELECT initiated_by FROM payments",UUID.class);
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?",actor);
        jdbc.update("UPDATE fraud_reviews SET status='APPROVED',reviewer_id=?,justification='Historical metadata only',version=version+1",actor);
        var identity=jdbc.queryForList("SELECT id,action,justification FROM audit_logs ORDER BY recorded_at,id");
        byte[] before=jdbc.queryForObject("SELECT transport_bytes FROM outbox_events",byte[].class);
        Flyway.configure().dataSource(f.ds()).load().migrate();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fraud_review_executions",Long.class)).isZero();
        assertThat(jdbc.queryForList("SELECT id,action,justification FROM audit_logs ORDER BY recorded_at,id")).isEqualTo(identity);
        assertThat(jdbc.queryForObject("SELECT transport_bytes FROM outbox_events",byte[].class)).isEqualTo(before);
        new TransactionTemplate(new DataSourceTransactionManager(f.ds())).executeWithoutResult(tx ->
            assertThat(jdbc.queryForObject("SELECT consume_transfer_assessment(?)",Boolean.class,f.payment())).isFalse());
        assertThat(jdbc.queryForObject("SELECT status FROM payments",String.class)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_journals",Long.class)).isZero();
    }

}

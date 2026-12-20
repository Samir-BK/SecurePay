package com.securepay.integration;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
class AssessmentContractUpgradeIntegrationTest {
    @Container static final PostgreSQLContainer postgres=new PostgreSQLContainer("postgres:17");
    @Test void upgradePreservesLegacyRequestIdentityAndBytesWithoutInventingBalances() {
        var ds=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
        Flyway.configure().dataSource(ds).target("7").load().migrate();
        var jdbc=new JdbcTemplate(ds);
        UUID actor=UUID.randomUUID(),source=UUID.randomUUID(),destination=UUID.randomUUID(),payment=UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,first_name,last_name,email,password_hash) VALUES (?,'Legacy','Test','legacy@example.test','test-only')",actor);
        jdbc.update("INSERT INTO bank_accounts(id,user_id,account_number) VALUES (?,?,'11111111111111111111'),(?,?,'22222222222222222222')",source,actor,destination,actor);
        jdbc.update("INSERT INTO fraud_policies(policy_version,model_version,model_digest,low_risk_threshold,approved_at,enabled) VALUES ('legacy','test-only',?,0.25,clock_timestamp(),true)",new byte[32]);
        new TransactionTemplate(new DataSourceTransactionManager(ds)).executeWithoutResult(tx -> {
            jdbc.update("INSERT INTO payments(id,initiated_by,type,source_account_id,destination_account_id,amount,idempotency_key,request_hash) VALUES (?,?,'TRANSFER',?,?,1,'legacy',?)",payment,actor,source,destination,new byte[32]);
            jdbc.queryForObject("SELECT prepare_transfer_workflow(?,'legacy',300000)",UUID.class,payment);
        });
        UUID event=jdbc.queryForObject("SELECT id FROM outbox_events",UUID.class);
        byte[] bytes=jdbc.queryForObject("SELECT transport_bytes FROM outbox_events",byte[].class);
        Flyway.configure().dataSource(ds).load().migrate();
        assertThat(jdbc.queryForObject("SELECT id FROM outbox_events",UUID.class)).isEqualTo(event);
        assertThat(jdbc.queryForObject("SELECT transport_bytes FROM outbox_events",byte[].class)).isEqualTo(bytes);
        assertThat(jdbc.queryForObject("SELECT event_type FROM outbox_events",String.class)).isEqualTo("PaymentRequested.v1");
        assertThat(jdbc.queryForObject("SELECT sender_balance_snapshot IS NULL AND recipient_balance_snapshot IS NULL AND request_schema_version=1 FROM transfer_assessments",Boolean.class)).isTrue();
        jdbc.update("UPDATE transfer_assessments SET result_event_id=?,result_hash=?,outcome='LOW_RISK',risk_score=0.1,result_model_version='test-only',result_model_digest=?,received_at=clock_timestamp()",UUID.randomUUID(),new byte[32],new byte[32]);
        assertThat(jdbc.queryForObject("SELECT valid_transfer_assessment(?,true)",Boolean.class,payment)).isFalse();
        new TransactionTemplate(new DataSourceTransactionManager(ds)).executeWithoutResult(tx ->
            assertThat(jdbc.queryForObject("SELECT consume_transfer_assessment(?)",Boolean.class,payment)).isFalse());
        assertThat(jdbc.queryForObject("SELECT mode FROM transfer_execution_control",String.class)).isEqualTo("SYNCHRONOUS");
    }
}

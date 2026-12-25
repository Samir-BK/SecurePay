package com.securepay.integration;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.UUID;
import java.util.Map;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import com.securepay.service.ManagementCommands;
import com.securepay.config.DeploymentSecurityConfig;

class RuntimePermissionsIntegrationTest extends AbstractIntegrationTest {
    @Autowired JdbcTemplate owner;
    private void denied(Connection db, String sql) throws Exception {
        SQLException failure=assertThrows(SQLException.class,()->{try(var query=db.createStatement()){query.execute(sql);}});
        assertTrue(java.util.Set.of("42501","23514").contains(failure.getSQLState()));
    }
    private void execute(Connection db,String sql,Object...parameters) throws Exception {
        try(var query=db.prepareStatement(sql)) { for(int i=0;i<parameters.length;i++) query.setObject(i+1,parameters[i]);query.execute(); }
    }
    @Test void restrictedRuntimeCanPostButCannotProvisionEditEvidenceOrBypassFraud() throws Exception {
        String role="runtime_"+UUID.randomUUID().toString().replace("-","");
        String password=UUID.randomUUID().toString();
        owner.execute("CREATE ROLE \""+role+"\" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '"+password+"'");
        try(var admin=DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword())) {
            assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateRuntimeRole(admin));
            ManagementCommands.applyRuntimeGrants(admin,role);
        }
        String email=UUID.randomUUID()+"@example.test";
        Map<String,String> environment=Map.of("DB_HOST",postgres.getHost(),"DB_PORT",postgres.getFirstMappedPort().toString(),
                "DB_NAME",postgres.getDatabaseName(),"DB_USERNAME",role,"DB_MIGRATION_USERNAME",postgres.getUsername(),"DB_MIGRATION_PASSWORD",postgres.getPassword());
        String input="{\"firstName\":\"Ops\",\"lastName\":\"Admin\",\"email\":\""+email+"\",\"password\":\"Isolated-only-password!\",\"reason\":\"Disposable controlled provisioning\"}";
        assertEquals(0,ManagementCommands.run("provision-admin",environment,new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8))));
        UUID actor=owner.queryForObject("SELECT id FROM users WHERE email=?",UUID.class,email);
        assertEquals(1,owner.queryForObject("SELECT count(*) FROM administrator_provisioning_audit WHERE user_id=?",Integer.class,actor));
        assertEquals(1,ManagementCommands.run("provision-admin",environment,new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8))));
        assertEquals(1,owner.queryForObject("SELECT count(*) FROM administrator_provisioning_audit WHERE user_id=?",Integer.class,actor));
        try(var runtime=DriverManager.getConnection(postgres.getJdbcUrl(),role,password)) {
            DeploymentSecurityConfig.validateRuntimeRole(runtime);
            denied(runtime,"CREATE TABLE public.not_allowed(id int)");
            denied(runtime,"ALTER TABLE payments DISABLE TRIGGER ALL");
            denied(runtime,"TRUNCATE audit_logs");
            denied(runtime,"UPDATE users SET role='ADMIN'");
            denied(runtime,"UPDATE transfer_execution_control SET mode='ASYNCHRONOUS'");
            denied(runtime,"UPDATE administrator_provisioning_audit SET reason='rewritten history'");
            denied(runtime,"INSERT INTO users(first_name,last_name,email,password_hash,role) VALUES ('Bad','Role','bad@example.test','unused','ADMIN')");
            UUID customer=UUID.randomUUID(),account=UUID.randomUUID(),liability=UUID.randomUUID(),payment=UUID.randomUUID(),journal=UUID.randomUUID();
            execute(runtime,"INSERT INTO users(id,first_name,last_name,email,password_hash) VALUES (?,'Customer','Test',?,'unused')",customer,customer+"@example.test");
            execute(runtime,"INSERT INTO bank_accounts(id,user_id,account_number) VALUES (?,?,'87654321098765432109')",account,customer);
            execute(runtime,"INSERT INTO ledger_accounts(id,code,bank_account_id,kind) VALUES (?,?,?,'CUSTOMER_LIABILITY')",liability,"CUSTOMER_"+account,account);
            runtime.setAutoCommit(false);
            execute(runtime,"SELECT id FROM users WHERE id IN (?,?) ORDER BY id FOR SHARE",actor,customer);
            execute(runtime,"SELECT id FROM bank_accounts WHERE id=? FOR UPDATE",account);
            execute(runtime,"INSERT INTO payments(id,initiated_by,type,destination_account_id,amount,idempotency_key,request_hash) VALUES (?,?,'SIMULATED_FUNDING',?,12.34,?,?)",payment,actor,account,UUID.randomUUID().toString(),new byte[32]);
            execute(runtime,"INSERT INTO ledger_journals(id,payment_id) VALUES (?,?)",journal,payment);
            execute(runtime,"INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount) SELECT ?,1,id,'DEBIT',12.34 FROM ledger_accounts WHERE code='SIMULATED_CLEARING_EUR'",journal);
            execute(runtime,"INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount) VALUES (?,2,?,'CREDIT',12.34)",journal,liability);
            execute(runtime,"UPDATE bank_accounts SET balance=12.34,version=version+1 WHERE id=?",account);
            execute(runtime,"UPDATE payments SET status='COMPLETED',completed_at=clock_timestamp(),version=1 WHERE id=?",payment);
            execute(runtime,"INSERT INTO outbox_events(payment_id,aggregate_version,event_type,payload) VALUES (?,1,'PaymentCompleted.v1','{}')",payment);
            runtime.commit();runtime.setAutoCommit(true);
            assertEquals("12.34",owner.queryForObject("SELECT balance::text FROM bank_accounts WHERE id=?",String.class,account));
            assertEquals(2,owner.queryForObject("SELECT count(*) FROM ledger_entries WHERE journal_id=?",Integer.class,journal));
            denied(runtime,"UPDATE ledger_journals SET id=id");
            denied(runtime,"INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount) VALUES ('"+journal+"',3,'"+liability+"','CREDIT',1.00)");
            denied(runtime,"DELETE FROM administrator_provisioning_audit");
            owner.update("INSERT INTO fraud_policies(policy_version,model_version,model_digest,low_risk_threshold,approved_at,enabled) VALUES ('permissions-test','test-only',?,0.25,clock_timestamp(),true)",new byte[32]);
            execute(runtime,"SELECT policy_version FROM fraud_policies FOR SHARE");
            denied(runtime,"UPDATE fraud_policies SET enabled=false");
            UUID transfer=UUID.randomUUID();
            // Legacy pending intent is deliberately gated after cutover, never synchronously released.
            execute(runtime,"INSERT INTO payments(id,initiated_by,type,source_account_id,destination_account_id,amount,idempotency_key,request_hash) VALUES (?,?,'TRANSFER',?,?,1.00,?,?)",transfer,customer,account,createDestination(customer),UUID.randomUUID().toString(),new byte[32]);
            execute(runtime,"SELECT prepare_transfer_workflow(?,'permissions-test',300000)",transfer);
            owner.update("UPDATE transfer_execution_control SET mode='ASYNCHRONOUS',policy_version='permissions-test' WHERE singleton");
            denied(runtime,"INSERT INTO ledger_journals(payment_id) VALUES ('"+transfer+"')");
            assertEquals(0,owner.queryForObject("SELECT count(*) FROM ledger_journals WHERE payment_id=?",Integer.class,transfer));
        }
        SQLException immutable=assertThrows(SQLException.class,()->{try(var db=DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword())){execute(db,"DELETE FROM administrator_provisioning_audit");}});
        assertEquals("23514",immutable.getSQLState());
    }
    private UUID createDestination(UUID user) {
        UUID id=UUID.randomUUID();owner.update("INSERT INTO bank_accounts(id,user_id,account_number) VALUES (?,?,'12345678909876543210')",id,user);
        owner.update("INSERT INTO ledger_accounts(code,bank_account_id,kind) VALUES (?,?,'CUSTOMER_LIABILITY')","CUSTOMER_"+id,id);return id;
    }
}

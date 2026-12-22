package com.securepay.repository;

import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Joins the existing acceptance/posting transaction; never opens an independent intent commit. */
@Repository
public class TransferWorkflowStore {
    private final JdbcTemplate jdbc;
    public TransferWorkflowStore(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public boolean asynchronousMode() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT mode='ASYNCHRONOUS' FROM transfer_execution_control WHERE singleton",Boolean.class));
    }
    public boolean gated(UUID payment) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT transfer_requires_assessment(?)",Boolean.class,payment));
    }
    public boolean configuredPolicy(String policy) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT policy_version=? FROM transfer_execution_control WHERE singleton",Boolean.class,policy));
    }
    public UUID prepare(UUID payment,String policy,Duration deadline) {
        requireTransaction();
        return jdbc.queryForObject("SELECT prepare_transfer_workflow(?,?,?)",UUID.class,payment,policy,deadline.toMillis());
    }
    public boolean consume(UUID payment) {
        requireTransaction();
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT consume_transfer_assessment(?)",Boolean.class,payment));
    }
    public UUID approvedReviewer(UUID payment) {
        return jdbc.query("SELECT r.reviewer_id FROM fraud_reviews r JOIN fraud_review_executions e ON e.review_id=r.id WHERE r.payment_id=? AND r.status='APPROVED' AND e.decision='APPROVED'",(rs,n)->rs.getObject(1,UUID.class),payment).stream().findFirst().orElse(null);
    }
    public boolean consumeReviewRejection(UUID payment) {
        requireTransaction();return Boolean.TRUE.equals(jdbc.queryForObject("SELECT consume_review_execution(?,'REJECTED')",Boolean.class,payment));
    }
    public void finish(UUID payment,String status) {
        requireTransaction();
        if (!java.util.Set.of("COMPLETED","REJECTED").contains(status)) throw new IllegalArgumentException();
        jdbc.update("UPDATE transfer_workflows SET stage=?,updated_at=clock_timestamp(),version=version+1 WHERE payment_id=?",status,payment);
        jdbc.update("UPDATE fraud_review_executions SET stage='DONE',lease_token=NULL,lease_until=NULL,last_error_code=NULL WHERE payment_id=? AND stage IN ('READY','RUNNING')",payment);
    }
    private void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Workflow changes require the financial transaction");
    }
}

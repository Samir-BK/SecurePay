package com.securepay.repository;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.securepay.enums.FraudReviewStatus;
import com.securepay.enums.PaymentStatus;

/** JDBC delivery metadata, separate from the immutable ML receipt/decision evidence. */
@Repository
public class FraudReviewExecutionRepository {
    private final JdbcTemplate jdbc;
    public FraudReviewExecutionRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public record Review(UUID id,UUID payment,FraudReviewStatus status,UUID reviewer,String reason) {}
    public record Claim(UUID review,UUID payment,UUID token,int attempts,boolean exhausted) {}
    private void joined() { if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Caller transaction required"); }
    public boolean eligibleAdmin(UUID actor) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM users WHERE id=? AND role='ADMIN' AND status='ACTIVE')",Boolean.class,actor));
    }
    public Optional<UUID> payment(UUID review) { return jdbc.query("SELECT payment_id FROM fraud_reviews WHERE id=?",(rs,n)->rs.getObject(1,UUID.class),review).stream().findFirst(); }
    public Review lock(UUID review,UUID payment) {
        joined();jdbc.queryForObject("SELECT payment_id FROM transfer_workflows WHERE payment_id=? FOR UPDATE",UUID.class,payment);
        jdbc.queryForObject("SELECT c.policy_version FROM fraud_policies c JOIN transfer_workflows w ON w.policy_version=c.policy_version WHERE w.payment_id=? FOR SHARE OF c",String.class,payment);
        return jdbc.queryForObject("SELECT id,payment_id,status,reviewer_id,justification FROM fraud_reviews WHERE id=? FOR UPDATE",
            (rs,n)->new Review(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),FraudReviewStatus.valueOf(rs.getString(3)),rs.getObject(4,UUID.class),rs.getString(5)),review);
    }
    public boolean readyForDecision(UUID payment) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM transfer_workflows w JOIN payments p ON p.id=w.payment_id
                WHERE p.id=? AND p.status='PENDING' AND w.stage='REVIEW_REQUIRED'
                    AND review_assessment_evidence(p.id,w.current_assessment_id,true))
            """,Boolean.class,payment));
    }
    public void decide(UUID review,FraudReviewStatus status,UUID actor,String reason) {
        joined();jdbc.update("UPDATE fraud_reviews SET status=?,reviewer_id=?,justification=?,version=version+1 WHERE id=?",status.name(),actor,reason,review);
    }
    public void enqueue(Review review,FraudReviewStatus status,UUID audit) {
        joined();jdbc.update("INSERT INTO fraud_review_executions(review_id,payment_id,audit_id,decision) VALUES (?,?,?,?)",review.id(),review.payment(),audit,status.name());
    }
    public boolean hasIntent(UUID review,FraudReviewStatus status) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM fraud_review_executions WHERE review_id=? AND decision=?)",Boolean.class,review,status.name()));
    }
    public boolean canStart(UUID payment,String decision) {
        joined();return Boolean.TRUE.equals(jdbc.queryForObject("SELECT review_can_start(?,?)",Boolean.class,payment,decision));
    }
    public PaymentStatus paymentStatus(UUID payment) { return PaymentStatus.valueOf(jdbc.queryForObject("SELECT status FROM payments WHERE id=?",String.class,payment)); }
    public Optional<Claim> claim(UUID payment) {
        joined();UUID token=UUID.randomUUID();
        return jdbc.query("""
            WITH candidate AS (SELECT review_id,attempts AS prior FROM fraud_review_executions
                WHERE decision='APPROVED' AND stage IN ('READY','RUNNING') AND due_at<=clock_timestamp()
                    AND (lease_until IS NULL OR lease_until<=clock_timestamp()) AND (?::uuid IS NULL OR payment_id=?::uuid)
                ORDER BY due_at,review_id LIMIT 1 FOR UPDATE SKIP LOCKED)
            UPDATE fraud_review_executions e SET stage='RUNNING',attempts=least(e.attempts+1,5),lease_token=?,
                lease_until=clock_timestamp()+interval '30 seconds'
            FROM candidate c WHERE e.review_id=c.review_id
            RETURNING e.review_id,e.payment_id,e.attempts,c.prior>=5 AS exhausted
            """,(rs,n)->new Claim(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),token,rs.getInt(3),rs.getBoolean(4)),payment,payment,token).stream().findFirst();
    }
    public boolean own(Claim claim) {
        joined();return !jdbc.queryForList("SELECT review_id FROM fraud_review_executions WHERE review_id=? AND stage='RUNNING' AND lease_token=? AND lease_until>clock_timestamp() FOR UPDATE",UUID.class,claim.review(),claim.token()).isEmpty();
    }
    public void fail(Claim claim,boolean permanent,boolean notPostable) {
        joined();boolean held=permanent || notPostable || claim.attempts()>=5;
        long[] delays={1,5,30,120,300};long delay=delays[Math.min(Math.max(0,claim.attempts()-1),4)];
        String code=notPostable ? "REVIEW_NOT_POSTABLE" : permanent ? "POSTING_INVARIANT" : held ? "RETRY_EXHAUSTED" : "POSTING_UNAVAILABLE";
        int changed=jdbc.update("UPDATE fraud_review_executions SET stage=?,due_at=clock_timestamp()+(? * interval '1 second'),lease_token=NULL,lease_until=NULL,last_error_code=? WHERE review_id=? AND lease_token=? AND stage='RUNNING' AND lease_until>clock_timestamp()",
            held ? "HELD" : "READY",delay,code,claim.review(),claim.token());
        if(held && changed==1) jdbc.update("UPDATE transfer_workflows SET stage='TECHNICAL_HOLD',last_error_code=?,updated_at=clock_timestamp(),version=version+1 WHERE payment_id=? AND stage NOT IN ('COMPLETED','REJECTED')",code,claim.payment());
    }
}

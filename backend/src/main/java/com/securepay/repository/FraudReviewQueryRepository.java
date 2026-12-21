package com.securepay.repository;

import java.time.Instant;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import com.securepay.dto.request.*;
import com.securepay.dto.response.*;
import com.securepay.mapper.FraudReviewQueryMapper;

@Repository
public class FraudReviewQueryRepository {
    private final JdbcTemplate jdbc;
    public FraudReviewQueryRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    private static final String FROM = """
            FROM fraud_reviews r JOIN payments p ON p.id=r.payment_id
            JOIN transfer_workflows w ON w.payment_id=r.payment_id
            LEFT JOIN fraud_review_executions e ON e.review_id=r.id
            """;
    private static final String SUMMARY = """
            SELECT r.id,r.payment_id,r.assessment_id,r.status,r.origin,r.reviewer_id,r.created_at,r.decided_at,
                p.amount,p.currency,p.status AS payment_status,w.stage AS workflow_stage,e.stage AS execution_stage
            """;
    public Optional<FraudReviewDetailsResponse> details(UUID id) {
        return jdbc.query(SUMMARY + """
                ,r.justification,p.type AS payment_type,p.source_account_id,p.destination_account_id,p.failure_code,
                p.created_at AS payment_created_at,p.completed_at,a.request_event_id,a.result_event_id,a.generation,
                a.request_schema_version,a.policy_version,a.result_model_version,a.outcome,a.risk_score,a.result_threshold,
                a.sender_balance_snapshot,a.recipient_balance_snapshot,a.received_at,a.deadline,e.attempts,e.due_at,e.applied_at
                """ + FROM + " JOIN transfer_assessments a ON a.id=r.assessment_id WHERE r.id=?",
                FraudReviewQueryMapper::details,id).stream().findFirst();
    }
    public PageResponse<FraudReviewSummaryResponse> reviews(FraudReviewFilter f,int page,int size) {
        var q = new Filter();
        q.add("r.status",f.status()); q.add("r.payment_id",f.paymentId()); q.add("r.reviewer_id",f.reviewerId());
        q.bound("r.created_at",">=",f.createdFrom()); q.bound("r.created_at","<",f.createdTo());
        return page(SUMMARY,FROM,q,"r.created_at DESC,r.id DESC",FraudReviewQueryMapper::summary,page,size);
    }
    public PageResponse<AuditLogResponse> audits(AuditLogFilter f,int page,int size) {
        var q = new Filter();
        q.add("a.review_id",f.reviewId()); q.add("a.payment_id",f.paymentId()); q.add("a.actor_id",f.actorId()); q.add("a.action",f.action());
        q.bound("a.recorded_at",">=",f.recordedFrom()); q.bound("a.recorded_at","<",f.recordedTo());
        return page("""
                SELECT a.id,a.review_id,a.payment_id,a.assessment_id,a.source_event_id,a.action,a.actor_type,
                    a.actor_id,a.actor_role,a.previous_status,a.new_status,a.justification,a.recorded_at
                """," FROM audit_logs a ",q,"a.recorded_at DESC,a.id DESC",FraudReviewQueryMapper::audit,page,size);
    }
    private <T> PageResponse<T> page(String select,String from,Filter q,String order,RowMapper<T> mapper,int page,int size) {
        long total=jdbc.queryForObject("SELECT count(*) " + from + q.sql,Long.class,q.args.toArray());
        var args=new ArrayList<>(q.args); args.add(size); args.add((long)page*size);
        var content=jdbc.query(select+from+q.sql+" ORDER BY "+order+" LIMIT ? OFFSET ?",mapper,args.toArray());
        return new PageResponse<>(content,page,size,total,(int)((total+size-1)/size));
    }
    /** Column/operator fragments are constants only; all caller values use bound parameters. */
    private static class Filter {
        String sql=" WHERE true"; final List<Object> args=new ArrayList<>();
        void add(String column,Object value) {
            if(value!=null) { sql+=" AND "+column+"=?"; args.add(value instanceof Enum<?> e ? e.name() : value); }
        }
        void bound(String column,String operator,Instant value) {
            if(value!=null) { sql+=" AND "+column+operator+"?"; args.add(Timestamp.from(value)); }
        }
    }
}

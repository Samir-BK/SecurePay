package com.securepay.mapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import com.securepay.dto.response.*;
import com.securepay.enums.*;

/** Narrow JDBC projections; never serialize persistence entities or SELECT * results. */
public final class FraudReviewQueryMapper {
    private FraudReviewQueryMapper() {}
    private static UUID id(ResultSet rs, String column) throws SQLException { return rs.getObject(column, UUID.class); }
    private static Instant time(ResultSet rs, String column) throws SQLException {
        var value = rs.getTimestamp(column); return value == null ? null : value.toInstant();
    }
    public static FraudReviewSummaryResponse summary(ResultSet rs, int row) throws SQLException {
        return new FraudReviewSummaryResponse(id(rs,"id"), id(rs,"payment_id"), id(rs,"assessment_id"),
                FraudReviewStatus.valueOf(rs.getString("status")), FraudReviewOrigin.valueOf(rs.getString("origin")),
                id(rs,"reviewer_id"), time(rs,"created_at"), time(rs,"decided_at"), rs.getBigDecimal("amount"),
                rs.getString("currency"), PaymentStatus.valueOf(rs.getString("payment_status")),
                TransferStage.valueOf(rs.getString("workflow_stage")), rs.getString("execution_stage"));
    }
    public static FraudReviewDetailsResponse details(ResultSet rs, int row) throws SQLException {
        var payment = new PaymentResponse(id(rs,"payment_id"), PaymentType.valueOf(rs.getString("payment_type")),
                id(rs,"source_account_id"), id(rs,"destination_account_id"), rs.getBigDecimal("amount"),
                rs.getString("currency"), PaymentStatus.valueOf(rs.getString("payment_status")), rs.getString("failure_code"),
                time(rs,"payment_created_at"), time(rs,"completed_at"),
                PaymentLifecycleStatus.from(PaymentStatus.valueOf(rs.getString("payment_status")), "PENDING".equals(rs.getString("status"))));
        var assessment = new FraudReviewDetailsResponse.Assessment(id(rs,"assessment_id"), id(rs,"request_event_id"),
                id(rs,"result_event_id"), rs.getInt("generation"), rs.getInt("request_schema_version"),
                rs.getString("policy_version"), rs.getString("result_model_version"),
                AssessmentOutcome.valueOf(rs.getString("outcome")), rs.getBigDecimal("risk_score"),
                rs.getBigDecimal("result_threshold"), rs.getBigDecimal("sender_balance_snapshot"),
                rs.getBigDecimal("recipient_balance_snapshot"), time(rs,"received_at"), time(rs,"deadline"));
        var execution = rs.getString("execution_stage") == null ? null : new FraudReviewDetailsResponse.Execution(
                rs.getString("execution_stage"), rs.getInt("attempts"),
                "READY".equals(rs.getString("execution_stage")) ? time(rs,"due_at") : null, time(rs,"applied_at"));
        return new FraudReviewDetailsResponse(summary(rs,row), rs.getString("justification"), payment, assessment, execution);
    }
    public static AuditLogResponse audit(ResultSet rs, int row) throws SQLException {
        String role=rs.getString("actor_role"), previous=rs.getString("previous_status");
        return new AuditLogResponse(id(rs,"id"), id(rs,"review_id"), id(rs,"payment_id"), id(rs,"assessment_id"),
                id(rs,"source_event_id"), AuditAction.valueOf(rs.getString("action")),
                AuditActorType.valueOf(rs.getString("actor_type")), id(rs,"actor_id"), role==null ? null : Role.valueOf(role),
                previous==null ? null : FraudReviewStatus.valueOf(previous), FraudReviewStatus.valueOf(rs.getString("new_status")),
                rs.getString("justification"), time(rs,"recorded_at"));
    }
}

package com.securepay.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import com.securepay.entity.*;
import com.securepay.enums.*;
import com.securepay.event.FraudResultValidator;
import com.securepay.repository.*;
import com.securepay.service.*;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

class FraudReviewFoundationIntegrationTest extends AbstractIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired javax.sql.DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;
    @Autowired UserRepository users;
    @Autowired BankAccountRepository accounts;
    @Autowired PaymentRepository payments;
    @Autowired AccountService accountService;
    @Autowired SimulatedFundingService funding;
    @Autowired TransferWorkflowStore workflows;
    @Autowired FraudResultService consumer;
    @Autowired FraudReviewRepository reviews;
    @Autowired AuditLogRepository audits;
    @Autowired AuditPersistenceService auditService;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private User sender,admin,customer;
    private UUID source,destination;
    private final byte[] digest=new byte[32];

    @BeforeEach void fixture() {
        assertThat(jdbc.queryForObject("SELECT current_database()",String.class)).isEqualTo("securepay_test");
        jdbc.execute("DROP SCHEMA public CASCADE");jdbc.execute("CREATE SCHEMA public");
        Flyway.configure().dataSource(dataSource).load().migrate();
        sender=user();customer=user();admin=user();
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?",admin.getId());
        source=accountService.createAccount(sender.getId()).id();destination=accountService.createAccount(customer.getId()).id();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(admin.getId().toString(),"unused",List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        funding.fund(admin.getId(),source,new BigDecimal("100.00"),"fixture");SecurityContextHolder.clearContext();
        jdbc.update("INSERT INTO fraud_policies(policy_version,model_version,model_digest,low_risk_threshold,approved_at,enabled) VALUES ('review-test','test-only-model',?,0.500000,clock_timestamp(),true)",digest);
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private User user() { return users.saveAndFlush(new User("Review","Test",UUID.randomUUID()+"@example.test","test-only-hash")); }
    private UUID pending() {
        return new TransactionTemplate(transactions).execute(tx -> {
            var payment=payments.saveAndFlush(new Payment(sender,PaymentType.TRANSFER,accounts.findById(source).orElseThrow(),accounts.findById(destination).orElseThrow(),BigDecimal.ONE,UUID.randomUUID().toString(),new byte[32]));
            workflows.prepare(payment.getId(),"review-test",java.time.Duration.ofMinutes(5));return payment.getId();
        });
    }
    private ObjectNode event(UUID payment,String outcome) {
        var a=jdbc.queryForMap("SELECT * FROM transfer_assessments WHERE payment_id=?",payment);
        var root=JSON.createObjectNode();
        root.put("eventId",UUID.randomUUID().toString()).put("eventType","FraudAssessmentCompleted.v2").put("schemaVersion",2)
            .put("producer","securepay-fraud").put("occurredAt",Instant.now().toString()).put("paymentId",payment.toString())
            .put("correlationId",payment.toString()).put("causationId",a.get("request_event_id").toString()).put("aggregateType","FRAUD_ASSESSMENT")
            .put("aggregateId",a.get("id").toString()).put("aggregateVersion",1).put("sequence",1);
        var p=root.putObject("payload");p.put("assessmentId",a.get("id").toString()).put("assessmentGeneration",1)
            .put("requestFingerprint",HexFormat.of().formatHex((byte[])a.get("request_hash"))).put("acceptedPaymentVersion",0)
            .put("policyVersion","review-test").put("outcome",outcome).put("threshold","0.500000").putArray("reasonCodes");
        if (outcome.equals("ERROR")) p.putNull("modelVersion").putNull("modelDigest").putNull("riskScore").put("errorCode","MODEL_UNAVAILABLE");
        else p.put("modelVersion","test-only-model").put("modelDigest",HexFormat.of().formatHex(digest))
            .put("riskScore",outcome.equals("LOW_RISK") ? "0.100000" : "0.900000").putNull("errorCode");
        return root;
    }
    private ConsumerRecord<String,byte[]> record(ObjectNode event) { return new ConsumerRecord<>(FraudResultValidator.TOPIC,0,0,event.get("paymentId").asText(),JSON.writeValueAsBytes(event)); }
    private FraudReview review() { UUID id=pending();consumer.processOnce(record(event(id,"REVIEW_REQUIRED")));return reviews.findByPaymentId(id).orElseThrow(); }
    private void decide(UUID review,String status,UUID actor,String reason) {
        jdbc.update("UPDATE fraud_reviews SET status=?,reviewer_id=?,justification=?,version=version+1 WHERE id=?",status,actor,reason,review);
    }
    private long count(String table,UUID payment) { return jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE payment_id=?",Long.class,payment); }
    private void unposted(UUID payment) {
        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(count("ledger_journals",payment)).isZero();
        assertThat(accounts.findById(source).orElseThrow().getBalance()).isEqualByComparingTo("100.00");
    }

    @Test void acceptedReviewCreatesOneCorrelatedReviewAndSystemAuditWithoutPosting() {
        UUID payment=pending();var event=event(payment,"REVIEW_REQUIRED");
        assertThat(consumer.processOnce(record(event))).isEqualTo("RECORDED");
        var r=reviews.findByPaymentId(payment).orElseThrow();
        assertThat(r.getId()).isEqualTo(r.getAssessmentId());assertThat(r.getStatus()).isEqualTo(FraudReviewStatus.PENDING);
        assertThat(r.getOrigin()).isEqualTo(FraudReviewOrigin.LIVE);assertThat(r.getReviewerId()).isNull();assertThat(r.getJustification()).isNull();
        assertThat(r.getVersion()).isZero();
        var a=audits.findByReviewIdOrderByRecordedAtAscIdAsc(r.getId()).getFirst();
        assertThat(a.getAction()).isEqualTo(AuditAction.REVIEW_CREATED);assertThat(a.getActorType()).isEqualTo(AuditActorType.SYSTEM);
        assertThat(a.getActorId()).isNull();assertThat(a.getSourceEventId()).isEqualTo(UUID.fromString(event.get("eventId").asText()));
        assertThat(a.getAssessmentId()).isEqualTo(r.getAssessmentId());assertThat(a.getDatabaseRole()).isNotBlank();
        assertThat(audits.findByPaymentIdOrderByRecordedAtAscIdAsc(payment,PageRequest.of(0,10)).getTotalElements()).isEqualTo(1);
        assertThat(consumer.processOnce(record(event))).isEqualTo("RECORDED");
        assertThat(count("fraud_reviews",payment)).isEqualTo(1);assertThat(count("audit_logs",payment)).isEqualTo(1);unposted(payment);
    }
    @ParameterizedTest @ValueSource(strings={"LOW_RISK","ERROR"})
    void nonReviewResultsNeverCreateReviews(String outcome) {
        UUID payment=pending();consumer.processOnce(record(event(payment,outcome)));
        assertThat(reviews.findByPaymentId(payment)).isEmpty();assertThat(count("audit_logs",payment)).isZero();
    }
    @Test void invalidAssessmentDoesNotCreateReviewOrAlterEvidence() {
        UUID payment=pending();var event=event(payment,"REVIEW_REQUIRED");event.withObject("payload").put("modelDigest","f".repeat(64));
        assertThat(consumer.processOnce(record(event))).isEqualTo("QUARANTINED");
        assertThat(reviews.findByPaymentId(payment)).isEmpty();unposted(payment);
    }
    @Test void acceptedReviewStillGetsAQueueRecordWhenPolicyIsHeld() {
        UUID payment=pending();jdbc.update("UPDATE fraud_policies SET enabled=false WHERE policy_version='review-test'");
        consumer.processOnce(record(event(payment,"REVIEW_REQUIRED")));
        assertThat(reviews.findByPaymentId(payment)).isPresent();
        assertThat(jdbc.queryForObject("SELECT stage FROM transfer_workflows WHERE payment_id=?",String.class,payment)).isEqualTo("TECHNICAL_HOLD");unposted(payment);
    }
    @ParameterizedTest @ValueSource(strings={"APPROVED","REJECTED"})
    void finalReviewPersistsIdentityJustificationAndCanonicalAuditButDoesNotExecutePayment(String status) {
        var r=review();byte[] before=jdbc.queryForObject("SELECT result_hash FROM transfer_assessments WHERE id=?",byte[].class,r.getAssessmentId());
        decide(r.getId(),status,admin.getId(),"Reviewed test evidence and recorded a justified decision.");
        var updated=reviews.findById(r.getId()).orElseThrow();assertThat(updated.getStatus().name()).isEqualTo(status);
        assertThat(updated.getReviewerId()).isEqualTo(admin.getId());assertThat(updated.getVersion()).isEqualTo(1);
        assertThat(updated.getDecidedAt()).isAfterOrEqualTo(updated.getCreatedAt());
        var history=audits.findByReviewIdOrderByRecordedAtAscIdAsc(r.getId());assertThat(history).hasSize(2);
        assertThat(history.getLast().getAction().name()).isEqualTo("REVIEW_"+status);assertThat(history.getLast().getActorId()).isEqualTo(admin.getId());
        assertThat(history.getLast().getActorRole()).isEqualTo(Role.ADMIN);assertThat(history.getLast().getPreviousStatus()).isEqualTo(FraudReviewStatus.PENDING);
        assertThat(jdbc.queryForObject("SELECT result_hash FROM transfer_assessments WHERE id=?",byte[].class,r.getAssessmentId())).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT outcome FROM transfer_assessments WHERE id=?",String.class,r.getAssessmentId())).isEqualTo("REVIEW_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT valid_transfer_assessment(?,true)",Boolean.class,r.getPaymentId())).isFalse();
        unposted(r.getPaymentId());
    }
    @ParameterizedTest @ValueSource(strings={"", "  ","\t\n"})
    void blankDecisionJustificationIsRejected(String reason) {
        var r=review();assertThrows(DataAccessException.class,() -> decide(r.getId(),"APPROVED",admin.getId(),reason));
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(1);
    }
    @Test void nullAndOversizedReasonsMissingReviewerAndIneligibleReviewersAreRejected() {
        var r=review();
        for (String reason:new String[]{null,"x".repeat(2001)}) assertThrows(DataAccessException.class,() -> decide(r.getId(),"APPROVED",admin.getId(),reason));
        for (UUID actor:Arrays.asList(null,customer.getId(),UUID.randomUUID())) assertThrows(DataAccessException.class,() -> decide(r.getId(),"REJECTED",actor,"Justification"));
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",admin.getId());
        assertThrows(DataAccessException.class,() -> decide(r.getId(),"APPROVED",admin.getId(),"Justification"));
        assertThat(reviews.findById(r.getId()).orElseThrow().getStatus()).isEqualTo(FraudReviewStatus.PENDING);
    }
    @ParameterizedTest @ValueSource(strings={"PENDING","APPROVED","REJECTED"})
    void finalReviewCannotBeReopenedOverwrittenOrReapplied(String status) {
        var r=review();decide(r.getId(),"APPROVED",admin.getId(),"Initial immutable decision");
        assertThrows(DataAccessException.class,() -> decide(r.getId(),status,admin.getId(),"Changed decision"));
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);unposted(r.getPaymentId());
    }
    @Test void reviewIdentityVersionAndHistoricalOriginCannotBeForged() {
        var r=review();UUID another=pending();
        for (String update:List.of("payment_id='"+another+"'","assessment_id='"+UUID.randomUUID()+"'","origin='BACKFILL'","created_at=created_at-interval '1 day'","version=version+1"))
            assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE fraud_reviews SET "+update+" WHERE id=?",r.getId()));
        assertThrows(DataAccessException.class,() -> jdbc.update("INSERT INTO fraud_reviews(id,payment_id,assessment_id) VALUES (?,?,?)",r.getId(),r.getPaymentId(),r.getAssessmentId()));
        assertThrows(DataAccessException.class,() -> jdbc.update("INSERT INTO fraud_reviews(id,payment_id,assessment_id,origin) VALUES (?,?,?,'BACKFILL')",UUID.randomUUID(),another,UUID.randomUUID()));
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE fraud_reviews SET status='APPROVED',reviewer_id=?,justification='Decision',version=version+2 WHERE id=?",admin.getId(),r.getId()));
    }
    @ParameterizedTest @ValueSource(strings={"fraud_reviews","audit_logs"})
    void persistedReviewsAndAuditsCannotBeDeletedOrTruncated(String table) {
        review();assertThrows(DataAccessException.class,() -> jdbc.update("DELETE FROM "+table));
        assertThrows(DataAccessException.class,() -> jdbc.execute("TRUNCATE "+table+" CASCADE"));
    }
    @Test void auditRecordsCannotBeModifiedAndForgedActorOrCorrelationIsRejected() {
        var r=review();
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE audit_logs SET recorded_at=clock_timestamp() WHERE review_id=?",r.getId()));
        assertThrows(DataAccessException.class,() -> jdbc.update("INSERT INTO audit_logs(review_id,payment_id,assessment_id,source_event_id,action,actor_type,actor_id,new_status) SELECT review_id,payment_id,assessment_id,source_event_id,action,actor_type,?,'PENDING' FROM audit_logs WHERE review_id=?",admin.getId(),r.getId()));
        assertThrows(DataAccessException.class,() -> jdbc.update("INSERT INTO audit_logs(review_id,payment_id,assessment_id,source_event_id,action,actor_type,new_status) SELECT review_id,?,assessment_id,source_event_id,action,actor_type,'PENDING' FROM audit_logs WHERE review_id=?",UUID.randomUUID(),r.getId()));
    }
    @Test void auditFailureRollsBackAssessmentInboxBindingReviewAndAuditThenRedeliverySucceeds() {
        UUID payment=pending();var event=record(event(payment,"REVIEW_REQUIRED"));
        jdbc.execute("CREATE FUNCTION reject_review_audit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test audit unavailable' USING ERRCODE='23514'; END $$");
        jdbc.execute("CREATE TRIGGER reject_review_audit BEFORE INSERT ON audit_logs FOR EACH ROW EXECUTE FUNCTION reject_review_audit()");
        assertThrows(DataAccessException.class,() -> consumer.processOnce(event));
        assertThat(jdbc.queryForObject("SELECT result_event_id FROM transfer_assessments WHERE payment_id=?",UUID.class,payment)).isNull();
        assertThat(count("consumer_inbox",payment)).isZero();assertThat(count("fraud_reviews",payment)).isZero();assertThat(count("audit_logs",payment)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fraud_result_bindings",Long.class)).isZero();unposted(payment);
        jdbc.execute("DROP TRIGGER reject_review_audit ON audit_logs");
        assertThat(consumer.processOnce(event)).isEqualTo("RECORDED");assertThat(count("fraud_reviews",payment)).isEqualTo(1);
    }
    @Test void auditServiceRequiresAndJoinsTheCallerTransactionAndReusesCanonicalIdentity() {
        var r=review();assertThrows(IllegalTransactionStateException.class,() -> auditService.recordReviewState(r.getId()));
        UUID original=audits.findByReviewIdOrderByRecordedAtAscIdAsc(r.getId()).getFirst().getId();
        UUID actual=new TransactionTemplate(transactions).execute(tx -> auditService.recordReviewState(r.getId()));assertThat(actual).isEqualTo(original);
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(1);
    }
    @Test void callerRollbackIncludesDecisionAndNewAuditRecord() {
        var r=review();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            decide(r.getId(),"REJECTED",admin.getId(),"Test caller transaction decision");
            assertThat(auditService.recordReviewState(r.getId())).isNotNull();tx.setRollbackOnly();
        });
        assertThat(reviews.findById(r.getId()).orElseThrow().getStatus()).isEqualTo(FraudReviewStatus.PENDING);
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(1);unposted(r.getPaymentId());
    }
    @Test void conservativeReviewIsNotPromotedBecauseItsScoreIsBelowThreshold() {
        UUID payment=pending();var event=event(payment,"REVIEW_REQUIRED");event.withObject("payload").put("riskScore","0.100000");
        consumer.processOnce(record(event));assertThat(reviews.findByPaymentId(payment)).isPresent();unposted(payment);
    }
    @Test void acceptedReviewIsCreatedAtCommitEvenWhenBindingIsWrittenAfterTheAssessment() {
        UUID payment=pending();UUID event=UUID.randomUUID();
        UUID assessment=jdbc.queryForObject("SELECT id FROM transfer_assessments WHERE payment_id=?",UUID.class,payment);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            jdbc.update("INSERT INTO consumer_inbox(consumer_name,event_id,body_hash,payment_id,source_topic,source_partition,source_offset,outcome) VALUES ('securepay-fraud-results-v1',?,?,?,'securepay.fraud-assessments.v1',0,0,'PROCESSING')",event,new byte[32],payment);
            jdbc.update("UPDATE transfer_assessments SET result_event_id=?,result_hash=?,outcome='REVIEW_REQUIRED',risk_score=0.9,result_model_version='test-only-model',result_model_digest=?,result_threshold=0.5,received_at=clock_timestamp() WHERE id=?",event,new byte[32],digest,assessment);
            jdbc.update("INSERT INTO fraud_result_bindings(assessment_id,consumer_name,event_id,body_hash) VALUES (?,'securepay-fraud-results-v1',?,?)",assessment,event,new byte[32]);
            jdbc.update("UPDATE consumer_inbox SET outcome='RECORDED',processed_at=clock_timestamp() WHERE event_id=?",event);
        });
        assertThat(reviews.findByPaymentId(payment)).isPresent();assertThat(count("audit_logs",payment)).isEqualTo(1);unposted(payment);
    }
    @Test void concurrentDuplicateAssessmentsCreateOneReviewAndAudit() throws Exception {
        UUID payment=pending();var event=record(event(payment,"REVIEW_REQUIRED"));
        try (var pool=Executors.newFixedThreadPool(2)) {
            var tasks=List.<Callable<String>>of(() -> consumer.processOnce(event),() -> consumer.processOnce(event));
            for (var result:pool.invokeAll(tasks)) assertThat(result.get(15,TimeUnit.SECONDS)).isEqualTo("RECORDED");
        }
        assertThat(count("fraud_reviews",payment)).isEqualTo(1);assertThat(count("audit_logs",payment)).isEqualTo(1);unposted(payment);
    }
    @Test void concurrentFinalMetadataTransitionsHaveOneWinnerAndDoNotPostMoney() throws Exception {
        var r=review();
        try (var pool=Executors.newFixedThreadPool(2)) {
            var tasks=List.<Callable<Boolean>>of(() -> attemptDecision(r.getId(),"APPROVED"),() -> attemptDecision(r.getId(),"REJECTED"));
            int successes=0;for (var result:pool.invokeAll(tasks)) if(result.get(15,TimeUnit.SECONDS)) successes++;
            assertThat(successes).isEqualTo(1);
        }
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);unposted(r.getPaymentId());
    }
    private boolean attemptDecision(UUID review,String status) {
        try { decide(review,status,admin.getId(),"Concurrent foundation test decision");return true; }
        catch (DataAccessException failure) { return false; }
    }
    @Test void queuePaginationUsesStableCreationAndUuidOrdering() {
        var first=review();var second=review();
        var page=reviews.findByStatusOrderByCreatedAtAscIdAsc(FraudReviewStatus.PENDING,PageRequest.of(0,1));
        assertThat(page.getTotalElements()).isEqualTo(2);assertThat(page.getContent().getFirst().getId()).isEqualTo(first.getId());
        assertThat(reviews.findByStatusOrderByCreatedAtAscIdAsc(FraudReviewStatus.PENDING,PageRequest.of(1,1)).getContent().getFirst().getId()).isEqualTo(second.getId());
    }
}

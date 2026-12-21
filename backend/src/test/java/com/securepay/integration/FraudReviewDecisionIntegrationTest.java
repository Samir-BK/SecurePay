package com.securepay.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.security.access.AccessDeniedException;
import com.securepay.exception.*;
import org.springframework.dao.DataAccessResourceFailureException;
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

class FraudReviewDecisionIntegrationTest extends AbstractIntegrationTest {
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
    @Autowired FraudReviewService decisions;
    @Autowired FraudReviewExecutionRepository executions;
    @MockitoSpyBean FraudReviewExecutionService recovery;
    @MockitoSpyBean LedgerPostingService posting;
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
    private UUID pending() { return pending("1.00",java.time.Duration.ofMinutes(5)); }
    private UUID pending(String amount,java.time.Duration timeout) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var payment=payments.saveAndFlush(new Payment(sender,PaymentType.TRANSFER,accounts.findById(source).orElseThrow(),accounts.findById(destination).orElseThrow(),new BigDecimal(amount),UUID.randomUUID().toString(),new byte[32]));
            workflows.prepare(payment.getId(),"review-test",timeout);return payment.getId();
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
    private long count(String table,UUID payment) { return jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE payment_id=?",Long.class,payment); }
    private void unposted(UUID payment) {
        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(count("ledger_journals",payment)).isZero();
        assertThat(accounts.findById(source).orElseThrow().getBalance()).isEqualByComparingTo("100.00");
    }

    private void auth(UUID user,String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user.toString(),"unused",List.of(new SimpleGrantedAuthority("ROLE_"+role))));
    }
    private void admin() { auth(admin.getId(),"ADMIN"); }
    private void pauseKick() { doReturn(false).when(recovery).attemptPayment(any(UUID.class)); }
    private void resume() { doCallRealMethod().when(recovery).attemptPayment(any(UUID.class)); }
    private FraudReview review(String amount) { UUID payment=pending(amount,java.time.Duration.ofMinutes(5));consumer.processOnce(record(event(payment,"REVIEW_REQUIRED")));return reviews.findByPaymentId(payment).orElseThrow(); }
    private void unchangedEvidence(UUID payment) {
        assertThat(jdbc.queryForObject("SELECT outcome FROM transfer_assessments WHERE payment_id=?",String.class,payment)).isEqualTo("REVIEW_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT consumed_at FROM transfer_assessments WHERE payment_id=?",java.sql.Timestamp.class,payment)).isNull();
        assertThat(jdbc.queryForObject("SELECT outcome FROM consumer_inbox WHERE payment_id=?",String.class,payment)).isEqualTo("RECORDED");
    }
    private void integrity() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bank_accounts b WHERE b.balance<0 OR b.balance<>(SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0) FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id WHERE a.bank_account_id=b.id)",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments p WHERE (SELECT count(*) FROM ledger_journals j WHERE j.payment_id=p.id)<>CASE p.status WHEN 'COMPLETED' THEN 1 ELSE 0 END",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM (SELECT j.id FROM ledger_journals j JOIN payments p ON p.id=j.payment_id LEFT JOIN ledger_entries e ON e.journal_id=j.id GROUP BY j.id,p.amount HAVING count(e.id)<>2 OR coalesce(sum(e.amount) FILTER(WHERE e.side='DEBIT'),0)<>p.amount OR coalesce(sum(e.amount) FILTER(WHERE e.side='CREDIT'),0)<>p.amount) bad",Long.class)).isZero();
    }
    @Test void approvalCommitsBeforePostingAndRetainsOriginalMlEvidence() {
        var r=review();admin();byte[] before=jdbc.queryForObject("SELECT result_hash FROM transfer_assessments WHERE payment_id=?",byte[].class,r.getPaymentId());
        doAnswer(call -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(jdbc.queryForObject("SELECT status FROM fraud_reviews WHERE id=?",String.class,r.getId())).isEqualTo("APPROVED");
            assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);return call.callRealMethod();
        }).when(recovery).attemptPayment(any(UUID.class));
        var result=decisions.approve(r.getId(),"  Validated review evidence  ");
        assertThat(result.status()).isEqualTo(FraudReviewStatus.APPROVED);assertThat(result.paymentStatus()).isEqualTo(PaymentStatus.COMPLETED);assertThat(result.replayed()).isFalse();
        assertThat(count("ledger_journals",r.getPaymentId())).isEqualTo(1);assertThat(count("outbox_events",r.getPaymentId())).isEqualTo(2);
        assertThat(reviews.findById(r.getId()).orElseThrow().getJustification()).isEqualTo("Validated review evidence");
        assertThat(jdbc.queryForObject("SELECT result_hash FROM transfer_assessments WHERE payment_id=?",byte[].class,r.getPaymentId())).isEqualTo(before);
        unchangedEvidence(r.getPaymentId());integrity();
    }
    @Test void rejectionCommitsDecisionAuditTerminalStatusAndEventWithoutJournal() {
        var r=review();admin();var result=decisions.reject(r.getId(),"Confirmed risky transfer");
        assertThat(result.status()).isEqualTo(FraudReviewStatus.REJECTED);assertThat(result.paymentStatus()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(payments.findById(r.getPaymentId()).orElseThrow().getFailureCode()).isEqualTo("FRAUD_REVIEW_REJECTED");
        assertThat(count("ledger_journals",r.getPaymentId())).isZero();assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);
        assertThat(count("outbox_events",r.getPaymentId())).isEqualTo(2);unchangedEvidence(r.getPaymentId());integrity();
    }
    @ParameterizedTest @ValueSource(strings={"APPROVED","REJECTED"})
    void identicalRetriesReturnOriginalAndConflictingDecisionOrReasonFails(String decision) {
        var r=review();admin();
        var first=decision.equals("APPROVED") ? decisions.approve(r.getId(),"Evidence reviewed") : decisions.reject(r.getId(),"Evidence reviewed");
        var replay=decision.equals("APPROVED") ? decisions.approve(r.getId()," Evidence reviewed ") : decisions.reject(r.getId()," Evidence reviewed ");
        assertThat(replay.replayed()).isTrue();assertThat(replay.status()).isEqualTo(first.status());
        assertThrows(FraudReviewConflictException.class,() -> decisions.approve(r.getId(),"Different justification"));
        assertThrows(FraudReviewConflictException.class,() -> decisions.reject(r.getId(),"Different justification"));
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);integrity();
    }
    @Test void missingAuthenticationCustomerAndMismatchedDatabaseRoleAreDenied() {
        var r=review();assertThrows(AccessDeniedException.class,() -> decisions.approve(r.getId(),"Evidence"));
        auth(customer.getId(),"CUSTOMER");assertThrows(AccessDeniedException.class,() -> decisions.reject(r.getId(),"Evidence"));
        auth(customer.getId(),"ADMIN");assertThrows(AccessDeniedException.class,() -> decisions.approve(r.getId(),"Evidence"));
        assertThat(reviews.findById(r.getId()).orElseThrow().getStatus()).isEqualTo(FraudReviewStatus.PENDING);unposted(r.getPaymentId());
    }
    @ParameterizedTest @ValueSource(strings={"ROLE","STATUS"})
    void currentEligibilityIsCheckedEvenDuringIdenticalReplay(String change) {
        var r=review();admin();decisions.reject(r.getId(),"Evidence reviewed");
        jdbc.update(change.equals("ROLE") ? "UPDATE users SET role='CUSTOMER' WHERE id=?" : "UPDATE users SET status='SUSPENDED' WHERE id=?",admin.getId());
        assertThrows(AccessDeniedException.class,() -> decisions.reject(r.getId(),"Evidence reviewed"));assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);
    }
    @Test void anotherAdministratorCannotReuseTheOriginalDecisionIdentity() {
        var r=review();admin();decisions.reject(r.getId(),"Evidence reviewed");
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?",customer.getId());auth(customer.getId(),"ADMIN");
        assertThrows(FraudReviewConflictException.class,() -> decisions.reject(r.getId(),"Evidence reviewed"));
    }
    @ParameterizedTest @ValueSource(strings={"", " ","\t\n"})
    void blankJustificationCannotDecide(String reason) {
        var r=review();admin();assertThrows(IllegalArgumentException.class,() -> decisions.approve(r.getId(),reason));unposted(r.getPaymentId());
    }
    @Test void nullAndOversizedReasonsAndUnknownReviewAreRejected() {
        var r=review();admin();assertThrows(IllegalArgumentException.class,() -> decisions.approve(r.getId(),null));
        assertThrows(IllegalArgumentException.class,() -> decisions.reject(r.getId(),"x".repeat(2001)));
        assertThrows(FraudReviewNotFoundException.class,() -> decisions.approve(UUID.randomUUID(),"Evidence reviewed"));unposted(r.getPaymentId());
    }
    @Test void interruptedApprovalIsRecoveredWithoutAuthenticationOrASecondDecision() {
        var r=review();pauseKick();admin();var response=decisions.approve(r.getId(),"Evidence reviewed");
        assertThat(response.paymentStatus()).isEqualTo(PaymentStatus.PENDING);unposted(r.getPaymentId());
        assertThat(jdbc.queryForObject("SELECT stage FROM fraud_review_executions",String.class)).isEqualTo("READY");
        SecurityContextHolder.clearContext();resume();assertThat(recovery.recoverOne()).isTrue();assertThat(recovery.recoverOne()).isFalse();
        assertThat(payments.findById(r.getPaymentId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(count("ledger_journals",r.getPaymentId())).isEqualTo(1);assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);unchangedEvidence(r.getPaymentId());integrity();
    }
    @Test void approvalSurvivesLateInfrastructureFailureAndPostingRollsBackBeforeRetry() {
        var r=review();admin();
        jdbc.execute("CREATE FUNCTION fail_review_terminal() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.event_type='PaymentCompleted.v1' AND NEW.payload->>'type'='TRANSFER' THEN RAISE EXCEPTION 'test unavailable terminal' USING ERRCODE='08006'; END IF; RETURN NEW; END $$");
        jdbc.execute("CREATE TRIGGER fail_review_terminal BEFORE INSERT ON outbox_events FOR EACH ROW EXECUTE FUNCTION fail_review_terminal()");
        var result=decisions.approve(r.getId(),"Evidence reviewed");assertThat(result.status()).isEqualTo(FraudReviewStatus.APPROVED);unposted(r.getPaymentId());
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);assertThat(count("outbox_events",r.getPaymentId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT applied_at FROM fraud_review_executions",java.sql.Timestamp.class)).isNull();
        jdbc.execute("DROP TRIGGER fail_review_terminal ON outbox_events");jdbc.update("UPDATE fraud_review_executions SET due_at=clock_timestamp()");
        SecurityContextHolder.clearContext();assertThat(recovery.recoverOne()).isTrue();assertThat(count("ledger_journals",r.getPaymentId())).isEqualTo(1);integrity();
    }
    @ParameterizedTest @ValueSource(strings={"AUDIT","OUTBOX"})
    void rejectionFailureRollsBackEveryDecisionEffect(String point) {
        var r=review();admin();
        if(point.equals("AUDIT")) {
            jdbc.execute("CREATE FUNCTION fail_review_reject() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.new_status='REJECTED' THEN RAISE EXCEPTION 'test unavailable audit' USING ERRCODE='23514'; END IF; RETURN NEW; END $$");
            jdbc.execute("CREATE TRIGGER fail_review_reject BEFORE INSERT ON audit_logs FOR EACH ROW EXECUTE FUNCTION fail_review_reject()");
        } else {
            jdbc.execute("CREATE FUNCTION fail_review_reject() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.event_type='PaymentRejected.v1' THEN RAISE EXCEPTION 'test unavailable outbox' USING ERRCODE='23514'; END IF; RETURN NEW; END $$");
            jdbc.execute("CREATE TRIGGER fail_review_reject BEFORE INSERT ON outbox_events FOR EACH ROW EXECUTE FUNCTION fail_review_reject()");
        }
        assertThrows(DataAccessException.class,() -> decisions.reject(r.getId(),"Evidence reviewed"));
        assertThat(reviews.findById(r.getId()).orElseThrow().getStatus()).isEqualTo(FraudReviewStatus.PENDING);
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(1);assertThat(count("fraud_review_executions",r.getPaymentId())).isZero();unposted(r.getPaymentId());
    }
    @Test void approvalRechecksFundsAndCanFinishAsDurableBusinessRejection() {
        var original=review();var drain=review("99.50");admin();decisions.approve(drain.getId(),"Drain fixture reviewed");
        var result=decisions.approve(original.getId(),"Original evidence reviewed");
        assertThat(result.status()).isEqualTo(FraudReviewStatus.APPROVED);assertThat(result.paymentStatus()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(payments.findById(original.getPaymentId()).orElseThrow().getFailureCode()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(count("ledger_journals",original.getPaymentId())).isZero();unchangedEvidence(original.getPaymentId());integrity();
    }
    @Test void frozenAccountIsRevalidatedBeforePosting() {
        var r=review();admin();jdbc.update("UPDATE bank_accounts SET status='FROZEN' WHERE id=?",destination);
        var result=decisions.approve(r.getId(),"Evidence reviewed");assertThat(result.paymentStatus()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(payments.findById(r.getPaymentId()).orElseThrow().getFailureCode()).isEqualTo("ACCOUNT_NOT_ACTIVE");integrity();
    }
    @Test void pendingOrRejectedReviewNeverPostsThroughCustomerOrRecoveryHelpers() {
        var r=review();auth(sender.getId(),"CUSTOMER");
        assertThat(posting.postTransfer(sender.getId(),r.getPaymentId()).status()).isEqualTo(PaymentStatus.PENDING);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> assertThat(posting.postAssessedTransfer(r.getPaymentId()).status()).isEqualTo(PaymentStatus.PENDING));
        admin();decisions.reject(r.getId(),"Evidence reviewed");SecurityContextHolder.clearContext();assertThat(recovery.recoverOne()).isFalse();
        assertThat(count("ledger_journals",r.getPaymentId())).isZero();integrity();
    }
    @Test void oldMetadataOnlyApprovalCannotBePromotedByReplayOrAnyPostingPath() {
        var r=review();jdbc.update("UPDATE fraud_reviews SET status='APPROVED',reviewer_id=?,justification='Old metadata',version=version+1 WHERE id=?",admin.getId(),r.getId());
        admin();assertThrows(FraudReviewConflictException.class,() -> decisions.approve(r.getId(),"Old metadata"));
        auth(sender.getId(),"CUSTOMER");assertThat(posting.postTransfer(sender.getId(),r.getPaymentId()).status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(recovery.recoverOne()).isFalse();unposted(r.getPaymentId());
    }
    @Test void expiredOrRevokedApprovalCannotBePostedDuringRecovery() throws Exception {
        UUID payment=pending("1.00",java.time.Duration.ofSeconds(2));consumer.processOnce(record(event(payment,"REVIEW_REQUIRED")));
        var r=reviews.findByPaymentId(payment).orElseThrow();pauseKick();admin();decisions.approve(r.getId(),"Evidence reviewed");
        Thread.sleep(2100);resume();SecurityContextHolder.clearContext();recovery.recoverOne();unposted(payment);
        assertThat(jdbc.queryForObject("SELECT stage FROM fraud_review_executions",String.class)).isEqualTo("HELD");
        assertThat(reviews.findById(r.getId()).orElseThrow().getStatus()).isEqualTo(FraudReviewStatus.APPROVED);
    }
    @Test void revokedPolicyPreventsApprovalButDoesNotPreventExplicitRejection() {
        var r=review();admin();jdbc.update("UPDATE fraud_policies SET enabled=false WHERE policy_version='review-test'");
        assertThrows(FraudReviewConflictException.class,() -> decisions.approve(r.getId(),"Evidence reviewed"));
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(1);assertThat(decisions.reject(r.getId(),"Policy rejected safely").paymentStatus()).isEqualTo(PaymentStatus.REJECTED);
    }
    @Test void failedClaimsDoNotResetRetryBudgetsOrFinalDecisions() {
        var r=review();pauseKick();admin();decisions.approve(r.getId(),"Evidence reviewed");resume();
        LedgerPostingService target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(posting);
        doThrow(new DataAccessResourceFailureException("test unavailable")).when(target).postAssessedTransfer(any(UUID.class));
        for(int n=0;n<5;n++) { jdbc.update("UPDATE fraud_review_executions SET due_at=clock_timestamp() WHERE stage='READY'");assertThat(recovery.recoverOne()).isTrue(); }
        assertThat(jdbc.queryForObject("SELECT stage FROM fraud_review_executions",String.class)).isEqualTo("HELD");
        assertThat(jdbc.queryForObject("SELECT attempts FROM fraud_review_executions",Integer.class)).isEqualTo(5);
        assertThat(recovery.recoverOne()).isFalse();assertThat(decisions.approve(r.getId(),"Evidence reviewed").replayed()).isTrue();
        unposted(r.getPaymentId());assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);
    }
    @Test void crashedClaimExpiresAndStaleClaimCannotPostTwice() {
        var r=review();pauseKick();admin();decisions.approve(r.getId(),"Evidence reviewed");resume();
        var old=new TransactionTemplate(transactions).execute(tx -> executions.claim(r.getPaymentId()).orElseThrow());
        jdbc.update("UPDATE fraud_review_executions SET lease_until=clock_timestamp()-interval '1 second'");
        SecurityContextHolder.clearContext();recovery.recoverOne();
        Boolean owns=new TransactionTemplate(transactions).execute(tx -> executions.own(old));assertThat(owns).isFalse();
        assertThat(jdbc.queryForObject("SELECT attempts FROM fraud_review_executions",Integer.class)).isEqualTo(2);
        assertThat(count("ledger_journals",r.getPaymentId())).isEqualTo(1);assertThat(recovery.recoverOne()).isFalse();integrity();
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void concurrentDecisionsHaveOneCanonicalWinner(boolean same) throws Exception {
        var r=review();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var tasks=List.<Callable<String>>of(() -> concurrent(r.getId(),true),() -> concurrent(r.getId(),same));
            var results=pool.invokeAll(tasks);List<String> values=new ArrayList<>();for(var result:results) values.add(result.get(30,TimeUnit.SECONDS));
            if(same) assertThat(values).doesNotContain("CONFLICT");else assertThat(values).containsExactlyInAnyOrder("CONFLICT",values.stream().filter(v->!v.equals("CONFLICT")).findFirst().orElseThrow());
        }
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);assertThat(count("fraud_review_executions",r.getPaymentId())).isEqualTo(1);
        boolean approved=reviews.findById(r.getId()).orElseThrow().getStatus()==FraudReviewStatus.APPROVED;
        assertThat(count("ledger_journals",r.getPaymentId())).isEqualTo(approved ? 1 : 0);integrity();
    }
    @ParameterizedTest @ValueSource(strings={"REVIEWER","SOURCE_OWNER","SOURCE_STATUS","POLICY"})
    void approvalCannotBypassChangedEligibilityDuringRecovery(String change) {
        var r=review();pauseKick();admin();decisions.approve(r.getId(),"Evidence reviewed");resume();
        switch(change) {
            case "REVIEWER" -> jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",admin.getId());
            case "SOURCE_OWNER" -> jdbc.update("UPDATE bank_accounts SET user_id=? WHERE id=?",customer.getId(),source);
            case "SOURCE_STATUS" -> jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",sender.getId());
            case "POLICY" -> jdbc.update("UPDATE fraud_policies SET enabled=false WHERE policy_version='review-test'");
            default -> throw new AssertionError();
        }
        SecurityContextHolder.clearContext();recovery.recoverOne();unposted(r.getPaymentId());
        assertThat(jdbc.queryForObject("SELECT stage FROM fraud_review_executions",String.class)).isEqualTo("HELD");
        assertThat(reviews.findById(r.getId()).orElseThrow().getStatus()).isEqualTo(FraudReviewStatus.APPROVED);unchangedEvidence(r.getPaymentId());
    }
    @Test void destinationOverflowIsRejectedWithExactBalances() {
        var r=review();admin();funding.fund(admin.getId(),destination,new BigDecimal("99999999999999999.99"),"maximum-fixture");
        var result=decisions.approve(r.getId(),"Evidence reviewed");assertThat(result.paymentStatus()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(payments.findById(r.getPaymentId()).orElseThrow().getFailureCode()).isEqualTo("BALANCE_OVERFLOW");
        assertThat(accounts.findById(destination).orElseThrow().getBalance()).isEqualByComparingTo("99999999999999999.99");integrity();
    }
    @ParameterizedTest @ValueSource(strings={"PENDING","REJECTED","METADATA_APPROVED"})
    void balancedSqlCannotBypassMissingHumanExecutionAuthorization(String state) {
        var r=review();
        if(state.equals("REJECTED")) { admin();decisions.reject(r.getId(),"Evidence rejected"); }
        if(state.equals("METADATA_APPROVED")) jdbc.update("UPDATE fraud_reviews SET status='APPROVED',reviewer_id=?,justification='Metadata only',version=version+1 WHERE id=?",admin.getId(),r.getId());
        assertThrows(RuntimeException.class,() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            UUID journal=jdbc.queryForObject("INSERT INTO ledger_journals(payment_id) VALUES (?) RETURNING id",UUID.class,r.getPaymentId());
            UUID debit=jdbc.queryForObject("SELECT id FROM ledger_accounts WHERE bank_account_id=?",UUID.class,source);
            UUID credit=jdbc.queryForObject("SELECT id FROM ledger_accounts WHERE bank_account_id=?",UUID.class,destination);
            jdbc.update("INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount) VALUES (?,1,?,'DEBIT',1.00),(?,2,?,'CREDIT',1.00)",journal,debit,journal,credit);
            jdbc.update("UPDATE bank_accounts SET balance=balance-1 WHERE id=?",source);jdbc.update("UPDATE bank_accounts SET balance=balance+1 WHERE id=?",destination);
            jdbc.update("UPDATE payments SET status='COMPLETED',completed_at=clock_timestamp(),updated_at=clock_timestamp(),version=version+1 WHERE id=?",r.getPaymentId());
        }));
        assertThat(count("ledger_journals",r.getPaymentId())).isZero();assertThat(accounts.findById(source).orElseThrow().getBalance()).isEqualByComparingTo("100.00");integrity();
    }
    @Test void executionIdentityCountersAndFinalDispositionAreProtected() {
        var r=review();pauseKick();admin();decisions.approve(r.getId(),"Evidence reviewed");resume();
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE fraud_review_executions SET decision='REJECTED'"));
        assertThrows(DataAccessException.class,() -> jdbc.update("DELETE FROM fraud_review_executions"));
        assertThrows(DataAccessException.class,() -> jdbc.execute("TRUNCATE fraud_review_executions"));
        recovery.recoverOne();assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE fraud_review_executions SET stage='READY',attempts=0,applied_at=NULL"));integrity();
    }
    @Test void staleFailureCannotHoldAReclaimedHealthyExecution() {
        var r=review();pauseKick();admin();decisions.approve(r.getId(),"Evidence reviewed");resume();
        var tx=new TransactionTemplate(transactions);var old=tx.execute(status -> executions.claim(r.getPaymentId()).orElseThrow());
        jdbc.update("UPDATE fraud_review_executions SET lease_until=clock_timestamp()-interval '1 second'");
        var current=tx.execute(status -> executions.claim(r.getPaymentId()).orElseThrow());
        tx.executeWithoutResult(status -> executions.fail(old,true,false));
        assertThat(jdbc.queryForObject("SELECT lease_token FROM fraud_review_executions",UUID.class)).isEqualTo(current.token());
        assertThat(jdbc.queryForObject("SELECT stage FROM transfer_workflows WHERE payment_id=?",String.class,r.getPaymentId())).isEqualTo("REVIEW_REQUIRED");
        jdbc.update("UPDATE fraud_review_executions SET lease_until=clock_timestamp()-interval '1 second'");
        recovery.recoverOne();assertThat(count("ledger_journals",r.getPaymentId())).isEqualTo(1);integrity();
    }
    private String concurrent(UUID review,boolean approve) {
        admin();try { return (approve ? decisions.approve(review,"Concurrent evidence") : decisions.reject(review,"Concurrent evidence")).status().name(); }
        catch(FraudReviewConflictException conflict) { return "CONFLICT"; }
        finally { SecurityContextHolder.clearContext(); }
    }
}

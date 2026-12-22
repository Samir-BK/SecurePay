package com.securepay.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.http.MediaType;
import com.securepay.mapper.UserMapper;
import com.jayway.jsonpath.JsonPath;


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

@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
class CustomerPaymentLifecycleIntegrationTest extends AbstractIntegrationTest {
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
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired com.securepay.security.JwtService jwtService;
    @MockitoSpyBean PaymentLifecycleRepository lifecycles;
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
            byte[] hash;
            try {
                String canonical="TRANSFER\n"+sender.getId()+"\n"+source+"\n"+destination+"\n"+new BigDecimal(amount).setScale(2).toPlainString()+"\nEUR";
                hash=java.security.MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch(java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
            var payment=payments.saveAndFlush(new Payment(sender,PaymentType.TRANSFER,accounts.findById(source).orElseThrow(),accounts.findById(destination).orElseThrow(),new BigDecimal(amount),UUID.randomUUID().toString(),hash));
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

    private String token(User user) { return jwtService.generateToken(UserMapper.toResponse(users.findById(user.getId()).orElseThrow())); }
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder getAs(User user,UUID id) {
        return get("/api/payments/"+id).header("Authorization","Bearer "+token(user));
    }
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder replay(UUID id,String amount) {
        var payment=payments.findById(id).orElseThrow();
        return post("/api/payments/transfers").header("Authorization","Bearer "+token(sender))
            .header("Idempotency-Key",payment.getIdempotencyKey()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\",\"amount\":%s}".formatted(source,destination,amount));
    }
    private void state(UUID payment,String status,String lifecycle) throws Exception {
        for(User owner:List.of(sender,customer)) mvc.perform(getAs(owner,payment)).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(status)).andExpect(jsonPath("$.lifecycleStatus").value(lifecycle));
    }
    @Test void pendingAssessmentAndOrdinaryPendingRemainProcessing() throws Exception {
        UUID id=pending();state(id,"PENDING","PROCESSING");unposted(id);
    }
    @Test void acceptedReviewIsUnderReviewForBothOwnersWithoutPrivateEvidence() throws Exception {
        var r=review();state(r.getPaymentId(),"PENDING","UNDER_REVIEW");
        var response=mvc.perform(getAs(sender,r.getPaymentId())).andReturn().getResponse().getContentAsString();
        Map<String,Object> fields=JsonPath.read(response,"$");
        assertThat(fields.keySet()).containsOnly("id","type","sourceAccountId","destinationAccountId","amount","currency","status","failureCode","createdAt","completedAt","lifecycleStatus");
        assertThat(response).doesNotContain("riskProbability","threshold","assessment","modelVersion","test-only-model","justification","reviewerId","audit","policyVersion","resultHash");unposted(r.getPaymentId());
    }
    @Test void approvalIsProcessingUntilTheFinancialEngineCommits() throws Exception {
        var r=review();pauseKick();admin();decisions.approve(r.getId(),"PRIVATE ADMIN REASON");SecurityContextHolder.clearContext();
        state(r.getPaymentId(),"PENDING","PROCESSING");unposted(r.getPaymentId());
        resume();recovery.recoverOne();state(r.getPaymentId(),"COMPLETED","COMPLETED");
        assertThat(count("ledger_journals",r.getPaymentId())).isEqualTo(1);unchangedEvidence(r.getPaymentId());integrity();
    }
    @Test void approvedButHeldExecutionDoesNotClaimSuccess() throws Exception {
        var r=review();pauseKick();admin();decisions.approve(r.getId(),"Reviewed evidence");SecurityContextHolder.clearContext();
        jdbc.update("UPDATE fraud_policies SET enabled=false WHERE policy_version='review-test'");resume();recovery.recoverOne();
        mvc.perform(getAs(sender,r.getPaymentId())).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.lifecycleStatus").value("PROCESSING")).andExpect(jsonPath("$.execution").doesNotExist());unposted(r.getPaymentId());
    }
    @Test void reviewRejectionIsUnsuccessfulWithoutJustificationOrAuditExposure() throws Exception {
        var r=review();admin();decisions.reject(r.getId(),"PRIVATE ADMIN REASON");SecurityContextHolder.clearContext();
        state(r.getPaymentId(),"REJECTED","UNSUCCESSFUL");String body=mvc.perform(getAs(sender,r.getPaymentId())).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("PRIVATE ADMIN REASON","justification","audit","modelVersion","riskProbability");assertThat(count("ledger_journals",r.getPaymentId())).isZero();integrity();
    }
    @Test void insufficientFundsAfterApprovalMapsFinancialRejection() throws Exception {
        var r=review();pauseKick();admin();decisions.approve(r.getId(),"Reviewed evidence");
        var spend=review("99.50");resume();decisions.approve(spend.getId(),"Other valid transfer");SecurityContextHolder.clearContext();recovery.attemptPayment(r.getPaymentId());
        state(r.getPaymentId(),"REJECTED","UNSUCCESSFUL");assertThat(reviews.findById(r.getId()).orElseThrow().getStatus()).isEqualTo(FraudReviewStatus.APPROVED);integrity();
    }
    @Test void lowRiskPostingStillCompletesNormally() throws Exception {
        UUID id=pending();consumer.processOnce(record(event(id,"LOW_RISK")));state(id,"COMPLETED","COMPLETED");integrity();
    }
    @Test void listsBatchOnlyAuthorizedPendingPaymentsAndPreservePagination() throws Exception {
        var r=review();UUID other=pending();clearInvocations(lifecycles);
        mvc.perform(get("/api/payments").header("Authorization","Bearer "+token(sender)).param("page","0").param("size","20"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(3))
            .andExpect(jsonPath("$.content[?(@.id=='"+r.getPaymentId()+"')].lifecycleStatus").value(org.hamcrest.Matchers.contains("UNDER_REVIEW")))
            .andExpect(jsonPath("$.content[?(@.id=='"+other+"')].lifecycleStatus").value(org.hamcrest.Matchers.contains("PROCESSING")));
        verify(lifecycles,times(1)).pendingReviewPayments(argThat(ids->ids.size()==2 && ids.contains(r.getPaymentId()) && ids.contains(other)));
    }
    @Test void unrelatedCustomersCannotQueryLifecycleOrListOtherOwners() throws Exception {
        var r=review();User stranger=user();
        for(UUID id:List.of(r.getPaymentId(),UUID.randomUUID()))mvc.perform(getAs(stranger,id)).andExpect(status().isNotFound());
        mvc.perform(get("/api/payments").header("Authorization","Bearer "+token(stranger)).param("ownerId",sender.getId().toString()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
    }
    @Test void missingJwtAdministratorAndSuspendedCustomerAreRejected() throws Exception {
        var r=review();mvc.perform(get("/api/payments/"+r.getPaymentId())).andExpect(status().isUnauthorized());
        mvc.perform(getAs(admin,r.getPaymentId())).andExpect(status().isForbidden());String stale=token(sender);
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",sender.getId());mvc.perform(get("/api/payments/"+r.getPaymentId()).header("Authorization","Bearer "+stale)).andExpect(status().isUnauthorized());
    }
    @Test void gatedHttpReplayReturnsUnderReviewWithoutPostingAndConflictingReuseFails() throws Exception {
        var r=review();mvc.perform(replay(r.getPaymentId(),"1.0")).andExpect(status().isOk()).andExpect(header().string("Idempotent-Replay","true"))
            .andExpect(jsonPath("$.lifecycleStatus").value("UNDER_REVIEW")).andExpect(jsonPath("$.id").value(r.getPaymentId().toString()));
        mvc.perform(replay(r.getPaymentId(),"2.00")).andExpect(status().isConflict());unposted(r.getPaymentId());
    }
    @Test void synchronousCreationAndIdenticalReplayKeepStatusHeadersAndOnlyOnePosting() throws Exception {
        String key=UUID.randomUUID().toString();
        var request=post("/api/payments/transfers").header("Authorization","Bearer "+token(sender)).header("Idempotency-Key",key).contentType(MediaType.APPLICATION_JSON)
            .content("{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\",\"amount\":1.01}".formatted(source,destination));
        String result=mvc.perform(request).andExpect(status().isCreated()).andExpect(header().string("Idempotent-Replay","false"))
            .andExpect(jsonPath("$.lifecycleStatus").value("COMPLETED")).andReturn().getResponse().getContentAsString();
        UUID id=UUID.fromString(JsonPath.read(result,"$.id"));mvc.perform(replay(id,"1.010")).andExpect(status().isBadRequest());
        mvc.perform(replay(id,"1.01")).andExpect(status().isOk()).andExpect(header().string("Idempotent-Replay","true"));assertThat(count("ledger_journals",id)).isEqualTo(1);integrity();
    }
    @Test void projectionFailureAfterCommitPreservesRecoveryLocationAndIntent() throws Exception {
        doThrow(new DataAccessResourceFailureException("PRIVATE PROJECTION FAILURE")).when(lifecycles).pendingReviewPayments(anyCollection());
        var result=mvc.perform(post("/api/payments/transfers").header("Authorization","Bearer "+token(sender)).header("Idempotency-Key","projection-failure").contentType(MediaType.APPLICATION_JSON)
            .content("{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\",\"amount\":1.00}".formatted(source,destination)))
            .andExpect(status().isServiceUnavailable()).andExpect(header().exists("Location")).andExpect(header().string("Idempotent-Replay","false"))
            .andReturn().getResponse();assertThat(result.getContentAsString()).doesNotContain("PRIVATE PROJECTION FAILURE");
        UUID id=UUID.fromString(result.getHeader("Location").replaceAll(".*/",""));doCallRealMethod().when(lifecycles).pendingReviewPayments(anyCollection());
        state(id,"COMPLETED","COMPLETED");mvc.perform(replay(id,"1.00")).andExpect(status().isOk());assertThat(count("ledger_journals",id)).isEqualTo(1);integrity();
    }
}

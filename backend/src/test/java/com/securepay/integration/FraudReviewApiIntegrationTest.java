package com.securepay.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.http.MediaType;
import com.securepay.mapper.UserMapper;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
class FraudReviewApiIntegrationTest extends AbstractIntegrationTest {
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
    @MockitoSpyBean FraudReviewExecutionService recovery;
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired com.securepay.security.JwtService jwtService;
    @Autowired org.springframework.security.oauth2.jwt.JwtEncoder encoder;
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
    private void integrity() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bank_accounts b WHERE b.balance<0 OR b.balance<>(SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0) FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id WHERE a.bank_account_id=b.id)",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments p WHERE (SELECT count(*) FROM ledger_journals j WHERE j.payment_id=p.id)<>CASE p.status WHEN 'COMPLETED' THEN 1 ELSE 0 END",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM (SELECT j.id FROM ledger_journals j JOIN payments p ON p.id=j.payment_id LEFT JOIN ledger_entries e ON e.journal_id=j.id GROUP BY j.id,p.amount HAVING count(e.id)<>2 OR coalesce(sum(e.amount) FILTER(WHERE e.side='DEBIT'),0)<>p.amount OR coalesce(sum(e.amount) FILTER(WHERE e.side='CREDIT'),0)<>p.amount) bad",Long.class)).isZero();
    }

    private String token(User user) { return sessionToken(users.findById(user.getId()).orElseThrow()); }
    private MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        return request.header("Authorization","Bearer "+token(admin));
    }
    private MockHttpServletRequestBuilder decision(UUID id,String command,String reason) {
        return asAdmin(post("/api/admin/fraud-reviews/"+id+"/"+command)).contentType(MediaType.APPLICATION_JSON)
            .content(JSON.writeValueAsString(JSON.createObjectNode().put("justification",reason)));
    }
    private List<MockHttpServletRequestBuilder> endpoints(UUID id) {
        return List.of(get("/api/admin/fraud-reviews"),get("/api/admin/fraud-reviews/"+id),get("/api/admin/audit-logs"),
            post("/api/admin/fraud-reviews/"+id+"/approve").contentType(MediaType.APPLICATION_JSON).content("{\"justification\":\"Evidence\"}"),
            post("/api/admin/fraud-reviews/"+id+"/reject").contentType(MediaType.APPLICATION_JSON).content("{\"justification\":\"Evidence\"}"));
    }
    @ParameterizedTest @ValueSource(strings={"MISSING","INVALID","CUSTOMER","SUSPENDED","DEMOTED","DELETED","EXPIRED"})
    void allEndpointsEnforceAuthenticationRoleAndCurrentEligibility(String kind) throws Exception {
        var r=review();String bearer=token(admin);
        switch(kind) {
            case "INVALID" -> bearer="invalid";
            case "CUSTOMER" -> bearer=token(customer);
            case "SUSPENDED" -> jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",admin.getId());
            case "DEMOTED" -> jdbc.update("UPDATE users SET role='CUSTOMER' WHERE id=?",admin.getId());
            case "DELETED" -> {
                // A valid signed token for a previously deleted, unrelated administrator.
                var former=user();jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?",former.getId());bearer=token(former);users.deleteById(former.getId());
            }
            case "EXPIRED" -> {
                var claims=org.springframework.security.oauth2.jwt.JwtClaimsSet.builder()
                    .issuer("securepay").audience(List.of("securepay-api")).subject(admin.getId().toString())
                    .issuedAt(Instant.now().minusSeconds(600)).expiresAt(Instant.now().minusSeconds(120))
                    .id(UUID.randomUUID().toString()).claim("role","ADMIN").build();
                var header=org.springframework.security.oauth2.jwt.JwsHeader.with(org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256).type("JWT").build();
                bearer=encoder.encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(header,claims)).getTokenValue();
            }
            default -> { }
        }
        int expected=Set.of("MISSING","INVALID","EXPIRED","SUSPENDED","DEMOTED","DELETED").contains(kind) ? 401 : 403;
        for(var endpoint:endpoints(r.getId())) {
            if(!kind.equals("MISSING")) endpoint.header("Authorization","Bearer "+bearer);
            mvc.perform(endpoint).andExpect(status().is(expected));
        }
        unposted(r.getPaymentId());
    }
    @Test void pendingInvestigationHasExactOriginalEvidenceAndNoSensitiveFields() throws Exception {
        var r=review("1.01");
        String body=mvc.perform(asAdmin(get("/api/admin/fraud-reviews/"+r.getId())))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.review.id").value(r.getId().toString()))
            .andExpect(jsonPath("$.review.status").value("PENDING"))
            .andExpect(jsonPath("$.review.workflowStage").value("REVIEW_REQUIRED"))
            .andExpect(jsonPath("$.review.executionStage").isEmpty()).andExpect(jsonPath("$.execution").isEmpty())
            .andExpect(jsonPath("$.assessment.outcome").value("REVIEW_REQUIRED"))
            .andExpect(jsonPath("$.assessment.modelVersion").value("test-only-model"))
            .andExpect(jsonPath("$.assessment.riskProbability").value(0.9))
            .andExpect(jsonPath("$.assessment.threshold").value(0.5))
            .andExpect(jsonPath("$.assessment.senderBalanceSnapshot").value(100.0))
            .andExpect(jsonPath("$.assessment.recipientBalanceSnapshot").value(0))
            .andExpect(jsonPath("$.payment.sourceAccountId").value(source.toString()))
            .andExpect(jsonPath("$.payment.amount").value(1.01))
            .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("password","email","requestHash","resultHash","modelDigest","leaseToken","databaseRole","idempotencyKey","test-only-hash");
        unposted(r.getPaymentId());
    }
    @Test void reviewPaginationAndAllFiltersAreDeterministicAndBounded() throws Exception {
        var first=review();var second=review();var third=review();
        var expected=jdbc.queryForList("SELECT id::text FROM fraud_reviews ORDER BY created_at DESC,id DESC",String.class);
        for(int page=0;page<3;page++) {
            mvc.perform(asAdmin(get("/api/admin/fraud-reviews").param("page",""+page).param("size","1").param("status","PENDING")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].id").value(expected.get(page)))
                .andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.totalElements").value(3)).andExpect(jsonPath("$.totalPages").value(3));
        }
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews").param("paymentId",second.getPaymentId().toString())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content.length()").value(1)).andExpect(jsonPath("$.content[0].id").value(second.getId().toString()));
        mvc.perform(decision(first.getId(),"reject","Reviewed" )).andExpect(status().isOk());
        String time=jdbc.queryForObject("SELECT created_at FROM fraud_reviews WHERE id=?",java.sql.Timestamp.class,first.getId()).toInstant().toString();
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews").param("status","REJECTED").param("reviewerId",admin.getId().toString())
            .param("createdFrom",time).param("createdTo",Instant.now().plusSeconds(1).toString())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].id").value(first.getId().toString())).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews").param("createdTo",time))).andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews").param("page","100").param("size","100")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty()).andExpect(jsonPath("$.totalElements").value(3));
    }
    @Test void auditHistoryUsesSafeDtoAndSupportsAllFilters() throws Exception {
        var r=review();mvc.perform(decision(r.getId(),"reject","Evidence reviewed")).andExpect(status().isOk());
        var expected=jdbc.queryForList("SELECT id::text FROM audit_logs WHERE review_id=? ORDER BY recorded_at DESC,id DESC",String.class,r.getId());
        for(int page=0;page<2;page++) {
            String body=mvc.perform(asAdmin(get("/api/admin/audit-logs").param("reviewId",r.getId().toString()).param("page",""+page).param("size","1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].id").value(expected.get(page)))
                .andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.totalElements").value(2)).andExpect(jsonPath("$.totalPages").value(2)).andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain("databaseRole","password","email","modelDigest","requestHash");
        }
        String from=jdbc.queryForObject("SELECT recorded_at FROM audit_logs WHERE review_id=? AND new_status='REJECTED'",java.sql.Timestamp.class,r.getId()).toInstant().toString();
        mvc.perform(asAdmin(get("/api/admin/audit-logs").param("reviewId",r.getId().toString()).param("paymentId",r.getPaymentId().toString())
            .param("actorId",admin.getId().toString()).param("action","REVIEW_REJECTED").param("recordedFrom",from).param("recordedTo",Instant.now().plusSeconds(1).toString())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].actorId").value(admin.getId().toString()))
            .andExpect(jsonPath("$.content[0].justification").value("Evidence reviewed"))
            .andExpect(jsonPath("$.content[0].previousStatus").value("PENDING"));
        mvc.perform(asAdmin(get("/api/admin/audit-logs").param("recordedTo",from).param("action","REVIEW_REJECTED")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
        mvc.perform(asAdmin(get("/api/admin/audit-logs").param("reviewId",UUID.randomUUID().toString())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"page=-1","size=0","size=101","page=2147483647&size=100","status=UNKNOWN","status=","paymentId=invalid","reviewerId=invalid","createdFrom=bad","createdFrom=2026-01-02T00:00:00Z&createdTo=2026-01-01T00:00:00Z","sort=password","size=1&size=2"})
    void invalidReviewFiltersReturnSanitized400(String query) throws Exception {
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews?"+query))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
    }
    @ParameterizedTest @ValueSource(strings={"page=-1","size=101","action=DELETE","reviewId=bad","actorId=bad","recordedFrom=bad","recordedFrom=2026-01-02T00:00:00Z&recordedTo=2026-01-01T00:00:00Z","unknown=value","action=","page=0&page=1"})
    void invalidAuditFiltersReturn400(String query) throws Exception {
        mvc.perform(asAdmin(get("/api/admin/audit-logs?"+query))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
    }
    @ParameterizedTest @ValueSource(strings={"approve","reject"})
    void commandsReturn200AndIdenticalReplayButConflictsReturn409(String command) throws Exception {
        var r=review();String expected=command.equals("approve") ? "APPROVED" : "REJECTED";
        mvc.perform(decision(r.getId(),command," Evidence reviewed "))
            .andExpect(status().isOk()).andExpect(header().string("Idempotent-Replay","false")).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.status").value(expected)).andExpect(jsonPath("$.replayed").value(false));
        mvc.perform(decision(r.getId(),command,"Evidence reviewed"))
            .andExpect(status().isOk()).andExpect(header().string("Idempotent-Replay","true"))
            .andExpect(jsonPath("$.replayed").value(true));
        mvc.perform(decision(r.getId(),command,"Different reason")).andExpect(status().isConflict()).andExpect(jsonPath("$.status").value(409));
        mvc.perform(decision(r.getId(),command.equals("approve") ? "reject" : "approve","Evidence reviewed")).andExpect(status().isConflict());
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews/"+r.getId())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.review.status").value(expected))
            .andExpect(jsonPath("$.execution.stage").value("DONE"))
            .andExpect(jsonPath("$.assessment.outcome").value("REVIEW_REQUIRED"));
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);integrity();
    }
    @Test void approvedIntentCanStillBePendingAndLaterInsufficientFundsIsFinancialRejection() throws Exception {
        var r=review();pauseKick();
        mvc.perform(decision(r.getId(),"approve","Evidence reviewed")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.paymentStatus").value("PENDING"));
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews/"+r.getId()))).andExpect(status().isOk())
            .andExpect(jsonPath("$.execution.stage").value("READY")).andExpect(jsonPath("$.execution.attempts").value(0));
        var spend=review("99.50");resume();mvc.perform(decision(spend.getId(),"approve","Other legitimate transfer")).andExpect(status().isOk());
        mvc.perform(decision(r.getId(),"approve","Evidence reviewed")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.paymentStatus").value("REJECTED"));
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews/"+r.getId()))).andExpect(status().isOk())
            .andExpect(jsonPath("$.payment.failureCode").value("INSUFFICIENT_FUNDS")).andExpect(jsonPath("$.review.status").value("APPROVED"));
        assertThat(count("ledger_journals",r.getPaymentId())).isZero();integrity();
    }
    @Test void callerSuppliedReviewerCannotChangeAuthenticatedDecisionActor() throws Exception {
        var r=review();
        mvc.perform(asAdmin(post("/api/admin/fraud-reviews/"+r.getId()+"/reject").param("reviewerId",customer.getId().toString()))
            .contentType(MediaType.APPLICATION_JSON).content("{\"justification\":\"Evidence reviewed\",\"reviewerId\":\""+customer.getId()+"\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(asAdmin(post("/api/admin/fraud-reviews/"+r.getId()+"/reject").param("reviewerId",customer.getId().toString()))
            .contentType(MediaType.APPLICATION_JSON).content("{\"justification\":\"Evidence reviewed\"}"))
            .andExpect(status().isOk());
        assertThat(reviews.findById(r.getId()).orElseThrow().getReviewerId()).isEqualTo(admin.getId());
        assertThat(jdbc.queryForObject("SELECT actor_id FROM audit_logs WHERE review_id=? AND action='REVIEW_REJECTED'",UUID.class,r.getId())).isEqualTo(admin.getId());
    }
    @Test void missingResourcesAndMalformedIdsHaveConsistentErrors() throws Exception {
        UUID missing=UUID.randomUUID();
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews/"+missing))).andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Fraud review not found"));
        for(String action:List.of("approve","reject")) mvc.perform(decision(missing,action,"Evidence")).andExpect(status().isNotFound());
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews/not-a-uuid"))).andExpect(status().isBadRequest());
    }
    @ParameterizedTest @ValueSource(strings={"{}","{\"justification\":null}","{\"justification\":\" \"}","{\"justification\":42}","bad"})
    void invalidDecisionBodiesReturn400WithoutChangingState(String body) throws Exception {
        var r=review();
        mvc.perform(asAdmin(post("/api/admin/fraud-reviews/"+r.getId()+"/approve")).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        assertThat(reviews.findById(r.getId()).orElseThrow().getStatus()).isEqualTo(FraudReviewStatus.PENDING);unposted(r.getPaymentId());
    }
    @Test void oversizedAndMissingBodyAreRejected() throws Exception {
        var r=review();mvc.perform(decision(r.getId(),"reject","x".repeat(2001))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.validationErrors.justification").exists());
        mvc.perform(asAdmin(post("/api/admin/fraud-reviews/"+r.getId()+"/reject")).contentType(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest());
    }
    @Test void monetaryValuesKeepAllDigitsInHttpJson() throws Exception {
        admin();funding.fund(admin.getId(),source,new BigDecimal("99999999999999899.99"),"maximum-fixture");SecurityContextHolder.clearContext();
        var r=review("99999999999999999.99");
        String body=mvc.perform(asAdmin(get("/api/admin/fraud-reviews/"+r.getId()))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).contains("\"amount\":99999999999999999.99", "\"senderBalanceSnapshot\":99999999999999999.99");
        integrity();
    }
    @Test void heldExecutionIsDistinctFromFinalApprovalAndFinancialCompletion() throws Exception {
        var r=review();pauseKick();mvc.perform(decision(r.getId(),"approve","Evidence")).andExpect(status().isOk());
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",sender.getId());resume();recovery.recoverOne();
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews/"+r.getId()))).andExpect(status().isOk())
            .andExpect(jsonPath("$.review.status").value("APPROVED")).andExpect(jsonPath("$.payment.status").value("PENDING"))
            .andExpect(jsonPath("$.execution.stage").value("HELD")).andExpect(jsonPath("$.execution.nextAttemptAt").isEmpty());
        unposted(r.getPaymentId());
    }
    @Test void extremeDatesAreValidatedBeforeDatabaseConversion() throws Exception {
        mvc.perform(asAdmin(get("/api/admin/fraud-reviews").param("createdFrom","+999999999-01-01T00:00:00Z"))).andExpect(status().isBadRequest());
        mvc.perform(asAdmin(get("/api/admin/audit-logs").param("recordedTo","0000-01-01T00:00:00Z"))).andExpect(status().isBadRequest());
    }
    @Test void identicalConcurrentHttpDecisionsPostOnlyOnce() throws Exception {
        var r=review();String bearer=token(admin);var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
        try {
            var jobs=new ArrayList<Future<Integer>>();
            for(int i=0;i<2;i++) jobs.add(pool.submit(() -> {
                start.await();return mvc.perform(post("/api/admin/fraud-reviews/"+r.getId()+"/approve").header("Authorization","Bearer "+bearer)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"justification\":\"Evidence\"}")).andReturn().getResponse().getStatus();
            }));
            start.countDown();for(var job:jobs) assertThat(job.get(20,TimeUnit.SECONDS)).isEqualTo(200);
        } finally { pool.shutdownNow(); }
        assertThat(count("ledger_journals",r.getPaymentId())).isEqualTo(1);assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);integrity();
    }
    @Test void normalizedMaximumLengthJustificationMatchesServiceContract() throws Exception {
        var r=review();mvc.perform(decision(r.getId(),"reject","  "+"x".repeat(2000)+"  ")).andExpect(status().isOk());
        mvc.perform(decision(r.getId(),"reject","x".repeat(2000))).andExpect(status().isOk()).andExpect(header().string("Idempotent-Replay","true"));
    }
    @Test void staleAdminCannotReplayDecisionOrReadItsAudit() throws Exception {
        var r=review();String bearer=token(admin);mvc.perform(decision(r.getId(),"reject","Evidence")).andExpect(status().isOk());
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",admin.getId());
        mvc.perform(post("/api/admin/fraud-reviews/"+r.getId()+"/reject").header("Authorization","Bearer "+bearer)
            .contentType(MediaType.APPLICATION_JSON).content("{\"justification\":\"Evidence\"}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/audit-logs").header("Authorization","Bearer "+bearer)).andExpect(status().isUnauthorized());
        assertThat(count("audit_logs",r.getPaymentId())).isEqualTo(2);
    }
}

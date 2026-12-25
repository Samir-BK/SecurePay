package com.securepay.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import com.securepay.config.*;
import com.securepay.entity.*;
import com.securepay.enums.*;
import com.securepay.event.*;
import com.securepay.mapper.UserMapper;
import com.securepay.repository.*;
import com.securepay.security.JwtService;
import com.securepay.service.*;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties={"securepay.transfers.async-enabled=true","securepay.transfers.policy-version=test-policy"})
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class AsyncTransferIntegrationTest {
    @Container @ServiceConnection static final PostgreSQLContainer postgres=new PostgreSQLContainer("postgres:17");
    @Container static final KafkaContainer kafka=new KafkaContainer("apache/kafka:4.4.0");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        byte[] key=new byte[32]; new SecureRandom().nextBytes(key);
        String secret=Base64.getEncoder().encodeToString(key);
        registry.add("securepay.jwt.secret",() -> secret);
        registry.add("securepay.kafka.enabled",() -> false);
        registry.add("spring.kafka.bootstrap-servers",() -> "127.0.0.1:1");
        registry.add("securepay.outbox.publisher.enabled",() -> false);
        registry.add("securepay.fraud.consumer.enabled",() -> false);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;
    @Autowired UserRepository users;
    @Autowired BankAccountRepository accounts;
    @Autowired PaymentRepository payments;
    @Autowired LedgerAccountRepository ledgerAccounts;
    @Autowired LedgerJournalRepository journals;
    @Autowired LedgerEntryRepository entries;
    @Autowired TransferWorkflowRepository workflows;
    @Autowired FraudAssessmentRepository assessments;
    @Autowired FraudPolicyRepository policies;
    @Autowired TransferWorkflowStore store;
    @Autowired TransferWorkflowService workflowService;
    @Autowired AccountService accountService;
    @Autowired TransferService transfers;
    @Autowired SimulatedFundingService funding;
    @Autowired LedgerPostingService posting;
    @Autowired OutboxRelayRepository relay;
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private User sender,recipient,admin;
    private UUID source,destination;
    private byte[] digest;

    @BeforeEach void setUp() throws Exception {
        try (var connection=dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).contains(":"+postgres.getMappedPort(5432)+"/");
        }
        // Only this test's disposable schema is reset; immutable history guards stay enabled in every case.
        jdbc.execute("DROP SCHEMA public CASCADE"); jdbc.execute("CREATE SCHEMA public");
        Flyway.configure().dataSource(dataSource).load().migrate();
        assertThat(policies.count()).isZero(); // No default-allow policy in V5.
        sender=user(); recipient=user(); admin=user();
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?",admin.getId());
        source=accountService.createAccount(sender.getId()).id();
        destination=accountService.createAccount(recipient.getId()).id();
        authenticate(admin.getId(),"ADMIN");
        funding.fund(admin.getId(),source,new BigDecimal("100.00"),"seed");
        digest=new byte[32]; Arrays.fill(digest,(byte)7);
        jdbc.update("""
                INSERT INTO fraud_policies(policy_version,model_version,model_digest,low_risk_threshold,approved_at,enabled)
                VALUES ('test-policy','test-only-model',?,0.500000,clock_timestamp(),true)
                """,digest);
        authenticate(sender.getId(),"CUSTOMER");
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private User user() { return users.saveAndFlush(new User("Async","Test",UUID.randomUUID()+"@example.com","test-only-hash")); }
    private void authenticate(UUID actor,String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor.toString(),"unused",
                List.of(new SimpleGrantedAuthority("ROLE_"+role))));
    }
    private void activate() {
        if (!store.asynchronousMode()) jdbc.update("UPDATE transfer_execution_control SET mode='ASYNCHRONOUS',policy_version='test-policy' WHERE singleton");
    }
    private com.securepay.dto.response.PaymentResponse accept(String amount,String key) {
        activate(); return transfers.transfer(sender.getId(),source,destination,new BigDecimal(amount),key);
    }
    @Autowired private com.securepay.service.AuthSessionService authSessions;
    private String sessionToken(User user) { return authSessions.login(UserMapper.toResponse(user),null).auth().accessToken(); }
    private String token(User user) { return sessionToken(users.findById(user.getId()).orElseThrow()); }
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(String key,String amount) {
        return post("/api/payments/transfers").header("Authorization","Bearer "+token(sender))
                .header("Idempotency-Key",key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\",\"amount\":%s}".formatted(source,destination,amount));
    }
    private long count(String table,UUID payment) {
        return jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE payment_id=?",Long.class,payment);
    }
    private void balances(String from,String to) {
        assertThat(accounts.findById(source).orElseThrow().getBalance()).isEqualByComparingTo(from);
        assertThat(accounts.findById(destination).orElseThrow().getBalance()).isEqualByComparingTo(to);
    }
    private void result(UUID payment,String outcome,String score,String model) {
        // Test-only signed-service-result surrogate. No runtime assessor or approval stub is installed.
        jdbc.update("""
                UPDATE transfer_assessments SET result_event_id=?,result_hash=?,outcome=?,risk_score=?,
                    result_model_version=?,result_model_digest=?,result_threshold=0.500000,received_at=clock_timestamp(),error_code=?
                WHERE payment_id=?
                """,UUID.randomUUID(),new byte[32],outcome,score==null ? null : new BigDecimal(score),
                model,model==null ? null : digest,outcome.equals("ERROR") ? "MODEL_UNAVAILABLE" : null,payment);
    }

    @Test void httpAcceptanceAndReplayPreserveContractsWithoutPosting() throws Exception {
        activate();
        var first=mvc.perform(request("http","0.01")).andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replay","false"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.requestHash").doesNotExist()).andExpect(jsonPath("$.workflow").doesNotExist())
                .andReturn().getResponse();
        UUID payment=UUID.fromString(JSON.readTree(first.getContentAsString()).get("id").asText());
        mvc.perform(request("http","0.01")).andExpect(status().isOk())
                .andExpect(header().string("Location","http://localhost/api/payments/"+payment))
                .andExpect(header().string("Idempotent-Replay","true")).andExpect(jsonPath("$.id").value(payment.toString()));
        assertThat(workflows.findById(payment).orElseThrow().getStage()).isEqualTo(TransferStage.AWAITING_ASSESSMENT);
        assertThat(assessments.count()).isEqualTo(1);
        assertThat(count("outbox_events",payment)).isEqualTo(1);
        assertThat(count("ledger_journals",payment)).isZero();
        balances("100.00","0.00");
    }

    @Test void conflictingKeysAndOwnershipStillRejectWithoutAnotherWorkflow() throws Exception {
        activate(); mvc.perform(request("same","1.00")).andExpect(status().isCreated());
        mvc.perform(request("same","2.00")).andExpect(status().isConflict());
        mvc.perform(request("same","1.00").with(mock -> {
            mock.removeHeader("Authorization");
            mock.addHeader("Authorization","Bearer "+token(recipient));
            return mock;
        })).andExpect(status().isNotFound());
        // The session must exist before suspension; suspended users cannot open one.
        var beforeSuspension = request("same","1.00");
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",sender.getId());
        mvc.perform(beforeSuspension).andExpect(status().isUnauthorized());
        assertThat(workflows.count()).isEqualTo(1);
        balances("100.00","0.00");
    }

    @Test void requestInsertFailureRollsBackPaymentWorkflowAndAssessmentTogether() {
        activate();
        jdbc.execute("""
                CREATE FUNCTION reject_test_request() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
                  IF NEW.event_type='PaymentRequested.v2' THEN RAISE EXCEPTION 'injected request failure' USING ERRCODE='23514'; END IF;
                  RETURN NEW; END $$
                """);
        jdbc.execute("CREATE TRIGGER fail_request BEFORE INSERT ON outbox_events FOR EACH ROW EXECUTE FUNCTION reject_test_request()");
        assertThrows(DataAccessException.class,() -> accept("1.00","rollback"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments WHERE type='TRANSFER'",Integer.class)).isZero();
        assertThat(workflows.count()).isZero(); assertThat(assessments.count()).isZero();
        balances("100.00","0.00");
        jdbc.execute("DROP TRIGGER fail_request ON outbox_events");
        assertThat(accept("1.00","rollback").status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(workflows.count()).isEqualTo(1);
    }

    @Test void concurrentDuplicatesCommitOneAssessmentAndOneRequest() throws Exception {
        activate(); var workers=Executors.newFixedThreadPool(4);
        try {
            var jobs=new ArrayList<Future<UUID>>();
            for (int i=0;i<8;i++) jobs.add(workers.submit(() -> {
                authenticate(sender.getId(),"CUSTOMER");
                try { return transfers.transfer(sender.getId(),source,destination,BigDecimal.ONE,"concurrent").id(); }
                finally { SecurityContextHolder.clearContext(); }
            }));
            Set<UUID> ids=new HashSet<>(); for (var job : jobs) ids.add(job.get(15,TimeUnit.SECONDS));
            assertThat(ids).hasSize(1); assertThat(assessments.count()).isEqualTo(1);
            assertThat(count("outbox_events",ids.iterator().next())).isEqualTo(1);
            balances("100.00","0.00");
        } finally { workers.shutdownNow(); }
    }

    @ParameterizedTest
    @ValueSource(strings={"NO_RESULT","REVIEW_REQUIRED","ERROR","WRONG_MODEL","HIGH_SCORE","REVOKED","EXPIRED","HOLD"})
    void everyUnapprovedPathStaysPending(String scenario) throws Exception {
        activate(); UUID payment;
        if (scenario.equals("EXPIRED")) {
            var shortService=new TransferWorkflowService(store,new TransferWorkflowProperties(true,"test-policy",Duration.ofMillis(150)));
            payment=new TransferService(users,accounts,payments,posting,transactions,shortService)
                    .transfer(sender.getId(),source,destination,BigDecimal.ONE,"blocked").id();
        } else payment=accept("1.00","blocked").id();
        if (!scenario.equals("NO_RESULT")) result(payment,scenario.equals("REVIEW_REQUIRED") ? "REVIEW_REQUIRED" : scenario.equals("ERROR") ? "ERROR" : "LOW_RISK",
                scenario.equals("ERROR") ? null : scenario.equals("HIGH_SCORE") || scenario.equals("REVIEW_REQUIRED") ? "0.900000" : "0.100000",
                scenario.equals("ERROR") ? null : scenario.equals("WRONG_MODEL") ? "wrong-model" : "test-only-model");
        if (scenario.equals("REVOKED")) jdbc.update("UPDATE fraud_policies SET enabled=false,revoked_at=clock_timestamp()");
        if (scenario.equals("EXPIRED")) Thread.sleep(200);
        if (scenario.equals("HOLD")) jdbc.update("UPDATE transfer_workflows SET stage='TECHNICAL_HOLD',version=version+1 WHERE payment_id=?",payment);
        assertThat(posting.postTransfer(sender.getId(),payment).status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(transfers.transfer(sender.getId(),source,destination,BigDecimal.ONE,"blocked").status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(count("ledger_journals",payment)).isZero();
        assertThat(assessments.findAll().getFirst().getConsumedAt()).isNull();
        balances("100.00","0.00");
    }

    @Test void validAssessmentPermitsOnlyFreshAtomicPostingAndBindsTerminalCausation() {
        UUID payment=accept("0.01","approved").id(); result(payment,"LOW_RISK","0.100000","test-only-model");
        // HTTP replay is status-only even when a result has been stored. It never substitutes for the consumer.
        assertThat(transfers.transfer(sender.getId(),source,destination,new BigDecimal("0.01"),"approved").status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(posting.postTransfer(sender.getId(),payment).status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(posting.postTransfer(sender.getId(),payment).status()).isEqualTo(PaymentStatus.COMPLETED);
        balances("99.99","0.01");
        assertThat(count("ledger_journals",payment)).isEqualTo(1);
        assertThat(workflows.findById(payment).orElseThrow().getStage()).isEqualTo(TransferStage.COMPLETED);
        assertThat(jdbc.queryForList("SELECT event_sequence FROM outbox_events WHERE payment_id=? ORDER BY event_sequence",Long.class,payment)).containsExactly(1L,2L);
        UUID resultId=assessments.findAll().getFirst().getResultEventId();
        assertThat(jdbc.queryForObject("SELECT transport_envelope->>'causationId' FROM outbox_events WHERE payment_id=? AND event_type='PaymentCompleted.v1'",String.class,payment)).isEqualTo(resultId.toString());
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE transfer_assessments SET risk_score=0.000000 WHERE payment_id=?",payment));
        assertThrows(DataAccessException.class,() -> jdbc.update("DELETE FROM transfer_workflows WHERE payment_id=?",payment));
        jdbc.update("UPDATE fraud_policies SET enabled=false,revoked_at=clock_timestamp()"); // Historical authorization stays valid.
        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.COMPLETED);
    }

    @Test void businessRejectionRemainsDurableAfterSuccessfulAssessment() {
        UUID payment=accept("75.00","insufficient").id(); result(payment,"LOW_RISK","0.100000","test-only-model");
        UUID other=accept("50.00","prior-spending").id(); result(other,"LOW_RISK","0.100000","test-only-model");
        assertThat(posting.postTransfer(sender.getId(),other).status()).isEqualTo(PaymentStatus.COMPLETED);
        var response=posting.postTransfer(sender.getId(),payment);
        assertThat(response.status()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(response.failureCode()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(count("ledger_journals",payment)).isZero();
        assertThat(count("outbox_events",payment)).isEqualTo(2);
        balances("50.00","50.00");
    }

    @Test void concurrentApprovedSpendingRechecksFundsWithoutReservations() throws Exception {
        UUID one=accept("75.00","spend-one").id(),two=accept("75.00","spend-two").id();
        balances("100.00","0.00");
        result(one,"LOW_RISK","0.100000","test-only-model"); result(two,"LOW_RISK","0.100000","test-only-model");
        var executor=Executors.newFixedThreadPool(2);
        try {
            var results=new ArrayList<Future<PaymentStatus>>();
            for (UUID id : List.of(one,two)) results.add(executor.submit(() -> {
                authenticate(sender.getId(),"CUSTOMER");
                try { return posting.postTransfer(sender.getId(),id).status(); }
                finally { SecurityContextHolder.clearContext(); }
            }));
            assertThat(List.of(results.get(0).get(10,TimeUnit.SECONDS),results.get(1).get(10,TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(PaymentStatus.COMPLETED,PaymentStatus.REJECTED);
            balances("25.00","75.00");
        } finally { executor.shutdownNow(); }
    }

    @Test void approvalConsumptionRollsBackWhenTerminalOutboxFails() {
        UUID payment=accept("1.00","post-rollback").id(); result(payment,"LOW_RISK","0.100000","test-only-model");
        var broken=org.mockito.Mockito.mock(OutboxEventRepository.class);
        org.mockito.Mockito.when(broken.saveAndFlush(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("injected outcome failure"));
        var failed=new LedgerPostingService(users,accounts,payments,ledgerAccounts,journals,entries,broken,transactions,workflowService);
        assertThrows(DataAccessException.class,() -> failed.postTransfer(sender.getId(),payment));
        assertThat(assessments.findAll().getFirst().getConsumedAt()).isNull();
        assertThat(workflows.findById(payment).orElseThrow().getStage()).isEqualTo(TransferStage.AWAITING_ASSESSMENT);
        assertThat(count("outbox_events",payment)).isEqualTo(1);
        balances("100.00","0.00");
        assertThat(posting.postTransfer(sender.getId(),payment).status()).isEqualTo(PaymentStatus.COMPLETED);
    }

    @Test void assessmentMustRemainValidAtCommitNotOnlyAtPostingStart() {
        activate();
        var shortService=new TransferWorkflowService(store,new TransferWorkflowProperties(true,"test-policy",Duration.ofSeconds(2)));
        UUID payment=new TransferService(users,accounts,payments,posting,transactions,shortService)
                .transfer(sender.getId(),source,destination,BigDecimal.ONE,"expires-at-commit").id();
        result(payment,"LOW_RISK","0.100000","test-only-model");
        jdbc.execute("""
                CREATE FUNCTION slow_test_post() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
                    PERFORM pg_sleep(2.2); RETURN NEW; END $$
                """);
        jdbc.execute("CREATE TRIGGER slow_post BEFORE INSERT ON ledger_journals FOR EACH ROW EXECUTE FUNCTION slow_test_post()");
        assertThat(assertThrows(RuntimeException.class,() -> posting.postTransfer(sender.getId(),payment)))
                .hasStackTraceContaining("expired");
        assertThat(assessments.findAll().getFirst().getConsumedAt()).isNull();
        assertThat(count("ledger_journals",payment)).isZero(); balances("100.00","0.00");
    }

    @Test void databaseRejectsBalancedJournalBypassWithoutAssessmentAndRollsEverythingBack() {
        UUID payment=accept("1.00","sql").id();
        var failure=assertThrows(RuntimeException.class,() -> new TransactionTemplate(transactions).execute(status -> {
            UUID journal=jdbc.queryForObject("INSERT INTO ledger_journals(payment_id) VALUES (?) RETURNING id",UUID.class,payment);
            UUID debit=jdbc.queryForObject("SELECT id FROM ledger_accounts WHERE bank_account_id=?",UUID.class,source);
            UUID credit=jdbc.queryForObject("SELECT id FROM ledger_accounts WHERE bank_account_id=?",UUID.class,destination);
            jdbc.update("INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount) VALUES (?,1,?,'DEBIT',1.00),(?,2,?,'CREDIT',1.00)",journal,debit,journal,credit);
            jdbc.update("UPDATE bank_accounts SET balance=balance-1 WHERE id=?",source);
            jdbc.update("UPDATE bank_accounts SET balance=balance+1 WHERE id=?",destination);
            jdbc.update("UPDATE payments SET status='COMPLETED',completed_at=clock_timestamp(),updated_at=clock_timestamp(),version=version+1 WHERE id=?",payment);
            return null;
        }));
        assertThat(failure).hasStackTraceContaining("assessment");
        assertThat(count("ledger_journals",payment)).isZero(); balances("100.00","0.00");
        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test void cutoverRequiresConvertedLegacyPendingAndCannotBeReversedOrDisabledByNodeFlag() {
        var legacy=payments.saveAndFlush(new Payment(sender,PaymentType.TRANSFER,accounts.findById(source).orElseThrow(),
                accounts.findById(destination).orElseThrow(),BigDecimal.ONE,"legacy",new byte[32]));
        assertThrows(DataAccessException.class,this::activate);
        new TransactionTemplate(transactions).execute(status -> store.prepare(legacy.getId(),"test-policy",Duration.ofMinutes(5)));
        activate();
        assertThat(posting.postTransfer(sender.getId(),legacy.getId()).status()).isEqualTo(PaymentStatus.PENDING);
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE transfer_execution_control SET mode='SYNCHRONOUS',policy_version=NULL,activated_at=NULL"));
        var off=new TransferWorkflowService(store,new TransferWorkflowProperties(false,"",Duration.ofMinutes(5)));
        var oldNode=new TransferService(users,accounts,payments,posting,transactions,off);
        assertThrows(DataAccessException.class,() -> oldNode.transfer(sender.getId(),source,destination,BigDecimal.ONE,"new-off"));
        assertThrows(RuntimeException.class,() -> payments.saveAndFlush(new Payment(sender,PaymentType.TRANSFER,
                accounts.findById(source).orElseThrow(),accounts.findById(destination).orElseThrow(),BigDecimal.ONE,"sql-without-flow",new byte[32])));
        balances("100.00","0.00");
    }

    @Test void flagsAloneDoNotCutOverAndHistoricalCompletedTransfersAreNotReassessed() {
        assertThrows(DataAccessException.class,() -> transfers.transfer(sender.getId(),source,destination,BigDecimal.ONE,"not-ready"));
        var synchronous=new TransferService(users,accounts,payments,posting,transactions,
                new TransferWorkflowService(store,new TransferWorkflowProperties(false,"",Duration.ofMinutes(5))));
        UUID old=synchronous.transfer(sender.getId(),source,destination,BigDecimal.ONE,"old-sync").id();
        activate();
        assertThat(transfers.transfer(sender.getId(),source,destination,BigDecimal.ONE,"old-sync").status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(workflows.count()).isZero(); assertThat(count("ledger_journals",old)).isEqualTo(1);
    }

    @Test void missingPolicyDoesNotEnableCutoverAndPrecisionConstraintsStayExact() {
        jdbc.update("UPDATE fraud_policies SET enabled=false");
        assertThrows(DataAccessException.class,this::activate);
        assertThat(store.asynchronousMode()).isFalse();
        jdbc.update("UPDATE fraud_policies SET enabled=true");
        UUID payment=accept("1.00","precision").id();
        assertThrows(DataAccessException.class,() -> result(payment,"LOW_RISK","0.1234567","test-only-model"));
        assertThat(posting.postTransfer(sender.getId(),payment).status()).isEqualTo(PaymentStatus.PENDING);
        balances("100.00","0.00");
    }

    @ParameterizedTest @ValueSource(strings={"0.01","99999999999999999.99"})
    void requestPublicationUsesStableMinimalSchemaAndFundingStaysOnTerminalTopic(String amount) throws Exception {
        UUID payment=accept(amount,"publish").id();
        UUID request=assessments.findAll().getFirst().getRequestEventId();
        byte[] expected=jdbc.queryForObject("SELECT transport_bytes FROM outbox_events WHERE id=?",byte[].class,request);
        var factory=new DefaultKafkaProducerFactory<String,byte[]>(Map.of("bootstrap.servers",kafka.getBootstrapServers(),"acks","all",
                "enable.idempotence",true,"max.in.flight.requests.per.connection",1),new StringSerializer(),new ByteArraySerializer());
        var heartbeat=Executors.newSingleThreadScheduledExecutor();
        try (Admin adminClient=Admin.create(Map.of("bootstrap.servers",kafka.getBootstrapServers()))) {
            if (!adminClient.listTopics().names().get(10,TimeUnit.SECONDS).contains(KafkaTopicConfig.PAYMENT_REQUESTS))
                adminClient.createTopics(List.of(new NewTopic(KafkaTopicConfig.PAYMENT_REQUESTS,3,(short)1),new NewTopic(KafkaTopicConfig.PAYMENT_EVENTS,3,(short)1))).all().get(10,TimeUnit.SECONDS);
            var publisher=new OutboxPublisher(relay,new KafkaOutboxEventSender(new KafkaTemplate<>(factory),Duration.ofSeconds(25)),
                    new TerminalEventValidator(),new OutboxPublisherProperties(10,Duration.ofSeconds(30),Duration.ofSeconds(5),
                        Duration.ofSeconds(25),Duration.ofSeconds(1),Duration.ofMinutes(5),Duration.ofSeconds(30)),heartbeat,Clock.systemUTC());
            assertThat(publisher.publishBatch()).isEqualTo(2); // Seed funding + transfer request, no transfer outcome.
            assertThat(jdbc.queryForObject("SELECT delivery_state FROM outbox_events WHERE id=?",String.class,request)).isEqualTo("PUBLISHED");
            try (var consumer=new KafkaConsumer<String,byte[]>(Map.of("bootstrap.servers",kafka.getBootstrapServers(),"enable.auto.commit",false),new StringDeserializer(),new ByteArrayDeserializer())) {
                var parts=List.of(new TopicPartition(KafkaTopicConfig.PAYMENT_REQUESTS,0),new TopicPartition(KafkaTopicConfig.PAYMENT_REQUESTS,1),new TopicPartition(KafkaTopicConfig.PAYMENT_REQUESTS,2));
                consumer.assign(parts); consumer.seekToBeginning(parts);
                boolean found=false; long until=System.nanoTime()+Duration.ofSeconds(10).toNanos();
                while (!found && System.nanoTime()<until) for (var record : consumer.poll(Duration.ofMillis(100))) {
                    var envelope=JSON.readTree(record.value());
                    assertThat(envelope.get("eventType").asText()).isEqualTo("PaymentRequested.v2");
                    if (record.key().equals(payment.toString())) {
                        found=true; assertThat(record.value()).isEqualTo(expected);
                        assertThat(envelope.get("payload").get("amount").asText()).isEqualTo(amount);
                        assertThat(new String(record.value(),java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("idempotencyKey","password","email","jwt");
                    }
                }
                assertThat(found).isTrue();
            }
        } finally { heartbeat.shutdownNow(); factory.destroy(); }
        balances("100.00","0.00");
    }
    @Test void immutableAcceptanceSnapshotsSurviveFundingAndIdempotentReplay() {
        UUID payment=accept("10.25","snapshot").id();
        byte[] bytes=jdbc.queryForObject("SELECT transport_bytes FROM outbox_events WHERE payment_id=?",byte[].class,payment);
        assertThat(jdbc.queryForObject("SELECT payload->>'senderBalance' FROM outbox_events WHERE payment_id=?",String.class,payment)).isEqualTo("100.00");
        assertThat(jdbc.queryForObject("SELECT payload->>'recipientBalance' FROM outbox_events WHERE payment_id=?",String.class,payment)).isEqualTo("0.00");
        authenticate(admin.getId(),"ADMIN");funding.fund(admin.getId(),source,new BigDecimal("25.00"),"later-funding");
        authenticate(sender.getId(),"CUSTOMER");
        assertThat(transfers.transfer(sender.getId(),source,destination,new BigDecimal("10.25"),"snapshot").id()).isEqualTo(payment);
        assertThat(jdbc.queryForObject("SELECT transport_bytes FROM outbox_events WHERE payment_id=?",byte[].class,payment)).isEqualTo(bytes);
        assertThat(count("outbox_events",payment)).isEqualTo(1);
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE transfer_assessments SET sender_balance_snapshot=125 WHERE payment_id=?",payment));
        assertThat(count("ledger_journals",payment)).isZero();balances("125.00","0.00");
    }

    @ParameterizedTest @ValueSource(strings={"OUTSIDE_DOMAIN","THRESHOLD_EQUALITY"})
    void databaseGateRejectsUnsupportedOrBoundaryLowRiskApproval(String scenario) {
        UUID payment=accept(scenario.equals("OUTSIDE_DOMAIN") ? "101.00" : "1.00","domain").id();
        result(payment,"LOW_RISK",scenario.equals("THRESHOLD_EQUALITY") ? "0.500000" : "0.100000","test-only-model");
        assertThat(posting.postTransfer(sender.getId(),payment).status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(count("ledger_journals",payment)).isZero();balances("100.00","0.00");
    }

    @Test void recipientSnapshotPreservesMaximumDecimalPrecision() {
        authenticate(admin.getId(),"ADMIN");funding.fund(admin.getId(),destination,new BigDecimal("99999999999999999.99"),"maximum-recipient");
        authenticate(sender.getId(),"CUSTOMER");UUID payment=accept("0.01","maximum-snapshot").id();
        assertThat(jdbc.queryForObject("SELECT payload->>'recipientBalance' FROM outbox_events WHERE payment_id=?",String.class,payment)).isEqualTo("99999999999999999.99");
        assertThat(count("ledger_journals",payment)).isZero();
    }

    @Test void snapshotLocksExcludeConcurrentFundingUntilAcceptanceCommit() throws Exception {
        activate();
        var executor=Executors.newFixedThreadPool(2);
        var captured=new CountDownLatch(1);var release=new CountDownLatch(1);
        try {
            var acceptance=executor.submit(() -> new TransactionTemplate(transactions).execute(tx -> {
                Payment payment=payments.saveAndFlush(new Payment(sender,PaymentType.TRANSFER,
                    accounts.findById(source).orElseThrow(),accounts.findById(destination).orElseThrow(),
                    BigDecimal.ONE,"concurrent-snapshot",new byte[32]));
                store.prepare(payment.getId(),"test-policy",Duration.ofMinutes(5));captured.countDown();
                try { if (!release.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("Test release timeout"); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt();throw new IllegalStateException(interrupted); }
                return payment.getId();
            }));
            assertThat(captured.await(5,TimeUnit.SECONDS)).isTrue();
            var started=new CountDownLatch(1);
            var deposit=executor.submit(() -> {
                authenticate(admin.getId(),"ADMIN");started.countDown();
                try { return funding.fund(admin.getId(),source,BigDecimal.TEN,"concurrent-deposit"); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
            assertThrows(TimeoutException.class,() -> deposit.get(150,TimeUnit.MILLISECONDS));
            release.countDown();UUID payment=acceptance.get(5,TimeUnit.SECONDS);deposit.get(5,TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT payload->>'senderBalance' FROM outbox_events WHERE payment_id=?",String.class,payment)).isEqualTo("100.00");
            assertThat(jdbc.queryForObject("SELECT payload->>'recipientBalance' FROM outbox_events WHERE payment_id=?",String.class,payment)).isEqualTo("0.00");
            balances("110.00","0.00");
        } finally { release.countDown();executor.shutdownNow(); }
    }

}

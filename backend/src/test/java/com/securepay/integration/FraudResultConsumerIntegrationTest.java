package com.securepay.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import com.securepay.config.*;
import com.securepay.entity.*;
import com.securepay.enums.*;
import com.securepay.event.*;
import com.securepay.repository.*;
import com.securepay.service.*;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.*;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties={"securepay.fraud.consumer.enabled=true","securepay.fraud.consumer.listener-auto-startup=false",
        "securepay.fraud.consumer.retry-initial-delay=1h","securepay.transfers.async-enabled=false"})
@Testcontainers @DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class FraudResultConsumerIntegrationTest {
    @Container @ServiceConnection static final PostgreSQLContainer postgres=new PostgreSQLContainer("postgres:17");
    @Container static final KafkaContainer kafka=new KafkaContainer("apache/kafka:4.4.0").withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE","false");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        byte[] key=new byte[32];new SecureRandom().nextBytes(key);String secret=Base64.getEncoder().encodeToString(key);
        registry.add("securepay.jwt.secret",() -> secret);
        registry.add("securepay.kafka.enabled",() -> true);
        registry.add("spring.kafka.bootstrap-servers",kafka::getBootstrapServers);
        registry.add("securepay.outbox.publisher.enabled",() -> false);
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
    @Autowired TransferWorkflowStore store;
    @Autowired TransferWorkflowService workflows;
    @Autowired TransferWorkflowProperties transferSettings;
    @Autowired AccountService accountService;
    @Autowired SimulatedFundingService funding;
    @Autowired LedgerPostingService posting;
    @Autowired FraudResultService results;
    @Autowired FraudResultValidator validator;
    @Autowired FraudInboxRepository inbox;
    @Autowired OutboxRelayRepository outbox;
    @Autowired KafkaListenerEndpointRegistry registry;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final AtomicLong offsets=new AtomicLong();
    private User sender,recipient;
    private UUID source,destination;
    private byte[] digest;
    private DefaultKafkaProducerFactory<String,byte[]> producerFactory;
    private KafkaTemplate<String,byte[]> kafkaTemplate;

    @BeforeEach void initialize() throws Exception {
        registry.getListenerContainer("fraud-results").stop();
        try (var connection=dataSource.getConnection()) { assertThat(connection.getMetaData().getURL()).contains(":"+postgres.getMappedPort(5432)+"/"); }
        jdbc.execute("DROP SCHEMA public CASCADE");jdbc.execute("CREATE SCHEMA public");
        Flyway.configure().dataSource(dataSource).load().migrate();
        assertThat(transferSettings.asyncEnabled()).isFalse();assertThat(store.asynchronousMode()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fraud_policies",Integer.class)).isZero();
        sender=user();recipient=user();User admin=user();
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?",admin.getId());
        source=accountService.createAccount(sender.getId()).id();destination=accountService.createAccount(recipient.getId()).id();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(admin.getId().toString(),"unused",List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        funding.fund(admin.getId(),source,new BigDecimal("100.00"),"seed");SecurityContextHolder.clearContext();
        digest=new byte[32];Arrays.fill(digest,(byte)7);
        jdbc.update("INSERT INTO fraud_policies(policy_version,model_version,model_digest,low_risk_threshold,approved_at,enabled) VALUES ('test-policy','test-only-model',?,0.500000,clock_timestamp(),true)",digest);
        producerFactory=new DefaultKafkaProducerFactory<>(Map.of("bootstrap.servers",kafka.getBootstrapServers(),"acks","all","enable.idempotence",true),new StringSerializer(),new ByteArraySerializer());
        kafkaTemplate=new KafkaTemplate<>(producerFactory);
        // Previous cases used the same disposable broker, but fresh database schemas. Do not redrive old fixtures.
        try (Admin adminClient=admin()) {
            if (adminClient.listConsumerGroups().all().get(10,TimeUnit.SECONDS).stream().anyMatch(g -> g.groupId().equals(FraudInboxRepository.CONSUMER))) {
                Map<TopicPartition,OffsetSpec> latest=new HashMap<>();for (int p=0;p<3;p++) latest.put(new TopicPartition(FraudResultValidator.TOPIC,p),OffsetSpec.latest());
                Map<TopicPartition,OffsetAndMetadata> end=new HashMap<>();
                adminClient.listOffsets(latest).all().get(10,TimeUnit.SECONDS).forEach((p,o) -> end.put(p,new OffsetAndMetadata(o.offset())));
                adminClient.alterConsumerGroupOffsets(FraudInboxRepository.CONSUMER,end).all().get(10,TimeUnit.SECONDS);
            }
        }
    }
    @AfterEach void cleanup() { registry.getListenerContainer("fraud-results").stop();producerFactory.destroy();SecurityContextHolder.clearContext(); }
    private Admin admin() { return Admin.create(Map.of("bootstrap.servers",kafka.getBootstrapServers())); }
    private User user() { return users.saveAndFlush(new User("Consumer","Test",UUID.randomUUID()+"@example.com","test-only-hash")); }
    private UUID pending(String amount) { return pending(amount,Duration.ofMinutes(5)); }
    private UUID pending(String amount,Duration timeout) {
        return new TransactionTemplate(transactions).execute(status -> {
            Payment payment=payments.saveAndFlush(new Payment(sender,PaymentType.TRANSFER,accounts.findById(source).orElseThrow(),accounts.findById(destination).orElseThrow(),new BigDecimal(amount),UUID.randomUUID().toString(),new byte[32]));
            store.prepare(payment.getId(),"test-policy",timeout);return payment.getId();
        });
    }
    private ObjectNode event(UUID payment,String outcome,String score) {
        var a=jdbc.queryForMap("SELECT * FROM transfer_assessments WHERE payment_id=?",payment);
        var root=JSON.createObjectNode();
        root.put("eventId",UUID.randomUUID().toString()).put("eventType","FraudAssessmentCompleted.v1").put("schemaVersion",1)
                .put("producer","securepay-fraud").put("occurredAt",Instant.now().toString()).put("paymentId",payment.toString())
                .put("correlationId",payment.toString()).put("causationId",a.get("request_event_id").toString()).put("aggregateType","FRAUD_ASSESSMENT")
                .put("aggregateId",a.get("id").toString()).put("aggregateVersion",1).put("sequence",1);
        var payload=root.putObject("payload");payload.put("assessmentId",a.get("id").toString()).put("assessmentGeneration",1)
                .put("requestFingerprint",HexFormat.of().formatHex((byte[])a.get("request_hash"))).put("acceptedPaymentVersion",((Number)a.get("accepted_payment_version")).longValue())
                .put("policyVersion","test-policy").put("outcome",outcome);
        payload.putArray("reasonCodes");
        if (outcome.equals("ERROR")) payload.putNull("modelVersion").putNull("modelDigest").putNull("riskScore").put("errorCode","MODEL_UNAVAILABLE");
        else payload.put("modelVersion","test-only-model").put("modelDigest",HexFormat.of().formatHex(digest)).put("riskScore",score).putNull("errorCode");
        return root;
    }
    private ConsumerRecord<String,byte[]> record(ObjectNode event) { return new ConsumerRecord<>(FraudResultValidator.TOPIC,0,offsets.incrementAndGet(),event.get("paymentId").asText(),JSON.writeValueAsBytes(event)); }
    private UUID id(ObjectNode event) { return UUID.fromString(event.get("eventId").asText()); }
    private String receipt(UUID event) { return jdbc.queryForObject("SELECT outcome FROM consumer_inbox WHERE event_id=?",String.class,event); }
    private String stage(UUID payment) { return jdbc.queryForObject("SELECT stage FROM transfer_workflows WHERE payment_id=?",String.class,payment); }
    private int count(String table,UUID payment) { return jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE payment_id=?",Integer.class,payment); }
    private void balances(String from,String to) {
        assertThat(accounts.findById(source).orElseThrow().getBalance()).isEqualByComparingTo(from);
        assertThat(accounts.findById(destination).orElseThrow().getBalance()).isEqualByComparingTo(to);
    }
    private FraudResultService broken() {
        OutboxEventRepository events=mock(OutboxEventRepository.class);
        when(events.saveAndFlush(any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("test-only posting failure"));
        var failed=new LedgerPostingService(users,accounts,payments,ledgerAccounts,journals,entries,events,transactions,workflows);
        return new FraudResultService(inbox,failed,validator,transactions);
    }
    private void await(BooleanSupplier done) throws Exception {
        long until=System.nanoTime()+Duration.ofSeconds(20).toNanos();
        while (!done.getAsBoolean() && System.nanoTime()<until) Thread.sleep(50);
        assertThat(done.getAsBoolean()).isTrue();
    }
    private long committed(TopicPartition partition) {
        try (Admin admin=admin()) { var offset=admin.listConsumerGroupOffsets(FraudInboxRepository.CONSUMER).partitionsToOffsetAndMetadata().get(10,TimeUnit.SECONDS).get(partition);return offset==null ? -1 : offset.offset(); }
        catch (Exception notCommitted) { return -1; }
    }

    @Test void lowRiskPostsAndReceiptCommitsBeforeAcknowledgementWithoutJwt() {
        UUID payment=pending("12.34");ObjectNode event=event(payment,"LOW_RISK","0.100000");AtomicBoolean ack=new AtomicBoolean();
        new FraudResultKafkaListener(results).receive(record(event),() -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(receipt(id(event))).isEqualTo("APPLIED");balances("87.66","12.34");ack.set(true);
        });
        assertThat(ack).isTrue();assertThat(count("ledger_journals",payment)).isEqualTo(1);
        assertThat(count("outbox_events",payment)).isEqualTo(2);assertThat(stage(payment)).isEqualTo("COMPLETED");
    }
    @ParameterizedTest @ValueSource(strings={"0.900000","0.100000"})
    void highRiskAndConservativeReviewNeverPromoteToPosting(String score) {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"REVIEW_REQUIRED",score);
        assertThat(results.handle(record(event))).isEqualTo("RECORDED");
        assertThat(stage(payment)).isEqualTo("REVIEW_REQUIRED");assertThat(receipt(id(event))).isEqualTo("RECORDED");
        assertThat(count("ledger_journals",payment)).isZero();balances("100.00","0.00");
    }
    @Test void errorIsHeldAndCannotBeReplacedByAnotherVerdict() {
        UUID payment=pending("1.00");ObjectNode error=event(payment,"ERROR",null);
        results.handle(record(error));assertThat(stage(payment)).isEqualTo("TECHNICAL_HOLD");
        ObjectNode conflicting=event(payment,"LOW_RISK","0.100000");
        assertThat(results.handle(record(conflicting))).isEqualTo("QUARANTINED");balances("100.00","0.00");
    }
    @Test void duplicateAndChangedBodyDoNotPostTwiceOrRewriteAppliedReceipt() {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");
        results.handle(record(event));results.handle(record(event));
        ((ObjectNode)event.get("payload")).put("riskScore","0.200000");
        assertThat(results.handle(record(event))).isEqualTo("QUARANTINED");
        assertThat(receipt(id(event))).isEqualTo("APPLIED");assertThat(count("consumer_inbox",payment)).isEqualTo(1);
        assertThat(count("ledger_journals",payment)).isEqualTo(1);balances("99.00","1.00");
    }
    @ParameterizedTest @ValueSource(strings={"FINGERPRINT","CAUSATION","DIGEST","POLICY","GENERATION","ASSESSMENT","UNKNOWN_PAYMENT","PRODUCER","NUMERIC_SCORE","SECRET","HIGH_LOW_SCORE","WRONG_KEY","INVALID_UTF8"})
    void invalidOrUncorrelatedInputNeverHoldsHealthyWorkflow(String variant) {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");ObjectNode payload=(ObjectNode)event.get("payload");
        switch (variant) {
            case "FINGERPRINT" -> payload.put("requestFingerprint","ab".repeat(32));
            case "CAUSATION" -> event.put("causationId",UUID.randomUUID().toString());
            case "DIGEST" -> payload.put("modelDigest","ab".repeat(32));
            case "POLICY" -> payload.put("policyVersion","unknown");
            case "GENERATION" -> payload.put("assessmentGeneration",2);
            case "ASSESSMENT" -> { String unknown=UUID.randomUUID().toString();event.put("aggregateId",unknown);payload.put("assessmentId",unknown); }
            case "UNKNOWN_PAYMENT" -> { String unknown=UUID.randomUUID().toString();event.put("paymentId",unknown).put("correlationId",unknown); }
            case "PRODUCER" -> event.put("producer","untrusted-name");
            case "NUMERIC_SCORE" -> payload.put("riskScore",0.1);
            case "SECRET" -> payload.put("jwt","test-only-private-sentinel");
            case "HIGH_LOW_SCORE" -> payload.put("riskScore","0.900000");
        }
        var record=record(event);
        if (variant.equals("WRONG_KEY")) record=new ConsumerRecord<>(FraudResultValidator.TOPIC,0,offsets.incrementAndGet(),UUID.randomUUID().toString(),record.value());
        if (variant.equals("INVALID_UTF8")) record=new ConsumerRecord<>(FraudResultValidator.TOPIC,0,offsets.incrementAndGet(),payment.toString(),new byte[]{(byte)0xc3,(byte)0x28});
        assertThat(results.handle(record)).isEqualTo("QUARANTINED");
        assertThat(stage(payment)).isEqualTo("AWAITING_ASSESSMENT");assertThat(count("ledger_journals",payment)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consumer_inbox WHERE outcome='APPLIED'",Integer.class)).isZero();
        byte[] diagnostic=jdbc.queryForObject("SELECT transport_bytes FROM message_quarantine",byte[].class);
        assertThat(new String(diagnostic,java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("test-only-private-sentinel","riskScore","requestFingerprint");
        balances("100.00","0.00");
    }
    @ParameterizedTest @ValueSource(strings={"ACTOR","POLICY","EXPIRED"})
    void verifiedCurrentFailuresUseHoldsWithoutPrivilegeBypass(String variant) throws Exception {
        UUID payment=pending("1.00",variant.equals("EXPIRED") ? Duration.ofMillis(150) : Duration.ofMinutes(5));
        ObjectNode event=event(payment,"LOW_RISK","0.100000");
        if (variant.equals("ACTOR")) jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",sender.getId());
        if (variant.equals("POLICY")) jdbc.update("UPDATE fraud_policies SET enabled=false,revoked_at=clock_timestamp()");
        if (variant.equals("EXPIRED")) Thread.sleep(200);
        results.handle(record(event));
        assertThat(stage(payment)).isEqualTo(variant.equals("ACTOR") ? "ELIGIBILITY_HOLD" : "TECHNICAL_HOLD");
        assertThat(receipt(id(event))).isEqualTo(variant.equals("EXPIRED") ? "IGNORED" : "RECORDED");
        assertThat(count("ledger_journals",payment)).isZero();balances("100.00","0.00");
    }
    @Test void insufficientFundsIsAnAtomicDurableBusinessRejection() {
        UUID payment=pending("101.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");
        assertThat(results.handle(record(event))).isEqualTo("APPLIED");assertThat(stage(payment)).isEqualTo("REJECTED");
        assertThat(payments.findById(payment).orElseThrow().getFailureCode()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(count("ledger_journals",payment)).isZero();balances("100.00","0.00");
    }
    @Test void postingFailureRollsBackResultBindingInboxAndLedgerBeforeRedelivery() {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");var record=record(event);
        assertThrows(DataAccessException.class,() -> broken().processOnce(record));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consumer_inbox",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fraud_result_bindings",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT result_event_id FROM transfer_assessments WHERE payment_id=?",UUID.class,payment)).isNull();
        balances("100.00","0.00");assertThat(count("ledger_journals",payment)).isZero();
        assertThat(results.handle(record)).isEqualTo("APPLIED");balances("99.00","1.00");
    }
    @Test void deferredReceiptHasDurableJobAndDecisionBindingAndDuplicateCannotResetIt() {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");var record=record(event);AtomicBoolean ack=new AtomicBoolean();
        new FraudResultKafkaListener(broken()).receive(record,() -> { assertThat(receipt(id(event))).isEqualTo("DEFERRED");assertThat(count("consumer_retry_tasks",payment)).isEqualTo(1);ack.set(true); });
        assertThat(ack).isTrue();balances("100.00","0.00");
        assertThat(results.handle(record)).isEqualTo("DEFERRED");
        assertThat(jdbc.queryForObject("SELECT attempts FROM consumer_retry_tasks",Integer.class)).isZero();
        assertThat(results.handle(record(event(payment,"LOW_RISK","0.100000")))).isEqualTo("QUARANTINED");
        jdbc.update("UPDATE consumer_retry_tasks SET due_at=clock_timestamp()");
        assertThat(results.retryOne()).isTrue();assertThat(receipt(id(event))).isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject("SELECT stage FROM consumer_retry_tasks",String.class)).isEqualTo("DONE");
        assertThat(results.retryOne()).isFalse();balances("99.00","1.00");
    }
    @Test void delayedRetryBudgetSurvivesDuplicatesAndStopsAtFiveAttempts() {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");var record=record(event);var failed=broken();
        assertThat(failed.handle(record)).isEqualTo("DEFERRED");
        for (int attempt=0;attempt<5;attempt++) { jdbc.update("UPDATE consumer_retry_tasks SET due_at=clock_timestamp()");assertThat(failed.retryOne()).isTrue(); }
        assertThat(jdbc.queryForObject("SELECT attempts FROM consumer_retry_tasks",Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT stage FROM consumer_retry_tasks",String.class)).isEqualTo("HELD");
        assertThat(results.handle(record)).isEqualTo("DEFERRED");assertThat(results.retryOne()).isFalse();
        assertThat(stage(payment)).isEqualTo("TECHNICAL_HOLD");balances("100.00","0.00");
    }
    @Test void deferredCommitFailureCannotLeaveAnAppliedReceiptOrFinancialEffect() {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");
        jdbc.execute("""
                CREATE FUNCTION fail_inbox_commit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
                  IF EXISTS(SELECT 1 FROM consumer_inbox WHERE event_id=NEW.event_id AND outcome='APPLIED') THEN
                    RAISE EXCEPTION 'test-only commit failure' USING ERRCODE='08006'; END IF; RETURN NULL; END $$
                """);
        jdbc.execute("CREATE CONSTRAINT TRIGGER fail_commit AFTER INSERT OR UPDATE ON consumer_inbox DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fail_inbox_commit()");
        assertThrows(RuntimeException.class,() -> results.processOnce(record(event)));
        assertThat(count("ledger_journals",payment)).isZero();assertThat(jdbc.queryForObject("SELECT count(*) FROM consumer_inbox",Integer.class)).isZero();balances("100.00","0.00");
        jdbc.execute("DROP TRIGGER fail_commit ON consumer_inbox");
        assertThat(results.handle(record(event))).isEqualTo("APPLIED");
    }
    @Test void joiningEntryRequiresTransactionAndCannotExecuteAnUnassessedLegacyPayment() {
        UUID payment=payments.saveAndFlush(new Payment(sender,PaymentType.TRANSFER,accounts.findById(source).orElseThrow(),accounts.findById(destination).orElseThrow(),BigDecimal.ONE,"legacy",new byte[32])).getId();
        assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,() -> posting.postAssessedTransfer(payment));
        var response=new TransactionTemplate(transactions).execute(status -> posting.postAssessedTransfer(payment));
        assertThat(response.status()).isEqualTo(PaymentStatus.PENDING);balances("100.00","0.00");
    }
    @Test void databaseCannotCommitAnUnfinishedOrFabricatedAppliedReceipt() {
        UUID payment=pending("1.00");
        for (String outcome : List.of("PROCESSING","APPLIED","DEFERRED","RECORDED")) {
            assertThrows(DataAccessException.class,() -> jdbc.update("INSERT INTO consumer_inbox(consumer_name,event_id,body_hash,payment_id,source_topic,source_partition,source_offset,outcome,processed_at) VALUES (?,?,?,?,'securepay.fraud-assessments.v1',0,0,?,clock_timestamp())",
                    FraudInboxRepository.CONSUMER,UUID.randomUUID(),new byte[32],payment,outcome));
        }
    }
    @Test void actualKafkaConsumerCommitsOffsetOnlyAfterTheDatabaseEffectAndDeduplicates() throws Exception {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");
        registry.getListenerContainer("fraud-results").start();
        var metadata=kafkaTemplate.send(FraudResultValidator.TOPIC,0,payment.toString(),JSON.writeValueAsBytes(event)).get(15,TimeUnit.SECONDS).getRecordMetadata();
        await(() -> count("ledger_journals",payment)==1);
        await(() -> committed(new TopicPartition(metadata.topic(),metadata.partition()))>metadata.offset());
        var duplicate=kafkaTemplate.send(FraudResultValidator.TOPIC,0,payment.toString(),JSON.writeValueAsBytes(event)).get(15,TimeUnit.SECONDS).getRecordMetadata();
        await(() -> committed(new TopicPartition(duplicate.topic(),duplicate.partition()))>duplicate.offset());
        assertThat(count("consumer_inbox",payment)).isEqualTo(1);assertThat(count("ledger_journals",payment)).isEqualTo(1);balances("99.00","1.00");
    }
    @Test void actualKafkaDoesNotCommitWhenBothProcessingAndDurableDeferralFail() throws Exception {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");
        jdbc.execute("CREATE SEQUENCE test_attempts");
        jdbc.execute("CREATE FUNCTION fail_inbox_insert() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN PERFORM nextval('test_attempts'); RAISE EXCEPTION 'test-only unavailable inbox' USING ERRCODE='08006'; END $$");
        jdbc.execute("CREATE TRIGGER fail_insert BEFORE INSERT ON consumer_inbox FOR EACH ROW EXECUTE FUNCTION fail_inbox_insert()");
        registry.getListenerContainer("fraud-results").start();
        var metadata=kafkaTemplate.send(FraudResultValidator.TOPIC,0,payment.toString(),JSON.writeValueAsBytes(event)).get(15,TimeUnit.SECONDS).getRecordMetadata();
        await(() -> jdbc.queryForObject("SELECT last_value FROM test_attempts",Long.class)>=2);
        assertThat(committed(new TopicPartition(metadata.topic(),metadata.partition()))).isLessThanOrEqualTo(metadata.offset());
        balances("100.00","0.00");assertThat(count("ledger_journals",payment)).isZero();
        jdbc.execute("DROP TRIGGER fail_insert ON consumer_inbox");
        await(() -> count("ledger_journals",payment)==1);
        await(() -> committed(new TopicPartition(metadata.topic(),metadata.partition()))>metadata.offset());balances("99.00","1.00");
    }
    @Test void brokerRedeliversAfterDatabaseCommitAndLostOffsetAcknowledgement() throws Exception {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");
        kafkaTemplate.send(FraudResultValidator.TOPIC,0,payment.toString(),JSON.writeValueAsBytes(event)).get(15,TimeUnit.SECONDS);
        String group="test-only-redelivery-"+UUID.randomUUID();
        try (var consumer=manualConsumer(group)) {
            var record=readOwn(consumer,payment);
            assertThrows(IllegalStateException.class,() -> new FraudResultKafkaListener(results).receive(record,() -> { throw new IllegalStateException("test-only lost offset"); }));
        }
        assertThat(receipt(id(event))).isEqualTo("APPLIED");
        try (var consumer=manualConsumer(group)) {
            var redelivered=readOwn(consumer,payment);
            new FraudResultKafkaListener(results).receive(redelivered,consumer::commitSync);
        }
        assertThat(count("ledger_journals",payment)).isEqualTo(1);balances("99.00","1.00");
    }
    @Test void concurrentDuplicateDeliveriesHaveOneReceiptAndOneFinancialEffect() throws Exception {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");var record=record(event);
        var executor=Executors.newFixedThreadPool(4);
        try {
            var jobs=new ArrayList<Future<String>>();for (int i=0;i<8;i++) jobs.add(executor.submit(() -> results.handle(record)));
            for (var job : jobs) assertThat(job.get(10,TimeUnit.SECONDS)).isEqualTo("APPLIED");
        } finally { executor.shutdownNow(); }
        assertThat(count("consumer_inbox",payment)).isEqualTo(1);assertThat(count("ledger_journals",payment)).isEqualTo(1);balances("99.00","1.00");
    }
    @Test void fraudInputCannotTurnSynchronousFundingIntoAnotherPosting() {
        UUID transfer=pending("1.00");ObjectNode event=event(transfer,"LOW_RISK","0.100000");
        UUID fund=jdbc.queryForObject("SELECT id FROM payments WHERE type='SIMULATED_FUNDING'",UUID.class);
        event.put("paymentId",fund.toString()).put("correlationId",fund.toString());
        assertThat(results.handle(record(event))).isEqualTo("QUARANTINED");
        assertThat(count("ledger_journals",fund)).isEqualTo(1);assertThat(stage(transfer)).isEqualTo("AWAITING_ASSESSMENT");balances("100.00","0.00");
    }
    @Test void malformedInputProducesPublishableSanitizedDlqWithoutRawBodyOrKey() throws Exception {
        var malformed=new ConsumerRecord<String,byte[]>(FraudResultValidator.TOPIC,0,offsets.incrementAndGet(),"test-only-private-key",new byte[]{(byte)0xc3,(byte)0x28});
        results.handle(malformed);
        UUID diagnostic=jdbc.queryForObject("SELECT id FROM message_quarantine",UUID.class);
        byte[] expected=jdbc.queryForObject("SELECT transport_bytes FROM message_quarantine",byte[].class);
        var heartbeats=Executors.newSingleThreadScheduledExecutor();
        try {
            var publisher=new OutboxPublisher(outbox,new KafkaOutboxEventSender(kafkaTemplate,Duration.ofSeconds(25)),new TerminalEventValidator(),
                    new OutboxPublisherProperties(10,Duration.ofSeconds(30),Duration.ofSeconds(5),Duration.ofSeconds(25),Duration.ofSeconds(1),Duration.ofMinutes(5),Duration.ofSeconds(30)),heartbeats,Clock.systemUTC());
            assertThat(publisher.publishBatch()).isEqualTo(2); // Funding terminal event + sanitized diagnostic.
            assertThat(jdbc.queryForObject("SELECT delivery_state FROM message_quarantine",String.class)).isEqualTo("PUBLISHED");
            try (var consumer=new KafkaConsumer<String,byte[]>(Map.of("bootstrap.servers",kafka.getBootstrapServers(),"enable.auto.commit",false),new StringDeserializer(),new ByteArrayDeserializer())) {
                var partitions=new ArrayList<TopicPartition>();for (int i=0;i<3;i++) partitions.add(new TopicPartition(FraudResultValidator.TOPIC+".dlq",i));
                consumer.assign(partitions);consumer.seekToBeginning(partitions);
                boolean found=false;long until=System.nanoTime()+Duration.ofSeconds(10).toNanos();
                while (!found && System.nanoTime()<until) for (var record : consumer.poll(Duration.ofMillis(100))) if (record.key().equals(diagnostic.toString())) {
                    found=true;assertThat(record.value()).isEqualTo(expected);
                    var body=JSON.readTree(record.value());assertThat(body.get("originalEventId").isNull()).isTrue();assertThat(body.get("paymentId").isNull()).isTrue();
                    assertThat(new String(record.value(),java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("test-only-private-key");
                }
                assertThat(found).isTrue();
            }
        } finally { heartbeats.shutdownNow(); }
    }
    @Test void immediateSqlRetriesUseFreshTransactionsAndDoNotCreateDelayedJobs() {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");
        jdbc.execute("CREATE SEQUENCE test_deadlocks");
        jdbc.execute("CREATE FUNCTION retry_test_post() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF nextval('test_deadlocks')<=2 THEN RAISE EXCEPTION 'test-only deadlock' USING ERRCODE='40P01'; END IF; RETURN NEW; END $$");
        jdbc.execute("CREATE TRIGGER retry_post BEFORE INSERT ON ledger_journals FOR EACH ROW EXECUTE FUNCTION retry_test_post()");
        assertThat(results.handle(record(event))).isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject("SELECT last_value FROM test_deadlocks",Long.class)).isEqualTo(3);
        assertThat(count("consumer_retry_tasks",payment)).isZero();assertThat(count("ledger_journals",payment)).isEqualTo(1);balances("99.00","1.00");
    }
    @Test void recoveryTransactionDoesNotClearAnExistingTechnicalHold() {
        UUID payment=pending("1.00");ObjectNode event=event(payment,"LOW_RISK","0.100000");
        jdbc.update("UPDATE transfer_workflows SET stage='TECHNICAL_HOLD',version=version+1 WHERE payment_id=?",payment);
        jdbc.execute("CREATE SEQUENCE test_transient_receipt");
        jdbc.execute("CREATE FUNCTION fail_first_receipt() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF nextval('test_transient_receipt')=1 THEN RAISE EXCEPTION 'test-only unavailable receipt' USING ERRCODE='08006'; END IF; RETURN NEW; END $$");
        jdbc.execute("CREATE TRIGGER fail_first BEFORE INSERT ON consumer_inbox FOR EACH ROW EXECUTE FUNCTION fail_first_receipt()");
        assertThat(results.handle(record(event))).isEqualTo("RECORDED");
        assertThat(stage(payment)).isEqualTo("TECHNICAL_HOLD");assertThat(count("consumer_retry_tasks",payment)).isZero();balances("100.00","0.00");
    }
    @Test void resultIdAlreadyUsedByLegacyAssessmentIsQuarantinedInsteadOfRetried() {
        UUID legacy=pending("1.00"),current=pending("1.00");ObjectNode legacyEvent=event(legacy,"LOW_RISK","0.100000");
        jdbc.update("UPDATE transfer_assessments SET result_event_id=?,result_hash=?,outcome='LOW_RISK',risk_score=0.100000,result_model_version='test-only-model',result_model_digest=?,received_at=clock_timestamp() WHERE payment_id=?",
                id(legacyEvent),new byte[32],digest,legacy);
        ObjectNode conflicting=event(current,"LOW_RISK","0.100000");conflicting.put("eventId",id(legacyEvent).toString());
        assertThat(results.handle(record(conflicting))).isEqualTo("QUARANTINED");
        assertThat(count("consumer_retry_tasks",current)).isZero();assertThat(stage(current)).isEqualTo("AWAITING_ASSESSMENT");balances("100.00","0.00");
    }
    private KafkaConsumer<String,byte[]> manualConsumer(String group) {
        var consumer=new KafkaConsumer<String,byte[]>(Map.of("bootstrap.servers",kafka.getBootstrapServers(),"group.id",group,"enable.auto.commit",false,"auto.offset.reset","earliest","max.poll.records",1),new StringDeserializer(),new ByteArrayDeserializer());
        consumer.assign(List.of(new TopicPartition(FraudResultValidator.TOPIC,0)));return consumer;
    }
    private ConsumerRecord<String,byte[]> readOwn(KafkaConsumer<String,byte[]> consumer,UUID payment) {
        long until=System.nanoTime()+Duration.ofSeconds(10).toNanos();
        while (System.nanoTime()<until) for (var record : consumer.poll(Duration.ofMillis(100))) if (record.key().equals(payment.toString())) return record;
        throw new AssertionError("Expected test-only broker record");
    }
}

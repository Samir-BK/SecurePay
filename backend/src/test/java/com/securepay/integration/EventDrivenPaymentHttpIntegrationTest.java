package com.securepay.integration;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertFalse;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import com.securepay.repository.FraudInboxRepository;
import com.securepay.security.SecurePayJwtAuthenticationConverter;
import com.securepay.service.*;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

/** Real TCP HTTP, production acceptance/relay/listener/posting, disposable DB/broker, test-only assessor. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "server.address=127.0.0.1","securepay.kafka.enabled=true","securepay.transfers.async-enabled=true",
    "securepay.transfers.policy-version=test-e2e-policy","securepay.transfers.assessment-timeout=30s",
    "securepay.outbox.publisher.enabled=true","securepay.outbox.publisher.initial-delay=1h",
    "securepay.outbox.publisher.acknowledgement-timeout=2s","securepay.outbox.publisher.retry-base=10ms",
    "securepay.outbox.publisher.retry-max=100ms","securepay.outbox.publisher.circuit-cooldown=100ms",
    "spring.kafka.producer.properties[delivery.timeout.ms]=1500","spring.kafka.producer.properties[request.timeout.ms]=500",
    "spring.kafka.producer.properties[max.block.ms]=500","securepay.fraud.consumer.enabled=true",
    "securepay.fraud.consumer.listener-auto-startup=false","securepay.fraud.consumer.retry-initial-delay=1h",
    "securepay.observability.snapshot-initial-delay=1h","securepay.observability.kafka-probe-initial-delay=1h"})
@Testcontainers @Execution(ExecutionMode.SAME_THREAD)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class EventDrivenPaymentHttpIntegrationTest {
    @Container @ServiceConnection static final PostgreSQLContainer postgres=new PostgreSQLContainer("postgres:17");
    @Container static final KafkaContainer kafka=new KafkaContainer("apache/kafka:4.4.0").withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE","false");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        byte[] key=new byte[32];new SecureRandom().nextBytes(key);String secret=Base64.getEncoder().encodeToString(key);
        registry.add("securepay.jwt.secret",() -> secret);registry.add("spring.kafka.bootstrap-servers",kafka::getBootstrapServers);
        // This suite drives many real HTTP logins and payments from one loopback peer; limits have their own tests.
        registry.add("securepay.api.auth-per-minute",() -> 10000);registry.add("securepay.api.requests-per-minute",() -> 100000);
        registry.add("securepay.api.sensitive-per-minute",() -> 10000);
    }
    private static final JsonMapper JSON=JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired KafkaTemplate<String,byte[]> template;
    @Autowired KafkaListenerEndpointRegistry listeners;
    @Autowired OutboxPublisher publisher;
    @Autowired FraudResultRetryWorker retries;
    @Autowired EventRedriveService redrive;
    @Autowired LedgerPostingService posting;
    @Autowired JwtDecoder decoder;
    @Autowired SecurePayJwtAuthenticationConverter converter;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final List<String> passwords=new CopyOnWriteArrayList<>();
    private TestFraudAssessor assessor;
    private String adminToken,aliceToken,bobToken;
    private UUID source,destination;
    private record Identity(UUID id,String email,String password) {}
    private record Reply(int status,JsonNode json,HttpHeaders headers) {}

    @BeforeEach void setup() throws Exception {
        listeners.getListenerContainer("fraud-results").stop();
        try(var connection=dataSource.getConnection()) { assertThat(connection.getMetaData().getURL()).isEqualTo(postgres.getJdbcUrl()); }
        assertThat(port).isPositive();
        jdbc.execute("DROP SCHEMA public CASCADE");jdbc.execute("CREATE SCHEMA public");
        Flyway.configure().dataSource(dataSource).load().migrate();
        assertThat(jdbc.queryForObject("SELECT mode FROM transfer_execution_control",String.class)).isEqualTo("SYNCHRONOUS");
        assertThat(count("SELECT count(*) FROM fraud_policies")).isZero();
        resetOffsets();assessor=new TestFraudAssessor(kafka.getBootstrapServers());passwords.clear();
        Identity admin=register("Administrator"),alice=register("Alice"),bob=register("Bob");
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?",admin.id());
        adminToken=login(admin);aliceToken=login(alice);bobToken=login(bob);
        source=account(aliceToken);destination=account(bobToken);
        byte[] digest=new byte[32];Arrays.fill(digest,(byte)9);
        jdbc.update("INSERT INTO fraud_policies(policy_version,model_version,model_digest,low_risk_threshold,approved_at,enabled) VALUES ('test-e2e-policy','test-only-assessor',?,0.500000,clock_timestamp(),true)",digest);
        // Both database mode and application opt-in are exercised only in this container's fresh schema.
        jdbc.update("UPDATE transfer_execution_control SET mode='ASYNCHRONOUS',policy_version='test-e2e-policy' WHERE singleton");
        assertThat(jdbc.queryForObject("SELECT mode FROM transfer_execution_control",String.class)).isEqualTo("ASYNCHRONOUS");
        fund(source,"100.00");flushOutbox();
    }
    @AfterEach void cleanupAndReconcile(TestInfo test) {
        SecurityContextHolder.clearContext();listeners.getListenerContainer("fraud-results").stop();
        try {
            flushOutbox();EventDrivenIntegrityAssertions.verify(jdbc);
            assertThat(count("SELECT count(*) FROM outbox_events WHERE delivery_state<>'PUBLISHED'")).isZero();
            System.out.printf("Event E2E reconciliation [%s]: payments=%d journals=%d entries=%d outbox=%d inbox=%d audits=%d reconciliation-mismatches=0%n",
                test.getTestMethod().orElseThrow().getName(),count("SELECT count(*) FROM payments"),count("SELECT count(*) FROM ledger_journals"),
                count("SELECT count(*) FROM ledger_entries"),count("SELECT count(*) FROM outbox_events"),count("SELECT count(*) FROM consumer_inbox"),count("SELECT count(*) FROM event_redrive_audit"));
        } finally { if(assessor!=null) assessor.close(); }
    }
    private Reply send(String method,String path,String token,String key,String body) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15)).header("Accept","application/json");
        if (path.equals("/api/auth/login")) {
            var csrfResponse = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/csrf")).GET().build(), HttpResponse.BodyHandlers.ofString());
            String csrf = JSON.readTree(csrfResponse.body()).path("token").asString();
            builder.header("X-CSRF-TOKEN", csrf).header("Cookie", "securepay_csrf=" + csrf);
        }
        if(token!=null) builder.header("Authorization","Bearer "+token);
        if(key!=null) builder.header("Idempotency-Key",key);
        if(body!=null) builder.header("Content-Type","application/json");
        builder.method(method,body==null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        for(String password:passwords) assertFalse(response.body().contains(password),"HTTP must not echo test credentials");
        return new Reply(response.statusCode(),JSON.readTree(response.body()),response.headers());
    }
    private void status(Reply reply,int status) { assertThat(reply.status()).as("HTTP status; credentials/body redacted").isEqualTo(status); }
    private Identity register(String name) throws Exception {
        byte[] secret=new byte[24];new SecureRandom().nextBytes(secret);String password=Base64.getUrlEncoder().withoutPadding().encodeToString(secret);passwords.add(password);
        String email=UUID.randomUUID()+"@securepay.test";
        var response=send("POST","/api/auth/register",null,null,JSON.writeValueAsString(Map.of("firstName",name,"lastName","EventTest","email",email,"password",password)));
        status(response,201);assertThat(response.json().path("role").asString()).isEqualTo("CUSTOMER");
        return new Identity(UUID.fromString(response.json().path("id").asString()),email,password);
    }
    private String login(Identity user) throws Exception {
        var response=send("POST","/api/auth/login",null,null,JSON.writeValueAsString(Map.of("email",user.email(),"password",user.password())));
        status(response,200);String token=response.json().path("accessToken").asString();assertFalse(token.isBlank(),"Login token must exist; value redacted");return token;
    }
    private UUID account(String token) throws Exception {
        var response=send("POST","/api/accounts",token,null,null);status(response,201);return UUID.fromString(response.json().path("id").asString());
    }
    private UUID fund(UUID account,String amount) throws Exception {
        String key=UUID.randomUUID().toString(),body="{\"destinationAccountId\":\""+account+"\",\"amount\":"+amount+"}";
        var response=send("POST","/api/admin/payments/funding",adminToken,key,body);
        status(response,201);safePayment(response);assertThat(response.json().path("status").asString()).isEqualTo("COMPLETED");
        var replay=send("POST","/api/admin/payments/funding",adminToken,key,body);status(replay,200);safePayment(replay);
        assertThat(id(replay)).isEqualTo(id(response));assertThat(replay.json().path("status").asString()).isEqualTo("COMPLETED");
        assertThat(replay.headers().firstValue("Idempotent-Replay")).contains("true");return id(response);
    }
    private String transferBody(UUID from,UUID to,String amount) { return "{\"sourceAccountId\":\""+from+"\",\"destinationAccountId\":\""+to+"\",\"amount\":"+amount+"}"; }
    private Reply transfer(String token,UUID from,UUID to,String amount,String key) throws Exception {
        return send("POST","/api/payments/transfers",token,key,transferBody(from,to,amount));
    }
    private UUID accept(String amount) throws Exception { return accept(aliceToken,source,destination,amount); }
    private UUID accept(String token,UUID from,UUID to,String amount) throws Exception {
        var response=transfer(token,from,to,amount,UUID.randomUUID().toString());status(response,201);safePayment(response);
        assertThat(response.json().path("status").asString()).isEqualTo("PENDING");
        assertThat(response.json().path("lifecycleStatus").asString()).isEqualTo("PROCESSING");UUID id=id(response);
        assertThat(response.headers().firstValue("Idempotent-Replay")).contains("false");
        assertThat(URI.create(response.headers().firstValue("Location").orElseThrow()).getPath()).isEqualTo("/api/payments/"+id);
        assertThat(count("SELECT count(*) FROM ledger_journals WHERE payment_id=?",id)).isZero();return id;
    }
    private UUID id(Reply response) { return UUID.fromString(response.json().path("id").asString()); }
    private void safePayment(Reply response) {
        assertThat(response.json().propertyNames()).containsExactlyInAnyOrder("id","type","sourceAccountId","destinationAccountId","amount","currency","status","failureCode","createdAt","completedAt","lifecycleStatus");
    }
    private void flushOutbox() {
        await(() -> {
            publisher.publishBatch();return count("SELECT count(*) FROM outbox_events WHERE delivery_state IN ('READY','CLAIMED')")==0
                && count("SELECT count(*) FROM message_quarantine WHERE delivery_state IN ('READY','CLAIMED')")==0;
        },Duration.ofSeconds(15));
    }
    private ConsumerRecord<String,byte[]> request(UUID payment) {
        flushOutbox();var record=assessor.take(TestFraudAssessor.REQUESTS,payment);wireMatches(record);return record;
    }
    private void wireMatches(ConsumerRecord<String,byte[]> record) {
        UUID event=UUID.fromString(JSON.readTree(record.value()).path("eventId").asString());
        assertThat(record.value()).isEqualTo(jdbc.queryForObject("SELECT transport_bytes FROM outbox_events WHERE id=?",byte[].class,event));
        assertThat(record.key()).isEqualTo(jdbc.queryForObject("SELECT payment_id::text FROM outbox_events WHERE id=?",String.class,event));
    }
    private RecordMetadata emit(UUID payment,byte[] result) throws Exception {
        return template.send(TestFraudAssessor.RESULTS,payment.toString(),result).get(5,TimeUnit.SECONDS).getRecordMetadata();
    }
    private RecordMetadata decide(UUID payment,String outcome) throws Exception {
        byte[] bytes=assessor.result(request(payment),outcome);listeners.getListenerContainer("fraud-results").start();return emit(payment,bytes);
    }
    private void acknowledged(RecordMetadata record) { await(() -> committed(record)>record.offset(),Duration.ofSeconds(15)); }
    private long committed(RecordMetadata record) {
        try(var admin=admin()) {
            var offset=admin.listConsumerGroupOffsets(FraudInboxRepository.CONSUMER).partitionsToOffsetAndMetadata().get(5,TimeUnit.SECONDS)
                .get(new TopicPartition(record.topic(),record.partition()));return offset==null ? -1 : offset.offset();
        } catch(Exception failure) { throw new IllegalStateException("Test broker offset lookup failed"); }
    }
    private Admin admin() { return Admin.create(Map.of("bootstrap.servers",kafka.getBootstrapServers(),"default.api.timeout.ms",5000,"request.timeout.ms",2000)); }
    private void resetOffsets() throws Exception {
        try(var admin=admin()) {
            if(admin.listConsumerGroups().all().get(5,TimeUnit.SECONDS).stream().noneMatch(g -> g.groupId().equals(FraudInboxRepository.CONSUMER))) return;
            Map<TopicPartition,OffsetSpec> partitions=new HashMap<>();for(int p=0;p<3;p++) partitions.put(new TopicPartition(TestFraudAssessor.RESULTS,p),OffsetSpec.latest());
            Map<TopicPartition,OffsetAndMetadata> end=new HashMap<>();admin.listOffsets(partitions).all().get(5,TimeUnit.SECONDS).forEach((p,o) -> end.put(p,new OffsetAndMetadata(o.offset())));
            admin.alterConsumerGroupOffsets(FraudInboxRepository.CONSUMER,end).all().get(5,TimeUnit.SECONDS);
        }
    }
    private void await(BooleanSupplier done,Duration timeout) {
        long until=System.nanoTime()+timeout.toNanos();
        while(!done.getAsBoolean()) {
            if(System.nanoTime()>until) throw new AssertionError("Expected isolated pipeline state was not reached");
            try { Thread.sleep(50); } catch(InterruptedException interrupted) { Thread.currentThread().interrupt();throw new IllegalStateException(interrupted); }
        }
    }
    private long count(String sql,Object... args) { return jdbc.queryForObject(sql,Long.class,args); }
    private String paymentStatus(UUID id) { return jdbc.queryForObject("SELECT status FROM payments WHERE id=?",String.class,id); }
    private String stage(UUID id) { return jdbc.queryForObject("SELECT stage FROM transfer_workflows WHERE payment_id=?",String.class,id); }
    private void balances(String from,String to) throws Exception {
        for(var pair:List.of(Map.entry(source,Map.entry(aliceToken,from)),Map.entry(destination,Map.entry(bobToken,to)))) {
            var response=send("GET","/api/accounts/"+pair.getKey(),pair.getValue().getKey(),null,null);status(response,200);
            assertThat(new BigDecimal(response.json().path("balance").asString())).isEqualByComparingTo(pair.getValue().getValue());
        }
    }
    private <T> T as(String token,Callable<T> operation) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(converter.convert(decoder.decode(token)));
        try { return operation.call(); } finally { SecurityContextHolder.clearContext(); }
    }

    @Test void successfulTransferTraversesHttpRequestKafkaResultLedgerAndHistory() throws Exception {
        UUID payment=accept("12.34");balances("100.00","0.00");
        var metadata=decide(payment,"LOW_RISK");acknowledged(metadata);
        var details=send("GET","/api/payments/"+payment,aliceToken,null,null);status(details,200);safePayment(details);
        assertThat(details.json().path("status").asString()).isEqualTo("COMPLETED");
        assertThat(details.json().path("lifecycleStatus").asString()).isEqualTo("COMPLETED");balances("87.66","12.34");
        flushOutbox();var terminal=assessor.take(TestFraudAssessor.EVENTS,payment);wireMatches(terminal);
        assertThat(JSON.readTree(terminal.value()).path("sequence").asLong()).isEqualTo(2);
        var history=send("GET","/api/accounts/"+destination+"/transactions",bobToken,null,null);status(history,200);
        assertThat(history.json().path("content").get(0).path("paymentId").asString()).isEqualTo(payment.toString());
        assertThat(history.json().path("content").get(0).path("side").asString()).isEqualTo("CREDIT");
    }
    @Test void highRiskRemainsPendingAndCannotBePromotedByASecondLowRiskResult() throws Exception {
        UUID payment=accept("25.00");var request=request(payment);byte[] review=assessor.result(request,"REVIEW_REQUIRED");
        listeners.getListenerContainer("fraud-results").start();acknowledged(emit(payment,review));
        assertThat(stage(payment)).isEqualTo("REVIEW_REQUIRED");assertThat(paymentStatus(payment)).isEqualTo("PENDING");
        acknowledged(emit(payment,assessor.result(request,"LOW_RISK")));assertThat(stage(payment)).isEqualTo("REVIEW_REQUIRED");
        balances("100.00","0.00");assertThat(count("SELECT count(*) FROM ledger_journals WHERE payment_id=?",payment)).isZero();
        assertThat(count("SELECT count(*) FROM message_quarantine WHERE payment_id=?",payment)).isEqualTo(1);
        var details=send("GET","/api/payments/"+payment,aliceToken,null,null);status(details,200);safePayment(details);
        assertThat(details.json().path("status").asString()).isEqualTo("PENDING");
        assertThat(details.json().path("lifecycleStatus").asString()).isEqualTo("UNDER_REVIEW");
    }
    @Test void duplicateKafkaDeliveryProducesOneReceiptAndOneFinancialPosting() throws Exception {
        UUID payment=accept("0.01");byte[] result=assessor.result(request(payment),"LOW_RISK");
        listeners.getListenerContainer("fraud-results").start();
        for(int i=0;i<5;i++) acknowledged(emit(payment,result));
        assertThat(count("SELECT count(*) FROM consumer_inbox WHERE payment_id=?",payment)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM ledger_journals WHERE payment_id=?",payment)).isEqualTo(1);balances("99.99","0.01");
    }
    @Test void concurrentHttpKeyReplaysReturnOnePendingIntentAndKeepApiMetadata() throws Exception {
        String key=UUID.randomUUID().toString();var executor=Executors.newFixedThreadPool(4);var start=new CountDownLatch(1);
        var responses=new ArrayList<Reply>();
        try {
            var futures=new ArrayList<Future<Reply>>();for(int i=0;i<8;i++) futures.add(executor.submit(() -> { start.await();return transfer(aliceToken,source,destination,"7.20",key); }));
            start.countDown();for(var future:futures) responses.add(future.get(15,TimeUnit.SECONDS));
        } finally { executor.shutdownNow(); }
        assertThat(responses.stream().filter(r -> r.status()==201).count()).isEqualTo(1);
        assertThat(responses.stream().filter(r -> r.status()==200).count()).isEqualTo(7);
        UUID payment=id(responses.getFirst());
        for(var response:responses) { assertThat(id(response)).isEqualTo(payment);assertThat(response.json().path("status").asString()).isEqualTo("PENDING");
            assertThat(response.headers().firstValue("Idempotent-Replay")).contains(response.status()==200 ? "true" : "false"); }
        assertThat(count("SELECT count(*) FROM outbox_events WHERE payment_id=?",payment)).isEqualTo(1);balances("100.00","0.00");
        status(transfer(aliceToken,source,destination,"7.21",key),409);acknowledged(decide(payment,"LOW_RISK"));
        var replay=transfer(aliceToken,source,destination,"7.2",key);status(replay,200);assertThat(id(replay)).isEqualTo(payment);
        assertThat(replay.json().path("status").asString()).isEqualTo("COMPLETED");balances("92.80","7.20");
    }
    @Test void brokerOutageKeepsIntentDurableAndFundingSynchronousThenRecovers() throws Exception {
        UUID payment;
        kafka.getDockerClient().pauseContainerCmd(kafka.getContainerId()).exec();
        try {
            payment=accept("12.34");fund(source,"1.01");publisher.publishBatch();
            assertThat(paymentStatus(payment)).isEqualTo("PENDING");balances("101.01","0.00");
            assertThat(count("SELECT count(*) FROM outbox_events WHERE payment_id=? AND attempts>0 AND last_error_code='ACK_UNCERTAIN'",payment)).isEqualTo(1);
        } finally { kafka.getDockerClient().unpauseContainerCmd(kafka.getContainerId()).exec(); }
        acknowledged(decide(payment,"LOW_RISK"));balances("88.67","12.34");
    }
    @Test void consumerEffectRollbackCommitsOnlyDeferredWorkThenExistingWorkerRecovers() throws Exception {
        UUID payment=accept("4.56");
        jdbc.execute("CREATE SEQUENCE test_effect_attempts");
        jdbc.execute("CREATE FUNCTION test_fail_effect() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.event_type='PaymentCompleted.v1' THEN PERFORM nextval('test_effect_attempts'); RAISE EXCEPTION 'test-only unavailable effect' USING ERRCODE='08006'; END IF; RETURN NEW; END $$");
        jdbc.execute("CREATE TRIGGER test_fail_effect BEFORE INSERT ON outbox_events FOR EACH ROW EXECUTE FUNCTION test_fail_effect()");
        var metadata=decide(payment,"LOW_RISK");acknowledged(metadata);
        assertThat(count("SELECT last_value FROM test_effect_attempts")).isPositive();balances("100.00","0.00");
        assertThat(count("SELECT count(*) FROM ledger_journals WHERE payment_id=?",payment)).isZero();
        assertThat(count("SELECT count(*) FROM outbox_events WHERE payment_id=? AND event_type<>'PaymentRequested.v2'",payment)).isZero();
        assertThat(jdbc.queryForObject("SELECT outcome FROM consumer_inbox WHERE payment_id=?",String.class,payment)).isEqualTo("DEFERRED");
        assertThat(count("SELECT count(*) FROM consumer_retry_tasks WHERE payment_id=? AND stage='READY'",payment)).isEqualTo(1);
        jdbc.execute("DROP TRIGGER test_fail_effect ON outbox_events");
        await(() -> { retries.runBatch();return paymentStatus(payment).equals("COMPLETED"); },Duration.ofSeconds(15));balances("95.44","4.56");
        assertThat(count("SELECT count(*) FROM consumer_retry_tasks WHERE payment_id=? AND stage='DONE' AND attempts=1",payment)).isEqualTo(1);
    }
    @Test void noReceiptCommitMeansNoKafkaAcknowledgementAndRealRedeliveryAfterRepair() throws Exception {
        UUID payment=accept("3.21");
        jdbc.execute("CREATE SEQUENCE test_inbox_attempts");
        jdbc.execute("CREATE FUNCTION test_fail_receipt() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN PERFORM nextval('test_inbox_attempts'); RAISE EXCEPTION 'test-only unavailable receipt' USING ERRCODE='08006'; END $$");
        jdbc.execute("CREATE TRIGGER test_fail_receipt BEFORE INSERT ON consumer_inbox FOR EACH ROW EXECUTE FUNCTION test_fail_receipt()");
        var metadata=decide(payment,"LOW_RISK");
        await(() -> count("SELECT last_value FROM test_inbox_attempts")>=2,Duration.ofSeconds(10));
        assertThat(committed(metadata)).isLessThanOrEqualTo(metadata.offset());balances("100.00","0.00");
        assertThat(count("SELECT count(*) FROM consumer_inbox WHERE payment_id=?",payment)).isZero();
        jdbc.execute("DROP TRIGGER test_fail_receipt ON consumer_inbox");
        acknowledged(metadata);assertThat(paymentStatus(payment)).isEqualTo("COMPLETED");balances("96.79","3.21");
    }
    @Test void auditedRequestAndTerminalRedrivePreserveIdentityAndNeverPostTwice() throws Exception {
        UUID payment=accept("6.78");var original=request(payment);UUID requestEvent=UUID.fromString(JSON.readTree(original.value()).path("eventId").asString());
        byte[] hash=jdbc.queryForObject("SELECT transport_sha256 FROM outbox_events WHERE id=?",byte[].class,requestEvent);
        var firstAck=jdbc.queryForObject("SELECT published_at FROM outbox_events WHERE id=?",java.sql.Timestamp.class,requestEvent);UUID operation=UUID.randomUUID();
        assertThatThrownBy(() -> as(bobToken,() -> redrive.redrive(operation,EventRedriveService.Target.OUTBOX,requestEvent,hash,EventRedriveService.Reason.INFRASTRUCTURE_REPAIRED,null)))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        var audit=as(adminToken,() -> redrive.redrive(operation,EventRedriveService.Target.OUTBOX,requestEvent,hash,EventRedriveService.Reason.INFRASTRUCTURE_REPAIRED,null));
        assertThat(as(adminToken,() -> redrive.redrive(operation,EventRedriveService.Target.OUTBOX,requestEvent,hash,EventRedriveService.Reason.INFRASTRUCTURE_REPAIRED,null))).isEqualTo(audit);
        flushOutbox();var replay=assessor.take(TestFraudAssessor.REQUESTS,payment);assertThat(replay.value()).isEqualTo(original.value());
        assertThat(jdbc.queryForObject("SELECT published_at FROM outbox_events WHERE id=?",java.sql.Timestamp.class,requestEvent)).isEqualTo(firstAck);
        byte[] result=assessor.result(original,"LOW_RISK");listeners.getListenerContainer("fraud-results").start();acknowledged(emit(payment,result));acknowledged(emit(payment,result));
        flushOutbox();var terminal=assessor.take(TestFraudAssessor.EVENTS,payment);UUID terminalId=UUID.fromString(JSON.readTree(terminal.value()).path("eventId").asString());
        byte[] terminalHash=jdbc.queryForObject("SELECT transport_sha256 FROM outbox_events WHERE id=?",byte[].class,terminalId);
        as(adminToken,() -> redrive.redrive(UUID.randomUUID(),EventRedriveService.Target.OUTBOX,terminalId,terminalHash,EventRedriveService.Reason.INFRASTRUCTURE_REPAIRED,null));
        flushOutbox();assertThat(assessor.take(TestFraudAssessor.EVENTS,payment).value()).isEqualTo(terminal.value());
        balances("93.22","6.78");assertThat(count("SELECT count(*) FROM event_redrive_audit WHERE payment_id=?",payment)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM transfer_assessments WHERE payment_id=?",payment)).isEqualTo(1);
    }
    @Test void realBrokerPoisonQuarantineCanBeAuditedAndRedrivenAfterConfigurationRepair() throws Exception {
        UUID payment=accept("5.43");
        var resource=new org.apache.kafka.common.config.ConfigResource(org.apache.kafka.common.config.ConfigResource.Type.TOPIC,TestFraudAssessor.REQUESTS);
        String original;
        try(var client=admin()) { original=client.describeConfigs(List.of(resource)).all().get(5,TimeUnit.SECONDS).get(resource).get("max.message.bytes").value(); }
        try {
            topicLimit(resource,"512");publisher.publishBatch();
            assertThat(count("SELECT count(*) FROM outbox_events WHERE payment_id=? AND delivery_state='QUARANTINED'",payment)).isEqualTo(1);
            balances("100.00","0.00");assertThat(paymentStatus(payment)).isEqualTo("PENDING");
        } finally { topicLimit(resource,original); }
        UUID event=jdbc.queryForObject("SELECT id FROM outbox_events WHERE payment_id=?",UUID.class,payment);
        byte[] hash=jdbc.queryForObject("SELECT transport_sha256 FROM outbox_events WHERE id=?",byte[].class,event);
        as(adminToken,() -> redrive.redrive(UUID.randomUUID(),EventRedriveService.Target.OUTBOX,event,hash,EventRedriveService.Reason.CONFIGURATION_REPAIRED,null));
        acknowledged(decide(payment,"LOW_RISK"));balances("94.57","5.43");
        assertThat(count("SELECT count(*) FROM message_quarantine WHERE original_outbox_id=?",event)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM event_redrive_audit WHERE event_id=? AND prior_state='QUARANTINED'",event)).isEqualTo(1);
    }
    private void topicLimit(org.apache.kafka.common.config.ConfigResource topic,String value) throws Exception {
        try(var client=admin()) {
            client.incrementalAlterConfigs(Map.of(topic,List.of(new AlterConfigOp(new ConfigEntry("max.message.bytes",value),AlterConfigOp.OpType.SET)))).all().get(5,TimeUnit.SECONDS);
        }
    }

    @Test void concurrentSpendingCannotOverdrawAndBothResultsAreDurable() throws Exception {
        var executor=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);UUID first,second;
        try {
            Callable<UUID> transfer=() -> { start.await();return accept("80.00"); };
            var a=executor.submit(transfer);var b=executor.submit(transfer);start.countDown();first=a.get(15,TimeUnit.SECONDS);second=b.get(15,TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
        byte[] a=assessor.result(request(first),"LOW_RISK"),b=assessor.result(request(second),"LOW_RISK");
        var ma=emit(first,a);var mb=emit(second,b);listeners.getListenerContainer("fraud-results").start();acknowledged(ma);acknowledged(mb);
        assertThat(List.of(paymentStatus(first),paymentStatus(second))).containsExactlyInAnyOrder("COMPLETED","REJECTED");balances("20.00","80.00");
        assertThat(count("SELECT count(*) FROM payments WHERE id IN (?,?) AND failure_code='INSUFFICIENT_FUNDS'",first,second)).isEqualTo(1);
    }
    @Test void oppositeDirectionTransfersRetainExactBalancesWithoutDeadlock() throws Exception {
        fund(destination,"100.00");var executor=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);UUID first,second;
        try {
            var a=executor.submit(() -> { start.await();return accept("15.37"); });
            var b=executor.submit(() -> { start.await();return accept(bobToken,destination,source,"9.12"); });start.countDown();first=a.get(15,TimeUnit.SECONDS);second=b.get(15,TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
        var ma=emit(first,assessor.result(request(first),"LOW_RISK"));var mb=emit(second,assessor.result(request(second),"LOW_RISK"));
        listeners.getListenerContainer("fraud-results").start();acknowledged(ma);acknowledged(mb);
        assertThat(paymentStatus(first)).isEqualTo("COMPLETED");assertThat(paymentStatus(second)).isEqualTo("COMPLETED");balances("93.75","106.25");
    }
    @Test void expiredAssessmentCannotPostEvenWithAnOtherwiseValidLowRiskResult() throws Exception {
        UUID payment=accept("10.00");byte[] result=assessor.result(request(payment),"LOW_RISK");
        await(() -> Boolean.TRUE.equals(jdbc.queryForObject("SELECT clock_timestamp()>deadline FROM transfer_assessments WHERE payment_id=?",Boolean.class,payment)),Duration.ofSeconds(35));
        listeners.getListenerContainer("fraud-results").start();acknowledged(emit(payment,result));
        assertThat(stage(payment)).isEqualTo("TECHNICAL_HOLD");assertThat(paymentStatus(payment)).isEqualTo("PENDING");balances("100.00","0.00");
        assertThat(jdbc.queryForObject("SELECT outcome FROM consumer_inbox WHERE payment_id=?",String.class,payment)).isEqualTo("IGNORED");
        UUID event=UUID.fromString(JSON.readTree(result).path("eventId").asString());byte[] hash=java.security.MessageDigest.getInstance("SHA-256").digest(result);
        assertThatThrownBy(() -> as(adminToken,() -> redrive.redrive(UUID.randomUUID(),EventRedriveService.Target.CONSUMER,event,hash,EventRedriveService.Reason.CONFIGURATION_REPAIRED,result))).isInstanceOf(IllegalStateException.class);
    }
    @Test void sufficientFundsAtAcceptanceAreRecheckedWhenTheApprovedPaymentPosts() throws Exception {
        UUID first=accept("80.00"),later=accept("30.00");balances("100.00","0.00");
        var firstRequest=request(first);var laterRequest=request(later);
        listeners.getListenerContainer("fraud-results").start();acknowledged(emit(first,assessor.result(firstRequest,"LOW_RISK")));balances("20.00","80.00");
        acknowledged(emit(later,assessor.result(laterRequest,"LOW_RISK")));var details=send("GET","/api/payments/"+later,aliceToken,null,null);status(details,200);safePayment(details);
        assertThat(details.json().path("status").asString()).isEqualTo("REJECTED");assertThat(details.json().path("failureCode").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(count("SELECT count(*) FROM ledger_journals WHERE payment_id=?",later)).isZero();balances("20.00","80.00");
    }
    @Test void legacyPostingAndDirectSqlCannotBypassTheGateAndBadCorrelationDoesNotApprove() throws Exception {
        UUID payment=accept("2.00");
        assertThat(as(aliceToken,() -> posting.postTransfer(UUID.fromString(decoder.decode(aliceToken).getSubject()),payment)).status().name()).isEqualTo("PENDING");
        // Attempt a financially balanced completion, then force the fraud gate specifically.
        // An empty journal rejection alone could pass for an unrelated accounting constraint.
        assertThatThrownBy(() -> new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(status -> {
            UUID journal=jdbc.queryForObject("INSERT INTO ledger_journals(payment_id) VALUES (?) RETURNING id",UUID.class,payment);
            UUID debit=jdbc.queryForObject("SELECT id FROM ledger_accounts WHERE bank_account_id=?",UUID.class,source);
            UUID credit=jdbc.queryForObject("SELECT id FROM ledger_accounts WHERE bank_account_id=?",UUID.class,destination);
            jdbc.update("INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount) VALUES (?,1,?,'DEBIT',2.00),(?,2,?,'CREDIT',2.00)",journal,debit,journal,credit);
            jdbc.update("UPDATE bank_accounts SET balance=balance-2.00 WHERE id=?",source);
            jdbc.update("UPDATE bank_accounts SET balance=balance+2.00 WHERE id=?",destination);
            jdbc.update("UPDATE payments SET status='COMPLETED',completed_at=clock_timestamp(),updated_at=clock_timestamp(),version=version+1 WHERE id=?",payment);
            jdbc.execute("SET CONSTRAINTS transfer_journal_gate IMMEDIATE");
        })).isInstanceOf(DataAccessException.class).hasStackTraceContaining("Terminal workflow requires matching consumed low-risk assessment");
        assertThat(paymentStatus(payment)).isEqualTo("PENDING");balances("100.00","0.00");
        var request=request(payment);byte[] valid=assessor.result(request,"LOW_RISK");var altered=JSON.readTree(valid).deepCopy();
        ((tools.jackson.databind.node.ObjectNode)altered.path("payload")).put("requestFingerprint","0".repeat(64));
        listeners.getListenerContainer("fraud-results").start();acknowledged(emit(payment,JSON.writeValueAsBytes(altered)));
        assertThat(stage(payment)).isEqualTo("AWAITING_ASSESSMENT");balances("100.00","0.00");
        // A new, genuinely correlated result uses a fresh identity; quarantined evidence is never mutated.
        acknowledged(emit(payment,assessor.result(request,"LOW_RISK")));balances("98.00","2.00");
        assertThatThrownBy(() -> jdbc.update("UPDATE transfer_execution_control SET mode='SYNCHRONOUS',policy_version=NULL,activated_at=NULL")).isInstanceOf(DataAccessException.class);
    }
    @Test void asyncAdmissionPreservesOwnershipAuthenticationAndValidationContracts() throws Exception {
        status(transfer(bobToken,source,destination,"1.00","foreign"),404);
        status(transfer(null,source,destination,"1.00","anonymous"),401);
        status(transfer(adminToken,source,destination,"1.00","admin-transfer"),403);
        status(transfer(aliceToken,source,destination,"0.001","subcent"),400);
        status(transfer(aliceToken,source,destination,"1.00",null),400);
        status(send("GET","/api/accounts/"+source+"/transactions",bobToken,null,null),404);
        UUID payment=accept("1.00");var pending=send("GET","/api/payments/"+payment,aliceToken,null,null);status(pending,200);safePayment(pending);
        var history=send("GET","/api/payments",aliceToken,null,null);status(history,200);assertThat(history.json().path("totalElements").asLong()).isEqualTo(2);
        var transactions=send("GET","/api/accounts/"+destination+"/transactions",bobToken,null,null);status(transactions,200);assertThat(transactions.json().path("totalElements").asLong()).isZero();
        balances("100.00","0.00");
    }
}

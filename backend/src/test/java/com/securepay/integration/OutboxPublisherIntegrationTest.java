package com.securepay.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import com.securepay.config.KafkaTopicConfig;
import com.securepay.config.OutboxPublisherProperties;
import com.securepay.event.*;
import com.securepay.repository.OutboxRelayRepository;
import com.securepay.service.OutboxPublisher;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
class OutboxPublisherIntegrationTest {
    @Container static final PostgreSQLContainer postgres=new PostgreSQLContainer("postgres:17");
    @Container static final KafkaContainer kafka=new KafkaContainer("apache/kafka:4.4.0")
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE","false");
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final AtomicInteger ACCOUNT_NUMBER=new AtomicInteger();
    private static final String TOPIC=KafkaTopicConfig.PAYMENT_EVENTS;
    private static final Duration LEASE=Duration.ofSeconds(30);
    private final ScheduledExecutorService heartbeats=Executors.newSingleThreadScheduledExecutor();
    private final List<DefaultKafkaProducerFactory<String,byte[]>> factories=new ArrayList<>();
    private JdbcTemplate jdbc;
    private DriverManagerDataSource dataSource;
    private DataSourceTransactionManager transactions;
    private OutboxRelayRepository repository;
    private String schema;
    private List<TopicPartition> partitions;
    private Map<TopicPartition,Long> startingOffsets;

    @BeforeEach
    void initialize() throws Exception {
        schema="relay_"+UUID.randomUUID().toString().replace("-","");
        dataSource=new DriverManagerDataSource(postgres.getJdbcUrl()
                +(postgres.getJdbcUrl().contains("?") ? "&" : "?")+"currentSchema="+schema,
                postgres.getUsername(),postgres.getPassword());
        jdbc=new JdbcTemplate(dataSource);
        transactions=new DataSourceTransactionManager(dataSource);
        repository=new OutboxRelayRepository(jdbc,transactions);
        // Each test has its own schema: immutable financial/outbox rows need no deletion bypass.
        migrate("3");
        try (Admin admin=Admin.create(Map.of("bootstrap.servers",kafka.getBootstrapServers()))) {
            var names=admin.listTopics().names().get(10,TimeUnit.SECONDS);
            List<NewTopic> missing=new ArrayList<>();
            for (String name : List.of(TOPIC,TOPIC+".dlq",KafkaTopicConfig.PAYMENT_REQUESTS))
                if (!names.contains(name)) missing.add(new NewTopic(name,3,(short)1));
            if (!missing.isEmpty()) admin.createTopics(missing).all().get(10,TimeUnit.SECONDS);
        }
        partitions=new ArrayList<>();
        for (String name : List.of(TOPIC,TOPIC+".dlq",KafkaTopicConfig.PAYMENT_REQUESTS))
            for (int p=0;p<3;p++) partitions.add(new TopicPartition(name,p));
        try (var consumer=consumer()) { startingOffsets=consumer.endOffsets(partitions,Duration.ofSeconds(10)); }
    }

    @AfterEach
    void cleanUp() {
        heartbeats.shutdownNow();
        factories.forEach(DefaultKafkaProducerFactory::destroy);
        // Disposable schema only; no development database or existing process is touched.
        jdbc.execute("DROP SCHEMA "+schema+" CASCADE");
    }

    private void migrate(String target) {
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
                .target(target).load().migrate();
    }
    private void upgrade() { migrate("latest"); }

    private UUID seed(boolean completed, boolean poison) {
        return new TransactionTemplate(transactions).execute(status -> {
            UUID user=UUID.randomUUID(),account=UUID.randomUUID(),payment=UUID.randomUUID(),event=UUID.randomUUID();
            jdbc.update("INSERT INTO users(id,first_name,last_name,email,password_hash) VALUES (?,'Relay','Test',?,'test-only-hash')",
                    user,user+"@example.com");
            jdbc.update("INSERT INTO bank_accounts(id,user_id,account_number) VALUES (?,?,?)",
                    account,user,String.format("%020d",ACCOUNT_NUMBER.incrementAndGet()));
            UUID liability=jdbc.queryForObject("""
                    INSERT INTO ledger_accounts(code,bank_account_id,kind) VALUES (?,?,'CUSTOMER_LIABILITY') RETURNING id
                    """,UUID.class,"CUSTOMER_"+account,account);
            jdbc.update("""
                    INSERT INTO payments(id,initiated_by,type,destination_account_id,amount,idempotency_key,request_hash)
                    VALUES (?,?,'SIMULATED_FUNDING',?,12.34,?,?)
                    """,payment,user,account,UUID.randomUUID().toString(),new byte[32]);
            if (completed) {
                UUID journal=jdbc.queryForObject("INSERT INTO ledger_journals(payment_id) VALUES (?) RETURNING id",UUID.class,payment);
                UUID clearing=jdbc.queryForObject("SELECT id FROM ledger_accounts WHERE code='SIMULATED_CLEARING_EUR'",UUID.class);
                jdbc.update("""
                        INSERT INTO ledger_entries(journal_id,line_number,ledger_account_id,side,amount)
                        VALUES (?,1,?,'DEBIT',12.34),(?,2,?,'CREDIT',12.34)
                        """,journal,clearing,journal,liability);
                jdbc.update("UPDATE bank_accounts SET balance=12.34 WHERE id=?",account);
                jdbc.update("UPDATE payments SET status='COMPLETED',completed_at=clock_timestamp(),updated_at=clock_timestamp(),version=1 WHERE id=?",payment);
            } else jdbc.update("UPDATE payments SET status='REJECTED',failure_code='ACCOUNT_NOT_ACTIVE',updated_at=clock_timestamp(),version=1 WHERE id=?",payment);
            var payload=new java.util.HashMap<String,Object>(Map.of("paymentId",payment.toString(),
                    "type","SIMULATED_FUNDING","status",completed ? "COMPLETED" : "REJECTED",
                    "destinationAccountId",account.toString(),"amount","12.34","currency","EUR"));
            if (!completed) payload.put("failureCode","ACCOUNT_NOT_ACTIVE");
            if (poison) payload.put("unexpected","must-not-reach-dlq");
            jdbc.update("INSERT INTO outbox_events(id,payment_id,aggregate_version,event_type,payload) VALUES (?,?,1,?,?::jsonb)",
                    event,payment,completed ? "PaymentCompleted.v1" : "PaymentRejected.v1",JSON.writeValueAsString(payload));
            return event;
        });
    }

    private OutboxPublisher publisher(OutboxRelayRepository repo, OutboxEventSender sender, int batch) {
        return publisher(repo,sender,batch,Duration.ofMillis(100));
    }
    private OutboxPublisher publisher(OutboxRelayRepository repo, OutboxEventSender sender, int batch, Duration cooldown) {
        return new OutboxPublisher(repo,sender,new TerminalEventValidator(),new OutboxPublisherProperties(batch,LEASE,
                Duration.ofSeconds(5),Duration.ofSeconds(3),Duration.ofMillis(10),Duration.ofMillis(100),cooldown),
                heartbeats,Clock.systemUTC());
    }
    private OutboxEventSender sender(String bootstrap) {
        var props=new java.util.HashMap<String,Object>();
        props.put("bootstrap.servers",bootstrap); props.put("acks","all"); props.put("enable.idempotence",true);
        props.put("max.in.flight.requests.per.connection",1); props.put("delivery.timeout.ms",1500);
        props.put("request.timeout.ms",500); props.put("max.block.ms",500);
        var factory=new DefaultKafkaProducerFactory<String,byte[]>(props,new StringSerializer(),new ByteArraySerializer());
        factories.add(factory);
        return new KafkaOutboxEventSender(new KafkaTemplate<>(factory),Duration.ofSeconds(3));
    }
    private KafkaConsumer<String,byte[]> consumer() {
        return new KafkaConsumer<>(Map.of("bootstrap.servers",kafka.getBootstrapServers(),"enable.auto.commit",false),
                new StringDeserializer(),new ByteArrayDeserializer());
    }
    private List<org.apache.kafka.clients.consumer.ConsumerRecord<String,byte[]>> records(int minimum) {
        List<org.apache.kafka.clients.consumer.ConsumerRecord<String,byte[]>> result=new ArrayList<>();
        try (var consumer=consumer()) {
            consumer.assign(partitions);
            startingOffsets.forEach(consumer::seek);
            long until=System.nanoTime()+Duration.ofSeconds(10).toNanos();
            do { consumer.poll(Duration.ofMillis(100)).forEach(result::add); }
            while (result.size()<minimum && System.nanoTime()<until);
        }
        return result;
    }
    private String state(UUID id) { return jdbc.queryForObject("SELECT delivery_state FROM outbox_events WHERE id=?",String.class,id); }
    private int attempts(UUID id) { return jdbc.queryForObject("SELECT attempts FROM outbox_events WHERE id=?",Integer.class,id); }
    private byte[] bytes(UUID id) { return jdbc.queryForObject("SELECT transport_bytes FROM outbox_events WHERE id=?",byte[].class,id); }

    @Test
    void publishesCompletedAndRejectedEventsWithoutChangingFinancialState() {
        upgrade();
        UUID complete=seed(true,false),reject=seed(false,false);
        var before=jdbc.queryForList("SELECT id,balance FROM bank_accounts ORDER BY id");
        assertThat(publisher(repository,sender(kafka.getBootstrapServers()),10).publishBatch()).isEqualTo(2);
        assertThat(state(complete)).isEqualTo("PUBLISHED");
        assertThat(state(reject)).isEqualTo("PUBLISHED");
        var messages=records(2);
        assertThat(messages).hasSize(2).allSatisfy(record -> {
            assertThat(record.topic()).isEqualTo(TOPIC);
            var envelope=JSON.readTree(record.value());
            UUID id=UUID.fromString(envelope.get("eventId").asText());
            assertThat(id).isIn(complete,reject);
            assertThat(record.value()).isEqualTo(bytes(id));
            assertThat(record.key()).isEqualTo(envelope.get("paymentId").asText());
        });
        assertThat(jdbc.queryForList("SELECT id,balance FROM bank_accounts ORDER BY id")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_journals",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries",Integer.class)).isEqualTo(2);
    }

    @Test
    void persistsBrokerFailureAndRecoversWithOriginalBytes() throws Exception {
        upgrade(); UUID event=seed(true,false); byte[] original=bytes(event);
        // Long cooldown: the open-circuit assertion below must not depend on how fast the host is.
        var failed=publisher(repository,sender("127.0.0.1:1"),10,Duration.ofSeconds(30));
        assertThat(failed.publishBatch()).isEqualTo(1);
        assertThat(state(event)).isEqualTo("READY");
        assertThat(attempts(event)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT last_error_code FROM outbox_events WHERE id=?",String.class,event)).isEqualTo("ACK_UNCERTAIN");
        assertThat(jdbc.queryForObject("SELECT published_at IS NULL FROM outbox_events WHERE id=?",Boolean.class,event)).isTrue();
        assertThat(failed.publishBatch()).isZero(); // local circuit breaker
        Thread.sleep(120);
        assertThat(publisher(repository,sender(kafka.getBootstrapServers()),10).publishBatch()).isEqualTo(1);
        assertThat(state(event)).isEqualTo("PUBLISHED");
        assertThat(attempts(event)).isEqualTo(2);
        assertThat(records(1)).singleElement().satisfies(record -> assertThat(record.value()).isEqualTo(original));
    }

    @Test
    void concurrentlyClaimsBoundedBatchesWithoutDoublePublishing() throws Exception {
        upgrade(); for (int i=0;i<12;i++) seed(i%2==0,false);
        var one=publisher(repository,sender(kafka.getBootstrapServers()),3);
        var two=publisher(repository,sender(kafka.getBootstrapServers()),3);
        var workers=Executors.newFixedThreadPool(2);
        try {
            var barrier=new CyclicBarrier(2);
            var first=workers.submit(() -> { barrier.await(); return one.publishBatch(); });
            var second=workers.submit(() -> { barrier.await(); return two.publishBatch(); });
            assertThat(first.get(15,TimeUnit.SECONDS)).isEqualTo(3);
            assertThat(second.get(15,TimeUnit.SECONDS)).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE delivery_state='PUBLISHED'",Integer.class)).isEqualTo(6);
            one.publishBatch(); two.publishBatch();
            assertThat(records(12)).hasSize(12).extracting(record -> JSON.readTree(record.value()).get("eventId").asText()).doesNotHaveDuplicates();
            assertThat(jdbc.queryForObject("SELECT max(attempts) FROM outbox_events",Integer.class)).isEqualTo(1);
        } finally { workers.shutdownNow(); }
    }

    @Test
    void duplicatesOriginalEventAfterBrokerAckButDatabaseAcknowledgementFailure() throws Exception {
        upgrade(); UUID event=seed(true,false); byte[] original=bytes(event);
        OutboxRelayRepository failed=spy(repository);
        doThrow(new DataAccessResourceFailureException("injected acknowledgement rollback")).when(failed).acknowledge(any());
        assertThat(publisher(failed,sender(kafka.getBootstrapServers()),10).publishBatch()).isEqualTo(1);
        assertThat(state(event)).isEqualTo("READY");
        Thread.sleep(120);
        publisher(repository,sender(kafka.getBootstrapServers()),10).publishBatch();
        assertThat(records(2)).hasSize(2).allSatisfy(record -> assertThat(record.value()).isEqualTo(original));
        assertThat(state(event)).isEqualTo("PUBLISHED");
        assertThat(attempts(event)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_journals",Integer.class)).isEqualTo(1);
    }

    @Test
    void expiredLeaseCanBeTakenOverButOldOwnerCannotAcknowledge() throws Exception {
        upgrade(); UUID event=seed(false,false);
        var old=repository.claimNext(Duration.ofMillis(80)).orElseThrow();
        Thread.sleep(120);
        var current=repository.claimNext(LEASE).orElseThrow();
        assertThat(current.id()).isEqualTo(event);
        assertThat(current.token()).isNotEqualTo(old.token());
        assertThat(repository.acknowledge(old)).isFalse();
        assertThat(repository.renew(old,LEASE)).isFalse();
        assertThat(repository.acknowledge(current)).isTrue();
        assertThat(attempts(event)).isEqualTo(2);
    }

    @Test
    void renewsLeaseAndSkipsLockedStreams() throws Exception {
        upgrade(); UUID first=seed(false,false),second=seed(false,false);
        UUID payment=jdbc.queryForObject("SELECT payment_id FROM outbox_events WHERE id=?",UUID.class,first);
        try (var connection=dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var lock=connection.prepareStatement("SELECT payment_id FROM payment_event_streams WHERE payment_id=? FOR UPDATE")) {
                lock.setObject(1,payment); lock.executeQuery().close();
                var claim=repository.claimNext(LEASE).orElseThrow();
                assertThat(claim.id()).isEqualTo(second);
                assertThat(repository.renew(claim,LEASE)).isTrue();
                assertThat(repository.acknowledge(claim)).isTrue();
            }
            connection.rollback();
        }
        assertThat(repository.claimNext(LEASE)).isPresent();
    }

    @Test
    void streamHeadRetryBlocksLaterSequenceAndDoesNotAbuseJpaVersion() throws Exception {
        upgrade(); UUID event=seed(false,false);
        jdbc.update("""
                INSERT INTO outbox_events(payment_id,aggregate_version,event_type,payload)
                SELECT payment_id,aggregate_version,'Unsupported.v1',payload FROM outbox_events WHERE id=?
                """,event);
        assertThat(jdbc.queryForList("SELECT event_sequence FROM outbox_events ORDER BY event_sequence",Long.class)).containsExactly(1L,2L);
        var head=repository.claimNext(LEASE).orElseThrow();
        assertThat(repository.claimNext(LEASE)).isEmpty();
        repository.retry(head,"ACK_UNCERTAIN",Duration.ofMillis(100));
        assertThat(repository.claimNext(LEASE)).isEmpty();
        Thread.sleep(130);
        var retry=repository.claimNext(LEASE).orElseThrow();
        assertThat(retry.id()).isEqualTo(event);
        repository.acknowledge(retry);
        var second=repository.claimNext(LEASE).orElseThrow();
        assertThat(JSON.readTree(second.bytes()).get("sequence").asLong()).isEqualTo(2);
        assertThat(JSON.readTree(second.bytes()).get("aggregateVersion").asLong()).isEqualTo(1);
    }

    @Test
    void quarantinesPoisonAndPublishesOnlySanitizedDiagnosticWhileOtherStreamsProgress() {
        upgrade(); UUID poison=seed(false,true),valid=seed(true,false);
        UUID blocked=jdbc.queryForObject("""
                INSERT INTO outbox_events(payment_id,aggregate_version,event_type,payload)
                SELECT payment_id,aggregate_version,'Unsupported.v1',payload FROM outbox_events WHERE id=? RETURNING id
                """,UUID.class,poison);
        publisher(repository,sender(kafka.getBootstrapServers()),10).publishBatch();
        assertThat(state(poison)).isEqualTo("QUARANTINED");
        assertThat(state(valid)).isEqualTo("PUBLISHED");
        assertThat(state(blocked)).isEqualTo("READY");
        assertThat(attempts(blocked)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message_quarantine WHERE delivery_state='PUBLISHED'",Integer.class)).isEqualTo(1);
        var messages=records(2);
        assertThat(messages).hasSize(2);
        assertThat(messages.stream().filter(r -> r.topic().endsWith(".dlq")).toList()).singleElement().satisfies(record -> {
            String diagnostic=new String(record.value(),StandardCharsets.UTF_8);
            assertThat(diagnostic).doesNotContain("must-not-reach-dlq","payload","unexpected");
            assertThat(JSON.readTree(diagnostic).get("originalEventId").asText()).isEqualTo(poison.toString());
        });
    }

    @Test
    void migrationPreservesHistoricalPayloadIdsAndAcknowledgementsAndNeverCreatesRequests() {
        UUID published=seed(true,false),historical=seed(false,false);
        String payload=jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE id=?",String.class,historical);
        jdbc.update("UPDATE outbox_events SET attempts=2,published_at=clock_timestamp() WHERE id=?",published);
        upgrade();
        assertThat(state(published)).isEqualTo("PUBLISHED");
        assertThat(attempts(published)).isEqualTo(2);
        assertThat(state(historical)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE id=?",String.class,historical)).isEqualTo(payload);
        publisher(repository,sender(kafka.getBootstrapServers()),10).publishBatch();
        assertThat(records(1)).singleElement().satisfies(record -> {
            assertThat(record.topic()).isEqualTo(TOPIC);
            assertThat(JSON.readTree(record.value()).get("eventId").asText()).isEqualTo(historical.toString());
            assertThat(JSON.readTree(record.value()).get("eventType").asText()).isEqualTo("PaymentRejected.v1");
        });
        try (var consumer=consumer()) {
            var requests=partitions.stream().filter(p -> p.topic().equals(KafkaTopicConfig.PAYMENT_REQUESTS)).toList();
            assertThat(consumer.endOffsets(requests)).isEqualTo(startingOffsets.entrySet().stream()
                    .filter(e -> requests.contains(e.getKey())).collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue)));
        }
    }

    @Test
    void doesNotHoldDatabaseTransactionOrStreamLockDuringKafkaIo() {
        upgrade(); UUID event=seed(true,false);
        var real=sender(kafka.getBootstrapServers());
        assertThrows(IllegalStateException.class,() -> new TransactionTemplate(transactions).execute(status ->
                publisher(repository,real,10).publishBatch()));
        publisher(repository,claim -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            try (var connection=dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try (var query=connection.prepareStatement("SELECT payment_id FROM payment_event_streams WHERE payment_id=? FOR UPDATE NOWAIT")) {
                    query.setObject(1,claim.paymentId()); query.executeQuery().close();
                }
                connection.rollback();
            }
            real.send(claim);
        },10).publishBatch();
        assertThat(state(event)).isEqualTo("PUBLISHED");
    }

    @Test
    void heartbeatRenewsLeaseWhileSenderWaits() {
        upgrade(); UUID event=seed(false,false);
        var real=sender(kafka.getBootstrapServers());
        var settings=new OutboxPublisherProperties(1,LEASE,Duration.ofMillis(30),Duration.ofSeconds(3),
                Duration.ofMillis(10),Duration.ofMillis(100),Duration.ofMillis(100));
        var publisher=new OutboxPublisher(repository,claim -> {
            var before=jdbc.queryForObject("SELECT relay_claim_until FROM payment_event_streams WHERE payment_id=?",
                    java.sql.Timestamp.class,claim.paymentId());
            long until=System.nanoTime()+Duration.ofSeconds(3).toNanos();
            java.sql.Timestamp renewed=before;
            while (!renewed.after(before) && System.nanoTime()<until) {
                Thread.sleep(20);
                renewed=jdbc.queryForObject("SELECT relay_claim_until FROM payment_event_streams WHERE payment_id=?",
                        java.sql.Timestamp.class,claim.paymentId());
            }
            assertThat(renewed).isAfter(before);
            real.send(claim);
        },new TerminalEventValidator(),settings,heartbeats,Clock.systemUTC());
        assertThat(publisher.publishBatch()).isEqualTo(1);
        assertThat(state(event)).isEqualTo("PUBLISHED");
    }

    @Test
    void rolledBackPaymentAndOutboxNeverBecomePublishable() {
        upgrade();
        assertThrows(IllegalStateException.class,() -> new TransactionTemplate(transactions).execute(status -> {
            seed(true,false);
            throw new IllegalStateException("injected financial rollback");
        }));
        for (String table : List.of("payments","ledger_journals","ledger_entries","outbox_events","payment_event_streams"))
            assertThat(jdbc.queryForObject("SELECT count(*) FROM "+table,Integer.class)).isZero();
        assertThat(publisher(repository,sender(kafka.getBootstrapServers()),10).publishBatch()).isZero();
    }

    @Test
    void guardsTransportIdentityTerminalUniquenessAndFirstAcknowledgement() {
        upgrade(); UUID event=seed(false,false);
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE outbox_events SET transport_bytes=convert_to('{}','UTF8') WHERE id=?",event));
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE outbox_events SET attempts=attempts+1 WHERE id=?",event));
        assertThrows(DataAccessException.class,() -> jdbc.update("INSERT INTO outbox_events(payment_id,aggregate_version,event_type,payload) SELECT payment_id,2,event_type,payload FROM outbox_events WHERE id=?",event));
        assertThat(jdbc.queryForObject("SELECT last_sequence FROM payment_event_streams",Long.class)).isEqualTo(1);
        assertThrows(DataAccessException.class,() -> jdbc.update("DELETE FROM outbox_events WHERE id=?",event));
        assertThrows(DataAccessException.class,() -> jdbc.execute("TRUNCATE outbox_events"));
        var claim=repository.claimNext(LEASE).orElseThrow();
        assertThat(repository.acknowledge(claim)).isTrue();
        var timestamp=jdbc.queryForObject("SELECT published_at FROM outbox_events WHERE id=?",java.sql.Timestamp.class,event);
        assertThat(repository.acknowledge(claim)).isFalse();
        assertThat(jdbc.queryForObject("SELECT published_at FROM outbox_events WHERE id=?",java.sql.Timestamp.class,event)).isEqualTo(timestamp);
    }

    @Test
    void diagnosticDeliveryAlsoRequiresLiveClaimAndIsImmutableAfterAck() throws Exception {
        upgrade(); seed(false,true);
        repository.quarantine(repository.claimNext(LEASE).orElseThrow());
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE message_quarantine SET delivery_state='PUBLISHED',published_at=clock_timestamp()"));
        var old=repository.claimNext(Duration.ofMillis(80)).orElseThrow();
        assertThat(old.diagnostic()).isTrue();
        Thread.sleep(120);
        var current=repository.claimNext(LEASE).orElseThrow();
        assertThat(repository.acknowledge(old)).isFalse();
        assertThat(repository.renew(current,LEASE)).isTrue();
        assertThat(repository.acknowledge(current)).isTrue();
        assertThrows(DataAccessException.class,() -> jdbc.update("UPDATE message_quarantine SET attempts=attempts+1"));
    }

    @ParameterizedTest
    @ValueSource(booleans={false,true})
    void quarantinesPermanentProducerFailuresWithoutDiscardingTheDiagnostic(boolean oversized) {
        upgrade(); UUID event=seed(false,false);
        var real=sender(kafka.getBootstrapServers());
        publisher(repository,claim -> {
            if (claim.diagnostic()) real.send(claim);
            else if (oversized) throw new org.apache.kafka.common.errors.RecordTooLargeException("test-only rejection");
            else throw new org.apache.kafka.common.errors.SerializationException("test-only serialization rejection");
        },10).publishBatch();
        assertThat(state(event)).isEqualTo("QUARANTINED");
        assertThat(jdbc.queryForObject("SELECT delivery_state FROM message_quarantine",String.class)).isEqualTo("PUBLISHED");
        assertThat(records(1)).singleElement().satisfies(record -> assertThat(record.topic()).isEqualTo(TOPIC+".dlq"));
    }
}

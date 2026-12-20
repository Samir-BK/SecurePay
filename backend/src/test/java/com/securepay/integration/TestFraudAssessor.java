package com.securepay.integration;

import java.time.*;
import java.util.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.assertThat;

/** Test source only. Generates fixtures from actual Kafka request bytes, never from financial DB writes. */
final class TestFraudAssessor implements AutoCloseable {
    static final String REQUESTS="securepay.payment-requests.v1", RESULTS="securepay.fraud-assessments.v1", EVENTS="securepay.payment-events.v1";
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final KafkaConsumer<String,byte[]> consumer;
    private final Map<String,Deque<ConsumerRecord<String,byte[]>>> buffered=new HashMap<>();
    TestFraudAssessor(String bootstrap) {
        consumer=new KafkaConsumer<>(Map.of("bootstrap.servers",bootstrap,"enable.auto.commit",false,"allow.auto.create.topics",false,
            "isolation.level","read_committed","default.api.timeout.ms",10000),new StringDeserializer(),new ByteArrayDeserializer());
        var partitions=new ArrayList<TopicPartition>();
        for(String topic:List.of(REQUESTS,EVENTS)) for(int p=0;p<3;p++) partitions.add(new TopicPartition(topic,p));
        consumer.assign(partitions);consumer.endOffsets(partitions).forEach(consumer::seek);
    }
    ConsumerRecord<String,byte[]> take(String topic,UUID payment) {
        String key=topic+payment;
        long until=System.nanoTime()+Duration.ofSeconds(15).toNanos();
        do {
            var queue=buffered.get(key);if(queue!=null && !queue.isEmpty()) return queue.removeFirst();
            for(var record:consumer.poll(Duration.ofMillis(100)))
                buffered.computeIfAbsent(record.topic()+record.key(),ignored -> new ArrayDeque<>()).add(record);
        } while(System.nanoTime()<until);
        throw new AssertionError("Expected test Kafka event was not delivered");
    }
    byte[] result(ConsumerRecord<String,byte[]> request,String outcome) {
        JsonNode input=JSON.readTree(request.value()),p=input.path("payload");
        assertThat(input.path("eventType").asString()).isEqualTo("PaymentRequested.v2");
        assertThat(p.path("policyVersion").asString()).isEqualTo("test-e2e-policy");
        assertThat(p.path("expectedModelVersion").asString()).isEqualTo("test-only-assessor");
        assertThat(request.key()).isEqualTo(input.path("paymentId").asString());
        ObjectNode result=JSON.createObjectNode();
        result.put("eventId",UUID.randomUUID().toString()).put("eventType","FraudAssessmentCompleted.v2").put("schemaVersion",2)
            .put("producer","securepay-fraud").put("occurredAt",Instant.now().toString()).put("paymentId",request.key())
            .put("correlationId",request.key()).put("causationId",input.path("eventId").asString())
            .put("aggregateType","FRAUD_ASSESSMENT").put("aggregateId",p.path("assessmentId").asString()).put("aggregateVersion",1).put("sequence",1);
        var body=result.putObject("payload");
        for(String field:List.of("assessmentId","assessmentGeneration","requestFingerprint","acceptedPaymentVersion","policyVersion")) body.set(field,p.get(field));
        body.put("outcome",outcome).put("modelVersion",p.path("expectedModelVersion").asString())
            .put("modelDigest",p.path("expectedModelDigest").asString()).put("riskScore",outcome.equals("LOW_RISK") ? "0.100000" : "0.900000").putNull("errorCode");
        body.put("threshold",p.path("threshold").asString());body.putArray("reasonCodes");return JSON.writeValueAsBytes(result);
    }
    @Override public void close() { consumer.close(Duration.ofSeconds(2)); }
}

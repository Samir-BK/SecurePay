package com.securepay.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

@Testcontainers
class KafkaInfrastructureIntegrationTest {

    @Container
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.4.0")
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
            .withEnv("KAFKA_UNCLEAN_LEADER_ELECTION_ENABLE", "false");

    private static final List<String> TOPICS = List.of(
            KafkaTopicConfig.PAYMENT_REQUESTS, KafkaTopicConfig.FRAUD_ASSESSMENTS,
            KafkaTopicConfig.PAYMENT_EVENTS, KafkaTopicConfig.PAYMENT_REQUESTS + ".dlq",
            KafkaTopicConfig.FRAUD_ASSESSMENTS + ".dlq", KafkaTopicConfig.PAYMENT_EVENTS + ".dlq");

    private ApplicationContextRunner runner() {
        return KafkaConfigurationTest.runner().withPropertyValues("securepay.kafka.enabled=true",
                "spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers(),
                "spring.kafka.admin.fail-fast=true");
    }

    @Test
    void cachedHealthProbeReachesDisposableBroker() {
        var properties=new org.springframework.boot.kafka.autoconfigure.KafkaProperties();
        properties.setBootstrapServers(List.of(kafka.getBootstrapServers()));
        var health=new PipelineObservabilityConfig.KafkaPipelineHealth(properties,true,new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        assertThat(health.health().getStatus().getCode()).isEqualTo("UNKNOWN");
        health.probe();assertThat(health.health().getStatus().getCode()).isEqualTo("UP");
        assertThat(health.health().getDetails()).containsOnlyKeys("enabled");
    }

    @Test
    void connectsAndExplicitlyProvisionsAllTopicsWithProposedPolicies() {
        runner().run(context -> {
            assertThat(context).hasNotFailed();
            try (Admin admin = Admin.create(context.getBean(KafkaAdmin.class).getConfigurationProperties())) {
                assertThat(admin.describeCluster().nodes().get(15, TimeUnit.SECONDS)).hasSize(1);
                var descriptions = admin.describeTopics(TOPICS).allTopicNames().get(15, TimeUnit.SECONDS);
                for (String name : TOPICS) {
                    assertThat(descriptions.get(name).partitions()).hasSize(3)
                            .allSatisfy(partition -> assertThat(partition.replicas()).hasSize(1));
                    var resource = new ConfigResource(ConfigResource.Type.TOPIC, name);
                    var config = admin.describeConfigs(List.of(resource)).all().get(15, TimeUnit.SECONDS).get(resource);
                    int days = name.endsWith(".dlq") ? 14 : name.equals(KafkaTopicConfig.PAYMENT_EVENTS) ? 30 : 7;
                    assertThat(config.get(TopicConfig.RETENTION_MS_CONFIG).value())
                            .isEqualTo(Long.toString(Duration.ofDays(days).toMillis()));
                    assertThat(config.get(TopicConfig.CLEANUP_POLICY_CONFIG).value()).isEqualTo("delete");
                    assertThat(config.get(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG).value()).isEqualTo("1");
                    assertThat(config.get(TopicConfig.UNCLEAN_LEADER_ELECTION_ENABLE_CONFIG).value()).isEqualTo("false");
                }
                var broker = new ConfigResource(ConfigResource.Type.BROKER, "1");
                assertThat(admin.describeConfigs(List.of(broker)).all().get(15, TimeUnit.SECONDS)
                        .get(broker).get("auto.create.topics.enable").value()).isEqualTo("false");
            }
        });
    }

    @Test
    void provisioningIsIdempotentAcrossApplicationStarts() {
        runner().run(first -> {
            assertThat(first).hasNotFailed();
            runner().run(second -> {
                assertThat(second).hasNotFailed();
                assertThat(second.getBean(KafkaAdmin.class).describeTopics(TOPICS.toArray(String[]::new)))
                        .hasSize(6);
            });
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void exchangesExactBytesAndPaymentKeysOnEveryTopicWithExplicitOffsetCommit() {
        runner().run(context -> {
            assertThat(context).hasNotFailed();
            var template = (KafkaTemplate<String, byte[]>) context.getBean(KafkaTemplate.class);
            var factory = (ConsumerFactory<String, byte[]>) context.getBean(ConsumerFactory.class);
            String key = UUID.randomUUID().toString();
            byte[] value = "{\"fixture\":\"infrastructure-only\",\"amount\":\"0.01\"}"
                    .getBytes(StandardCharsets.UTF_8);
            try (var consumer = factory.createConsumer("securepay-infrastructure-test-" + UUID.randomUUID(), "test")) {
                consumer.subscribe(TOPICS);
                for (String topic : TOPICS) {
                    template.send(topic, key, value).get(25, TimeUnit.SECONDS);
                }
                var received = new java.util.HashSet<String>();
                long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
                while (received.size() < TOPICS.size() && System.nanoTime() < deadline) {
                    for (var record : consumer.poll(Duration.ofMillis(500))) {
                        assertThat(record.key()).isEqualTo(key);
                        assertThat(record.value()).isEqualTo(value);
                        received.add(record.topic());
                    }
                }
                assertThat(received).containsExactlyInAnyOrderElementsOf(TOPICS);
                consumer.commitSync(Duration.ofSeconds(10));
                Map<org.apache.kafka.common.TopicPartition, org.apache.kafka.clients.consumer.OffsetAndMetadata> offsets =
                        consumer.committed(consumer.assignment(), Duration.ofSeconds(10));
                assertThat(offsets.values()).anySatisfy(offset -> assertThat(offset.offset()).isPositive());
            }
        });
    }
}

package com.securepay.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.ProducerFactory;

class KafkaConfigurationTest {

    static ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(
                        KafkaAutoConfiguration.class, ValidationAutoConfiguration.class))
                .withUserConfiguration(KafkaTopicConfig.class);
    }

    @Test
    void infrastructureIsDisabledByDefaultWithoutAnAvailableBroker() {
        runner().withPropertyValues("spring.kafka.bootstrap-servers=127.0.0.1:1")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(KafkaAdmin.NewTopics.class);
                    assertThat(context.getEnvironment().getProperty("spring.kafka.admin.auto-create"))
                            .isEqualTo("false");
                    assertThat(context.getEnvironment().getProperty("spring.kafka.listener.auto-startup"))
                            .isEqualTo("false");
                });
    }

    @Test
    void configuresRawBytesIdempotentProducerAndManualConsumer() {
        runner().run(context -> {
            var producer = context.getBean(ProducerFactory.class).getConfigurationProperties();
            assertThat(producer).containsEntry(ProducerConfig.ACKS_CONFIG, "all")
                    .containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
                    .containsEntry(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, "1")
                    .containsEntry(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "20000")
                    .containsEntry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
            var consumer = context.getBean(ConsumerFactory.class).getConfigurationProperties();
            assertThat(consumer).containsEntry(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)
                    .containsEntry(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, "false")
                    .containsEntry(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
                    .containsEntry(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 1)
                    .containsEntry(ConsumerConfig.GROUP_ID_CONFIG, "securepay-fraud-results-v1")
                    .containsEntry(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
            assertThat(context.getEnvironment().getProperty("spring.kafka.listener.ack-mode"))
                    .isEqualTo("manual_immediate");
        });
    }

    @Test
    void rejectsMinimumIsrAboveReplicationFactor() {
        runner().withPropertyValues("securepay.kafka.enabled=true", "spring.kafka.admin.auto-create=false",
                "securepay.kafka.min-in-sync-replicas=2", "securepay.kafka.replication-factor=1")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsNonpositivePartitionCount() {
        runner().withPropertyValues("securepay.kafka.enabled=true", "spring.kafka.admin.auto-create=false",
                "securepay.kafka.partitions=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void acceptsResilientClusterTopicSettingsWithoutContactingBroker() {
        runner().withPropertyValues("securepay.kafka.enabled=true", "spring.kafka.admin.auto-create=false",
                "securepay.kafka.replication-factor=3", "securepay.kafka.min-in-sync-replicas=2")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(KafkaAdmin.NewTopics.class);
                    assertThat(context.getBean(KafkaInfrastructureProperties.class).replicationFactor()).isEqualTo(3);
                });
    }
}

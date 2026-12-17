package com.securepay.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.securepay.repository.OutboxRelayRepository;
import com.securepay.service.OutboxPublisher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class OutboxPublisherConfigurationTest {
    private ApplicationContextRunner runner() {
        return KafkaConfigurationTest.runner().withUserConfiguration(OutboxPublisherConfig.class)
                .withBean(OutboxRelayRepository.class,() -> mock(OutboxRelayRepository.class))
                .withBean(com.securepay.service.PipelineTelemetry.class,() -> mock(com.securepay.service.PipelineTelemetry.class))
                .withPropertyValues("spring.kafka.admin.auto-create=false",
                        "securepay.outbox.publisher.initial-delay=1h");
    }

    @Test
    void publisherIsDisabledByDefault() {
        runner().run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(OutboxPublisher.class));
    }

    @Test
    void enablingPublisherRequiresKafkaInfrastructure() {
        runner().withPropertyValues("securepay.outbox.publisher.enabled=true","securepay.kafka.enabled=false")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void validConfigurationStartsWithoutConnectingOrChangingPaymentExecution() {
        runner().withPropertyValues("securepay.outbox.publisher.enabled=true","securepay.kafka.enabled=true",
                "spring.kafka.bootstrap-servers=127.0.0.1:1")
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(OutboxPublisher.class));
    }

    @ParameterizedTest
    @ValueSource(strings={
            "spring.kafka.producer.acks=1",
            "spring.kafka.producer.properties[enable.idempotence]=false",
            "spring.kafka.producer.properties[max.in.flight.requests.per.connection]=5",
            "spring.kafka.producer.properties[retries]=0",
            "spring.kafka.producer.value-serializer=org.apache.kafka.common.serialization.StringSerializer",
            "spring.kafka.producer.transaction-id-prefix=forbidden-relay-",
            "spring.kafka.producer.properties[delivery.timeout.ms]=30000",
            "securepay.outbox.publisher.acknowledgement-timeout=1s",
            "securepay.outbox.publisher.acknowledgement-timeout=60s",
            "spring.kafka.producer.properties[max.block.ms]=60000",
            "spring.kafka.producer.properties[request.timeout.ms]=25000",
            "spring.kafka.producer.properties[linger.ms]=30000",
            "securepay.outbox.publisher.batch-size=0",
            "securepay.outbox.publisher.lease-duration=20s",
            "securepay.outbox.publisher.heartbeat-interval=15s",
            "securepay.outbox.publisher.retry-base=10m"
    })
    void rejectsUnsafeProducerOrPublisherOverrides(String setting) {
        runner().withPropertyValues("securepay.outbox.publisher.enabled=true","securepay.kafka.enabled=true",setting)
                .run(context -> assertThat(context).hasFailed());
    }
}

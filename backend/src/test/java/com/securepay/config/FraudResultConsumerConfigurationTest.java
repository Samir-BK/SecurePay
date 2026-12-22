package com.securepay.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.securepay.event.FraudResultKafkaListener;
import com.securepay.service.FraudResultService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.listener.ContainerProperties;

class FraudResultConsumerConfigurationTest {
    private ApplicationContextRunner runner() {
        return KafkaConfigurationTest.runner().withUserConfiguration(FraudResultSupportConfig.class,FraudResultConsumerConfig.class)
                .withBean(FraudResultService.class,() -> mock(FraudResultService.class))
                .withPropertyValues("spring.kafka.admin.auto-create=false","securepay.fraud.consumer.listener-auto-startup=false",
                        "securepay.fraud.consumer.retry-initial-delay=1h");
    }
    @Test void consumerAndAdmissionRemainDisabledByDefault() {
        runner().run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(FraudResultKafkaListener.class);
            assertThat(context.getEnvironment().getProperty("securepay.transfers.async-enabled")).isEqualTo("false");
        });
    }
    @Test void enabledConsumerRequiresKafkaInfrastructure() {
        runner().withPropertyValues("securepay.fraud.consumer.enabled=true","securepay.kafka.enabled=false")
                .run(context -> assertThat(context).hasFailed());
    }
    @Test void explicitConsumerUsesManualAcknowledgementAndDoesNotEnableAdmission() {
        runner().withPropertyValues("securepay.fraud.consumer.enabled=true","securepay.kafka.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(FraudResultKafkaListener.class);
                    var factory=context.getBean("fraudResultKafkaListenerContainerFactory",ConcurrentKafkaListenerContainerFactory.class);
                    assertThat(factory.getContainerProperties().getAckMode()).isEqualTo(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
                    assertThat(factory.getContainerProperties().isAsyncAcks()).isFalse();
                    assertThat(factory.getContainerProperties().isMissingTopicsFatal()).isFalse();
                    assertThat(context.getEnvironment().getProperty("securepay.transfers.async-enabled")).isEqualTo("false");
                });
    }
    @Test void enabledConsumerCanStartWithoutAnAvailableBroker() {
        runner().withPropertyValues("securepay.fraud.consumer.enabled=true","securepay.kafka.enabled=true",
                "securepay.fraud.consumer.listener-auto-startup=true","spring.kafka.bootstrap-servers=127.0.0.1:1",
                "securepay.fraud.consumer.concurrency=1")
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(FraudResultKafkaListener.class));
    }
    @ParameterizedTest @ValueSource(strings={"spring.kafka.consumer.enable-auto-commit=true",
            "spring.kafka.consumer.value-deserializer=org.apache.kafka.common.serialization.StringDeserializer",
            "spring.kafka.consumer.max-poll-records=10","spring.kafka.consumer.properties[allow.auto.create.topics]=true",
            "spring.kafka.consumer.properties[isolation.level]=read_uncommitted","securepay.fraud.consumer.concurrency=0",
            "securepay.fraud.consumer.allowed-reason-codes=free-form private data"})
    void unsafeOverridesFailStartup(String setting) {
        runner().withPropertyValues("securepay.fraud.consumer.enabled=true","securepay.kafka.enabled=true",setting)
                .run(context -> assertThat(context).hasFailed());
    }
    @Test void enabledRecoveryIncludesTheReviewExecutionServiceWhenInstalled() {
        var reviews=mock(com.securepay.service.FraudReviewExecutionService.class);
        runner().withBean(com.securepay.service.FraudReviewExecutionService.class,() -> reviews)
            .withPropertyValues("securepay.fraud.consumer.enabled=true","securepay.kafka.enabled=true")
            .run(context -> {
                assertThat(context).hasNotFailed();context.getBean(com.securepay.service.FraudResultRetryWorker.class).runBatch();
                org.mockito.Mockito.verify(reviews).recoverOne();
            });
    }

}

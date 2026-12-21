package com.securepay.config;

import java.util.Map;
import com.securepay.event.FraudResultKafkaListener;
import com.securepay.service.*;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="securepay.fraud.consumer.enabled",havingValue="true")
@EnableScheduling
public class FraudResultConsumerConfig {
    @Bean ConcurrentKafkaListenerContainerFactory<String,byte[]> fraudResultKafkaListenerContainerFactory(
            ConsumerFactory<String,byte[]> consumer,FraudConsumerProperties settings,Environment environment) {
        var config=consumer.getConfigurationProperties();
        if (!environment.getProperty("securepay.kafka.enabled",Boolean.class,false)
                || !"false".equals(String.valueOf(config.get(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG)))
                || !StringDeserializer.class.equals(config.get(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG))
                || !ByteArrayDeserializer.class.equals(config.get(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG))
                || !"1".equals(String.valueOf(config.get(ConsumerConfig.MAX_POLL_RECORDS_CONFIG)))
                || !"false".equals(String.valueOf(config.get(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG)))
                || !"read_committed".equals(String.valueOf(config.get(ConsumerConfig.ISOLATION_LEVEL_CONFIG))))
            throw new IllegalArgumentException("Fraud consumption requires enabled Kafka and raw single-record manual-commit settings");
        var factory=new ConcurrentKafkaListenerContainerFactory<String,byte[]>();
        factory.setConsumerFactory(consumer);factory.setConcurrency(settings.concurrency());
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        factory.getContainerProperties().setAsyncAcks(false);
        // A broker/topic outage must not prevent HTTP/funding startup. Auto topic creation remains disabled.
        factory.getContainerProperties().setMissingTopicsFatal(false);
        var errors=new DefaultErrorHandler(new FixedBackOff(1000L,FixedBackOff.UNLIMITED_ATTEMPTS));
        errors.setClassifications(Map.of(Exception.class,true),true);errors.setAckAfterHandle(false);errors.setCommitRecovered(false);
        factory.setCommonErrorHandler(errors);return factory;
    }
    @Bean FraudResultKafkaListener fraudResultKafkaListener(FraudResultService service) { return new FraudResultKafkaListener(service); }
    @Bean FraudResultRetryWorker fraudResultRetryWorker(FraudResultService service,FraudConsumerProperties settings,
            org.springframework.beans.factory.ObjectProvider<PipelineTelemetry> telemetry,org.springframework.beans.factory.ObjectProvider<FraudReviewExecutionService> reviews) {
        var observer=telemetry.getIfAvailable();
        return new FraudResultRetryWorker(service,settings,observer,reviews.getIfAvailable());
    }
}

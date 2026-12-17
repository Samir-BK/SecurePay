package com.securepay.config;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import com.securepay.event.KafkaOutboxEventSender;
import com.securepay.event.TerminalEventValidator;
import com.securepay.repository.OutboxRelayRepository;
import com.securepay.service.OutboxPublisher;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="securepay.outbox.publisher.enabled",havingValue="true")
@EnableConfigurationProperties(OutboxPublisherProperties.class)
@EnableScheduling
public class OutboxPublisherConfig {
    @Bean(destroyMethod="shutdownNow")
    ScheduledExecutorService outboxHeartbeats() {
        return Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread=new Thread(r,"outbox-lease-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean
    OutboxPublisher outboxPublisher(OutboxRelayRepository repository, KafkaTemplate<String,byte[]> kafka,
            OutboxPublisherProperties settings, ScheduledExecutorService outboxHeartbeats, Environment environment, com.securepay.service.PipelineTelemetry telemetry) {
        if (!environment.getProperty("securepay.kafka.enabled",Boolean.class,false))
            throw new IllegalArgumentException("Outbox publishing requires Kafka infrastructure enabled");
        Map<String,Object> producer=kafka.getProducerFactory().getConfigurationProperties();
        String acks=String.valueOf(producer.get(ProducerConfig.ACKS_CONFIG));
        if (!(acks.equals("all") || acks.equals("-1"))
                || !Boolean.parseBoolean(String.valueOf(producer.get(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG)))
                || !"1".equals(String.valueOf(producer.get(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION)))
                || !StringSerializer.class.equals(producer.get(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG))
                || !ByteArraySerializer.class.equals(producer.get(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG))
                || kafka.getProducerFactory().transactionCapable())
            throw new IllegalArgumentException("Outbox requires idempotent nontransactional byte-array producer with acks=all and in-flight=1");
        Object retries=producer.get(ProducerConfig.RETRIES_CONFIG);
        if (retries!=null && Long.parseLong(String.valueOf(retries))<1)
            throw new IllegalArgumentException("Outbox producer retries must preserve Kafka idempotence");
        long delivery=Long.parseLong(String.valueOf(producer.get(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG)));
        long request=Long.parseLong(String.valueOf(producer.getOrDefault(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG,30000)));
        long linger=Long.parseLong(String.valueOf(producer.getOrDefault(ProducerConfig.LINGER_MS_CONFIG,5)));
        long blocking=Long.parseLong(String.valueOf(producer.getOrDefault(ProducerConfig.MAX_BLOCK_MS_CONFIG,60000)));
        if (delivery<=0 || delivery>=settings.leaseDuration().minus(settings.heartbeatInterval()).toMillis()
                || settings.acknowledgementTimeout().toMillis()<delivery
                || settings.acknowledgementTimeout().compareTo(settings.leaseDuration())>=0
                || request<=0 || linger<0 || request>delivery || linger>delivery-request
                || blocking<=0 || blocking>=settings.leaseDuration().toMillis())
            throw new IllegalArgumentException("Outbox acknowledgement/delivery timeouts must fit the renewable lease");
        return new OutboxPublisher(repository,new KafkaOutboxEventSender(kafka,settings.acknowledgementTimeout()),
                new TerminalEventValidator(),settings,outboxHeartbeats,Clock.systemUTC(),telemetry);
    }
}

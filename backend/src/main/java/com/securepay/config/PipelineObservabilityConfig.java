package com.securepay.config;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import io.micrometer.core.instrument.*;
import org.apache.kafka.clients.admin.Admin;
import org.springframework.boot.health.contributor.*;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.*;

@Configuration(proxyBeanMethods=false)
@EnableScheduling
public class PipelineObservabilityConfig {
    @Bean io.micrometer.core.instrument.Gauge applicationReadiness(MeterRegistry meters,
            org.springframework.boot.availability.ApplicationAvailability availability) {
        return Gauge.builder("securepay.application.ready",availability,a ->
            a.getReadinessState()==org.springframework.boot.availability.ReadinessState.ACCEPTING_TRAFFIC ? 1 : 0).register(meters);
    }
    @Bean org.springframework.kafka.support.ProducerListener<Object,Object> pipelineProducerListener() {
        return new org.springframework.kafka.support.ProducerListener<>() {
            @Override public void onError(org.apache.kafka.clients.producer.ProducerRecord<Object,Object> record,
                    org.apache.kafka.clients.producer.RecordMetadata metadata,Exception failure) {
                org.slf4j.LoggerFactory.getLogger(PipelineObservabilityConfig.class).atWarn()
                    .addKeyValue("operation","kafka_send").addKeyValue("outcome","failed")
                    .log("Kafka send failed; durable delivery remains retryable");
            }
        };
    }
    @Bean KafkaPipelineHealth kafkaHealthIndicator(KafkaProperties properties,Environment environment,MeterRegistry meters) {
        return new KafkaPipelineHealth(properties,environment.getProperty("securepay.kafka.enabled",Boolean.class,false),meters);
    }
    /** Cached probe: no Kafka I/O in HTTP health checks/scrapes or startup. No broker addresses in details. */
    public static final class KafkaPipelineHealth implements HealthIndicator {
        private final KafkaProperties properties;
        private final boolean enabled;
        private volatile int available;
        public KafkaPipelineHealth(KafkaProperties properties,boolean enabled,MeterRegistry meters) {
            this.properties=properties;this.enabled=enabled;
            Gauge.builder("securepay.kafka.available",this,h -> h.available).register(meters);
        }
        @Scheduled(fixedDelayString="${securepay.observability.kafka-probe-interval:30s}",initialDelayString="${securepay.observability.kafka-probe-initial-delay:5s}")
        public void probe() {
            if (!enabled) return;
            var settings=properties.buildAdminProperties();
            settings.put("request.timeout.ms",2000);settings.put("default.api.timeout.ms",2000);
            Admin admin=null;
            try {
                admin=Admin.create(settings);admin.describeCluster().clusterId().get(2,TimeUnit.SECONDS);available=1;
            } catch (Exception failure) {
                if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
                available=-1;
            } finally { if(admin!=null) admin.close(Duration.ofSeconds(1)); }
        }
        @Override public Health health() {
            return Health.status(!enabled || available==0 ? "UNKNOWN" : available==1 ? "UP" : "KAFKA_UNAVAILABLE")
                .withDetail("enabled",enabled).build();
        }
    }
}

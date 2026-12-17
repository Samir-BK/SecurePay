package com.securepay.config;

import static org.assertj.core.api.Assertions.*;
import java.time.Duration;
import java.util.List;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;

class KafkaPipelineHealthTest {
    @Test void disabledKafkaNeverConnects() {
        var properties=new KafkaProperties();properties.setBootstrapServers(List.of("127.0.0.1:1"));
        var health=new PipelineObservabilityConfig.KafkaPipelineHealth(properties,false,new SimpleMeterRegistry());
        assertThatCode(health::probe).doesNotThrowAnyException();assertThat(health.health().getStatus().getCode()).isEqualTo("UNKNOWN");
        assertThat(health.health().getDetails()).containsEntry("enabled",false);
    }
    @Test void failureProbeIsBoundedAndHealthReadsAreCachedAndSanitized() {
        var properties=new KafkaProperties();properties.setBootstrapServers(List.of("127.0.0.1:1"));
        var registry=new SimpleMeterRegistry();var health=new PipelineObservabilityConfig.KafkaPipelineHealth(properties,true,registry);
        assertThat(health.health().getStatus().getCode()).isEqualTo("UNKNOWN");
        org.junit.jupiter.api.Assertions.assertTimeout(Duration.ofSeconds(6),health::probe);
        org.junit.jupiter.api.Assertions.assertTimeout(Duration.ofMillis(100),() -> {
            for(int i=0;i<100;i++) assertThat(health.health().getStatus().getCode()).isEqualTo("KAFKA_UNAVAILABLE");
        });
        assertThat(health.health().getDetails()).containsOnlyKeys("enabled");
        assertThat(registry.get("securepay.kafka.available").gauge().value()).isEqualTo(-1);
    }
}

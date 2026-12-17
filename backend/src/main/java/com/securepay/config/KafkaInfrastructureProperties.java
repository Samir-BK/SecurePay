package com.securepay.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("securepay.kafka")
public record KafkaInfrastructureProperties(
        @Min(1) @Max(1000) int partitions,
        @Min(1) @Max(32767) int replicationFactor,
        @Min(1) int minInSyncReplicas) {

    @AssertTrue(message = "minimum in-sync replicas must not exceed the replication factor")
    public boolean isReplicationValid() {
        return minInSyncReplicas <= replicationFactor;
    }
}

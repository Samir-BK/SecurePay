package com.securepay.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("securepay.outbox.publisher")
public record OutboxPublisherProperties(int batchSize, Duration leaseDuration, Duration heartbeatInterval,
        Duration acknowledgementTimeout, Duration retryBase, Duration retryMax, Duration circuitCooldown) {
    public OutboxPublisherProperties {
        if (batchSize<1 || batchSize>100 || !positive(leaseDuration) || !positive(heartbeatInterval)
                || !positive(acknowledgementTimeout) || !positive(retryBase) || !positive(retryMax)
                || !positive(circuitCooldown) || heartbeatInterval.multipliedBy(3).compareTo(leaseDuration)>=0
                || retryBase.compareTo(retryMax)>0 || leaseDuration.toMillis()<30000) {
            throw new IllegalArgumentException("Invalid outbox publisher bounds or timing configuration");
        }
    }
    private static boolean positive(Duration value) { return value!=null && value.toMillis()>0; }
}

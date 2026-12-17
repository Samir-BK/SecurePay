package com.securepay.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("securepay.transfers")
public record TransferWorkflowProperties(boolean asyncEnabled, String policyVersion, Duration assessmentTimeout) {
    public TransferWorkflowProperties {
        if (assessmentTimeout==null || assessmentTimeout.toMillis()<1 || assessmentTimeout.compareTo(Duration.ofMinutes(5))>0
                || (asyncEnabled && (policyVersion==null || policyVersion.isBlank() || policyVersion.length()>64)))
            throw new IllegalArgumentException("Async transfers require an explicit policy and a bounded assessment deadline");
    }
}

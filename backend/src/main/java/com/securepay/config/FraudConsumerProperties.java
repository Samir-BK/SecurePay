package com.securepay.config;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("securepay.fraud.consumer")
public record FraudConsumerProperties(int concurrency,int retryBatchSize,Set<String> allowedReasonCodes) {
    public FraudConsumerProperties {
        if (concurrency<1 || concurrency>100 || retryBatchSize<1 || retryBatchSize>100)
            throw new IllegalArgumentException("Fraud consumer concurrency/batch must be bounded");
        allowedReasonCodes=allowedReasonCodes==null ? Set.of() : Set.copyOf(allowedReasonCodes);
        if (allowedReasonCodes.stream().anyMatch(code -> !code.matches("[A-Z0-9_]{1,64}")))
            throw new IllegalArgumentException("Only approved bounded reason identifiers may be configured");
    }
}

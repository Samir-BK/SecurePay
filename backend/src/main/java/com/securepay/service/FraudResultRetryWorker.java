package com.securepay.service;

import com.securepay.config.FraudConsumerProperties;
import org.springframework.scheduling.annotation.Scheduled;

public final class FraudResultRetryWorker {
    private final FraudResultService results;
    private final int batch;
    public FraudResultRetryWorker(FraudResultService results,FraudConsumerProperties properties) { this.results=results;batch=properties.retryBatchSize(); }
    @Scheduled(fixedDelayString="${securepay.fraud.consumer.retry-poll-interval:1s}",initialDelayString="${securepay.fraud.consumer.retry-initial-delay:5s}")
    public void runBatch() { for (int n=0;n<batch;n++) if (!results.retryOne()) break; }
}

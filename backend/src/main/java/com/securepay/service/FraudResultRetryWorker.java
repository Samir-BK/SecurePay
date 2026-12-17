package com.securepay.service;

import com.securepay.config.FraudConsumerProperties;
import org.springframework.scheduling.annotation.Scheduled;

public final class FraudResultRetryWorker {
    private final FraudResultService results;
    private final int batch;
    private PipelineTelemetry telemetry=PipelineTelemetry.noop();
    public FraudResultRetryWorker(FraudResultService results,FraudConsumerProperties properties) { this.results=results;batch=properties.retryBatchSize(); }
    public FraudResultRetryWorker(FraudResultService results,FraudConsumerProperties properties,PipelineTelemetry telemetry) {
        this(results,properties);this.telemetry=telemetry;
    }
    @Scheduled(fixedDelayString="${securepay.fraud.consumer.retry-poll-interval:1s}",initialDelayString="${securepay.fraud.consumer.retry-initial-delay:5s}")
    public void runBatch() {
        try { for (int n=0;n<batch;n++) if (!results.retryOne()) break; }
        catch(RuntimeException unavailable) { telemetry.signal(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.FAILED); }
    }
}

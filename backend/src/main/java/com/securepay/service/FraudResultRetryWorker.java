package com.securepay.service;

import com.securepay.config.FraudConsumerProperties;
import org.springframework.scheduling.annotation.Scheduled;

public final class FraudResultRetryWorker {
    private final FraudResultService results;
    private final int batch;
    private FraudReviewExecutionService reviews;
    private PipelineTelemetry telemetry=PipelineTelemetry.noop();
    public FraudResultRetryWorker(FraudResultService results,FraudConsumerProperties properties) { this.results=results;batch=properties.retryBatchSize(); }
    public FraudResultRetryWorker(FraudResultService results,FraudConsumerProperties properties,PipelineTelemetry telemetry) {
        this(results,properties);this.telemetry=telemetry;
    }
    public FraudResultRetryWorker(FraudResultService results,FraudConsumerProperties properties,PipelineTelemetry telemetry,FraudReviewExecutionService reviews) {
        this(results,properties);if(telemetry!=null) this.telemetry=telemetry;this.reviews=reviews;
    }
    @Scheduled(fixedDelayString="${securepay.fraud.consumer.retry-poll-interval:1s}",initialDelayString="${securepay.fraud.consumer.retry-initial-delay:5s}")
    public void runBatch() {
        try { for (int n=0;n<batch;n++) {
            boolean handled;
            if(reviews!=null && n%2==0) handled=reviews.recoverOne() || results.retryOne();
            else handled=results.retryOne() || (reviews!=null && reviews.recoverOne());
            if(!handled) break;
        } }
        catch(RuntimeException unavailable) { telemetry.signal(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.FAILED); }
    }
}

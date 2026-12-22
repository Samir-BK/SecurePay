package com.securepay.service;
import static org.mockito.Mockito.*;
import com.securepay.config.FraudConsumerProperties;
import java.util.Set;
import org.junit.jupiter.api.Test;
class FraudReviewRetryWorkerTest {
    @Test void sharedBatchAlternatesReviewAndConsumerRecoveryWithoutExceedingBudget() {
        var results=mock(FraudResultService.class);var reviews=mock(FraudReviewExecutionService.class);
        when(results.retryOne()).thenReturn(true);when(reviews.recoverOne()).thenReturn(true);
        new FraudResultRetryWorker(results,new FraudConsumerProperties(1,4,Set.of()),PipelineTelemetry.noop(),reviews).runBatch();
        verify(results,times(2)).retryOne();verify(reviews,times(2)).recoverOne();
    }
    @Test void emptyReviewQueueFallsBackToTheExistingConsumerWorker() {
        var results=mock(FraudResultService.class);var reviews=mock(FraudReviewExecutionService.class);
        when(reviews.recoverOne()).thenReturn(false);when(results.retryOne()).thenReturn(true,false);
        new FraudResultRetryWorker(results,new FraudConsumerProperties(1,4,Set.of()),PipelineTelemetry.noop(),reviews).runBatch();
        verify(results,times(2)).retryOne();verify(reviews,times(2)).recoverOne();
    }
}

package com.securepay.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.*;

class PipelineTelemetryTest {
    @Test void metersHaveOnlyFixedVocabulariesAndMeasureLatency() {
        var registry=new SimpleMeterRegistry();var telemetry=new PipelineTelemetry(registry,null);
        for(var path:PipelineTelemetry.Path.values()) for(var outcome:PipelineTelemetry.Outcome.values()) telemetry.signal(path,outcome);
        telemetry.latency(PipelineTelemetry.Path.CONSUMER,System.nanoTime());
        assertThat(registry.get("securepay.pipeline.processing").timer().count()).isEqualTo(1);
        assertThat(registry.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTags()).allSatisfy(tag ->
            assertThat(tag.getKey()).isIn("path","outcome","state","type")));
        assertThat(registry.get("securepay.pipeline.events").tag("path","consumer").tag("outcome","duplicate").counter().count()).isEqualTo(1);
    }
    @Test void rolledBackWorkDoesNotIncrementCommittedCounters() {
        var registry=new SimpleMeterRegistry();var telemetry=new PipelineTelemetry(registry,null);
        TransactionSynchronizationManager.initSynchronization();
        try {
            telemetry.committed(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.HELD);
            assertThat(registry.find("securepay.pipeline.events").counter()).isNull();
            for(var synchronization:TransactionSynchronizationManager.getSynchronizations()) synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            assertThat(registry.find("securepay.pipeline.events").counter()).isNull();
        } finally { TransactionSynchronizationManager.clearSynchronization(); }
    }
    @Test void committedWorkIncrementsAfterCommitOnly() {
        var registry=new SimpleMeterRegistry();var telemetry=new PipelineTelemetry(registry,null);
        TransactionSynchronizationManager.initSynchronization();
        try {
            telemetry.committed(PipelineTelemetry.Path.RETRY,PipelineTelemetry.Outcome.SCHEDULED);
            assertThat(registry.find("securepay.pipeline.events").counter()).isNull();
            for(var synchronization:TransactionSynchronizationManager.getSynchronizations()) synchronization.afterCommit();
            assertThat(registry.get("securepay.pipeline.events").counter().count()).isEqualTo(1);
        } finally { TransactionSynchronizationManager.clearSynchronization(); }
    }
    @Test void databaseSamplingFailureIsVisibleWithoutThrowingAtScrapeTime() {
        var registry=new SimpleMeterRegistry();var jdbc=mock(JdbcTemplate.class);
        when(jdbc.query(anyString(),any(org.springframework.jdbc.core.ResultSetExtractor.class))).thenThrow(new IllegalStateException("private failure"));
        var telemetry=new PipelineTelemetry(registry,jdbc);telemetry.refresh();
        assertThat(registry.get("securepay.pipeline.snapshot.available").gauge().value()).isZero();
    }
}

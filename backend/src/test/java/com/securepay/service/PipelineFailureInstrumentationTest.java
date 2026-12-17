package com.securepay.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import com.securepay.config.*;
import com.securepay.event.*;
import com.securepay.repository.OutboxRelayRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

class PipelineFailureInstrumentationTest {
    @Test void uncertainPublicationRetainsRetryAndRecordsBoundedAttemptAndLatency() {
        var repository=mock(OutboxRelayRepository.class);var validator=mock(TerminalEventValidator.class);
        var event=new ClaimedOutboxEvent(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"securepay.payment-events.v1",new byte[0],new byte[32],1,false,Instant.now());
        when(repository.claimNext(any(),anyBoolean())).thenReturn(Optional.of(event));when(repository.retry(eq(event),eq("ACK_UNCERTAIN"),any())).thenReturn(true);
        var meters=new SimpleMeterRegistry();var telemetry=new PipelineTelemetry(meters,null);var executor=Executors.newSingleThreadScheduledExecutor();
        try {
            var settings=new OutboxPublisherProperties(1,Duration.ofSeconds(30),Duration.ofSeconds(5),Duration.ofSeconds(25),Duration.ofSeconds(1),Duration.ofMinutes(5),Duration.ofSeconds(30));
            var publisher=new OutboxPublisher(repository,e -> { throw new IllegalStateException("private-key-and-payload"); },validator,settings,executor,Clock.systemUTC(),telemetry);
            assertThat(publisher.publishBatch()).isEqualTo(1);verify(repository).retry(eq(event),eq("ACK_UNCERTAIN"),any());verify(repository,never()).acknowledge(any());
            assertThat(meters.get("securepay.pipeline.events").tag("path","outbox").tag("outcome","attempt").counter().count()).isEqualTo(1);
            assertThat(meters.get("securepay.pipeline.events").tag("path","outbox").tag("outcome","deferred").counter().count()).isEqualTo(1);
            assertThat(meters.get("securepay.pipeline.processing").tag("path","outbox").timer().count()).isEqualTo(1);
        } finally { executor.shutdownNow(); }
    }
    @Test void untrackedConsumerFailuresAreSanitizedAndNeverAcknowledged() {
        var service=mock(FraudResultService.class);var record=new ConsumerRecord<String,byte[]>("securepay.fraud-assessments.v1",0,1,"private-key","private-payload".getBytes());
        when(service.handle(record)).thenThrow(new IllegalStateException("password-and-private-sql"));var ack=mock(Acknowledgment.class);
        assertThatThrownBy(() -> new FraudResultKafkaListener(service).receive(record,ack))
            .isInstanceOf(IllegalStateException.class).hasMessage("Fraud delivery is unacknowledged; durable redelivery is required").hasNoCause();
        verifyNoInteractions(ack);
    }
    @Test void workerFailureIsObservedWithoutDiscardingTheDurableLease() {
        var service=mock(FraudResultService.class);when(service.retryOne()).thenThrow(new IllegalStateException("private-sql"));
        var meters=new SimpleMeterRegistry();var worker=new FraudResultRetryWorker(service,new FraudConsumerProperties(1,10,Set.of()),new PipelineTelemetry(meters,null));
        worker.runBatch();verify(service,times(1)).retryOne();assertThat(meters.get("securepay.pipeline.events").tag("path","retry").tag("outcome","failed").counter().count()).isEqualTo(1);
    }
}

package com.securepay.event;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.kafka.core.KafkaTemplate;

public final class KafkaOutboxEventSender implements OutboxEventSender {
    private final KafkaTemplate<String,byte[]> kafka;
    private final Duration acknowledgementTimeout;

    public KafkaOutboxEventSender(KafkaTemplate<String,byte[]> kafka, Duration acknowledgementTimeout) {
        this.kafka=kafka;
        this.acknowledgementTimeout=acknowledgementTimeout;
    }

    @Override
    public void send(ClaimedOutboxEvent event) throws Exception {
        // Do not reserialize: event ID and original bytes must survive every retry/crash window.
        kafka.send(event.topic(),(event.paymentId()==null ? event.id() : event.paymentId()).toString(),event.bytes())
                .get(acknowledgementTimeout.toMillis(),TimeUnit.MILLISECONDS);
    }
}

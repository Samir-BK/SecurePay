package com.securepay.event;

import com.securepay.service.FraudResultService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;

public final class FraudResultKafkaListener {
    private final FraudResultService results;
    public FraudResultKafkaListener(FraudResultService results) { this.results=results; }
    @KafkaListener(id="fraud-results",groupId="securepay-fraud-results-v1",topics=FraudResultValidator.TOPIC,
            containerFactory="fraudResultKafkaListenerContainerFactory",
            autoStartup="${securepay.fraud.consumer.listener-auto-startup:true}")
    public void receive(ConsumerRecord<String,byte[]> record,Acknowledgment acknowledgment) {
        try (var correlation=com.securepay.service.PaymentLogContext.fromKey(record.key())) {
            results.handle(record); // Returns only after a committed effect, receipt+job, or sanitized quarantine.
            acknowledgment.acknowledge();
        } catch(RuntimeException unavailable) {
            // Container logs must not repeat raw records, SQL values or exception messages/causes.
            throw new IllegalStateException("Fraud delivery is unacknowledged; durable redelivery is required");
        }
    }
}

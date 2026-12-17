package com.securepay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;
import com.securepay.config.OutboxPublisherProperties;
import com.securepay.event.TerminalEventValidator;
import com.securepay.repository.OutboxRelayRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OutboxPublisherTest {
    @ParameterizedTest
    @CsvSource({"1,1000","2,2000","9,256000","10,300000","2147483647,300000"})
    void fullJitterBackoffStaysPositiveAndCappedEvenAfterManyFailures(int attempts,long capMillis) {
        var settings=new OutboxPublisherProperties(10,Duration.ofSeconds(30),Duration.ofSeconds(5),
                Duration.ofSeconds(25),Duration.ofSeconds(1),Duration.ofMinutes(5),Duration.ofSeconds(30));
        var publisher=new OutboxPublisher(mock(OutboxRelayRepository.class),event -> {},
                new TerminalEventValidator(),settings,mock(ScheduledExecutorService.class),Clock.systemUTC());
        for (int i=0;i<100;i++) assertThat(publisher.retryDelay(attempts).toMillis()).isBetween(1L,capMillis);
    }
}

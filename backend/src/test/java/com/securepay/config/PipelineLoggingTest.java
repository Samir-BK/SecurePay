package com.securepay.config;

import static org.assertj.core.api.Assertions.*;
import ch.qos.logback.classic.*;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class PipelineLoggingTest {
    @Test void producerFailureLogsOnlyAllowlistedOperationAndOutcome() {
        Logger logger=(Logger)LoggerFactory.getLogger(PipelineObservabilityConfig.class);
        var events=new ListAppender<ILoggingEvent>();events.start();logger.addAppender(events);
        try {
            new PipelineObservabilityConfig().pipelineProducerListener().onError(
                new ProducerRecord<>("private-topic","private-key","private-payload"),null,new IllegalStateException("private-credentials"));
            assertThat(events.list).hasSize(1);var event=events.list.getFirst();
            assertThat(event.getFormattedMessage()).doesNotContain("private");assertThat(event.getThrowableProxy()).isNull();
            assertThat(event.getKeyValuePairs()).extracting(pair -> pair.key).containsExactly("operation","outcome");
        } finally { logger.detachAppender(events);events.stop(); }
    }
}

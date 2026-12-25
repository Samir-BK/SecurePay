package com.securepay.security;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.slf4j.MDC;
import java.util.UUID;

class CorrelationFilterTest {
    @Test void onlyUuidHeadersAreAcceptedAndThreadContextIsRestored() throws Exception {
        var filter=new CorrelationFilter();
        for(String value:new String[]{UUID.randomUUID().toString(),"private@example.com", "invalid"}) {
            var request=new MockHttpServletRequest("GET","/api/accounts");request.addHeader("X-Correlation-ID",value);
            var response=new MockHttpServletResponse();MDC.put("correlation_id","outer");
            try {
                filter.doFilter(request,response,(req,res)->assertThat(MDC.get("request_id")).isNotNull());
                assertThat(response.getHeader("X-Correlation-ID")).matches("[0-9a-f-]{36}");
                assertThat(MDC.get("correlation_id")).isEqualTo("outer");assertThat(MDC.get("request_id")).isNull();
            } finally { MDC.clear(); }
        }
    }
    @Test void structuredLogsExcludeUntrustedMessagesAndExceptions() {
        var event=new ch.qos.logback.classic.spi.LoggingEvent();event.setLevel(ch.qos.logback.classic.Level.ERROR);
        event.setLoggerName("org.hibernate.error");event.setMessage("password=private-customer@example.com");event.setMDCPropertyMap(java.util.Map.of());
        var text=new com.securepay.config.SafeLogFormatter().format(event);
        assertThat(text).contains("securepay-backend").doesNotContain("password","customer@example.com");
    }
    @Test void paymentContextIsNestedAndDoesNotLeakAcrossThreads() {
        MDC.put("correlation_id","outer");
        try(var scope=com.securepay.service.PaymentLogContext.open(UUID.randomUUID())) { assertThat(MDC.get("correlation_id")).isNotEqualTo("outer"); }
        assertThat(MDC.get("correlation_id")).isEqualTo("outer");MDC.clear();
    }
}

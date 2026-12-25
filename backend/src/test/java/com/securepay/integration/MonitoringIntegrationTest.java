package com.securepay.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics(export=true)
@AutoConfigureMockMvc
class MonitoringIntegrationTest extends AbstractIntegrationTest {
    static final String token;
    static final Path file;
    static { try {
        byte[] value=new byte[32];new SecureRandom().nextBytes(value);token=Base64.getUrlEncoder().withoutPadding().encodeToString(value);
        file=Files.createTempFile("securepay-scrape-",".secret");Files.writeString(file,token);
    } catch(Exception failure) { throw new ExceptionInInitializerError(); } }
    @DynamicPropertySource static void monitoring(DynamicPropertyRegistry registry) {
        registry.add("securepay.monitoring.enabled",()->true);registry.add("securepay.monitoring.token-file",()->file.toString());
    }
    @AfterAll static void cleanup() throws Exception { Files.deleteIfExists(file); }
    @Autowired MockMvc mvc;
    @Autowired com.securepay.service.PipelineTelemetry telemetry;
    @Test void scrapeCredentialIsNarrowAndReadOnly() throws Exception {
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/prometheus").header("Authorization","Bearer wrong")).andExpect(status().isUnauthorized());
        telemetry.refresh();
        var result=mvc.perform(get("/actuator/prometheus").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andReturn();
        org.assertj.core.api.Assertions.assertThat(result.getResponse().getContentAsString())
            .contains("securepay_payments_records","securepay_fraud_reviews_records").doesNotContain(token,"password","request_id","correlation_id");
        mvc.perform(post("/actuator/prometheus").header("Authorization","Bearer "+token)).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/api/accounts").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/env").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
    }
}

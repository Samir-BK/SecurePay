package com.securepay.integration;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.util.UUID;
import com.securepay.entity.User;
import com.securepay.mapper.UserMapper;
import com.securepay.repository.UserRepository;
import com.securepay.security.JwtService;
import com.securepay.service.PipelineTelemetry;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics(export=true)
@AutoConfigureMockMvc
class ObservabilitySecurityIntegrationTest extends AbstractIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JwtService jwt;
    @Autowired JdbcTemplate jdbc;
    @Autowired PipelineTelemetry telemetry;
    @Autowired MeterRegistry meters;
    @Autowired com.securepay.service.AccountService accounts;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.securepay.config.PipelineObservabilityConfig.KafkaPipelineHealth kafkaHealth;
    private User admin,customer;
    private String adminToken,customerToken;
    @BeforeEach void setup() {
        admin=users.saveAndFlush(new User("Ops","Admin",UUID.randomUUID()+"@example.com","not-a-real-password"));
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?",admin.getId());
        adminToken=jwt.generateToken(UserMapper.toResponse(users.findById(admin.getId()).orElseThrow()));
        customer=users.saveAndFlush(new User("Ops","Customer",UUID.randomUUID()+"@example.com","not-a-real-password"));
        customerToken=jwt.generateToken(UserMapper.toResponse(customer));
    }
    @Test void publicHealthRemainsStatusOnlyAndUpWithoutKafka() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(content().json("{\"status\":\"UP\"}"))
            .andExpect(jsonPath("$.components").doesNotExist()).andExpect(jsonPath("$.details").doesNotExist());
    }
    @ParameterizedTest @ValueSource(strings={"/actuator/prometheus","/actuator/metrics","/actuator/info","/actuator/health/kafka","/actuator/health/messaging"})
    void operationalEndpointsRequireCurrentAdministrator(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization","Bearer "+customerToken)).andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",admin.getId());
        mvc.perform(get(path).header("Authorization","Bearer "+adminToken)).andExpect(status().isUnauthorized());
    }
    @Test void administratorCanInspectBoundedMetricsWithoutSensitiveValues() throws Exception {
        telemetry.refresh();telemetry.signal(PipelineTelemetry.Path.CONSUMER,PipelineTelemetry.Outcome.DUPLICATE);
        mvc.perform(get("/actuator/metrics/securepay.pipeline.events").header("Authorization","Bearer "+adminToken)).andExpect(status().isOk());
        // Prometheus endpoint must actually exist, not merely be forbidden by the filter chain.
        String body=mvc.perform(get("/actuator/prometheus").header("Authorization","Bearer "+adminToken)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).contains("securepay_pipeline_events_total","securepay_outbox_backlog").doesNotContain(adminToken,customerToken,"not-a-real-password",admin.getEmail(),customer.getEmail());
        assertThat(meters.get("securepay.pipeline.snapshot.available").gauge().value()).isEqualTo(1);
    }
    @Test void brokerOutageDoesNotDisableRootHealthOrSynchronousFunding() throws Exception {
        org.mockito.Mockito.doReturn(org.springframework.boot.health.contributor.Health.status("KAFKA_UNAVAILABLE").withDetail("enabled",true).build())
            .when(kafkaHealth).health();
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/actuator/health/messaging").header("Authorization","Bearer "+adminToken)).andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.status").value("KAFKA_UNAVAILABLE"));
        UUID account=accounts.createAccount(customer.getId()).id();
        mvc.perform(post("/api/admin/payments/funding").header("Authorization","Bearer "+adminToken)
            .header("Idempotency-Key",UUID.randomUUID().toString()).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .content("{\"destinationAccountId\":\""+account+"\",\"amount\":1.23}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("COMPLETED"));
    }
    @ParameterizedTest @ValueSource(strings={"/actuator/prometheus","/actuator/metrics","/actuator/health"})
    void operationalEndpointsAreReadOnlyEvenForAdministrators(String path) throws Exception {
        mvc.perform(post(path).header("Authorization","Bearer "+adminToken)).andExpect(status().isForbidden());
    }
    @ParameterizedTest @ValueSource(strings={"DOWN","OUT_OF_SERVICE"})
    void customBrokerMappingPreservesStandardFailureHttpStatus(String healthStatus) throws Exception {
        org.mockito.Mockito.doReturn(org.springframework.boot.health.contributor.Health.status(healthStatus).build()).when(kafkaHealth).health();
        mvc.perform(get("/actuator/health")).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.status").value(healthStatus));
        mvc.perform(get("/actuator/health/messaging").header("Authorization","Bearer "+adminToken)).andExpect(status().isServiceUnavailable());
    }
    @Test void messagingHealthIsProtectedAndReportsDisabledKafkaExplicitly() throws Exception {
        mvc.perform(get("/actuator/health/messaging").header("Authorization","Bearer "+adminToken))
            .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.status").value("UNKNOWN"))
            .andExpect(jsonPath("$.components.kafka.details.enabled").value(false));
    }
    @ParameterizedTest @ValueSource(strings={"/actuator/env","/actuator/beans","/actuator/configprops","/actuator/loggers","/actuator"})
    void sensitiveAndUndeclaredEndpointsRemainDeniedEvenToAdministrators(String path) throws Exception {
        mvc.perform(get(path).header("Authorization","Bearer "+adminToken)).andExpect(status().isForbidden());
    }
}

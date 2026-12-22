package com.securepay.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import com.securepay.entity.User;
import com.securepay.mapper.UserMapper;
import com.securepay.repository.UserRepository;
import com.securepay.service.AuthSessionService;

@SpringBootTest(properties={"securepay.kafka.enabled=false","spring.kafka.admin.auto-create=false",
    "securepay.outbox.publisher.enabled=false","securepay.fraud.consumer.enabled=false","securepay.transfers.async-enabled=false",
    "securepay.api.auth-per-minute=2","securepay.api.requests-per-minute=5","securepay.api.sensitive-per-minute=1"})
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class RateLimitIntegrationTest {
    @Container @ServiceConnection static final PostgreSQLContainer postgres=new PostgreSQLContainer("postgres:17");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        byte[] secret=new byte[32];new SecureRandom().nextBytes(secret);
        String key=Base64.getEncoder().encodeToString(secret);
        registry.add("securepay.jwt.secret",()->key);
    }
    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired AuthSessionService sessions;
    @Autowired JdbcTemplate jdbc;

    @Test void authenticationPostsHave429WithRetryAfterDespiteForwardedHeaderChanges() throws Exception {
        for(int i=0;i<3;i++) {
            var response=mvc.perform(post("/api/auth/login").with(csrf()).with(request->{request.setRemoteAddr("192.0.2.10");return request;})
                .header("X-Forwarded-For","different-"+i).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"unknown@example.test\",\"password\":\"unknown-test-password\"}"));
            if(i<2) response.andExpect(status().isUnauthorized());
            else response.andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.status").value(429));
        }
    }
    @Test void sensitiveBudgetUsesRealSessionIdentityAndRejectsBeforeAccountCreation() throws Exception {
        var user=users.saveAndFlush(new User("Rate","Test",UUID.randomUUID()+"@example.test","unused-test-fixture"));
        String token=sessions.login(UserMapper.toResponse(user),null).auth().accessToken();
        for(int i=0;i<2;i++) {
            final int peer=i;
            mvc.perform(post("/api/accounts").header("Authorization","Bearer "+token)
                .with(request->{request.setRemoteAddr("192.0.2."+(20+peer));return request;}))
                .andExpect(i==0?status().isCreated():status().isTooManyRequests());
        }
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM bank_accounts WHERE user_id=?",Integer.class,user.getId()));
    }
    @Test void generalPeerBudgetAlsoBoundsPublicReads() throws Exception {
        for(int i=0;i<6;i++) mvc.perform(get("/api/auth/csrf")
                .with(request->{request.setRemoteAddr("192.0.2.30");return request;}))
                .andExpect(i<5?status().isOk():status().isTooManyRequests());
    }
}

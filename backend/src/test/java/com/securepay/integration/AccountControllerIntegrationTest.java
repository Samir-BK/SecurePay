package com.securepay.integration;

import java.util.Map;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.securepay.entity.User;
import com.securepay.repository.BankAccountRepository;
import com.securepay.repository.UserRepository;

@AutoConfigureMockMvc
class AccountControllerIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository users;
    @Autowired private BankAccountRepository accounts;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JdbcTemplate jdbc;

    private User owner;
    private String token;
    private static final String PASSWORD = "SecurePay@12345";

    @BeforeEach
    void setUp() throws Exception {
        jdbc.update("DELETE FROM ledger_accounts WHERE bank_account_id IS NOT NULL");
        accounts.deleteAll();
        users.deleteAll();
        owner = users.saveAndFlush(new User("Test", "Customer", "customer@example.com",
                passwords.encode(PASSWORD)));
        token = login(owner.getEmail());
    }

    private String login(String email) throws Exception {
        String response = mvc.perform(post("/api/auth/login").with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.accessToken");
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + token);
    }

    private String create() throws Exception {
        return mvc.perform(authorized(post("/api/accounts")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void shouldCreateWithoutBodyAndFollowLocation() throws Exception {
        var response = mvc.perform(authorized(post("/api/accounts")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountNumber").value(org.hamcrest.Matchers.matchesPattern("[0-9]{20}")))
                .andExpect(jsonPath("$.balance").value(0))
                .andExpect(jsonPath("$.currency").value("EUR"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.updatedAt").isNotEmpty())
                .andReturn().getResponse();
        String id = JsonPath.read(response.getContentAsString(), "$.id");
        assertThat(response.getHeader("Location")).isEqualTo("http://localhost/api/accounts/" + id);
        mvc.perform(authorized(get(response.getHeader("Location"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        assertThat(accounts.findById(UUID.fromString(id)).orElseThrow().getUser().getId()).isEqualTo(owner.getId());
    }

    @Test
    void shouldReturnStructured400ForMalformedAccountId() throws Exception {
        mvc.perform(authorized(get("/api/accounts/not-a-uuid")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Invalid request parameter"))
                .andExpect(jsonPath("$.path").value("/api/accounts/not-a-uuid"))
                .andExpect(jsonPath("$.validationErrors").isMap());
    }

    @Test
    void shouldReturnEmptyList() throws Exception {
        mvc.perform(authorized(get("/api/accounts")))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test
    void shouldIsolateOwnershipAndReturnIdenticalNotFoundErrors() throws Exception {
        String ownId = JsonPath.read(create(), "$.id");
        User other = users.saveAndFlush(new User("Other", "Customer", "other@example.com", passwords.encode(PASSWORD)));
        String originalToken = token;
        token = login(other.getEmail());
        String otherId = JsonPath.read(create(), "$.id");
        token = originalToken;
        mvc.perform(authorized(get("/api/accounts")).param("userId", other.getId().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(ownId));
        for (String id : new String[] {otherId, UUID.randomUUID().toString()}) {
            mvc.perform(authorized(get("/api/accounts/" + id)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.message").value("Account not found"));
        }
    }

    @Test
    void shouldIgnoreClientSuppliedOwnerAndAccountDefaults() throws Exception {
        UUID other = users.saveAndFlush(new User("Other", "Owner", "other@example.com", "hash")).getId();
        String body = "{\"userId\":\"%s\",\"balance\":999,\"currency\":\"USD\",\"status\":\"FROZEN\"}".formatted(other);
        String response = mvc.perform(authorized(post("/api/accounts")).param("userId", other.toString())
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.balance").value(0))
                .andExpect(jsonPath("$.currency").value("EUR"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(response, "$.id"));
        assertThat(accounts.findByIdAndUserId(id, owner.getId())).isPresent();
        assertThat(accounts.findAllByUserId(other)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"MISSING", "INVALID", "ADMIN", "SUSPENDED", "DISABLED", "DELETED", "ROLE_CHANGED"})
    void shouldProtectAllEndpoints(String scenario) throws Exception {
        String id = JsonPath.read(create(), "$.id");
        int expected = 401;
        if (scenario.equals("ADMIN")) {
            jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", owner.getId());
            token = login(owner.getEmail());
            expected = 403;
        } else if (scenario.equals("SUSPENDED") || scenario.equals("DISABLED")) {
            jdbc.update("UPDATE users SET status = ? WHERE id = ?", scenario, owner.getId());
        } else if (scenario.equals("DELETED")) {
            jdbc.update("DELETE FROM ledger_accounts WHERE bank_account_id IS NOT NULL");
        accounts.deleteAll();
            users.deleteById(owner.getId());
        } else if (scenario.equals("ROLE_CHANGED")) {
            jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", owner.getId());
        }
        for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] {
                post("/api/accounts"), get("/api/accounts"), get("/api/accounts/" + id)}) {
            if (!scenario.equals("MISSING")) {
                request.header("Authorization", "Bearer " + (scenario.equals("INVALID") ? "invalid-token" : token));
            }
            mvc.perform(request).andExpect(status().is(expected));
        }
        assertThat(accounts.count()).isEqualTo(scenario.equals("DELETED") ? 0 : 1);
    }

    @Test
    void shouldExposeOnlyAccountResponseFields() throws Exception {
        String created = create();
        String id = JsonPath.read(created, "$.id");
        String fetched = mvc.perform(authorized(get("/api/accounts/" + id)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String listed = mvc.perform(authorized(get("/api/accounts")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Map<String, Object> listItem = JsonPath.read(listed, "$[0]");
        for (Map<String, Object> account : java.util.List.of(
                JsonPath.<Map<String, Object>>read(created, "$"),
                JsonPath.<Map<String, Object>>read(fetched, "$"), listItem)) {
            assertThat(account.keySet()).containsExactlyInAnyOrder(
                    "id", "accountNumber", "currency", "balance", "status", "createdAt", "updatedAt");
        }
    }
}

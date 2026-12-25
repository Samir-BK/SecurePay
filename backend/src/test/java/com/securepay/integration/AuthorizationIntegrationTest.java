package com.securepay.integration;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.securepay.entity.User;
import com.securepay.repository.UserRepository;

@AutoConfigureMockMvc
class AuthorizationIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final String CUSTOMER_EMAIL =
            "customer@securepay.test";

    private static final String ADMIN_EMAIL =
            "admin@securepay.test";

    private static final String PASSWORD =
            "SecurePay@12345";

    @BeforeEach
    void cleanDatabase() {

        String database = jdbcTemplate.queryForObject(
                "SELECT current_database()", String.class
        );

        assertThat(database).isEqualTo("securepay_test");

        userRepository.deleteAll();
    }

    // Helper: Register a user
    private void registerUser(String email) throws Exception {

        String body = """
                {
                    "firstName": "Test",
                    "lastName": "User",
                    "email": "%s",
                    "password": "%s"
                }
                """.formatted(email, PASSWORD);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());
    }

    // Helper: Generate a real JWT through login
    private String login(String email) throws Exception {

        String body = """
                {
                    "email": "%s",
                    "password": "%s"
                }
                """.formatted(email, PASSWORD);

        String response = mockMvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        return JsonPath.read(response, "$.accessToken");
    }

    // Helper: Update user role
    private void updateRole(String email, String role) {

        jdbcTemplate.update("""
                UPDATE users
                SET role = ?, updated_at = CURRENT_TIMESTAMP
                WHERE email = ?
                """, role, email);
    }

    // Helper: Update account status
    private void updateStatus(String email, String status) {

        jdbcTemplate.update("""
                UPDATE users
                SET status = ?, updated_at = CURRENT_TIMESTAMP
                WHERE email = ?
                """, status, email);
    }

    // Helper: Create an administrator
    private void registerAdmin() throws Exception {

        registerUser(ADMIN_EMAIL);
        updateRole(ADMIN_EMAIL, "ADMIN");
    }

    @Test
    void shouldAllowCustomerToAccessOwnProfile() throws Exception {

        registerUser(CUSTOMER_EMAIL);
        String token = login(CUSTOMER_EMAIL);

        User user = userRepository.findByEmail(CUSTOMER_EMAIL)
                .orElseThrow();

        mockMvc.perform(get("/api/users/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id")
                        .value(user.getId().toString()))
                .andExpect(jsonPath("$.email").value(CUSTOMER_EMAIL))
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void shouldRejectMissingJwt() throws Exception {

        mockMvc.perform(get("/api/users/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldRejectInvalidJwt() throws Exception {

        mockMvc.perform(get("/api/users/me")
                        .header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldRejectCustomerAccessToAdminEndpoint() throws Exception {

        registerUser(CUSTOMER_EMAIL);
        String token = login(CUSTOMER_EMAIL);

        mockMvc.perform(get("/api/admin/status")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void shouldAllowAdminAccessToAdminEndpoint() throws Exception {

        registerAdmin();
        String token = login(ADMIN_EMAIL);

        mockMvc.perform(get("/api/admin/status")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.message")
                        .value("Administrator access granted"));
    }

    @Test
    void shouldAllowAdminToAccessOwnProfile() throws Exception {

        registerAdmin();
        String token = login(ADMIN_EMAIL);

        mockMvc.perform(get("/api/users/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(ADMIN_EMAIL))
                .andExpect(jsonPath("$.role").value("ADMIN"));
    }

    @Test
    void shouldRejectUnauthenticatedAdminAccess() throws Exception {

        mockMvc.perform(get("/api/admin/status"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldRejectExistingJwtAfterSuspension() throws Exception {

        registerUser(CUSTOMER_EMAIL);
        String token = login(CUSTOMER_EMAIL);

        updateStatus(CUSTOMER_EMAIL, "SUSPENDED");

        mockMvc.perform(get("/api/users/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldRejectSuspendedUserLogin() throws Exception {

        registerUser(CUSTOMER_EMAIL);
        updateStatus(CUSTOMER_EMAIL, "SUSPENDED");

        String body = """
                {
                    "email": "%s",
                    "password": "%s"
                }
                """.formatted(CUSTOMER_EMAIL, PASSWORD);

        mockMvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.accessToken").doesNotExist());
    }

    @Test
    void shouldAllowLoginAfterReactivation() throws Exception {

        registerUser(CUSTOMER_EMAIL);

        updateStatus(CUSTOMER_EMAIL, "SUSPENDED");
        updateStatus(CUSTOMER_EMAIL, "ACTIVE");

        String token = login(CUSTOMER_EMAIL);

        assertThat(token).isNotBlank();
    }

    @Test
    void shouldRejectJwtAfterRoleChange() throws Exception {

        registerAdmin();
        String token = login(ADMIN_EMAIL);

        updateRole(ADMIN_EMAIL, "CUSTOMER");

        mockMvc.perform(get("/api/admin/status")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldPreventPrivilegeEscalationDuringRegistration()
            throws Exception {

        String body = """
                {
                    "firstName": "Test",
                    "lastName": "User",
                    "email": "customer@securepay.test",
                    "password": "SecurePay@12345",
                    "role": "ADMIN"
                }
                """;

        int status = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn()
                .getResponse()
                .getStatus();

        assertThat(status).isIn(201, 400);

        if (status == 201) {

            User user = userRepository.findByEmail(CUSTOMER_EMAIL)
                    .orElseThrow();

            assertThat(user.getRole().name())
                    .isEqualTo("CUSTOMER");

        } else {

            assertThat(userRepository.findByEmail(CUSTOMER_EMAIL))
                    .isEmpty();
        }
    }
}
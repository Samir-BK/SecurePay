package com.securepay.integration;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;
import com.securepay.entity.*;
import com.securepay.enums.*;
import com.securepay.mapper.UserMapper;
import com.securepay.repository.*;
import com.securepay.security.JwtService;
import com.securepay.service.AccountService;

@AutoConfigureMockMvc
class PaymentApiIntegrationTest extends AbstractIntegrationTest {
    @Autowired private MockMvc mvc;
    @Autowired private UserRepository users;
    @Autowired private BankAccountRepository accounts;
    @Autowired private PaymentRepository payments;
    @Autowired private LedgerAccountRepository ledgerAccounts;
    @Autowired private LedgerJournalRepository journals;
    @Autowired private LedgerEntryRepository entries;
    @Autowired private AccountService accountService;
    @Autowired private JwtService jwtService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private User admin;
    private User sender;
    private User recipient;
    private User stranger;
    private UUID source;
    private UUID destination;
    private UUID strangerAccount;
    private String adminToken;
    private String senderToken;
    private String recipientToken;
    private String strangerToken;
    private String seedId;

    private User user() {
        return users.saveAndFlush(new User("API", "Test", UUID.randomUUID() + "@example.com", "test-hash"));
    }

    private String token(User user) {
        return sessionToken(users.findById(user.getId()).orElseThrow());
    }

    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    private String transferBody(UUID from, UUID to, String amount) {
        return "{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\",\"amount\":%s}".formatted(from, to, amount);
    }

    private MockHttpServletRequestBuilder transfer(String key, String amount) {
        return auth(post("/api/payments/transfers"), senderToken)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(transferBody(source, destination, amount));
    }

    private MockHttpServletRequestBuilder funding(String key, UUID account, String amount) {
        return auth(post("/api/admin/payments/funding"), adminToken)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationAccountId\":\"%s\",\"amount\":%s}".formatted(account, amount));
    }

    @BeforeEach
    void setUp() throws Exception {
        admin = user();
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", admin.getId());
        sender = user(); recipient = user(); stranger = user();
        source = accountService.createAccount(sender.getId()).id();
        destination = accountService.createAccount(recipient.getId()).id();
        strangerAccount = accountService.createAccount(stranger.getId()).id();
        adminToken = token(admin); senderToken = token(sender); recipientToken = token(recipient); strangerToken = token(stranger);
        seedId = JsonPath.read(mvc.perform(funding("seed", source, "20.00"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    @Test
    void shouldCreateAndReplayTransfersAndFundingWithCorrectLocations() throws Exception {
        var response = mvc.perform(transfer("transfer", "2.50"))
                .andExpect(status().isCreated()).andExpect(header().string("Idempotent-Replay", "false"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.sourceAccountId").value(source.toString()))
                .andReturn().getResponse();
        String id = JsonPath.read(response.getContentAsString(), "$.id");
        assertThat(response.getHeader("Location")).isEqualTo("http://localhost/api/payments/" + id);
        mvc.perform(transfer("transfer", "2.5"))
                .andExpect(status().isOk()).andExpect(header().string("Idempotent-Replay", "true"))
                .andExpect(jsonPath("$.id").value(id));
        mvc.perform(auth(get(response.getHeader("Location")), senderToken)).andExpect(status().isOk());
        mvc.perform(funding("seed", source, "20"))
                .andExpect(status().isOk()).andExpect(header().string("Idempotent-Replay", "true"))
                .andExpect(header().string("Location", "http://localhost/api/admin/payments/" + seedId));
        mvc.perform(auth(get("/api/admin/payments/" + id), adminToken)).andExpect(status().isOk());
        mvc.perform(auth(get("/api/admin/payments/" + seedId), adminToken)).andExpect(status().isOk());
        assertThat(accounts.findById(source).orElseThrow().getBalance()).isEqualByComparingTo("17.50");
        assertThat(accounts.findById(destination).orElseThrow().getBalance()).isEqualByComparingTo("2.50");
    }

    @Test
    void shouldAllowBothOwnersAndHidePaymentsFromUnrelatedCustomers() throws Exception {
        String id = JsonPath.read(mvc.perform(transfer("owned", "1")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
        for (String token : List.of(senderToken, recipientToken)) {
            mvc.perform(auth(get("/api/payments/" + id), token)).andExpect(status().isOk());
        }
        mvc.perform(auth(get("/api/payments/" + seedId), senderToken)).andExpect(status().isOk());
        for (String missing : List.of(id, UUID.randomUUID().toString())) {
            mvc.perform(auth(get("/api/payments/" + missing), strangerToken))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Payment not found"));
        }
        mvc.perform(auth(get("/api/payments").param("userId", sender.getId().toString()), strangerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty()).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(auth(get("/api/payments"), recipientToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].id").value(id));
    }

    @Test
    void shouldExtractActorOnlyFromJwtAndRejectUnownedSource() throws Exception {
        String body = transferBody(source, destination, "1");
        body = body.substring(0, body.length() - 1) + ",\"actorId\":\"" + stranger.getId() + "\",\"initiatedBy\":\"" + admin.getId() + "\"}";
        mvc.perform(auth(post("/api/payments/transfers"), senderToken)
                .header("Idempotency-Key", "unknown-actor").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        body = transferBody(source, destination, "1");
        String id = JsonPath.read(mvc.perform(auth(post("/api/payments/transfers").param("actorId", admin.getId().toString()), senderToken)
                        .header("Idempotency-Key", "actor").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        assertThat(payments.findById(UUID.fromString(id)).orElseThrow().getInitiatedBy().getId()).isEqualTo(sender.getId());
        mvc.perform(auth(post("/api/payments/transfers"), strangerToken).header("Idempotency-Key", "unowned")
                        .contentType(MediaType.APPLICATION_JSON).content(transferBody(source, strangerAccount, "1")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Account not found"));
    }

    @Test
    void shouldReturnDurableBusinessRejectionAndConflictErrors() throws Exception {
        String id = JsonPath.read(mvc.perform(transfer("rejected", "30"))
                        .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("REJECTED"))
                        .andExpect(jsonPath("$.failureCode").value("INSUFFICIENT_FUNDS"))
                        .andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(transfer("rejected", "30.00")).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        mvc.perform(transfer("rejected", "1")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409)).andExpect(jsonPath("$.path").value("/api/payments/transfers"));
        mvc.perform(funding("seed", source, "21")).andExpect(status().isConflict());
        mvc.perform(auth(get("/api/payments/" + id), senderToken)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        assertThat(journals.findByPaymentId(UUID.fromString(id))).isEmpty();
        mvc.perform(auth(get("/api/accounts/" + destination + "/transactions"), recipientToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"MISSING", "BLANK", "LONG", "MULTIPLE"})
    void shouldRequireExactlyOneValidIdempotencyKey(String scenario) throws Exception {
        for (boolean admin : List.of(false, true)) {
            var request = auth(post(admin ? "/api/admin/payments/funding" : "/api/payments/transfers"), admin ? adminToken : senderToken)
                    .contentType(MediaType.APPLICATION_JSON).content(admin
                            ? "{\"destinationAccountId\":\"%s\",\"amount\":1}".formatted(destination)
                            : transferBody(source, destination, "1"));
            switch (scenario) {
                case "BLANK" -> request.header("Idempotency-Key", " ");
                case "LONG" -> request.header("Idempotency-Key", "k".repeat(129));
                case "MULTIPLE" -> request.header("Idempotency-Key", "one", "two");
                default -> { }
            }
            mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        }
        assertThat(accounts.findById(destination).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.001", "100000000000000000.00", "null"})
    void shouldRejectInvalidAmountsWithStructuredValidationErrors(String amount) throws Exception {
        mvc.perform(transfer("invalid", amount)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.validationErrors.amount").exists());
        mvc.perform(funding("invalid", destination, amount)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.validationErrors.amount").exists());
    }

    @Test
    void shouldHandleMalformedRequestsAndMissingResources() throws Exception {
        mvc.perform(auth(post("/api/payments/transfers"), senderToken).header("Idempotency-Key", "bad")
                        .contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("Malformed or invalid request body"));
        mvc.perform(auth(post("/api/payments/transfers"), senderToken).header("Idempotency-Key", "self")
                        .contentType(MediaType.APPLICATION_JSON).content(transferBody(source, source, "1")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        mvc.perform(auth(get("/api/payments/not-a-uuid"), senderToken))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("Invalid request parameter"));
        mvc.perform(auth(get("/api/admin/payments/" + UUID.randomUUID()), adminToken))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Payment not found"));
        for (UUID id : List.of(strangerAccount, UUID.randomUUID())) {
            mvc.perform(auth(get("/api/accounts/" + id + "/transactions"), senderToken))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Account not found"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"MISSING", "INVALID", "SUSPENDED", "DISABLED", "ROLE_CHANGED"})
    void shouldProtectAllSixEndpoints(String scenario) throws Exception {
        if (scenario.equals("SUSPENDED") || scenario.equals("DISABLED")) {
            jdbc.update("UPDATE users SET status=? WHERE id IN (?,?)", scenario, sender.getId(), admin.getId());
        } else if (scenario.equals("ROLE_CHANGED")) {
            jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", sender.getId());
            jdbc.update("UPDATE users SET role='CUSTOMER' WHERE id=?", admin.getId());
        }
        List<MockHttpServletRequestBuilder> requests = List.of(
                post("/api/payments/transfers").header("Idempotency-Key", "guard").contentType(MediaType.APPLICATION_JSON).content(transferBody(source, destination, "1")),
                get("/api/payments/" + seedId), get("/api/payments"), get("/api/accounts/" + source + "/transactions"),
                post("/api/admin/payments/funding").header("Idempotency-Key", "guard").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"destinationAccountId\":\"%s\",\"amount\":1}".formatted(destination)),
                get("/api/admin/payments/" + seedId));
        for (int i = 0; i < requests.size(); i++) {
            var request = requests.get(i);
            if (!scenario.equals("MISSING")) auth(request, scenario.equals("INVALID") ? "invalid-jwt" : i >= 4 ? adminToken : senderToken);
            mvc.perform(request).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void shouldRejectWrongRolesAcrossCustomerAndAdminEndpoints() throws Exception {
        for (String path : List.of("/api/payments", "/api/payments/" + seedId, "/api/accounts/" + source + "/transactions")) {
            mvc.perform(auth(get(path), adminToken)).andExpect(status().isForbidden());
        }
        mvc.perform(auth(post("/api/payments/transfers"), adminToken).header("Idempotency-Key", "role")
                        .contentType(MediaType.APPLICATION_JSON).content(transferBody(source, destination, "1"))).andExpect(status().isForbidden());
        mvc.perform(auth(get("/api/admin/payments/" + seedId), senderToken)).andExpect(status().isForbidden());
        mvc.perform(auth(post("/api/admin/payments/funding"), senderToken).header("Idempotency-Key", "role")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"destinationAccountId\":\"%s\",\"amount\":1}".formatted(destination)))
                .andExpect(status().isForbidden());
    }

    @Test
    void shouldPagePaymentsAndLedgerHistoryWithBoundedSizesAndNoEntityFields() throws Exception {
        for (int i = 0; i < 3; i++) mvc.perform(transfer("page-" + i, "1")).andExpect(status().isCreated());
        List<String> expectedPayments = jdbc.queryForList("""
                SELECT id::text FROM payments WHERE source_account_id=? OR destination_account_id=? ORDER BY created_at DESC,id DESC
                """, String.class, source, source);
        List<String> expectedEntries = jdbc.queryForList("""
                SELECT e.id::text FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id
                WHERE a.bank_account_id=? ORDER BY e.created_at DESC,e.id DESC
                """, String.class, source);
        List<String> actualPayments = new ArrayList<>(), actualEntries = new ArrayList<>();
        for (int page = 0; page < 2; page++) {
            String result = mvc.perform(auth(get("/api/payments").param("page", "" + page).param("size", "2"), senderToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(4))
                    .andExpect(jsonPath("$.totalPages").value(2)).andReturn().getResponse().getContentAsString();
            actualPayments.addAll(JsonPath.read(result, "$.content[*].id"));
            String history = mvc.perform(auth(get("/api/accounts/" + source + "/transactions").param("page", "" + page).param("size", "2"), senderToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(4))
                    .andReturn().getResponse().getContentAsString();
            actualEntries.addAll(JsonPath.read(history, "$.content[*].id"));
            List<Map<String,Object>> paymentRows = JsonPath.read(result, "$.content");
            for (var row : paymentRows) assertThat(row.keySet()).containsOnly("id", "type", "sourceAccountId", "destinationAccountId",
                    "amount", "currency", "status", "failureCode", "createdAt", "completedAt", "lifecycleStatus");
            List<Map<String,Object>> transactionRows = JsonPath.read(history, "$.content");
            for (var row : transactionRows) assertThat(row.keySet()).containsOnly("id", "paymentId", "accountId", "type", "side", "amount", "currency", "createdAt");
        }
        assertThat(actualPayments).containsExactlyElementsOf(expectedPayments);
        assertThat(actualEntries).containsExactlyElementsOf(expectedEntries);
        mvc.perform(auth(get("/api/accounts/" + destination + "/transactions"), recipientToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.length()").value(3))
                .andExpect(jsonPath("$.content[0].side").value("CREDIT"));
        mvc.perform(auth(get("/api/accounts/" + strangerAccount + "/transactions"), strangerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
        mvc.perform(auth(get("/api/payments").param("page", "10"), senderToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
        mvc.perform(auth(get("/api/payments").param("size", "100"), senderToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.size").value(100));
    }

    @ParameterizedTest
    @ValueSource(strings = {"page=-1", "size=0", "size=101", "page=2147483647&size=100", "page=bad"})
    void shouldRejectInvalidPagination(String query) throws Exception {
        for (String path : List.of("/api/payments", "/api/accounts/" + source + "/transactions")) {
            var request = auth(get(path), senderToken);
            for (String value : query.split("&")) { String[] pair = value.split("="); request.param(pair[0], pair[1]); }
            mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        }
    }

    @Test
    void shouldOrderEqualTimestampsByIdAcrossPageBoundaries() throws Exception {
        Instant tie = Instant.parse("2025-01-01T00:00:00Z");
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var actor = users.findById(admin.getId()).orElseThrow();
            var target = accounts.findById(destination).orElseThrow();
            var clearing = ledgerAccounts.findByCode("SIMULATED_CLEARING_EUR").orElseThrow();
            var customer = ledgerAccounts.findByBankAccountId(destination).orElseThrow();
            for (int i = 0; i < 2; i++) {
                Payment payment = new Payment(actor, PaymentType.SIMULATED_FUNDING, null, target, BigDecimal.ONE, "tie-" + i, new byte[32]);
                ReflectionTestUtils.setField(payment, "createdAt", tie);
                ReflectionTestUtils.setField(payment, "updatedAt", tie);
                payments.saveAndFlush(payment);
                var journal = journals.saveAndFlush(new LedgerJournal(payment));
                var debit = new LedgerEntry(journal, (short) 1, clearing, EntrySide.DEBIT, BigDecimal.ONE);
                var credit = new LedgerEntry(journal, (short) 2, customer, EntrySide.CREDIT, BigDecimal.ONE);
                ReflectionTestUtils.setField(debit, "createdAt", tie);
                ReflectionTestUtils.setField(credit, "createdAt", tie);
                entries.saveAllAndFlush(List.of(debit, credit));
                target.setBalance(target.getBalance().add(BigDecimal.ONE));
                accounts.saveAndFlush(target);
                payment.complete(); payments.saveAndFlush(payment);
            }
        });
        for (String path : List.of("/api/payments", "/api/accounts/" + destination + "/transactions")) {
            List<String> ids = new ArrayList<>();
            for (int page = 0; page < 2; page++) {
                String body = mvc.perform(auth(get(path).param("page", "" + page).param("size", "1"), recipientToken))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
                ids.add(JsonPath.read(body, "$.content[0].id"));
            }
            assertThat(ids).hasSize(2).doesNotHaveDuplicates().isSortedAccordingTo(java.util.Comparator.reverseOrder());
        }
    }

    @Test
    void shouldDeduplicatePaymentsOwnedOnBothSidesAndExposeOnlySafeAdminFields() throws Exception {
        UUID ownDestination = accountService.createAccount(sender.getId()).id();
        String id = JsonPath.read(mvc.perform(auth(post("/api/payments/transfers"), senderToken)
                        .header("Idempotency-Key", "own-accounts").contentType(MediaType.APPLICATION_JSON)
                        .content(transferBody(source, ownDestination, "1")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String page = mvc.perform(auth(get("/api/payments"), senderToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(page, "$.content[*].id");
        assertThat(ids).containsExactlyInAnyOrder(id, seedId).doesNotHaveDuplicates();
        User otherAdmin = user();
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", otherAdmin.getId());
        String adminBody = mvc.perform(auth(get("/api/admin/payments/" + id), token(otherAdmin)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Map<String,Object> fields = JsonPath.read(adminBody, "$");
        assertThat(fields.keySet()).containsOnly("id", "type", "sourceAccountId", "destinationAccountId", "amount", "currency",
                "status", "failureCode", "createdAt", "completedAt", "lifecycleStatus");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldReturnSafe503WithoutLocationWhenAcceptanceRollsBack(boolean admin) throws Exception {
        jdbc.execute("CREATE FUNCTION reject_api_intent() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'sensitive acceptance failure' USING ERRCODE='53000'; END $$");
        jdbc.execute("CREATE TRIGGER reject_api_intent BEFORE INSERT ON payments FOR EACH ROW EXECUTE FUNCTION reject_api_intent()");
        try {
            String body = mvc.perform(admin ? funding("accept-failure", destination, "1") : transfer("accept-failure", "1"))
                    .andExpect(status().isServiceUnavailable()).andExpect(header().doesNotExist("Location"))
                    .andExpect(jsonPath("$.message").value("Service temporarily unavailable"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain("sensitive acceptance failure", "SQLException");
            assertThat(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(admin ? this.admin.getId() : sender.getId(),
                    admin ? PaymentType.SIMULATED_FUNDING : PaymentType.TRANSFER, "accept-failure")).isEmpty();
        } finally {
            jdbc.execute("DROP TRIGGER reject_api_intent ON payments");
            jdbc.execute("DROP FUNCTION reject_api_intent()");
        }
        mvc.perform(admin ? funding("accept-failure", destination, "1") : transfer("accept-failure", "1"))
                .andExpect(status().isCreated()).andExpect(header().string("Idempotent-Replay", "false"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldReportNewAndReplayedPendingResourcesAfterCommitFailure(boolean admin) throws Exception {
        jdbc.execute("CREATE FUNCTION reject_api_event() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'sensitive internal failure' USING ERRCODE='23514'; END $$");
        jdbc.execute("CREATE CONSTRAINT TRIGGER reject_api_event AFTER INSERT ON outbox_events DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION reject_api_event()");
        String location;
        try {
            var first = mvc.perform(admin ? funding("recover-api", destination, "1") : transfer("recover-api", "1"))
                    .andExpect(status().isServiceUnavailable()).andExpect(header().string("Idempotent-Replay", "false"))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("same Idempotency-Key")))
                    .andReturn().getResponse();
            assertThat(first.getContentAsString()).doesNotContain("sensitive internal failure", "SQLException", "request_hash");
            location = first.getHeader("Location");
            assertThat(location).startsWith(admin ? "/api/admin/payments/" : "/api/payments/");
            mvc.perform(auth(get(location), admin ? adminToken : senderToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
            mvc.perform(admin ? funding("recover-api", destination, "1") : transfer("recover-api", "1"))
                    .andExpect(status().isServiceUnavailable()).andExpect(header().string("Idempotent-Replay", "true"))
                    .andExpect(header().string("Location", location));
            mvc.perform(auth(get("/api/accounts/" + destination + "/transactions"), recipientToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
        } finally {
            jdbc.execute("DROP TRIGGER reject_api_event ON outbox_events");
            jdbc.execute("DROP FUNCTION reject_api_event()");
        }
        String id = location.substring(location.lastIndexOf('/') + 1);
        mvc.perform(admin ? funding("recover-api", destination, "1") : transfer("recover-api", "1"))
                .andExpect(status().isOk()).andExpect(header().string("Idempotent-Replay", "true"))
                .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.status").value("COMPLETED"));
        assertThat(journals.findByPaymentId(UUID.fromString(id))).isPresent();
        assertThat(accounts.findById(destination).orElseThrow().getBalance()).isEqualByComparingTo("1.00");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldReturnExactlyOneCreatedResponseForConcurrentDuplicates(boolean admin) throws Exception {
        var executor = Executors.newFixedThreadPool(3);
        var start = new CyclicBarrier(3);
        try {
            List<Future<org.springframework.mock.web.MockHttpServletResponse>> futures = new ArrayList<>();
            for (int i = 0; i < 3; i++) futures.add(executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return mvc.perform(admin ? funding("http-concurrent", destination, "1") : transfer("http-concurrent", "1"))
                        .andReturn().getResponse();
            }));
            List<Integer> statuses = new ArrayList<>(); List<String> ids = new ArrayList<>();
            for (var future : futures) {
                var response = future.get(30, TimeUnit.SECONDS);
                statuses.add(response.getStatus());
                ids.add(JsonPath.read(response.getContentAsString(), "$.id"));
                assertThat(response.getHeader("Idempotent-Replay")).isEqualTo(response.getStatus() == 201 ? "false" : "true");
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 200, 200);
            assertThat(ids.stream().distinct().count()).isEqualTo(1);
            assertThat(accounts.findById(source).orElseThrow().getBalance()).isEqualByComparingTo(admin ? "20.00" : "19.00");
            assertThat(accounts.findById(destination).orElseThrow().getBalance()).isEqualByComparingTo("1.00");
        } finally {
            executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}

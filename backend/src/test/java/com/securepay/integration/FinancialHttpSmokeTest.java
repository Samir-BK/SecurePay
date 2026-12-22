package com.securepay.integration;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import com.jayway.jsonpath.JsonPath;

/** Real TCP HTTP + embedded server + disposable PostgreSQL; deliberately no MockMvc. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
class FinancialHttpSmokeTest extends AbstractIntegrationTest {
    @Value("${local.server.port}") private int port;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private javax.sql.DataSource dataSource;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final List<String> credentials = new ArrayList<>();

    private record Identity(UUID id, String email, String password) {}

    private HttpResponse<String> send(String method, String path, String token, String key, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20)).header("Accept", "application/json");
        if (path.equals("/api/auth/login")) {
            var csrfResponse = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/csrf")).GET().build(), HttpResponse.BodyHandlers.ofString());
            String csrf = JsonPath.read(csrfResponse.body(), "$.token");
            builder.header("X-CSRF-TOKEN", csrf).header("Cookie", "securepay_csrf=" + csrf);
        }
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (key != null) builder.header("Idempotency-Key", key);
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> result = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        // Boolean assertions avoid putting credentials or response tokens into failure output.
        for (String credential : credentials) {
            assertFalse(result.body().contains(credential), "HTTP responses must not echo submitted passwords");
        }
        return result;
    }

    private void status(HttpResponse<String> response, int expected) {
        assertThat(response.statusCode()).as("HTTP status (response body deliberately redacted)").isEqualTo(expected);
    }

    private String text(HttpResponse<String> response, String path) { return JsonPath.read(response.body(), path); }

    private Identity register(String firstName) throws Exception {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        String password = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        credentials.add(password);
        String email = UUID.randomUUID() + "@securepay.test";
        var response = send("POST", "/api/auth/register", null, null,
                "{\"firstName\":\"%s\",\"lastName\":\"Smoke\",\"email\":\"%s\",\"password\":\"%s\"}".formatted(firstName, email, password));
        status(response, 201);
        assertThat(text(response, "$.role")).isEqualTo("CUSTOMER");
        assertThat(text(response, "$.status")).isEqualTo("ACTIVE");
        return new Identity(UUID.fromString(text(response, "$.id")), email, password);
    }

    private String login(Identity identity, String role) throws Exception {
        var response = send("POST", "/api/auth/login", null, null,
                "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(identity.email(), identity.password()));
        status(response, 200);
        assertThat(text(response, "$.user.role")).isEqualTo(role);
        assertThat(text(response, "$.tokenType")).isEqualTo("Bearer");
        String token = text(response, "$.accessToken");
        assertTrue(token != null && !token.isBlank(), "Login must provide a token (value redacted)");
        return token;
    }

    private UUID account(String token) throws Exception {
        var response = send("POST", "/api/accounts", token, null, null);
        status(response, 201);
        assertThat(text(response, "$.currency")).isEqualTo("EUR");
        assertThat(text(response, "$.status")).isEqualTo("ACTIVE");
        assertThat(new BigDecimal(JsonPath.read(response.body(), "$.balance").toString())).isEqualByComparingTo("0.00");
        return UUID.fromString(text(response, "$.id"));
    }

    private String transferBody(UUID source, UUID destination, String amount) {
        return "{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\",\"amount\":%s}".formatted(source, destination, amount);
    }

    private void assertSafePayment(HttpResponse<String> response) {
        Map<String, Object> fields = JsonPath.read(response.body(), "$");
        assertThat(fields.keySet()).containsOnly("id", "type", "sourceAccountId", "destinationAccountId", "amount",
                "currency", "status", "failureCode", "createdAt", "completedAt", "lifecycleStatus");
    }

    private long count(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }

    @Test
    void shouldVerifyCompleteFinancialFlowOverRealHttpAndReconcileDatabase() throws Exception {
        // Verify exact container routing before any registration or bootstrap writes.
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).isEqualTo(postgres.getJdbcUrl());
        }
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("securepay_test");
        assertThat(count("SELECT count(*) FROM users")).isZero();
        assertThat(count("SELECT count(*) FROM bank_accounts")).isZero();
        assertThat(count("SELECT count(*) FROM payments")).isZero();
        assertTrue(port > 0, "HTTP server must use an assigned port");

        Identity administrator = register("Administrator");
        Identity alice = register("Alice");
        Identity bob = register("Bob");
        // Only this disposable test account is promoted; no public privilege-escalation API exists.
        assertThat(jdbc.update("UPDATE users SET role='ADMIN' WHERE id=? AND email=? AND role='CUSTOMER'",
                administrator.id(), administrator.email())).isEqualTo(1);
        String adminToken = login(administrator, "ADMIN");
        String aliceToken = login(alice, "CUSTOMER");
        String bobToken = login(bob, "CUSTOMER");
        UUID aliceAccount = account(aliceToken);
        UUID bobAccount = account(bobToken);
        for (var pair : List.of(Map.entry(aliceToken, aliceAccount), Map.entry(bobToken, bobAccount))) {
            var ownedAccounts = send("GET", "/api/accounts", pair.getKey(), null, null);
            status(ownedAccounts, 200);
            List<String> ids = JsonPath.read(ownedAccounts.body(), "$[*].id");
            assertThat(ids).containsExactly(pair.getValue().toString());
        }

        String fundingBody = "{\"destinationAccountId\":\"%s\",\"amount\":100.00}".formatted(aliceAccount);
        var funding = send("POST", "/api/admin/payments/funding", adminToken, "smoke-funding", fundingBody);
        status(funding, 201);
        assertSafePayment(funding);
        assertThat(text(funding, "$.status")).isEqualTo("COMPLETED");
        assertThat(text(funding, "$.lifecycleStatus")).isEqualTo("COMPLETED");
        UUID fundingId = UUID.fromString(text(funding, "$.id"));
        assertThat(funding.headers().firstValue("Idempotent-Replay")).contains("false");
        var fundingReplay = send("POST", "/api/admin/payments/funding", adminToken, "smoke-funding", fundingBody);
        status(fundingReplay, 200);
        assertThat(text(fundingReplay, "$.id")).isEqualTo(fundingId.toString());
        assertThat(fundingReplay.headers().firstValue("Idempotent-Replay")).contains("true");
        status(send("POST", "/api/admin/payments/funding", bobToken, "forbidden-funding", fundingBody), 403);

        var transfer = send("POST", "/api/payments/transfers", aliceToken, "smoke-transfer",
                transferBody(aliceAccount, bobAccount, "25.30"));
        status(transfer, 201);
        assertSafePayment(transfer);
        UUID transferId = UUID.fromString(text(transfer, "$.id"));
        assertThat(text(transfer, "$.status")).isEqualTo("COMPLETED");
        URI location = URI.create(transfer.headers().firstValue("Location").orElseThrow());
        assertThat(location.getHost()).isEqualTo("127.0.0.1");
        assertThat(location.getPort()).isEqualTo(port);
        assertThat(location.getPath()).isEqualTo("/api/payments/" + transferId);
        var replay = send("POST", "/api/payments/transfers", aliceToken, "smoke-transfer",
                transferBody(aliceAccount, bobAccount, "25.3"));
        status(replay, 200);
        assertThat(text(replay, "$.id")).isEqualTo(transferId.toString());
        assertThat(replay.headers().firstValue("Idempotent-Replay")).contains("true");
        status(send("POST", "/api/payments/transfers", aliceToken, "smoke-transfer",
                transferBody(aliceAccount, bobAccount, "25.31")), 409);

        var insufficient = send("POST", "/api/payments/transfers", aliceToken, "smoke-insufficient",
                transferBody(aliceAccount, bobAccount, "1000.00"));
        status(insufficient, 201);
        assertThat(text(insufficient, "$.status")).isEqualTo("REJECTED");
        assertThat(text(insufficient, "$.failureCode")).isEqualTo("INSUFFICIENT_FUNDS");
        UUID rejectedId = UUID.fromString(text(insufficient, "$.id"));
        var insufficientReplay = send("POST", "/api/payments/transfers", aliceToken, "smoke-insufficient",
                transferBody(aliceAccount, bobAccount, "1000.00"));
        status(insufficientReplay, 200);
        assertThat(text(insufficientReplay, "$.id")).isEqualTo(rejectedId.toString());
        assertThat(text(insufficientReplay, "$.status")).isEqualTo("REJECTED");

        status(send("POST", "/api/payments/transfers", bobToken, "smoke-unowned",
                transferBody(aliceAccount, bobAccount, "1.00")), 404);
        status(send("GET", "/api/accounts/" + aliceAccount, bobToken, null, null), 404);
        status(send("GET", "/api/accounts/" + aliceAccount + "/transactions", bobToken, null, null), 404);
        for (UUID id : List.of(fundingId, UUID.randomUUID())) {
            var hidden = send("GET", "/api/payments/" + id, bobToken, null, null);
            status(hidden, 404);
            assertThat(text(hidden, "$.message")).isEqualTo("Payment not found");
        }
        var owned = send("GET", location.getPath(), bobToken, null, null);
        status(owned, 200); assertSafePayment(owned);
        var inspected = send("GET", "/api/admin/payments/" + transferId, adminToken, null, null);
        status(inspected, 200); assertSafePayment(inspected);
        status(send("GET", "/api/payments", null, null, null), 401);
        status(send("GET", "/api/payments", "invalid-jwt", null, null), 401);
        status(send("GET", "/api/payments", adminToken, null, null), 403);
        status(send("POST", "/api/payments/transfers", aliceToken, "smoke-subcent",
                transferBody(aliceAccount, bobAccount, "0.001")), 400);
        status(send("POST", "/api/payments/transfers", aliceToken, null,
                transferBody(aliceAccount, bobAccount, "1")), 400);

        List<String> paymentIds = new ArrayList<>();
        for (int page = 0; page < 2; page++) {
            var history = send("GET", "/api/payments?page=" + page + "&size=2", aliceToken, null, null);
            status(history, 200);
            assertThat(((Number) JsonPath.read(history.body(), "$.totalElements")).intValue()).isEqualTo(3);
            List<Map<String,Object>> rows = JsonPath.read(history.body(), "$.content");
            for (var row : rows) {
                assertThat(row.keySet()).containsOnly("id", "type", "sourceAccountId", "destinationAccountId", "amount",
                        "currency", "status", "failureCode", "createdAt", "completedAt", "lifecycleStatus");
                paymentIds.add((String) row.get("id"));
            }
        }
        assertThat(paymentIds).containsExactlyInAnyOrder(fundingId.toString(), transferId.toString(), rejectedId.toString());
        var bobPayments = send("GET", "/api/payments", bobToken, null, null);
        status(bobPayments, 200);
        List<String> visibleToBob = JsonPath.read(bobPayments.body(), "$.content[*].id");
        assertThat(visibleToBob).containsExactlyInAnyOrder(transferId.toString(), rejectedId.toString());
        List<String> bookedPayments = new ArrayList<>();
        for (int page = 0; page < 2; page++) {
            var history = send("GET", "/api/accounts/" + aliceAccount + "/transactions?page=" + page + "&size=1", aliceToken, null, null);
            status(history, 200);
            assertThat(((Number) JsonPath.read(history.body(), "$.totalElements")).intValue()).isEqualTo(2);
            List<Map<String,Object>> rows = JsonPath.read(history.body(), "$.content");
            assertThat(rows).hasSize(1);
            assertThat(rows.getFirst().keySet()).containsOnly("id", "paymentId", "accountId", "type", "side", "amount", "currency", "createdAt");
            bookedPayments.add((String) rows.getFirst().get("paymentId"));
        }
        assertThat(bookedPayments).containsExactlyInAnyOrder(fundingId.toString(), transferId.toString());
        var bobHistory = send("GET", "/api/accounts/" + bobAccount + "/transactions", bobToken, null, null);
        status(bobHistory, 200);
        assertThat(((Number) JsonPath.read(bobHistory.body(), "$.totalElements")).intValue()).isEqualTo(1);
        assertThat(text(bobHistory, "$.content[0].side")).isEqualTo("CREDIT");

        assertThat(count("SELECT count(*) FROM users")).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM bank_accounts")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT user_id FROM bank_accounts WHERE id=?", UUID.class, aliceAccount)).isEqualTo(alice.id());
        assertThat(jdbc.queryForObject("SELECT user_id FROM bank_accounts WHERE id=?", UUID.class, bobAccount)).isEqualTo(bob.id());
        assertThat(count("SELECT count(*) FROM users WHERE password_hash LIKE '$2a$12$%'")).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM ledger_accounts")).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM payments")).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM payments WHERE status='COMPLETED'")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM payments WHERE status='REJECTED'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM payments WHERE status='PENDING'")).isZero();
        assertThat(count("SELECT count(*) FROM ledger_journals")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM ledger_entries")).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM outbox_events")).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM ledger_journals WHERE payment_id=?", rejectedId)).isZero();
        assertThat(jdbc.queryForObject("SELECT balance FROM bank_accounts WHERE id=?", BigDecimal.class, aliceAccount)).isEqualByComparingTo("74.70");
        assertThat(jdbc.queryForObject("SELECT balance FROM bank_accounts WHERE id=?", BigDecimal.class, bobAccount)).isEqualByComparingTo("25.30");
        assertThat(jdbc.queryForObject("SELECT sum(balance) FROM bank_accounts", BigDecimal.class)).isEqualByComparingTo("100.00");
        assertThat(count("""
                SELECT count(*) FROM bank_accounts b WHERE b.balance <> (
                    SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0)
                    FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id WHERE a.bank_account_id=b.id)
                """)).isZero();
        assertThat(count("""
                SELECT count(*) FROM payments p LEFT JOIN ledger_journals j ON j.payment_id=p.id
                WHERE (p.status='COMPLETED' AND j.id IS NULL) OR (p.status<>'COMPLETED' AND j.id IS NOT NULL)
                """)).isZero();
        assertThat(count("""
                SELECT count(*) FROM (
                    SELECT j.id FROM ledger_journals j JOIN payments p ON p.id=j.payment_id
                    JOIN ledger_entries e ON e.journal_id=j.id GROUP BY j.id,p.amount
                    HAVING count(*)<>2 OR coalesce(sum(e.amount) FILTER(WHERE e.side='DEBIT'),0)<>p.amount
                        OR coalesce(sum(e.amount) FILTER(WHERE e.side='CREDIT'),0)<>p.amount
                ) violations
                """)).isZero();
        assertThat(count("""
                SELECT count(*) FROM payments p WHERE (
                    SELECT count(*) FROM outbox_events o WHERE o.payment_id=p.id)<>1
                """)).isZero();
        assertThat(count("""
                SELECT count(*) FROM outbox_events o JOIN payments p ON p.id=o.payment_id
                WHERE o.aggregate_version IS DISTINCT FROM p.version
                   OR (o.payload->>'paymentId') IS DISTINCT FROM p.id::text
                   OR (o.payload->>'status') IS DISTINCT FROM p.status OR (o.payload->>'type') IS DISTINCT FROM p.type
                   OR (o.payload->>'amount')::numeric IS DISTINCT FROM p.amount
                   OR (o.payload->>'currency') IS DISTINCT FROM p.currency
                   OR (o.payload->>'sourceAccountId') IS DISTINCT FROM p.source_account_id::text
                   OR (o.payload->>'destinationAccountId') IS DISTINCT FROM p.destination_account_id::text
                   OR (o.payload->>'failureCode') IS DISTINCT FROM p.failure_code
                   OR o.event_type<>CASE WHEN p.status='COMPLETED' THEN 'PaymentCompleted.v1' ELSE 'PaymentRejected.v1' END
                   OR o.published_at IS NOT NULL OR o.attempts<>0
                """)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT sum(CASE WHEN e.side='DEBIT' THEN e.amount ELSE -e.amount END)
                FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id
                WHERE a.code='SIMULATED_CLEARING_EUR'
                """, BigDecimal.class)).isEqualByComparingTo("100.00");
        assertThat(count("""
                SELECT count(*) FROM (
                    SELECT initiated_by,type,idempotency_key FROM payments
                    GROUP BY initiated_by,type,idempotency_key HAVING count(*)<>1) duplicates
                """)).isZero();
        assertThat(count("SELECT count(*) FROM flyway_schema_history WHERE success AND version IN ('1','2','3')")).isEqualTo(3);
        System.out.println("Financial HTTP smoke PASS: registrations=3; logins=3; accounts=2; funding=201/replay200; transfer=201/replay200; conflict=409; insufficient=REJECTED; isolation=404; auth=401/403; balances=74.70+25.30; payments=3; journals=2; entries=4; outbox=3; reconciliation violations=0. Credentials/tokens redacted.");
    }
}

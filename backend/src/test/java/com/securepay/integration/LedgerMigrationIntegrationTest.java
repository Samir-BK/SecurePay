package com.securepay.integration;

import java.sql.DriverManager;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

class LedgerMigrationIntegrationTest {

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldBackfillOnlyZeroBalancesAndPreserveEarlierMigrations(boolean nonzero) throws Exception {
        try (var postgres = new PostgreSQLContainer("postgres:17")) {
            postgres.start();
            String url = postgres.getJdbcUrl();
            Flyway.configure().dataSource(url, postgres.getUsername(), postgres.getPassword())
                    .target("2").load().migrate();
            UUID user = UUID.randomUUID();
            UUID account = UUID.randomUUID();
            try (var connection = DriverManager.getConnection(url, postgres.getUsername(), postgres.getPassword())) {
                try (var insert = connection.prepareStatement("INSERT INTO users(id,first_name,last_name,email,password_hash) VALUES (?,'Old','User','old@example.com','test-hash')")) {
                    insert.setObject(1, user);
                    insert.executeUpdate();
                }
                try (var insert = connection.prepareStatement("INSERT INTO bank_accounts(id,user_id,account_number,balance) VALUES (?,?,'00000000000000000001',?)")) {
                    insert.setObject(1, account);
                    insert.setObject(2, user);
                    insert.setBigDecimal(3, new java.math.BigDecimal(nonzero ? "1.00" : "0.00"));
                    insert.executeUpdate();
                }
                Flyway migration = Flyway.configure().dataSource(url, postgres.getUsername(), postgres.getPassword()).load();
                if (nonzero) {
                    assertThrows(FlywayException.class, migration::migrate);
                    try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                            "SELECT balance, to_regclass('public.ledger_accounts') AS ledger FROM bank_accounts")) {
                        rows.next();
                        assertThat(rows.getBigDecimal("balance")).isEqualByComparingTo("1.00");
                        assertThat(rows.getString("ledger")).isNull();
                    }
                } else {
                    migration.migrate();
                    try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                            "SELECT count(*) FROM ledger_accounts WHERE bank_account_id IS NOT NULL")) {
                        rows.next();
                        assertThat(rows.getInt(1)).isEqualTo(1);
                    }
                    migration.validate();
                }
            }
        }
    }
}

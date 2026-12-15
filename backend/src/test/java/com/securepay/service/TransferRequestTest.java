package com.securepay.service;

import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TransferRequestTest {
    @Test
    void shouldCanonicalizeAndBindBothAccountsAndActor() {
        UUID actor = UUID.randomUUID(), source = UUID.randomUUID(), destination = UUID.randomUUID();
        var first = new TransferRequest(source, destination, BigDecimal.ONE, "key");
        assertThat(first.hash(actor)).containsExactly(new TransferRequest(source, destination, new BigDecimal("1.00"), "key").hash(actor));
        assertThat(first.hash(actor)).isNotEqualTo(new TransferRequest(destination, source, BigDecimal.ONE, "key").hash(actor));
        assertThat(first.hash(actor)).isNotEqualTo(first.hash(UUID.randomUUID()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.001", "100000000000000000.00"})
    void shouldRejectInvalidAmounts(String value) {
        assertThrows(RuntimeException.class, () -> new TransferRequest(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal(value), "key"));
    }

    @Test
    void shouldRequireDistinctAccountsAndValidKey() {
        UUID id = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> new TransferRequest(id, id, BigDecimal.ONE, "key"));
        assertThrows(IllegalArgumentException.class, () -> new TransferRequest(id, UUID.randomUUID(), BigDecimal.ONE, " "));
        assertThrows(IllegalArgumentException.class, () -> new TransferRequest(id, UUID.randomUUID(), BigDecimal.ONE, "k".repeat(129)));
    }
}

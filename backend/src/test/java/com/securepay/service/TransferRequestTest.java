package com.securepay.service;

import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TransferRequestTest {
    @ParameterizedTest
    @ValueSource(strings = {"1", "1.0", "1.00", "1.0000", "1E+0", "0.1E+1"})
    void shouldKeepStableFingerprintForEquivalentDecimalsAndDifferentKeys(String amount) {
        UUID actor = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID destination = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID source = UUID.fromString("00000000-0000-0000-0000-000000000003");
        var request = new TransferRequest(source, destination, new BigDecimal(amount), "key");
        assertThat(java.util.HexFormat.of().formatHex(request.hash(actor))).isEqualTo("592070c394ee79739c8caaa2d9116ac59543cc606840a625d32854427b70881f");
        assertThat(request.hash(actor)).containsExactly(new TransferRequest(source, destination, new BigDecimal(amount), "another-key").hash(actor));
    }

    @Test
    void shouldCanonicalizeAndBindBothAccountsAndActor() {
        UUID actor = UUID.randomUUID(), source = UUID.randomUUID(), destination = UUID.randomUUID();
        var first = new TransferRequest(source, destination, BigDecimal.ONE, "key");
        assertThat(first.hash(actor)).containsExactly(new TransferRequest(source, destination, new BigDecimal("1.00"), "key").hash(actor));
        assertThat(first.hash(actor)).isNotEqualTo(new TransferRequest(destination, source, BigDecimal.ONE, "key").hash(actor));
        assertThat(first.hash(actor)).isNotEqualTo(first.hash(UUID.randomUUID()));
        assertThat(first.hash(actor)).isNotEqualTo(new TransferRequest(UUID.randomUUID(), destination, BigDecimal.ONE, "key").hash(actor));
        assertThat(first.hash(actor)).isNotEqualTo(new TransferRequest(source, UUID.randomUUID(), BigDecimal.ONE, "key").hash(actor));
        assertThat(first.hash(actor)).isNotEqualTo(new TransferRequest(source, destination, new BigDecimal("2"), "key").hash(actor));
        assertThat(first.hash(actor)).isNotEqualTo(new FundingRequest(destination, BigDecimal.ONE, "key").hash(actor));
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

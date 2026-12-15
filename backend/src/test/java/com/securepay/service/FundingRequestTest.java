package com.securepay.service;

import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FundingRequestTest {
    @Test
    void shouldCanonicalizeEquivalentAmountsAndSeparateRequests() {
        UUID actor = UUID.randomUUID();
        UUID destination = UUID.randomUUID();
        FundingRequest first = new FundingRequest(destination, new BigDecimal("1"), "key");
        FundingRequest second = new FundingRequest(destination, new BigDecimal("1.00"), "key");
        assertThat(first.hash(actor)).hasSize(32).containsExactly(second.hash(actor));
        assertThat(first.amount().scale()).isEqualTo(2);
        assertThat(first.hash(actor)).isNotEqualTo(new FundingRequest(destination, new BigDecimal("2"), "key").hash(actor));
        assertThat(first.hash(actor)).isNotEqualTo(new FundingRequest(UUID.randomUUID(), new BigDecimal("1"), "key").hash(actor));
        assertThat(first.hash(actor)).isNotEqualTo(first.hash(UUID.randomUUID()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.001", "100000000000000000.00"})
    void shouldRejectInvalidAmounts(String amount) {
        assertThrows(RuntimeException.class, () -> new FundingRequest(UUID.randomUUID(), new BigDecimal(amount), "key"));
    }

    @Test
    void shouldRequireValidKeyAndAmount() {
        assertThrows(IllegalArgumentException.class, () -> new FundingRequest(UUID.randomUUID(), BigDecimal.ONE, null));
        assertThrows(IllegalArgumentException.class, () -> new FundingRequest(UUID.randomUUID(), BigDecimal.ONE, "  "));
        assertThrows(IllegalArgumentException.class, () -> new FundingRequest(UUID.randomUUID(), BigDecimal.ONE, "k".repeat(129)));
        assertThrows(NullPointerException.class, () -> new FundingRequest(UUID.randomUUID(), null, "key"));
    }
}

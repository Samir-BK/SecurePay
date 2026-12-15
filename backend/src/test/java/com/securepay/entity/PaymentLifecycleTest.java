package com.securepay.entity;

import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import com.securepay.enums.PaymentStatus;
import com.securepay.enums.PaymentType;

class PaymentLifecycleTest {
    private Payment payment(byte[] hash) {
        User user = new User("Payment", "Test", "payment@example.com", "test-hash");
        BankAccount destination = new BankAccount(user, "00000000000000000001");
        return new Payment(user, PaymentType.SIMULATED_FUNDING, null, destination, BigDecimal.ONE, "key", hash);
    }

    @ParameterizedTest
    @EnumSource(value = PaymentStatus.class, names = {"COMPLETED", "REJECTED"})
    void shouldPreserveTerminalOutcomeOnEveryRepeatedTransition(PaymentStatus status) {
        Payment payment = payment(new byte[32]);
        if (status == PaymentStatus.COMPLETED) payment.complete();
        else payment.reject("ORIGINAL_REASON");
        var updatedAt = payment.getUpdatedAt();
        var completedAt = payment.getCompletedAt();
        var failureCode = payment.getFailureCode();
        assertThrows(IllegalStateException.class, payment::complete);
        assertThrows(IllegalStateException.class, () -> payment.reject("OTHER_REASON"));
        assertThat(payment.getStatus()).isEqualTo(status);
        assertThat(payment.getUpdatedAt()).isEqualTo(updatedAt);
        assertThat(payment.getCompletedAt()).isEqualTo(completedAt);
        assertThat(payment.getFailureCode()).isEqualTo(failureCode);
    }

    @Test
    void shouldDefensivelyCopyRequestFingerprint() {
        byte[] hash = new byte[32];
        Payment payment = payment(hash);
        hash[0] = 1;
        byte[] returned = payment.getRequestHash();
        returned[1] = 2;
        assertThat(payment.getRequestHash()).containsExactly(new byte[32]);
    }
}

package com.securepay.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import com.securepay.enums.*;

class PaymentLifecycleStatusTest {
    @ParameterizedTest
    @CsvSource({"PENDING,false,PROCESSING", "PENDING,true,UNDER_REVIEW", "COMPLETED,false,COMPLETED",
            "COMPLETED,true,COMPLETED", "REJECTED,false,UNSUCCESSFUL", "REJECTED,true,UNSUCCESSFUL"})
    void financialTerminalStateAlwaysWins(PaymentStatus status, boolean pendingReview, PaymentLifecycleStatus expected) {
        assertThat(PaymentLifecycleStatus.from(status, pendingReview)).isEqualTo(expected);
    }
}

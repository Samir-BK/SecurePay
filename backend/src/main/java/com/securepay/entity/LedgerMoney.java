package com.securepay.entity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

public final class LedgerMoney {
    private LedgerMoney() {}

    public static BigDecimal positive(BigDecimal amount) {
        BigDecimal value = Objects.requireNonNull(amount, "Amount is required")
                .setScale(2, RoundingMode.UNNECESSARY);
        if (value.signum() <= 0 || value.precision() > 19) {
            throw new IllegalArgumentException("Amount must be positive and fit 19 digits with two decimals");
        }
        return value;
    }
}

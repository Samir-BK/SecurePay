package com.securepay.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.securepay.enums.AccountStatus;

public record AccountResponse(
        UUID id,
        String accountNumber,
        String currency,
        BigDecimal balance,
        AccountStatus status,
        Instant createdAt,
        Instant updatedAt
) {}

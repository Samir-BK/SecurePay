package com.securepay.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import com.securepay.enums.EntrySide;
import com.securepay.enums.PaymentType;

public record TransactionResponse(UUID id, UUID paymentId, UUID accountId, PaymentType type,
        EntrySide side, BigDecimal amount, String currency, Instant createdAt) {}

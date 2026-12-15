package com.securepay.mapper;

import com.securepay.dto.response.PaymentResponse;
import com.securepay.entity.Payment;

public final class PaymentMapper {
    private PaymentMapper() {}

    public static PaymentResponse toResponse(Payment payment) {
        return new PaymentResponse(payment.getId(), payment.getType(),
                payment.getSourceAccount() == null ? null : payment.getSourceAccount().getId(), payment.getDestinationAccount().getId(),
                payment.getAmount(), payment.getCurrency(), payment.getStatus(), payment.getFailureCode(),
                payment.getCreatedAt(), payment.getCompletedAt());
    }
}

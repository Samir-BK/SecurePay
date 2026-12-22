package com.securepay.mapper;

import com.securepay.dto.response.PaymentResponse;
import com.securepay.entity.Payment;
import com.securepay.enums.PaymentLifecycleStatus;

public final class PaymentMapper {
    private PaymentMapper() {}

    public static PaymentResponse toResponse(Payment payment) {
        return toResponse(payment, PaymentLifecycleStatus.from(payment.getStatus(), false));
    }

    public static PaymentResponse toResponse(Payment payment, PaymentLifecycleStatus lifecycle) {
        return new PaymentResponse(payment.getId(), payment.getType(),
                payment.getSourceAccount() == null ? null : payment.getSourceAccount().getId(), payment.getDestinationAccount().getId(),
                payment.getAmount(), payment.getCurrency(), payment.getStatus(), payment.getFailureCode(),
                payment.getCreatedAt(), payment.getCompletedAt(), lifecycle);
    }
}

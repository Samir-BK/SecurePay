package com.securepay.mapper;

import com.securepay.dto.response.TransactionResponse;
import com.securepay.entity.LedgerEntry;

public final class TransactionMapper {
    private TransactionMapper() {}

    public static TransactionResponse toResponse(LedgerEntry entry) {
        var payment = entry.getJournal().getPayment();
        return new TransactionResponse(entry.getId(), payment.getId(), entry.getLedgerAccount().getBankAccount().getId(),
                payment.getType(), entry.getSide(), entry.getAmount(), payment.getCurrency(), entry.getCreatedAt());
    }
}

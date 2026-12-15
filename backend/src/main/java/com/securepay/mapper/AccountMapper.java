package com.securepay.mapper;

import com.securepay.dto.response.AccountResponse;
import com.securepay.entity.BankAccount;

public final class AccountMapper {

    private AccountMapper() {}

    public static AccountResponse toResponse(BankAccount account) {
        return new AccountResponse(
                account.getId(), account.getAccountNumber(), account.getCurrency(),
                account.getBalance(), account.getStatus(),
                account.getCreatedAt(), account.getUpdatedAt());
    }
}

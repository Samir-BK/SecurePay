package com.securepay.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.securepay.entity.BankAccount;

public interface BankAccountRepository extends JpaRepository<BankAccount, UUID> {

    List<BankAccount> findAllByUserId(UUID userId);

    Optional<BankAccount> findByIdAndUserId(UUID id, UUID userId);

    Optional<BankAccount> findByAccountNumberAndUserId(String accountNumber, UUID userId);
}

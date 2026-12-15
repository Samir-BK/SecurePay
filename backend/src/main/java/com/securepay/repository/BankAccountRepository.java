package com.securepay.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import com.securepay.entity.BankAccount;

public interface BankAccountRepository extends JpaRepository<BankAccount, UUID> {

    List<BankAccount> findAllByUserId(UUID userId);

    Optional<BankAccount> findByIdAndUserId(UUID id, UUID userId);

    Optional<BankAccount> findByAccountNumberAndUserId(String accountNumber, UUID userId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from BankAccount a where a.id = :id")
    Optional<BankAccount> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select a from BankAccount a where a.id = :id")
    Optional<BankAccount> findByIdForAcceptance(@Param("id") UUID id);

    @Query("select a.user.id from BankAccount a where a.id = :id")
    Optional<UUID> findOwnerIdById(@Param("id") UUID id);
}

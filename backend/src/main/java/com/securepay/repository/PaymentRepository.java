package com.securepay.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.securepay.entity.Payment;
import com.securepay.enums.PaymentType;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByInitiatedByIdAndTypeAndIdempotencyKey(UUID initiatedById, PaymentType type, String key);
    Optional<Payment> findByIdAndInitiatedById(UUID id, UUID initiatedById);
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id")
    Optional<Payment> findByIdForUpdate(@Param("id") UUID id);
}

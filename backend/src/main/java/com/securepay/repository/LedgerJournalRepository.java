package com.securepay.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import com.securepay.entity.LedgerJournal;

public interface LedgerJournalRepository extends JpaRepository<LedgerJournal, UUID> {
    Optional<LedgerJournal> findByPaymentId(UUID paymentId);
}

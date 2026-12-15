package com.securepay.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import com.securepay.entity.LedgerEntry;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {
    List<LedgerEntry> findAllByJournalIdOrderByLineNumber(UUID journalId);
    List<LedgerEntry> findAllByLedgerAccountIdOrderByCreatedAtAscIdAsc(UUID ledgerAccountId);
}

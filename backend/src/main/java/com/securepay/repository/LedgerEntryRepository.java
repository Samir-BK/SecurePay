package com.securepay.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import com.securepay.entity.LedgerEntry;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {
    List<LedgerEntry> findAllByJournalIdOrderByLineNumber(UUID journalId);
    List<LedgerEntry> findAllByLedgerAccountIdOrderByCreatedAtAscIdAsc(UUID ledgerAccountId);
    @Query(value = "select e from LedgerEntry e join fetch e.journal j join fetch j.payment p " +
            "join fetch e.ledgerAccount a join fetch a.bankAccount b " +
            "where b.id = :account and b.user.id = :owner and p.status = com.securepay.enums.PaymentStatus.COMPLETED",
            countQuery = "select count(e) from LedgerEntry e join e.journal j join j.payment p " +
            "join e.ledgerAccount a join a.bankAccount b " +
            "where b.id = :account and b.user.id = :owner and p.status = com.securepay.enums.PaymentStatus.COMPLETED")
    Page<LedgerEntry> findTransactions(@Param("account") UUID account, @Param("owner") UUID owner, Pageable pageable);
}

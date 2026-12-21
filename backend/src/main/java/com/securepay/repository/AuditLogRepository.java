package com.securepay.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;
import com.securepay.entity.AuditLog;

public interface AuditLogRepository extends Repository<AuditLog,UUID> {
    Optional<AuditLog> findById(UUID id);
    List<AuditLog> findByReviewIdOrderByRecordedAtAscIdAsc(UUID reviewId);
    Page<AuditLog> findByPaymentIdOrderByRecordedAtAscIdAsc(UUID paymentId,Pageable pageable);
    long count();
}

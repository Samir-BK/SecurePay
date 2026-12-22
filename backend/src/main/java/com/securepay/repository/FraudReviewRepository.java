package com.securepay.repository;

import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import com.securepay.entity.FraudReview;
import com.securepay.enums.FraudReviewStatus;

public interface FraudReviewRepository extends Repository<FraudReview,UUID> {
    Optional<FraudReview> findById(UUID id);
    Optional<FraudReview> findByPaymentId(UUID paymentId);
    Page<FraudReview> findByStatusOrderByCreatedAtAscIdAsc(FraudReviewStatus status,Pageable pageable);
    long count();
    // Future decision callers must acquire payment/user/account locks before this review lock.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from FraudReview r where r.id=:id")
    Optional<FraudReview> findByIdForUpdate(UUID id);
}

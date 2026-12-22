package com.securepay.repository;

import java.util.Collection;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Minimal, batched presentation projection. Call only after payment ownership authorization. */
@Repository
public class PaymentLifecycleRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public PaymentLifecycleRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Set<UUID> pendingReviewPayments(Collection<UUID> authorizedPaymentIds) {
        if (authorizedPaymentIds.isEmpty()) return Set.of();
        return new HashSet<>(jdbc.query("""
                SELECT payment_id FROM fraud_reviews
                WHERE status='PENDING' AND payment_id IN (:ids)
                """, Map.of("ids", authorizedPaymentIds), (rs, row) -> rs.getObject(1, UUID.class)));
    }
}

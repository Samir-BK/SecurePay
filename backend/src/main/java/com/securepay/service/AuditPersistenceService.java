package com.securepay.service;

import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Joins the business transaction; canonical identity/action comes from guarded DB state. */
@Service
public class AuditPersistenceService {
    private final JdbcTemplate jdbc;
    public AuditPersistenceService(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    @Transactional(propagation=Propagation.MANDATORY)
    public UUID recordReviewState(UUID reviewId) {
        return jdbc.queryForObject("SELECT append_fraud_review_audit(?)",UUID.class,Objects.requireNonNull(reviewId));
    }
}

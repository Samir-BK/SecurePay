package com.securepay.service;

import java.util.UUID;
import com.securepay.config.TransferWorkflowProperties;
import com.securepay.repository.TransferWorkflowStore;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.stereotype.Service;

@Service
public class TransferWorkflowService {
    private final TransferWorkflowStore store;
    private final TransferWorkflowProperties properties;
    public TransferWorkflowService(TransferWorkflowStore store,TransferWorkflowProperties properties) {
        this.store=store; this.properties=properties;
    }
    public boolean requireAcceptanceMode() {
        boolean asynchronous=store.asynchronousMode();
        if (asynchronous!=properties.asyncEnabled() || (asynchronous && !store.configuredPolicy(properties.policyVersion())))
            throw new DataAccessResourceFailureException("Transfer execution configuration is not ready");
        return asynchronous;
    }
    public boolean gated(UUID payment) { return store.gated(payment); }
    public void create(UUID payment) { store.prepare(payment,properties.policyVersion(),properties.assessmentTimeout()); }
    public boolean preparePosting(UUID payment) { return store.consume(payment); }
    public UUID approvedReviewer(UUID payment) { return store.approvedReviewer(payment); }
    public boolean prepareReviewRejection(UUID payment) { return store.consumeReviewRejection(payment); }
    public void finish(UUID payment,String status) { store.finish(payment,status); }
}

package com.securepay.event;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import com.securepay.enums.AssessmentOutcome;

public record FraudResultEvent(UUID eventId,UUID paymentId,UUID assessmentId,UUID requestEventId,
        int generation,byte[] fingerprint,long acceptedVersion,String policyVersion,String modelVersion,
        byte[] modelDigest,AssessmentOutcome outcome,BigDecimal riskScore,List<String> reasonCodes,String errorCode, int schemaVersion, BigDecimal threshold) {
    public FraudResultEvent {
        fingerprint=fingerprint.clone(); modelDigest=modelDigest==null ? null : modelDigest.clone();
        reasonCodes=List.copyOf(reasonCodes);
    }
    @Override public byte[] fingerprint() { return fingerprint.clone(); }
    @Override public byte[] modelDigest() { return modelDigest==null ? null : modelDigest.clone(); }
}

package com.securepay.service;

import java.util.UUID;
import org.slf4j.MDC;

/** Scoped correlation uses existing payment UUIDs; event contracts and metric labels stay unchanged. */
public final class PaymentLogContext implements AutoCloseable {
    private final String previous=MDC.get("correlation_id");
    private PaymentLogContext(UUID payment) { if(payment!=null) MDC.put("correlation_id",payment.toString()); }
    public static PaymentLogContext open(UUID payment) { return new PaymentLogContext(payment); }
    public static PaymentLogContext fromKey(String key) {
        return open(key!=null && key.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}") ? UUID.fromString(key) : null);
    }
    @Override public void close() { if(previous==null) MDC.remove("correlation_id");else MDC.put("correlation_id",previous); }
}

package com.securepay.event;

/** Returning successfully means a broker acknowledgement was received, not a financial effect. */
@FunctionalInterface
public interface OutboxEventSender {
    void send(ClaimedOutboxEvent event) throws Exception;
}

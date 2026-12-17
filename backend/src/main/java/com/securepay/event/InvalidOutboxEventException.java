package com.securepay.event;

/** Deliberately excludes event bytes and parser/serialization exception messages. */
public final class InvalidOutboxEventException extends IllegalArgumentException {
    public InvalidOutboxEventException() { super("Outbox transport contract is invalid"); }
}

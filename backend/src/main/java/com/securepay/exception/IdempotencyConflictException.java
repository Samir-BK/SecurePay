package com.securepay.exception;

public class IdempotencyConflictException extends RuntimeException {
    public IdempotencyConflictException() {
        super("Idempotency key has already been used with different request data");
    }
}

package com.securepay.exception;

public class FraudReviewConflictException extends RuntimeException {
    public FraudReviewConflictException() { super("Review decision conflicts with the recorded decision or current review state"); }
}

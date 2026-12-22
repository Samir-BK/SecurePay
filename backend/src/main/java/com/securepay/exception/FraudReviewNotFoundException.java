package com.securepay.exception;

public class FraudReviewNotFoundException extends RuntimeException {
    public FraudReviewNotFoundException() { super("Fraud review not found"); }
}

package com.securepay.event;

public final class InvalidFraudEventException extends IllegalArgumentException {
    private final String code;
    public InvalidFraudEventException(String code) { super("Fraud result contract is invalid"); this.code=code; }
    public String code() { return code; }
}

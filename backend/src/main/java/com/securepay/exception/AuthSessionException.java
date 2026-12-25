package com.securepay.exception;

public class AuthSessionException extends RuntimeException {
    public AuthSessionException() {
        super("Session unavailable; sign in again");
    }
}

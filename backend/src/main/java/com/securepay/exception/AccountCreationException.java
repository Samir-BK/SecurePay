package com.securepay.exception;

public class AccountCreationException extends RuntimeException {

    public AccountCreationException() {
        super("Unable to allocate an account number; please try again");
    }
}

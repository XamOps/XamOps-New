package com.xammer.billops.service;

import org.springframework.http.HttpStatus;

/** A request about an account's billing defaults that can't be honoured. The message is written to be shown as-is. */
public class AccountBillingDefaultsException extends RuntimeException {

    private final HttpStatus status;

    public AccountBillingDefaultsException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}

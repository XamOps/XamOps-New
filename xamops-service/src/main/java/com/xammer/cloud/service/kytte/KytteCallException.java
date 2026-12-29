package com.xammer.cloud.service.kytte;

/** A Kytte call that failed: not configured, unreachable, or an error answer. {@link #code} is safe to show. */
public class KytteCallException extends RuntimeException {

    private final String code;

    public KytteCallException(String code) {
        super(code);
        this.code = code;
    }

    public String code() {
        return code;
    }
}

package com.xammer.cloud.xamai.spi;

/** A safety screen could not run (network, auth, quota). Safe to log, not to show users. */
public class SafetyCheckException extends RuntimeException {

    public SafetyCheckException(String message) {
        super(message);
    }

    public SafetyCheckException(String message, Throwable cause) {
        super(message, cause);
    }
}

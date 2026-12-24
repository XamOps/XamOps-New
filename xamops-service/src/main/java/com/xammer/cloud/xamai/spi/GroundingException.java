package com.xammer.cloud.xamai.spi;

/** A knowledge search could not run (network, auth, missing index). Safe to log, not to show users. */
public class GroundingException extends RuntimeException {

    public GroundingException(String message) {
        super(message);
    }

    public GroundingException(String message, Throwable cause) {
        super(message, cause);
    }
}

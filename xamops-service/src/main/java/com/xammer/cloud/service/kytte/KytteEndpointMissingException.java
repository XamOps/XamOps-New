package com.xammer.cloud.service.kytte;

/**
 * A step that needs a Kytte endpoint Kytte does not offer yet. {@link #endpoint} names what XamOps would call,
 * so the admin screen can say exactly what it is waiting on.
 */
public class KytteEndpointMissingException extends RuntimeException {

    private final String endpoint;

    public KytteEndpointMissingException(String endpoint, String what) {
        super(what);
        this.endpoint = endpoint;
    }

    public String endpoint() {
        return endpoint;
    }
}

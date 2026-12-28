package com.xammer.cloud.xampulse.service.alert.channel;

import java.io.IOException;
import java.time.Duration;

/**
 * A destination answered but did not accept the message. The message is the reason code only (for example
 * {@code HTTP_429} or {@code SLACK_channel_is_archived}); it never contains the URL or the payload.
 */
public class DeliveryException extends IOException {

    private final int status;
    private final Duration retryAfter;
    private final boolean retryable;
    private final String reason;

    public DeliveryException(int status, Duration retryAfter, boolean retryable, String reason) {
        super(reason);
        this.status = status;
        this.retryAfter = retryAfter;
        this.retryable = retryable;
        this.reason = reason;
    }

    public int status() {
        return status;
    }

    /** The destination's Retry-After, or null when it sent none. */
    public Duration retryAfter() {
        return retryAfter;
    }

    /** True for 429 and 5xx answers: the same message may succeed later. */
    public boolean retryable() {
        return retryable;
    }

    public String reason() {
        return reason;
    }
}

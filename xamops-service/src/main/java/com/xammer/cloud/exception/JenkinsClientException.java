package com.xammer.cloud.exception;

import org.springframework.http.HttpStatusCode;

/**
 * A safe, classified failure from a configured Jenkins server.
 *
 * <p>The message is suitable for an authenticated user. It deliberately omits the API token,
 * response body, and full target URL so connection failures cannot leak credentials or internal
 * endpoint details into API responses and logs.
 */
public class JenkinsClientException extends RuntimeException {

    public enum Reason {
        INVALID_CONFIGURATION,
        AUTHENTICATION,
        UNAVAILABLE,
        RESPONSE
    }

    private final Reason reason;
    private final HttpStatusCode statusCode;

    public JenkinsClientException(Reason reason, String message) {
        this(reason, message, null, null);
    }

    public JenkinsClientException(Reason reason, String message, Throwable cause) {
        this(reason, message, null, cause);
    }

    public JenkinsClientException(Reason reason, String message, HttpStatusCode statusCode, Throwable cause) {
        super(message, cause);
        this.reason = reason;
        this.statusCode = statusCode;
    }

    public Reason getReason() {
        return reason;
    }

    public HttpStatusCode getStatusCode() {
        return statusCode;
    }

    public boolean isBlockedConfiguration() {
        return reason == Reason.INVALID_CONFIGURATION;
    }
}

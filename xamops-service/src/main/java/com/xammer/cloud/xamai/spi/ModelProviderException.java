package com.xammer.cloud.xamai.spi;

/** A model call failed (network, auth, quota, bad response). The message is safe to log, not to show users. */
public class ModelProviderException extends RuntimeException {

    public ModelProviderException(String message) {
        super(message);
    }

    public ModelProviderException(String message, Throwable cause) {
        super(message, cause);
    }
}

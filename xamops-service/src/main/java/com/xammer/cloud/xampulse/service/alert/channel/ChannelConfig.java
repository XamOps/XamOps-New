package com.xammer.cloud.xampulse.service.alert.channel;

import java.util.List;

/**
 * Decrypted channel settings. Never serialised into responses or logs. {@code secret} is the HMAC signing secret of a
 * generic webhook (null for every other kind and for webhooks created before signing existed).
 */
public record ChannelConfig(List<String> to, String url, String secret) {

    public ChannelConfig(List<String> to, String url) {
        this(to, url, null);
    }

    @Override
    public String toString() {
        return "ChannelConfig[redacted]";
    }
}

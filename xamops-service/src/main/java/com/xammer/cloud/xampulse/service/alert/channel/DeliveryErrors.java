package com.xammer.cloud.xampulse.service.alert.channel;

import java.util.Set;

/**
 * Turns a destination's answer into success or a {@link DeliveryException}. Only 429 and 5xx are retryable; any other
 * non-2xx answer is final. Slack answers some 4xx with a plain-text token, which becomes the reason {@code SLACK_<token>}.
 */
public final class DeliveryErrors {

    private static final Set<String> SLACK_TOKENS = Set.of("channel_is_archived", "no_service", "invalid_payload", "action_prohibited");

    private DeliveryErrors() {
    }

    public static void check(String kind, OutboundHttp.Response r) throws DeliveryException {
        int status = r.status();
        if (status / 100 == 2) {
            return;
        }
        if (status == 429) {
            throw new DeliveryException(status, r.retryAfter(), true, "HTTP_429");
        }
        if (status / 100 == 5) {
            throw new DeliveryException(status, r.retryAfter(), true, "HTTP_5XX");
        }
        if ("SLACK".equals(kind) && status / 100 == 4 && r.body() != null && SLACK_TOKENS.contains(r.body().trim())) {
            throw new DeliveryException(status, null, false, "SLACK_" + r.body().trim());
        }
        throw new DeliveryException(status, null, false, "HTTP_" + status);
    }
}

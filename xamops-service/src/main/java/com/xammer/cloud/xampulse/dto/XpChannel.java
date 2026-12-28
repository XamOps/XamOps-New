package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A channel as the UI sees it. {@code warning} flags a stored URL that may no longer deliver. {@code signingSecret} is
 * only set in the response that created a webhook channel; it is never listed or replayed.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpChannel(Long id, Long accountId, String kind, String name, boolean configured, String summary,
                        String warning, String signingSecret) {

    public XpChannel(Long id, Long accountId, String kind, String name, boolean configured, String summary) {
        this(id, accountId, kind, name, configured, summary, null, null);
    }

    public XpChannel withoutSecret() {
        return new XpChannel(id, accountId, kind, name, configured, summary, warning, null);
    }

    @Override
    public String toString() {
        return "XpChannel[id=" + id + ", kind=" + kind + "]";
    }
}

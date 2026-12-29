package com.xammer.cloud.xampulse.dto;

import java.util.List;

/**
 * An account's host security allow-lists: source networks (CIDRs or bare IPs, stored as /32 or /128) and user names
 * whose activity the host rules treat as expected. {@code note} is an optional reason shown next to the entry.
 */
public record XpHostSecurityAllowList(List<Entry> cidrs, List<Entry> users) {

    public record Entry(String value, String note) {}
}

package com.xammer.cloud.service.autospotting.core;

import java.time.ZoneId;

/**
 * The day boundary of every AutoSpotting figure shown to a customer: the Asia/Kolkata (IST) day (decision D8, which
 * amends PD-21's "months are UTC" for display figures). The analytics and audit endpoints read their {@code from} and
 * {@code to} days in it, the daily series, the cost days and the month so far are cut at its midnight, and the page
 * shows IST everywhere. The billing ledger ({@code spot_usage_interval}, billing months) stays UTC: it is not a display
 * figure.
 */
public final class AsDayZone {
    /** Asia/Kolkata. */
    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private AsDayZone() {
    }
}

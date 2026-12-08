package com.xammer.cloud.xampulse.dto;

/**
 * A predefined alert as one account runs it: what it watches (description, with the threshold in force), its severity,
 * on or off, email on or off, and its threshold with the default and the range allowed (null for an alert without one:
 * a spike from the learned normal range, a container stopping or restarting). customized: the account changed it.
 */
public record XpPredefinedAlert(long accountId, String key, String title, String description, String severity, boolean enabled,
                                boolean email, Double threshold, Double defaultThreshold, String unit, Double min, Double max,
                                boolean customized) {

    /** A change to one predefined alert; a null field is left as it is. */
    public record Update(Boolean enabled, Boolean email, Double threshold) {}
}

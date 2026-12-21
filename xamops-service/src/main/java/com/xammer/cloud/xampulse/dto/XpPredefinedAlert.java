package com.xammer.cloud.xampulse.dto;

/**
 * A predefined alert as one account runs it: what it watches (description, with the threshold in force), its severity,
 * on or off, email on or off, and its threshold with the default and the range allowed (null for an alert without one:
 * a spike from the learned normal range, a container stopping or restarting). customized: the account changed it.
 * emailRecipients: who its email goes to, when chosen for this alert; null: the account's primary user.
 */
public record XpPredefinedAlert(long accountId, String key, String title, String description, String severity, boolean enabled,
                                boolean email, Double threshold, Double defaultThreshold, String unit, Double min, Double max,
                                boolean customized, XpEmailRecipients emailRecipients) {

    /**
     * A change to one predefined alert; a null field is left as it is. emailRecipients with nobody on it puts the
     * alert back on its default, the account's primary user.
     */
    public record Update(Boolean enabled, Boolean email, Double threshold, XpEmailRecipients emailRecipients) {
        public Update(Boolean enabled, Boolean email, Double threshold) {
            this(enabled, email, threshold, null);
        }
    }
}

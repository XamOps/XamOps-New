package com.xammer.cloud.service.autospotting.notify;

/**
 * The customer notice kinds of design-ux-ops.md section 7.2 and PO-24. {@code mandatory} notices ignore the
 * customer's AutoSpotting email opt-out; PO-24 allows opting out of everything except failures. The design's
 * table also marks {@code CONFIG_DEFERRED_BY_FALLBACK}, {@code DEGRADED_LONG}, {@code DRIFT_PAUSED} and
 * {@code ADMIN_ENABLED} as mandatory: each tells the customer something their configuration or access did
 * that they did not do themselves, so they are kept mandatory as designed.
 */
public enum NotificationEvent {
    PLAN_APPLIED(false, "Plan applied"),
    APPLY_FAILED(true, "Apply failed"),
    FALLBACK_ENTERED(false, "Fallback entered"),
    CONFIG_DEFERRED_BY_FALLBACK(true, "Configuration change deferred"),
    FALLBACK_EXITED(false, "Fallback exited"),
    DEGRADED_LONG(true, "Group degraded"),
    REVERT_STARTED(false, "Revert started"),
    REVERT_COMPLETED(false, "Revert completed"),
    REVERT_FAILED(true, "Revert failed"),
    DRIFT_PAUSED(true, "Paused: configuration changed outside XamOps"),
    ADMIN_ENABLED(true, "Enabled by an administrator"),
    STATEMENT_READY(false, "Statement ready"),
    DISPUTE_UPDATED(false, "Dispute updated"),
    /** A stateful handoff failed or was aborted: HIGH and immediate (PD-14). Mandatory: it is a data-safety notice. */
    STATEFUL_HANDOFF_FAILED(true, "Stateful handoff failed"),
    /** A slot volume nobody claimed for the stranded window, or a launch with no slot: MEDIUM (PD-14, PD-26). */
    STATEFUL_SLOT_STRANDED(true, "Stateful slot unclaimed"),
    /** An instance is serving with no slot volume (PD-22). */
    STATEFUL_SLOTLESS_SERVING(true, "Instance serving without a data volume"),
    /** The AutoSpotting-only role went missing: groups cannot be managed and fees pause until it returns. */
    AS_ROLE_MISSING(true, "AutoSpotting connection role is missing"),
    /** The role stayed missing 30 days (or the owner confirmed the exit): the account's groups are released. */
    AS_ROLE_MISSING_EXIT(true, "AutoSpotting released this account's groups"),
    /** The AutoSpotting-only connection was made, or restored after it was lost (OQ-32). */
    AS_CONNECTED(false, "AutoSpotting connection is active"),
    /** The role works but cannot be used: its permissions are missing or its stack cannot be read (OQ-32). */
    AS_ROLE_UNUSABLE(true, "AutoSpotting connection needs attention"),
    /** The owner or an administrator disconnected the AutoSpotting-only connection (OQ-32). */
    AS_DISCONNECTED(false, "AutoSpotting connection was disconnected");

    private final boolean mandatory;
    private final String title;

    NotificationEvent(boolean mandatory, String title) {
        this.mandatory = mandatory;
        this.title = title;
    }

    public boolean mandatory() {
        return mandatory;
    }

    /** The short heading used in the subject, the email and the in-app list. */
    public String title() {
        return title;
    }

    /** Finance notices go to the billing contact when one is recorded, else the account recipients. */
    public boolean finance() {
        return this == STATEMENT_READY || this == DISPUTE_UPDATED;
    }
}

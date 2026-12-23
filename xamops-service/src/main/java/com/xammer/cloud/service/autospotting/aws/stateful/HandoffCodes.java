package com.xammer.cloud.service.autospotting.aws.stateful;

/** Stable codes written to {@code spot_stateful_handoff.error_code} and to audit records (design.md 9.3, 10). */
public final class HandoffCodes {
    private HandoffCodes() {
    }

    public static final String ABANDONED_UNREACHABLE = "HANDOFF_ABANDONED_UNREACHABLE";
    public static final String ABANDONED_NO_SLOT = "HANDOFF_ABANDONED_NO_SLOT";
    public static final String ATTEMPTS_EXHAUSTED = "HANDOFF_ATTEMPTS_EXHAUSTED";
    public static final String ABORTED = "HANDOFF_ABORTED";
    public static final String TIMEOUT = "HANDOFF_TIMEOUT";
    public static final String SLOT_BUSY_TIMEOUT = "SLOT_BUSY_TIMEOUT";
    public static final String SLOT_MISMATCH = "SLOT_MISMATCH";
    public static final String VOLUME_DOT = "STATEFUL_VOLUME_DOT";
    public static final String FENCE_SKIPPED = "FENCE_SKIPPED";
    public static final String WAIT_NO_HANDOFF_TIMEOUT = "WAIT_NO_HANDOFF_TIMEOUT";
    public static final String RECIPIENT_GONE = "HANDOFF_RECIPIENT_GONE";
    public static final String NO_SLOT_MARK = "NO_SLOT";
    /** PD-03: the planned move would pause writes for longer than {@code max-write-pause}. */
    public static final String WRITE_PAUSE_EXCEEDED = "WRITE_PAUSE_EXCEEDED";
}

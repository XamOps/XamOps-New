package com.xammer.cloud.service.autospotting.aws.stateful;

/** Slot states (design.md 4.1). */
public enum SlotState {
    /** Owned by an instance and mounted. */
    ATTACHED,
    /** Application stopped, volume still attached. */
    FENCED,
    DETACHING,
    /** Detached and unowned. */
    AVAILABLE,
    /** The owner is terminating and the volume is not yet {@code available}. */
    PENDING_RELEASE,
    /** {@code AVAILABLE} longer than {@code stranded-after} with nobody to take it. */
    STRANDED
}

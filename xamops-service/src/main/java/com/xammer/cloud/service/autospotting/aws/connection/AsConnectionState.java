package com.xammer.cloud.service.autospotting.aws.connection;

/** The states of a {@code feature_connection} row (design 3.1, amended by section 17 OQ-45). */
public enum AsConnectionState {
    /** A link was issued; the customer has not finished (or the stack is still being created). */
    PENDING,
    /** The role is assumable and the stack was read. */
    CONNECTED,
    /** The role is assumable but the stack cannot be read or is not healthy: connected but blocked (OQ-45). */
    STACK_UNREADABLE,
    /** The role stopped being assumable after the failure threshold. */
    ROLE_MISSING,
    /** The customer disconnected, or an unused link expired. */
    DISCONNECTED
}

package com.xammer.cloud.service.autospotting.aws.connection;

/** What XamOps may do to an AWS account's Auto Scaling groups. Computed, never stored (design 3.2). */
public enum AutoSpottingAccess {
    /** A read-write account: the read-write role signs writes. */
    FULL,
    /** A read-only account with a verified AutoSpotting-only connection. */
    AUTOSPOTTING_ONLY,
    /** Anything else: writes are refused. */
    READ_ONLY
}

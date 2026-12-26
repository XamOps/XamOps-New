package com.xammer.cloud.service.autospotting.aws.connection;

/**
 * Who signs AutoSpotting writes for an account. Carries no secret: the only way to obtain one is
 * {@link AutoSpottingIdentityResolver#writeCredentials}.
 *
 * @param kind              FULL, AUTOSPOTTING_ONLY or READ_ONLY
 * @param simulateTargetArn the role ARN that signs writes; null when READ_ONLY
 * @param eventsStack       the stack whose outputs carry the forwarder role id and regions; may be null
 * @param templateVersion   version of the stack that carries the write role
 * @param templateFamily    {@code rw} or {@code as}
 */
public record AutoSpottingIdentity(Kind kind, String simulateTargetArn, StackRef eventsStack,
                                   String templateVersion, String templateFamily) {
    public enum Kind { FULL, AUTOSPOTTING_ONLY, READ_ONLY }

    /** A CloudFormation stack by id and region. */
    public record StackRef(String stackId, String region) {
    }

    public static final String FAMILY_RW = "rw";
    public static final String FAMILY_AS = "as";

    public boolean readOnly() {
        return kind == Kind.READ_ONLY;
    }

    public boolean autoSpottingOnly() {
        return kind == Kind.AUTOSPOTTING_ONLY;
    }

    public static AutoSpottingIdentity readOnlyIdentity() {
        return new AutoSpottingIdentity(Kind.READ_ONLY, null, null, null, FAMILY_RW);
    }
}

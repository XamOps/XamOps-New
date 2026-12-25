package com.xammer.cloud.service.autospotting.spi;

/**
 * The live status of a group as a provider's {@code getStatus} reads it (design-core.md §9.1, §9.2):
 * the live configuration fingerprint, health, and whether foreign activity is in progress.
 * {@code getStatus} makes bounded calls per group (NFR-04) and distinguishes NOT_FOUND from
 * PERMISSION. The reconciler feeds this to {@code reconcile}, which decides without further I/O.
 *
 * <p>Cloud-neutral: {@code liveFingerprint} is the provider's managed-field hash (never a raw
 * provider etag); {@code health} and {@code capacity} are opaque JSON the provider fills, read back
 * by that provider. {@code foreignActivity} is true when a customer-initiated change is in flight.
 * {@code stableId} is the cloud's own identity of the group (the ASG ARN) and {@code createdAt} when the cloud created
 * it; both are null where unknown. A group recreated under the same name has a different {@code stableId}.
 * {@code found} is false when the group no longer exists (NOT_FOUND, feeds the GONE check DR-7).
 */
public record GroupStatus(
        boolean found,
        String liveFingerprint,
        String healthJson,
        String capacityJson,
        boolean foreignActivity,
        String stableId,
        java.time.Instant createdAt) {
    /** A status with no stable identity (GCP, or a test): the recreation check does not apply. */
    public GroupStatus(boolean found, String liveFingerprint, String healthJson, String capacityJson,
                       boolean foreignActivity) {
        this(found, liveFingerprint, healthJson, capacityJson, foreignActivity, null, null);
    }
    /** The same status with the health JSON replaced (the identity and the rest are kept). */
    public GroupStatus withHealth(String newHealthJson) {
        return new GroupStatus(found, liveFingerprint, newHealthJson, capacityJson, foreignActivity, stableId, createdAt);
    }

    /** The group was not found in the cloud (NOT_FOUND): feeds the DR-7 GONE check. */
    public static GroupStatus notFound() {
        return new GroupStatus(false, null, null, null, false);
    }
}

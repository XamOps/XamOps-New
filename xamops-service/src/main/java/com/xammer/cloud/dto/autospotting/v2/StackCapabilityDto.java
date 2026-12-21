package com.xammer.cloud.dto.autospotting.v2;
import java.util.List;
/**
 * What the account's stack can do for AutoSpotting, and what "Update stack" would add
 * (design-aws.md §10.1, §10.3). {@code applicable} is false for a read-only connection, which has no
 * stack to update for this purpose; reconnecting read-write is the fix there.
 */
public record StackCapabilityDto(boolean applicable, String templateVersion, String latestVersion,
                                 boolean updateRequired, List<Missing> missing, String versionStatus) {
    /** The stack's {@code TemplateVersion} is recorded (or the connection is read-only and has none to check). */
    public static final String RECORDED = "RECORDED";
    /** No version is recorded and the stack could not be read just now; the page says it is checking (D-23d-03). */
    public static final String UNVERIFIED = "UNVERIFIED";
    /** The stack was read, is settled, and carries no {@code TemplateVersion}: it predates the marker. */
    public static final String LEGACY = "LEGACY";

    /** One capability the stack lacks; {@code requiredForConversion} is false when a conversion works without it. */
    public record Missing(String code, String label, boolean requiredForConversion) {
    }
}

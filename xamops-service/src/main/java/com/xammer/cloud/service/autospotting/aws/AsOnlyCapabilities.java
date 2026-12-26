package com.xammer.cloud.service.autospotting.aws;

import java.util.ArrayList;
import java.util.List;

/**
 * What each version of the customer's AutoSpotting-only stack can do (design 5.10, amended by section 17 OQ-24 and
 * OQ-40). A table of capabilities over {@code as-YYYY.MM.N}, like {@link StackCapabilities}, but with two
 * differences. A null version (stack not found or not read) is not older than anything, so the lists are empty and
 * eligibility warns {@code AS_STACK_VERSION_UNVERIFIED} instead of blocking. And a missing capability blocks a
 * conversion only when it is marked security relevant; otherwise the customer gets a warning and an update banner.
 */
public enum AsOnlyCapabilities {
    /** The AutoSpotting access role itself. */
    AS_ONLY_BASE("as-2026.12.1", false, "AutoSpotting access"),
    /** Event rules in every enabled region. */
    AS_ONLY_EVENTS_MULTI_REGION("as-2026.12.1", false, "events from every region");

    public static final String MINIMUM_VERSION = "as-2026.12.1";
    private static final String PREFIX = "as-";

    private final String minimumVersion;
    private final boolean securityRelevant;
    private final String label;

    AsOnlyCapabilities(String minimumVersion, boolean securityRelevant, String label) {
        this.minimumVersion = minimumVersion;
        this.securityRelevant = securityRelevant;
        this.label = label;
    }

    public String minimumVersion() {
        return minimumVersion;
    }

    /** True when a stack without it must not convert groups (OQ-40). */
    public boolean securityRelevant() {
        return securityRelevant;
    }

    /** Whether a conversion needs it: the same as {@link #securityRelevant()}. */
    public boolean requiredForConversion() {
        return securityRelevant;
    }

    public String label() {
        return label;
    }

    public boolean presentAt(String version) {
        return atLeast(version, minimumVersion);
    }

    /** Security-relevant capabilities a recorded version lacks; empty for a null version. */
    public static List<AsOnlyCapabilities> missingForConversion(String version) {
        List<AsOnlyCapabilities> missing = new ArrayList<>();
        if (version == null) {
            return missing;
        }
        for (AsOnlyCapabilities c : values()) {
            if (c.securityRelevant && !c.presentAt(version)) {
                missing.add(c);
            }
        }
        return missing;
    }

    /** Every capability a recorded version lacks; empty for a null version. */
    public static List<AsOnlyCapabilities> missingForUpdate(String version) {
        List<AsOnlyCapabilities> missing = new ArrayList<>();
        if (version == null) {
            return missing;
        }
        for (AsOnlyCapabilities c : values()) {
            if (!c.presentAt(version)) {
                missing.add(c);
            }
        }
        return missing;
    }

    public static String latestVersion() {
        String latest = values()[0].minimumVersion;
        for (AsOnlyCapabilities c : values()) {
            if (atLeast(c.minimumVersion, latest)) {
                latest = c.minimumVersion;
            }
        }
        return latest;
    }

    /** {@code as-YYYY.MM.N} comparison; an unparseable {@code have} is older than everything. */
    public static boolean atLeast(String have, String want) {
        int[] h = parse(have);
        int[] w = parse(want);
        if (h == null || w == null) {
            return false;
        }
        for (int i = 0; i < w.length; i++) {
            if (h[i] != w[i]) {
                return h[i] > w[i];
            }
        }
        return true;
    }

    public static String describe(List<AsOnlyCapabilities> capabilities) {
        List<String> labels = new ArrayList<>();
        for (AsOnlyCapabilities c : capabilities) {
            labels.add(c.label);
        }
        return String.join(", ", labels);
    }

    private static int[] parse(String v) {
        if (v == null || !v.startsWith(PREFIX)) {
            return null;
        }
        String[] parts = v.substring(PREFIX.length()).split("\\.");
        if (parts.length != 3) {
            return null;
        }
        try {
            return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

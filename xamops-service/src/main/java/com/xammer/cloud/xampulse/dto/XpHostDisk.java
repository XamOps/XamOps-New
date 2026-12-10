package com.xammer.cloud.xampulse.dto;

import java.time.Instant;
import java.util.List;

/**
 * What fills one host's disks, from the agent's last scan (agent 1.8.0 and later; it measures every 15 minutes, so the
 * newest scan may be up to that old): per filesystem, what was measured as du -x measures it and the biggest folders and
 * files down to three levels; and Docker's own accounting of its images, containers, volumes, build cache and logs.
 */
public record XpHostDisk(String instanceId, Instant from, Instant to, List<Filesystem> filesystems, Docker docker) {

    /**
     * One filesystem. sizeBytes and usedBytes are df's; measuredBytes is what the scan found; notMeasuredBytes is the
     * rest of what df counts as used: folders the agent is not allowed to read (home folders, /tmp), files deleted while
     * still open, and filesystem overhead. complete false: the scan ran out of time and its sizes are too small.
     * measuredBytesAtStart is what the scan found at the start of the range (null without a scan that early).
     */
    public record Filesystem(String mountpoint, Double sizeBytes, Double usedBytes, Double measuredBytes,
                             Double measuredBytesAtStart, Double notMeasuredBytes, Instant measuredAt, Boolean complete,
                             Double scanSeconds, List<Entry> entries) {}

    /** type: dir, file, or docker (Docker's data root, as Docker counts it). */
    public record Entry(String path, String type, double bytes, Double bytesAtStart) {}

    /**
     * null when the host has no Docker (or an agent that does not read it). repositories counts every image (agent 1.8.1
     * and later; empty before), where items has only the 25 biggest of everything.
     */
    public record Docker(Instant measuredAt, List<Kind> kinds, List<Item> items, List<Repository> repositories) {}

    /** kind: images, containers, volumes, build_cache or logs; reclaimable is what nothing uses (could be deleted). */
    public record Kind(String kind, double totalBytes, double reclaimableBytes) {}

    /** kind: image (its own size, not what it shares), container (its writable layer), logs or volume. */
    public record Item(String name, String kind, boolean inUse, double bytes) {}

    /**
     * The images of one repository (the image name without its tag; "untagged"; "other" for the rest past the agent's
     * 20 biggest), in use by a container or not, each counted at its own size (what it does not share with other images).
     */
    public record Repository(String name, int inUseImages, int unusedImages, double inUseBytes, double unusedBytes) {}
}

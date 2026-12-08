package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.dto.XpDisk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A host's disk space from {@code system.filesystem.usage} (bytes per filesystem, by state: used, free, reserved),
 * read the way df reads it, on the filesystems that hold data.
 *
 * <p>Left out: read-only images (snap packages are squashfs and always read 100% full; ISO and EROFS images), loop
 * devices behind them, and anything mounted read-only (it cannot fill up). A device mounted at several places (a bind
 * mount) is counted once, at its shortest mount point, so sizes are never added twice. Container overlays and tmpfs
 * never arrive: the agent's collector leaves virtual filesystems out.
 */
public final class DiskSpace {

    public static final double FULL_PCT = 90;
    public static final double HIGH_PCT = 75;
    public static final double UNDER_PCT = 20;
    /** Below this a filesystem is never "under-utilized": a small boot or root volume is not wasted money. */
    public static final long UNDER_MIN_BYTES = 10L * 1024 * 1024 * 1024;
    private static final Set<String> IMAGE_TYPES = Set.of("squashfs", "iso9660", "udf", "cramfs", "erofs");

    /** device and mount point -> {used, free, reserved}, and what the filesystem is. */
    private final Map<String, long[]> bytes = new LinkedHashMap<>();
    private final Map<String, String[]> what = new LinkedHashMap<>();

    /** Whether a filesystem series (its labels) is one that holds data. */
    public static boolean counts(Map<String, String> labels) {
        String mount = labels.get("mountpoint");
        if (mount == null || mount.isEmpty()) {
            return false;
        }
        String type = labels.getOrDefault("type", "").toLowerCase(Locale.ROOT);
        String device = labels.getOrDefault("device", "");
        return !IMAGE_TYPES.contains(type) && !device.startsWith("/dev/loop") && !"ro".equals(labels.get("mode"));
    }

    /** One latest value of system.filesystem.usage, with its labels key ("device=...,mode=...,mountpoint=...,state=...,type=..."). */
    public void add(String labelsKey, Double value) {
        if (value == null || !Double.isFinite(value) || value < 0) {
            return;
        }
        Map<String, String> l = ContainerQueryService.labels(labelsKey == null ? "" : labelsKey);
        if (!counts(l)) {
            return;
        }
        int slot = switch (l.getOrDefault("state", "")) {
            case "used" -> 0;
            case "free" -> 1;
            case "reserved" -> 2;
            default -> -1;
        };
        if (slot < 0) {
            return;
        }
        String key = l.getOrDefault("device", "") + "\u0000" + l.get("mountpoint");
        bytes.computeIfAbsent(key, k -> new long[3])[slot] = Math.round(value);
        what.putIfAbsent(key, new String[] {l.get("mountpoint"), l.getOrDefault("device", ""), l.getOrDefault("type", "")});
    }

    /** The host's filesystems, "/" first, then by mount point; one per device. */
    public List<XpDisk> mounts() {
        Map<String, String> shortest = new LinkedHashMap<>(); // device -> key of its shortest mount point
        what.forEach((key, w) -> {
            String device = w[1].isEmpty() ? key : w[1];
            String prev = shortest.get(device);
            if (prev == null || what.get(prev)[0].length() > w[0].length()) {
                shortest.put(device, key);
            }
        });
        List<XpDisk> out = new ArrayList<>();
        for (String key : shortest.values()) {
            long[] b = bytes.get(key);
            String[] w = what.get(key);
            long size = b[0] + b[1] + b[2];
            if (size <= 0) {
                continue;
            }
            double pct = b[0] + b[1] == 0 ? 0 : Math.round(b[0] * 1000.0 / (b[0] + b[1])) / 10.0;
            out.add(new XpDisk(w[0], w[1].isEmpty() ? null : w[1], w[2].isEmpty() ? null : w[2], size, b[0], b[1], pct, status(pct, size)));
        }
        out.sort(Comparator.comparing((XpDisk d) -> !"/".equals(d.mountpoint())).thenComparing(XpDisk::mountpoint));
        return out;
    }

    /** A filesystem's status from its share in use and its size. */
    public static String status(double usedPct, long sizeBytes) {
        if (usedPct >= FULL_PCT) {
            return "FULL";
        }
        if (usedPct >= HIGH_PCT) {
            return "HIGH";
        }
        return usedPct < UNDER_PCT && sizeBytes >= UNDER_MIN_BYTES ? "UNDER" : "OK";
    }

    /**
     * A host's status: its fullest filesystem when that one is filling up (one full disk stops the host whatever the
     * others hold), else UNDER when the host as a whole uses under 20% of 10 GiB or more, else OK. Null with no data.
     */
    public static String hostStatus(List<XpDisk> mounts) {
        if (mounts.isEmpty()) {
            return null;
        }
        if (mounts.stream().anyMatch(d -> "FULL".equals(d.status()))) {
            return "FULL";
        }
        if (mounts.stream().anyMatch(d -> "HIGH".equals(d.status()))) {
            return "HIGH";
        }
        long used = mounts.stream().mapToLong(XpDisk::usedBytes).sum();
        long free = mounts.stream().mapToLong(XpDisk::freeBytes).sum();
        long size = mounts.stream().mapToLong(XpDisk::sizeBytes).sum();
        double pct = used + free == 0 ? 0 : used * 100.0 / (used + free);
        return pct < UNDER_PCT && size >= UNDER_MIN_BYTES ? "UNDER" : "OK";
    }
}

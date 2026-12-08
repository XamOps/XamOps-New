package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.dto.XpDisk;
import com.xammer.cloud.xampulse.dto.XpDiskFleet;
import com.xammer.cloud.xampulse.dto.XpHealth;
import com.xammer.cloud.xampulse.dto.XpHostRow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Disk space as df reads it, from the collector's system.filesystem.usage: sizes, used, available, the share in use
 * and the status (fully utilized, filling up, healthy, under-utilized), on the filesystems that hold data.
 */
class DiskSpaceTest {

    private static final long GIB = 1024L * 1024 * 1024;

    /** The three states of one filesystem, labelled as the collector labels them (keys sorted). */
    private static void fs(DiskSpace d, String device, String mount, String type, String mode, double usedGib, double freeGib, double reservedGib) {
        String base = "device=" + device + ",mode=" + mode + ",mountpoint=" + mount + ",state=%s,type=" + type;
        d.add(base.formatted("used"), usedGib * GIB);
        d.add(base.formatted("free"), freeGib * GIB);
        d.add(base.formatted("reserved"), reservedGib * GIB);
    }

    @Test
    void sizesUsedAndShareInUseAreDfsOnTheFilesystemsThatHoldData() {
        DiskSpace d = new DiskSpace();
        fs(d, "/dev/nvme1n1", "/data", "ext4", "rw", 470, 5, 25);          // 500 GiB, 98.9% used (reserved blocks are not available)
        fs(d, "/dev/nvme0n1p1", "/", "xfs", "rw", 12, 18, 0);              // 30 GiB, 40%
        fs(d, "/dev/nvme0n1p1", "/var/lib/docker/overlay2", "xfs", "rw", 12, 18, 0); // the same device again: a bind mount
        fs(d, "/dev/loop3", "/snap/amazon-ssm-agent/9881", "squashfs", "ro", 0.03, 0, 0); // a snap: always "100% full"
        fs(d, "/dev/nvme2n1", "/mnt/iso", "iso9660", "ro", 4, 0, 0);
        fs(d, "/dev/nvme3n1", "/archive", "ext4", "ro", 90, 10, 0);        // read-only: cannot fill up

        List<XpDisk> m = d.mounts();
        assertEquals(List.of("/", "/data"), m.stream().map(XpDisk::mountpoint).toList(), "data-holding filesystems, each device once, / first");
        XpDisk root = m.get(0);
        assertEquals(30 * GIB, root.sizeBytes());
        assertEquals(12 * GIB, root.usedBytes());
        assertEquals(18 * GIB, root.freeBytes());
        assertEquals(40.0, root.usedPct());
        assertEquals("OK", root.status());
        XpDisk data = m.get(1);
        assertEquals(500 * GIB, data.sizeBytes(), "size includes the blocks reserved for root, as df's Size");
        assertEquals(98.9, data.usedPct(), "used / (used + available), as df's Use%");
        assertEquals("FULL", data.status());
        assertEquals("FULL", DiskSpace.hostStatus(m), "one full filesystem makes the host full whatever the others hold");
    }

    @Test
    void statusesFullFillingUpHealthyAndUnderUtilized() {
        assertEquals("FULL", DiskSpace.status(90, 100 * GIB));
        assertEquals("HIGH", DiskSpace.status(75, 100 * GIB));
        assertEquals("OK", DiskSpace.status(20, 100 * GIB));
        assertEquals("UNDER", DiskSpace.status(19.9, 100 * GIB));
        assertEquals("OK", DiskSpace.status(5, 8 * GIB), "a small boot or root volume is never 'under-utilized'");

        DiskSpace quiet = new DiskSpace();
        fs(quiet, "/dev/nvme0n1p1", "/", "xfs", "rw", 2.4, 27.6, 0);    // 30 GiB, 8% used
        fs(quiet, "/dev/nvme0n1p128", "/boot/efi", "vfat", "rw", 0.001, 0.009, 0);
        assertEquals("UNDER", DiskSpace.hostStatus(quiet.mounts()));
        assertNull(DiskSpace.hostStatus(List.of()), "no sizes, no status");
    }

    @Test
    void theHostListCarriesSizesAndTheFleetAddsThemUp() {
        HostQueryService.Live live = new HostQueryService.Live();
        live.accept(row("system.filesystem.utilization", "device=/dev/loop3,mode=ro,mountpoint=/snap/core/1,state=used,type=squashfs", 1.0));
        live.accept(row("system.filesystem.utilization", "device=/dev/nvme0n1p1,mode=rw,mountpoint=/,state=used,type=xfs", 0.4));
        assertEquals(40.0, live.diskPct(), 1e-9, "a snap package at 100% is not the host's disk");
        live.accept(row("system.filesystem.usage", "device=/dev/nvme0n1p1,mode=rw,mountpoint=/,state=used,type=xfs", 24.0 * GIB));
        live.accept(row("system.filesystem.usage", "device=/dev/nvme0n1p1,mode=rw,mountpoint=/,state=free,type=xfs", 6.0 * GIB));
        live.accept(row("system.filesystem.usage", "device=/dev/nvme0n1p1,mode=rw,mountpoint=/,state=reserved,type=xfs", 0.0));
        assertEquals(80.0, live.diskPct(), 1e-9, "from the sizes once they arrive, so the % and the GB agree");
        assertEquals(30 * GIB, live.diskSizeBytes());
        assertEquals(24 * GIB, live.diskUsedBytes());
        assertEquals("HIGH", live.diskStatus());

        XpDiskFleet f = HostQueryService.diskFleet(List.of(
                host("i-full", 98.0, 500 * GIB, 490 * GIB, "FULL"), host("i-ok", 40.0, 100 * GIB, 40 * GIB, "OK"),
                host("i-under", 8.0, 1000 * GIB, 80 * GIB, "UNDER"), host("i-small", 10.0, 30 * GIB, 3 * GIB, "UNDER"),
                host("i-nodata", null, null, null, null)));
        assertEquals(4, f.servers(), "a host that sent no sizes is not counted");
        assertEquals(1630 * GIB, f.sizeBytes());
        assertEquals(613 * GIB, f.usedBytes());
        assertEquals(1017 * GIB, f.unusedBytes());
        assertEquals(Map.of("FULL", 1, "HIGH", 0, "OK", 1, "UNDER", 2), f.byStatus());
        assertEquals("i-full", f.fullest().get(0).instanceId());
        assertEquals(List.of("i-under", "i-small"), f.underUsed().stream().map(XpDiskFleet.Host::instanceId).toList(), "most unused space first");
    }

    private static Map<String, Object> row(String metric, String labels, double v) {
        Map<String, Object> r = new HashMap<>();
        r.put("metric", metric);
        r.put("labels_key", labels);
        r.put("v", v);
        r.put("last_ts", 1_800_000_000L);
        return r;
    }

    private static XpHostRow host(String id, Double pct, Long size, Long used, String status) {
        return new XpHostRow(7L, id, id, "ap-south-1", "linux", null, "running", XpHealth.OK, 90, null, 10.0, 20.0, pct, null, null, null,
                List.of(), Instant.parse("2026-12-08T10:00:00Z"), "ACTIVE", "T1", Map.of(), size, used, status);
    }
}

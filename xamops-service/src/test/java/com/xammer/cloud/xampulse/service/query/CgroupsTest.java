package com.xammer.cloud.xampulse.service.query;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Where a process runs, from the cgroup shapes Linux hosts actually have. */
class CgroupsTest {

    private static final String ID = "bbbfbd3ba3e42bd960461e72b8306746f39b0bd17b25b311422ea062ad527a19";

    @Test
    void aContainerIsFoundWhateverTheDriverOrCgroupVersion() {
        assertEquals(ID, Cgroups.parse("0::/system.slice/docker-" + ID + ".scope").containerId(), "cgroup v2, systemd driver");
        assertEquals(ID, Cgroups.parse("0::/docker/" + ID).containerId(), "cgroupfs driver");
        assertEquals(ID, Cgroups.parse("0::/kubepods.slice/kubepods-burstable.slice/kubepods-burstable-podabc.slice/cri-containerd-" + ID + ".scope").containerId());
        assertEquals(ID, Cgroups.parse("12:cpu,cpuacct:/docker/" + ID + "\n11:memory:/docker/" + ID).containerId(), "cgroup v1, one line per controller");
        assertNull(Cgroups.parse("0::/system.slice/docker-" + ID + ".scope").unit(), "a container process is not a host service");
        // An agent inside its own cgroup namespace (as the 1.4.3 collector reported under Docker Desktop) sees paths
        // relative to its own cgroup; the host itself is "/../..".
        assertEquals(ID, Cgroups.parse("0::/../" + ID).containerId(), "relative to the agent's cgroup namespace");
        assertEquals(new Cgroups.Where(null, null), Cgroups.parse("0::/../.."));
    }

    @Test
    void aHostProcessGetsItsSystemdServiceAndNothingIsGuessed() {
        Cgroups.Where w = Cgroups.parse("0::/system.slice/upwind-agent.service");
        assertNull(w.containerId());
        assertEquals("upwind-agent.service", w.unit());
        assertEquals("xampulse-agent.service", Cgroups.parse("0::/system.slice/xampulse-agent.service").unit());
        assertNull(Cgroups.parse("0::/user.slice/user-1000.slice/session-3.scope").unit(), "a login session is no service");
        assertEquals(new Cgroups.Where(null, null), Cgroups.parse(""));
        assertEquals(new Cgroups.Where(null, null), Cgroups.parse(null));
        assertNull(Cgroups.parse("0::/system.slice/docker-1234.scope").containerId(), "a short id is not a container id");
    }

    @Test
    void containerCpuComesFromTheCountersIncrease() {
        // UAT, 25 Nov 05:48: xamops-service used 0.82 cores.
        assertEquals(82.0, ContainerCpu.pctOfOneCpu(1_000_000_000d, 1_000_000_000d + 49_200_000_000d, 60_000), 1e-9, "49.2 s of CPU in 60 s");
        assertNull(ContainerCpu.pctOfOneCpu(5e9, 1e9, 60_000), "a counter that went down (a restart) gives no value");
        assertNull(ContainerCpu.pctOfOneCpu(1e9, 2e9, 0));
        assertEquals(82.0, ContainerCpu.fromRate(820_000_000d), 1e-9);
    }
}

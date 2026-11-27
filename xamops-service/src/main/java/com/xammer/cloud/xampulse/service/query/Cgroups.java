package com.xammer.cloud.xampulse.service.query;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a process runs, read from its cgroup (the hostmetrics {@code process.cgroup} attribute, agent 1.4.3 and later):
 * the Docker, containerd or CRI-O container it is in, or the systemd service of a process on the host.
 *
 * <p>Shapes seen: cgroup v2 with the systemd driver {@code 0::/system.slice/docker-<id>.scope}, the cgroupfs driver
 * {@code 0::/docker/<id>}, Kubernetes {@code /kubepods.slice/.../cri-containerd-<id>.scope}, and v1 files with one line
 * per controller ({@code 12:cpu,cpuacct:/docker/<id>}). A host process: {@code 0::/system.slice/upwind-agent.service}.
 */
public final class Cgroups {

    /** containerId: the 64-character id, or null; unit: the systemd service (for a process not in a container), or null. */
    public record Where(String containerId, String unit) {
        static final Where NOWHERE = new Where(null, null);
    }

    private static final Pattern CONTAINER = Pattern.compile("(?:^|[/:-])([0-9a-f]{64})(?:\\.scope)?(?=$|[/\\n])");
    private static final Pattern UNIT = Pattern.compile("/([A-Za-z0-9@_.:\\\\-]+\\.service)(?=$|[/\\n])");

    private Cgroups() {}

    public static Where parse(String cgroup) {
        if (cgroup == null || cgroup.isBlank()) {
            return Where.NOWHERE;
        }
        Matcher c = CONTAINER.matcher(cgroup);
        if (c.find()) {
            return new Where(c.group(1), null);
        }
        Matcher u = UNIT.matcher(cgroup);
        String unit = null;
        while (u.find()) {
            unit = u.group(1); // the deepest service in the path
        }
        return new Where(null, unit);
    }
}

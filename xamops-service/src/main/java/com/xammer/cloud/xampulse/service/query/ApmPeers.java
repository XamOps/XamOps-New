package com.xammer.cloud.xampulse.service.query;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What the APM map draws. An eBPF tracer (Grafana Beyla) traces every process on a host, so next to the apps come host
 * daemons and agents; and an app that scans AWS calls hundreds of API endpoints (each service in each region). Both
 * are real, but drawn one by one they hide the apps. These rules say which services are system processes, which
 * remote hosts are AWS APIs (grouped into one node, broken down by AWS service and region), and which calls are a
 * process talking to itself (loopback, not drawn).
 */
public final class ApmPeers {

    /** Host daemons and agents by process name: exact names and prefixes. Apps never use these names. */
    private static final Set<String> SYSTEM = Set.of("dockerd", "containerd", "chronyd", "ntpd", "systemd", "systemd-resolved",
            "systemd-networkd", "systemd-journald", "systemd-logind", "sshd", "snapd", "cron", "crond", "rsyslogd", "amazon-ssm-agent",
            "ssm-agent-worker", "ssm-session-worker", "amazon-cloudwatch-agent", "kubelet", "kube-proxy", "beyla", "runner.listener",
            "runner.worker", "multipathd", "irqbalance", "polkitd", "networkd-dispatcher", "unattended-upgrade", "packagekitd",
            "aws-node", "dd-agent", "google_guest_agent", "google_osconfig_agent", "waagent");
    private static final List<String> SYSTEM_PREFIXES = List.of("containerd-shim", "upwind-", "xampulse-", "falco", "datadog-",
            "newrelic-", "otelcol");
    private static final Pattern REGION = Pattern.compile("^[a-z]{2}(-gov|-iso[a-z]?)?-[a-z]+-\\d$");
    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    /** An IPv6 literal as spans carry it (two or more colons; hex digits, and a dotted tail for a mapped IPv4). */
    private static final Pattern IPV6 = Pattern.compile("^(?=.*:.*:)[0-9A-Fa-f:.]{2,45}$");
    /**
     * Azure Resource Manager (management.azure.com): every path starts /subscriptions/{subscription GUID}. Matched on a raw
     * path or on a request as the APM pages show it ("GET /subscriptions/{id}/providers/Microsoft.Security/alerts").
     */
    private static final Pattern AZURE_ARM = Pattern.compile("^(?:[A-Z]+ )?/subscriptions/(?:[0-9a-fA-F-]{36}|\\{id\\})(?:/.*)?$");

    private ApmPeers() {}

    /** Whether the address is a bare IPv4 address (an eBPF tracer often sees no host name for an HTTPS call). */
    public static boolean isIp(String peer) {
        return peer != null && (IPV4.matcher(peer).matches() || IPV6.matcher(peer).matches());
    }

    /**
     * A host name that only restates its address, so it names nothing: EC2's own names (ip-10-30-21-26.ap-south-1.
     * compute.internal, ec2-3-1-2-3.compute-1.amazonaws.com) and the like, whose first label holds the address.
     */
    public static boolean restatesAddress(String name, String ip) {
        if (name == null || ip == null || !IPV4.matcher(ip).matches()) {
            return false;
        }
        String first = name.split("\\.", 2)[0];
        return first.contains(ip.replace('.', '-')) || name.startsWith(ip + ".");
    }

    /**
     * A well-known API recognised from the paths called on an address, or null. Only for bare IPs, where it is the
     * only name there is: Azure Resource Manager is recognised by its /subscriptions/{id}/providers/Microsoft.* paths.
     */
    public static String recognizeApi(List<String> paths) {
        if (paths == null) {
            return null;
        }
        long arm = paths.stream().filter(p -> p != null && AZURE_ARM.matcher(p).matches()).count();
        return arm > 0 && arm * 2 >= paths.stream().filter(p -> p != null && !p.isEmpty()).count() ? "Azure Resource Manager" : null;
    }

    /** RFC 1918, carrier-grade NAT, link-local and IPv6 unique-local / link-local addresses. */
    public static boolean isPrivate(String ip) {
        if (ip == null) {
            return false;
        }
        String p = ip.toLowerCase(Locale.ROOT);
        if (p.contains(":")) {
            return p.startsWith("fc") || p.startsWith("fd") || p.startsWith("fe8") || p.startsWith("fe9") || p.startsWith("fea") || p.startsWith("feb");
        }
        String[] o = p.split("\\.");
        if (o.length != 4) {
            return false;
        }
        int a;
        int b;
        try {
            a = Integer.parseInt(o[0]);
            b = Integer.parseInt(o[1]);
        } catch (NumberFormatException e) {
            return false;
        }
        return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 100 && b >= 64 && b <= 127) || (a == 169 && b == 254);
    }

    /** A host daemon or agent rather than an app. */
    public static boolean isSystem(String service) {
        if (service == null) {
            return false;
        }
        String s = service.toLowerCase(Locale.ROOT);
        return SYSTEM.contains(s) || SYSTEM_PREFIXES.stream().anyMatch(s::startsWith);
    }

    /** A call to the same machine or container (127.0.0.0/8, ::1, localhost): not drawn on the map. */
    public static boolean isLoopback(String peer) {
        if (peer == null || peer.isEmpty()) {
            return false;
        }
        String p = peer.toLowerCase(Locale.ROOT);
        return p.equals("localhost") || p.equals("::1") || p.equals("[::1]") || p.startsWith("127.") && IPV4.matcher(p).matches();
    }

    /** Where something the map draws is: on the caller's own host, in the account's network, or on the internet. */
    public static final String SAME_HOST = "SAME_HOST";
    public static final String NETWORK = "NETWORK";
    public static final String INTERNET = "INTERNET";

    /** An address with a port: 10.1.2.3:8080, [fd00::1]:443, localhost:3000. */
    private static final Pattern WITH_PORT = Pattern.compile("^(\\[[0-9A-Fa-f:.]+\\]|[^:\\[\\]]+):\\d{1,5}$");
    /** Host names that only resolve inside a network: a single label (a container or compose name) or an internal zone. */
    private static final Pattern INTERNAL_NAME = Pattern.compile("^[^.]+$|\\.(internal|local|localdomain|lan|intranet|corp|home|svc|cluster\\.local|consul)$");

    /** The host of an address that may carry a port ("10.1.2.3:8080" is 10.1.2.3), without IPv6 brackets. */
    public static String hostOf(String peer) {
        if (peer == null) {
            return "";
        }
        String h = WITH_PORT.matcher(peer).matches() ? peer.substring(0, peer.lastIndexOf(':')) : peer;
        return h.startsWith("[") && h.endsWith("]") ? h.substring(1, h.length() - 1) : h;
    }

    /**
     * Where a remote host or caller is, from its address or name as the tracer recorded it: {@link #SAME_HOST} for
     * loopback (with or without a port), {@link #NETWORK} for a private address or a name that only resolves inside a
     * network (one label, or an internal zone such as .internal or .svc), else {@link #INTERNET}.
     */
    public static String placeOf(String peer) {
        String h = hostOf(peer).toLowerCase(Locale.ROOT);
        if (isLoopback(h)) {
            return SAME_HOST;
        }
        if (isIp(h)) {
            return isPrivate(h) ? NETWORK : INTERNET;
        }
        return h.isEmpty() || INTERNAL_NAME.matcher(h).find() ? NETWORK : INTERNET;
    }

    /** An AWS API endpoint: its service and region ("global" when the endpoint has none). */
    public record AwsApi(String service, String region) {}

    /**
     * The AWS service and region an endpoint belongs to, or null when it is not an AWS API. Shapes: ec2.ap-south-1.amazonaws.com,
     * api.pricing.us-east-1.amazonaws.com (pricing), sts.amazonaws.com (global), bucket.s3.amazonaws.com and
     * s3.eu-west-1.amazonaws.com (s3), the .amazonaws.com.cn and dual-stack .api.aws domains, and the instance's link-local
     * endpoints (instance metadata 169.254.169.254, Amazon Time Sync 169.254.169.123, the VPC resolver 169.254.169.253).
     */
    public static AwsApi awsApi(String peer) {
        if (peer == null) {
            return null;
        }
        String h = peer.toLowerCase(Locale.ROOT);
        // The link-local endpoints every EC2 instance has: its metadata and credentials, Amazon Time Sync, the VPC resolver.
        switch (h) {
            case "169.254.169.254", "fd00:ec2::254" -> {
                return new AwsApi("instance metadata", "this instance");
            }
            case "169.254.169.123", "fd00:ec2::123" -> {
                return new AwsApi("time sync", "this instance");
            }
            case "169.254.169.253", "fd00:ec2::253" -> {
                return new AwsApi("vpc dns", "this instance");
            }
            default -> {
                // an endpoint name, below
            }
        }
        String rest;
        if (h.endsWith(".amazonaws.com")) {
            rest = h.substring(0, h.length() - ".amazonaws.com".length());
        } else if (h.endsWith(".amazonaws.com.cn")) {
            rest = h.substring(0, h.length() - ".amazonaws.com.cn".length());
        } else if (h.endsWith(".api.aws")) {
            rest = h.substring(0, h.length() - ".api.aws".length());
        } else {
            return null;
        }
        String[] labels = rest.split("\\.");
        String region = "global";
        int regionAt = -1;
        for (int i = 0; i < labels.length; i++) {
            if (REGION.matcher(labels[i]).matches()) {
                region = labels[i];
                regionAt = i;
                break;
            }
        }
        for (String l : labels) {
            if (l.equals("s3") || l.startsWith("s3-")) {
                return new AwsApi("s3", region);
            }
        }
        String service = regionAt > 0 ? labels[regionAt - 1] : labels[0];
        return service.isEmpty() ? null : new AwsApi(service, region);
    }
}

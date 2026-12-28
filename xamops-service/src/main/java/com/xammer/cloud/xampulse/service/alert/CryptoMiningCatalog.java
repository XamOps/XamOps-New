package com.xammer.cloud.xampulse.service.alert;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
/**
 * The curated lists of the crypto-mining alert, in one place: miner and loader process names, mining pool ports and
 * mining pool domains, the agent's own processes (never candidates) and the suggested next steps of its incident.
 */
public final class CryptoMiningCatalog {
    private CryptoMiningCatalog() {}
    /**
     * Miner and miner-loader executables (lower case). A name matches when it equals one, or starts with one followed by
     * "-", "_", "." or a digit ("xmrig-6.21.0", "kinsing2"), so "xmrigger" or "minerdb" do not.
     */
    public static final List<String> MINER_NAMES = List.of("xmrig", "xmr-stak", "minerd", "cpuminer", "ccminer", "t-rex", "nbminer",
            "lolminer", "phoenixminer", "ethminer", "teamredminer", "srbminer", "nanominer", "bzminer", "kdevtmpfsi", "kinsing",
            "kthreaddi", "sysrv");
    /** Outbound ports of mining pools (stratum). 8888 and 9999 are left out: common for HTTP-alt, proxies and admin consoles. */
    public static final List<Integer> POOL_PORTS = List.of(3333, 4444, 5555, 7777, 14433, 14444, 45700);
    /** Mining pool domains: a name matches when it equals one or ends with "." and one. */
    public static final List<String> POOL_DOMAIN_SUFFIXES = List.of("nanopool.org", "supportxmr.com", "minexmr.com", "hashvault.pro",
            "2miners.com", "f2pool.com", "nicehash.com", "moneroocean.stream", "c3pool.com", "herominers.com", "xmrpool.eu",
            "unmineable.com");
    /** The agent's own processes, never candidates (as HostAppSignals.AGENT_PREFIXES). */
    public static final List<String> AGENT_PREFIXES = List.of("otelcol", "xampulse", "xamops", "beyla");
    private static final String DELETED = " (deleted)";
    /**
     * The miner list as one regular expression over the lower-cased executable name, for Java and bound as a parameter to
     * ClickHouse's {@code match()} (RE2). The kernel's " (deleted)" suffix of a binary removed after it started is allowed,
     * as {@link #minerName} strips it.
     */
    public static final String MINER_REGEX = "^(?:" + String.join("|", MINER_NAMES) + ")(?:[-_.0-9].*| \\(deleted\\))?$";
    static final Pattern MINER = Pattern.compile(MINER_REGEX);
    /** The last sentence of the incident text. */
    public static final String NEXT_STEPS = " Suggested next steps (XamPulse runs nothing): isolate the server (tighten its security group"
            + " or take it out of its load balancer), stop the process and remove its file and whatever restarts it (cron entry, service,"
            + " container), rotate the keys and passwords on this server, and find how it got in (SSH logins, exposed ports, recent"
            + " deploys or images).";
    /** Whether an executable name is on the miner list (case-insensitive; a trailing " (deleted)" is stripped first). */
    public static boolean minerName(String name) {
        if (name == null) {
            return false;
        }
        String n = name.trim().toLowerCase(Locale.ROOT);
        if (n.endsWith(DELETED)) {
            n = n.substring(0, n.length() - DELETED.length()).trim();
        }
        return !n.isEmpty() && MINER.matcher(n).matches();
    }
    /** Whether a looked-up name is a mining pool's (the name, lower-cased, without a trailing dot). */
    public static boolean poolDomain(String name) {
        if (name == null) {
            return false;
        }
        String n = name.trim().toLowerCase(Locale.ROOT);
        while (n.endsWith(".")) {
            n = n.substring(0, n.length() - 1);
        }
        if (n.isEmpty()) {
            return false;
        }
        for (String s : POOL_DOMAIN_SUFFIXES) {
            if (n.equals(s) || n.endsWith("." + s)) {
                return true;
            }
        }
        return false;
    }
    public static boolean poolPort(int port) {
        return POOL_PORTS.contains(port);
    }
    /** The agent's own processes (otelcol-contrib, xampulse-agent, ...). */
    public static boolean agentName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String n = name.toLowerCase(Locale.ROOT);
        return AGENT_PREFIXES.stream().anyMatch(n::startsWith);
    }
}

package com.xammer.cloud.xampulse.service.agent;

import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.agent.HeartbeatRequest;
import com.xammer.cloud.xampulse.service.platform.ClickHouseWrites;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Keeps the DNS answers agents report (which name each address was looked up as) in {@code xp_dns_names}, for the
 * tenant and host the agent's own token names. What the agent sent is checked, not trusted: only literal IP
 * addresses (never resolved here) and well-formed host names are kept, at most {@link #MAX_PER_BEAT} a heartbeat,
 * with times clamped to the last day. A failed write loses those names until the agent sends them again (it resends
 * names still in use every 10 minutes) and never fails the heartbeat.
 */
@Service("xpDnsNameRecorder")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class DnsNameRecorder {

    private static final Logger log = LoggerFactory.getLogger(DnsNameRecorder.class);

    static final int MAX_PER_BEAT = 500;
    static final List<String> COLUMNS = List.of("tenant_id", "instance_id", "ip", "name", "last_seen");
    private static final Pattern IPV4 = Pattern.compile("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9a-f:.]{2,45}$");
    /** A host name of two or more labels, as DNS allows (letters, digits, hyphens, underscores), not a reverse lookup. */
    private static final Pattern NAME = Pattern.compile("^(?=.{3,253}$)([a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?\\.)+[a-z0-9_]([a-z0-9-]{0,61}[a-z0-9])?$");

    private final ClickHouseWrites writes;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public DnsNameRecorder(ClickHouseWrites writes) {
        this(writes, Clock.systemUTC());
    }

    DnsNameRecorder(ClickHouseWrites writes, Clock clock) {
        this.writes = writes;
        this.clock = clock;
    }

    /** Stores what the heartbeat carried; returns how many pairs were kept. */
    public int record(XpAgent agent, List<HeartbeatRequest.DnsName> names) {
        if (agent == null || agent.getCloudAccountId() == null || agent.getInstanceId() == null || names == null || names.isEmpty()) {
            return 0;
        }
        List<List<Object>> rows = rows(agent.getCloudAccountId(), agent.getInstanceId(), names, clock.instant());
        if (rows.isEmpty()) {
            return 0;
        }
        try {
            writes.insert("xp_dns_names", COLUMNS, rows);
            return rows.size();
        } catch (Exception e) {
            log.warn("XamPulse: could not store {} DNS names from {}: {}", rows.size(), agent.getInstanceId(), e.getMessage());
            return 0;
        }
    }

    static List<List<Object>> rows(long tenant, String instanceId, List<HeartbeatRequest.DnsName> names, Instant now) {
        Instant oldest = now.minus(Duration.ofDays(1));
        Set<String> seen = new LinkedHashSet<>();
        List<List<Object>> out = new ArrayList<>();
        for (HeartbeatRequest.DnsName n : names) {
            if (out.size() == MAX_PER_BEAT) {
                break;
            }
            if (n == null) {
                continue;
            }
            String ip = ip(n.ip());
            String name = name(n.name());
            if (ip == null || name == null || !seen.add(ip + " " + name)) {
                continue;
            }
            Instant at = n.seenAt() == null ? now : Instant.ofEpochSecond(n.seenAt());
            if (at.isAfter(now)) {
                at = now;
            }
            if (at.isBefore(oldest)) {
                at = oldest;
            }
            out.add(List.of(tenant, instanceId, ip, name, at));
        }
        return out;
    }

    /** The address in its usual written form, or null when it is not a literal IPv4 or IPv6 address. */
    static String ip(String v) {
        if (v == null || v.length() > 45) {
            return null;
        }
        String s = v.trim().toLowerCase(Locale.ROOT);
        if (IPV4.matcher(s).matches()) {
            return s;
        }
        if (!s.contains(":") || !IPV6.matcher(s).matches()) {
            return null;
        }
        try {
            // In brackets the JDK accepts only an IPv6 literal and never resolves a name; written back in short form.
            InetAddress a = InetAddress.getByName("[" + s + "]");
            return a instanceof java.net.Inet6Address ? shortV6(a.getAddress()) : a.getHostAddress();
        } catch (Exception e) {
            return null;
        }
    }

    static String name(String v) {
        if (v == null) {
            return null;
        }
        String s = v.trim().toLowerCase(Locale.ROOT);
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return NAME.matcher(s).matches() && !s.endsWith(".arpa") && !IPV4.matcher(s).matches() ? s : null;
    }

    /** RFC 5952 form (the one spans carry): lower case, leading zeros dropped, the longest run of zero groups as "::". */
    static String shortV6(byte[] b) {
        int[] g = new int[8];
        for (int i = 0; i < 8; i++) {
            g[i] = ((b[2 * i] & 0xff) << 8) | (b[2 * i + 1] & 0xff);
        }
        int best = -1;
        int bestLen = 1;
        for (int i = 0; i < 8; ) {
            if (g[i] != 0) {
                i++;
                continue;
            }
            int j = i;
            while (j < 8 && g[j] == 0) {
                j++;
            }
            if (j - i > bestLen) {
                best = i;
                bestLen = j - i;
            }
            i = j;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i == best) {
                sb.append("::");
                i += bestLen - 1;
                continue;
            }
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ':') {
                sb.append(':');
            }
            sb.append(Integer.toHexString(g[i]));
        }
        return sb.toString();
    }
}

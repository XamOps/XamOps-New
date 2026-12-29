package com.xammer.cloud.xampulse.service.security;

import com.xammer.cloud.xampulse.domain.XpHostSecurityAllow;
import com.xammer.cloud.xampulse.dto.XpHostSecurityAllowList;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpHostSecurityAllowRepository;
import com.xammer.cloud.xampulse.service.query.ApmPeers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Per-account allow-lists of the host security rules. An allow-listed network silences every SSH rule for a source IP
 * inside it; an allow-listed user silences the rules whose subject is that user. Callers check access to the account
 * first; every read and write here is keyed by it, so one account's list never applies to another.
 *
 * <p>
 * Limits: {@value #MAX_ENTRIES} networks and {@value #MAX_ENTRIES} users; IPv4 prefix at least /{@value #MIN_V4_PREFIX},
 * IPv6 at least /{@value #MIN_V6_PREFIX}; a bare IP is stored as /32 or /128, a network with its host bits cleared.
 * Addresses are parsed only as literals ({@link ApmPeers#isIp}, octets up to 255, {@link InetAddress#ofLiteral}), so
 * neither a saved entry nor log text can cause a DNS lookup.
 */
@Service("xpHostSecurityAllowListService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class HostSecurityAllowListService {

    static final int MAX_ENTRIES = 100;
    static final int MIN_V4_PREFIX = 8;
    static final int MIN_V6_PREFIX = 32;
    static final int MAX_NOTE = 200;
    static final Pattern USER = Pattern.compile("^[A-Za-z0-9_][A-Za-z0-9_.@-]{0,63}$");
    private static final Pattern PREFIX = Pattern.compile("^[0-9]{1,3}$");

    private final XpHostSecurityAllowRepository repo;
    private final Clock clock;

    @Autowired
    public HostSecurityAllowListService(XpHostSecurityAllowRepository repo) {
        this(repo, Clock.systemUTC());
    }

    HostSecurityAllowListService(XpHostSecurityAllowRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    /** The account's allow-lists, networks and users each sorted by value. */
    @Transactional(readOnly = true)
    public XpHostSecurityAllowList list(Long accountId) {
        List<XpHostSecurityAllowList.Entry> cidrs = new ArrayList<>();
        List<XpHostSecurityAllowList.Entry> users = new ArrayList<>();
        for (XpHostSecurityAllow row : rows(accountId)) {
            XpHostSecurityAllowList.Entry e = new XpHostSecurityAllowList.Entry(row.getValue(), row.getNote());
            if (XpHostSecurityAllow.KIND_CIDR.equals(row.getKind())) {
                cidrs.add(e);
            } else if (XpHostSecurityAllow.KIND_USER.equals(row.getKind())) {
                users.add(e);
            }
        }
        return new XpHostSecurityAllowList(List.copyOf(cidrs), List.copyOf(users));
    }

    /**
     * Replaces the account's allow-lists. Every entry is checked first; any error rejects the whole request with all
     * errors listed ({@code XP_INVALID_REQUEST}, 400). Entries are stored normalised; a repeat of the same value is
     * kept once. Returns what was stored.
     */
    @Transactional
    public XpHostSecurityAllowList replace(Long accountId, XpHostSecurityAllowList input, String actor) {
        List<String> errors = new ArrayList<>();
        List<XpHostSecurityAllowList.Entry> cidrIn = input == null || input.cidrs() == null ? List.of() : input.cidrs();
        List<XpHostSecurityAllowList.Entry> userIn = input == null || input.users() == null ? List.of() : input.users();
        if (cidrIn.size() > MAX_ENTRIES) {
            errors.add("At most " + MAX_ENTRIES + " networks.");
        }
        if (userIn.size() > MAX_ENTRIES) {
            errors.add("At most " + MAX_ENTRIES + " users.");
        }
        Map<String, XpHostSecurityAllowList.Entry> cidrs = new LinkedHashMap<>();
        for (XpHostSecurityAllowList.Entry e : cidrIn) {
            String raw = e == null || e.value() == null ? "" : e.value().trim();
            String cidr = normaliseCidr(raw);
            if (cidr == null) {
                errors.add("Network " + abbreviate(raw) + " must be an IP address or CIDR, with an IPv4 prefix of at least /"
                        + MIN_V4_PREFIX + " or an IPv6 prefix of at least /" + MIN_V6_PREFIX + ".");
                continue;
            }
            String note = note(e.note(), errors);
            cidrs.putIfAbsent(cidr, new XpHostSecurityAllowList.Entry(cidr, note));
        }
        Map<String, XpHostSecurityAllowList.Entry> users = new LinkedHashMap<>();
        for (XpHostSecurityAllowList.Entry e : userIn) {
            String raw = e == null || e.value() == null ? "" : e.value().trim();
            if (!USER.matcher(raw).matches()) {
                errors.add("User " + abbreviate(raw) + " must be 1-64 letters, digits, '_', '.', '@' or '-', "
                        + "not starting with '.', '@' or '-'.");
                continue;
            }
            String note = note(e.note(), errors);
            users.putIfAbsent(raw, new XpHostSecurityAllowList.Entry(raw, note));
        }
        if (!errors.isEmpty()) {
            throw new XamPulseException("XP_INVALID_REQUEST", 400, errors.get(0), Map.of("errors", List.copyOf(errors)));
        }

        repo.deleteByCloudAccountId(accountId);
        repo.flush(); // the deletes reach the database before the inserts that may reuse their values
        Instant now = clock.instant();
        List<XpHostSecurityAllow> rows = new ArrayList<>();
        cidrs.values().forEach(e -> rows.add(row(accountId, XpHostSecurityAllow.KIND_CIDR, e, actor, now)));
        users.values().forEach(e -> rows.add(row(accountId, XpHostSecurityAllow.KIND_USER, e, actor, now)));
        repo.saveAll(rows);

        Comparator<XpHostSecurityAllowList.Entry> byValue = Comparator.comparing(XpHostSecurityAllowList.Entry::value);
        return new XpHostSecurityAllowList(cidrs.values().stream().sorted(byValue).toList(),
                users.values().stream().sorted(byValue).toList());
    }

    /** The account's allow-lists as a matcher for one evaluation. */
    @Transactional(readOnly = true)
    public AllowList matcher(Long accountId) {
        List<IpAddressMatcher> networks = new ArrayList<>();
        List<String> users = new ArrayList<>();
        for (XpHostSecurityAllow row : rows(accountId)) {
            if (XpHostSecurityAllow.KIND_CIDR.equals(row.getKind())) {
                String cidr = normaliseCidr(row.getValue()); // only literals reach IpAddressMatcher
                if (cidr != null) {
                    networks.add(new IpAddressMatcher(cidr));
                }
            } else if (XpHostSecurityAllow.KIND_USER.equals(row.getKind())
                    && row.getValue() != null && USER.matcher(row.getValue()).matches()) {
                users.add(row.getValue());
            }
        }
        return new AllowList(networks, users);
    }

    /** An account's allow-lists, fixed at the time they were read. */
    public static final class AllowList {

        public static final AllowList EMPTY = new AllowList(List.of(), List.of());

        private final List<IpAddressMatcher> networks;
        private final Set<String> users;

        AllowList(List<IpAddressMatcher> networks, List<String> users) {
            this.networks = List.copyOf(networks);
            this.users = Set.copyOf(users);
        }

        /** Whether the IP literal lies in an allow-listed network. False for anything that is not an IP literal. */
        public boolean allowsIp(String ip) {
            if (networks.isEmpty() || parseIp(ip) == null) {
                return false;
            }
            for (IpAddressMatcher m : networks) {
                try {
                    if (m.matches(ip)) {
                        return true;
                    }
                } catch (RuntimeException e) {
                    return false;
                }
            }
            return false;
        }

        /** Whether the user name is allow-listed (exact, case-sensitive, as Linux user names are). */
        public boolean allowsUser(String user) {
            return user != null && users.contains(user);
        }

        public boolean isEmpty() {
            return networks.isEmpty() && users.isEmpty();
        }
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private List<XpHostSecurityAllow> rows(Long accountId) {
        if (accountId == null) {
            return List.of();
        }
        List<XpHostSecurityAllow> rows = repo.findByCloudAccountIdOrderByKindAscValueAsc(accountId);
        return rows == null ? List.of() : rows.stream().filter(r -> accountId.equals(r.getCloudAccountId())).toList();
    }

    private static XpHostSecurityAllow row(Long accountId, String kind, XpHostSecurityAllowList.Entry e, String actor,
                                           Instant now) {
        XpHostSecurityAllow row = new XpHostSecurityAllow();
        row.setCloudAccountId(accountId);
        row.setKind(kind);
        row.setValue(e.value());
        row.setNote(e.note());
        row.setCreatedBy(actor);
        row.setCreatedAt(now);
        return row;
    }

    /** The trimmed note, null when blank; an error when too long or not printable. */
    private static String note(String raw, List<String> errors) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String note = raw.trim();
        if (note.length() > MAX_NOTE || note.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.UNASSIGNED)) {
            errors.add("A note must be at most " + MAX_NOTE + " printable characters.");
            return null;
        }
        return note;
    }

    /**
     * An IP literal or CIDR as {@code network/prefix} with host bits cleared (bare IP: /32 or /128), or null when it is
     * not one or its prefix is too wide.
     */
    static String normaliseCidr(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 64) {
            return null;
        }
        int slash = raw.indexOf('/');
        String address = slash < 0 ? raw : raw.substring(0, slash);
        InetAddress ip = parseIp(address);
        if (ip == null) {
            return null;
        }
        int bits = ip instanceof Inet4Address ? 32 : 128;
        int prefix = bits;
        if (slash >= 0) {
            String p = raw.substring(slash + 1);
            if (!PREFIX.matcher(p).matches()) {
                return null;
            }
            prefix = Integer.parseInt(p);
        }
        int min = ip instanceof Inet4Address ? MIN_V4_PREFIX : MIN_V6_PREFIX;
        if (prefix < min || prefix > bits) {
            return null;
        }
        byte[] masked = mask(ip.getAddress(), prefix);
        try {
            return InetAddress.getByAddress(masked).getHostAddress() + "/" + prefix;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The address of an IP literal, or null. Checked with {@link ApmPeers#isIp} and octets up to 255 before
     * {@link InetAddress#ofLiteral}, which never resolves a name.
     */
    static InetAddress parseIp(String s) {
        if (s == null || !ApmPeers.isIp(s)) {
            return null;
        }
        if (s.indexOf(':') < 0) {
            for (String octet : s.split("\\.")) {
                if (Integer.parseInt(octet) > 255) {
                    return null;
                }
            }
        }
        try {
            return InetAddress.ofLiteral(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] mask(byte[] address, int prefix) {
        BigInteger value = new BigInteger(1, address);
        int bits = address.length * 8;
        BigInteger hostMask = BigInteger.ONE.shiftLeft(bits - prefix).subtract(BigInteger.ONE);
        byte[] raw = value.andNot(hostMask).toByteArray();
        byte[] out = new byte[address.length];
        int copy = Math.min(raw.length, out.length);
        System.arraycopy(raw, raw.length - copy, out, out.length - copy, copy);
        return out;
    }

    private static String abbreviate(String s) {
        String clean = s.replaceAll("\\p{Cntrl}", "?");
        return clean.length() > 40 ? "'" + clean.substring(0, 40) + "…'" : "'" + clean + "'";
    }
}

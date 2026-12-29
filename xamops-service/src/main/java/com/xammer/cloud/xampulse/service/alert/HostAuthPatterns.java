package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.service.query.ApmPeers;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
/**
 * What the host security rules read in auth logs: the programs, the collected file paths and the line patterns, with
 * the Java parsers the rules use on raw lines.
 *
 * <p>Two forms of the same line reach {@code xp_logs}. A file line ({@code source='file'}, {@code service=''}) holds the
 * whole syslog line: timestamp (traditional {@code Jan  5 10:00:00} or RFC 3339), host, {@code program[pid]: } and the
 * message. A journald line ({@code source='journald'}) holds the message only, with the program in {@code service}
 * (SYSLOG_IDENTIFIER). A line counts only from a collected auth file (not from a container or an app's own file) or
 * from journald under the exact program, so application text that quotes an sshd message never counts.
 *
 * <p>Every regex here is bound as a parameter to ClickHouse ({@code match}, {@code extractGroups}) as well as used in
 * Java, so it keeps to the syntax RE2 and Java share (no look-around, no back-references), as RedactionDefaults does.
 */
public final class HostAuthPatterns {
    private HostAuthPatterns() {
    }
    /** sshd, and sshd-session, which logs the per-connection lines from OpenSSH 9.8 on (Ubuntu 24.10 and later). */
    public static final List<String> SSH_PROGRAMS = List.of("sshd", "sshd-session");
    /** The programs whose lines the event rules read: logins, user and group changes, crontab edits. */
    public static final List<String> EVENT_PROGRAMS = List.of("sshd", "sshd-session", "useradd", "usermod", "gpasswd", "crontab");
    /** journald programs whose lines show a host's auth logs are collected (coverage). */
    public static final List<String> PRESENCE_PROGRAMS = List.of("sshd", "sshd-session", "useradd", "usermod", "gpasswd", "crontab",
            "sudo", "CRON", "cron", "crond");
    /** The agent's default auth and system log files; a line from any other path never counts. */
    public static final List<String> FILE_PATHS = List.of("/var/log/auth.log", "/var/log/secure", "/var/log/syslog", "/var/log/messages");
    /** Admin groups whose new members the admin-group rule reports. */
    public static final Set<String> ADMIN_GROUPS = Set.of("sudo", "wheel", "admin", "docker");
    /** The syslog header of a file line: traditional or RFC 3339 timestamp, then the host name. */
    public static final String HEADER = "^(?:[A-Z][a-z]{2} [ 0-9][0-9] [0-9]{2}:[0-9]{2}:[0-9]{2}"
            + "|[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+(?:Z|[+-][0-9]{2}:?[0-9]{2})) \\S+ ";
    /**
     * One failed SSH login; group 1 the source IP, group 2 the port (empty on old OpenSSH lines without one). The
     * attacker-typed user part of "Failed password" and "Invalid user" is greedy and the address must end the line (bar
     * sshd's own {@code ssh2} or {@code [preauth]}), so a user name typed with spaces and a fake "from IP port" in it
     * cannot move the count to another address. "Connection closed by authenticating user" names an existing user.
     */
    static final String FAILURE = "(?:Failed (?:password|keyboard-interactive/pam) for .* from |Invalid user .* from "
            + "|Connection closed by authenticating user \\S+ )([0-9A-Fa-f:.]+)(?: port ([0-9]+))?(?: ssh2| \\[preauth\\])?$";
    /** A failed login in a journald message. */
    public static final String FAILURE_JOURNALD = "^" + FAILURE;
    /** A failed login in a file line: the header, sshd's tag, the message. */
    public static final String FAILURE_FILE = HEADER + "sshd(?:-session)?\\[[0-9]+\\]: " + FAILURE;
    /** A cheap test that a line may be an event (login, new user, group change, crontab replace). */
    public static final String EVENT_PREFILTER = "Accepted |new user: name=|add '|added by |\\) REPLACE \\(";
    /** A file line from one of the auth programs (coverage). */
    public static final String PRESENCE_FILE = HEADER
            + "(?:sshd|sshd-session|sudo|CRON|cron|crontab|crond|useradd|usermod|gpasswd)(?:\\[[0-9]+\\])?: ";
    /** sshd: a successful login; method, user, IP, port. */
    public static final String ACCEPTED = "^Accepted (password|keyboard-interactive/pam|publickey|gssapi-with-mic|hostbased) for (\\S+) from (\\S+) port ([0-9]+)";
    /** useradd: a user was created; name. */
    public static final String NEW_USER = "^new user: name=([^,\\s]+),";
    /** useradd / usermod: user added to a group; user, group. */
    public static final String GROUP_ADD = "^add '([^']+)' to (?:shadow )?group '([^']+)'";
    /** gpasswd: user added to a group; user, by whom, group. */
    public static final String GPASSWD_ADD = "^user (\\S+) added by (\\S+) to group (\\S+)";
    /** crontab: a crontab was replaced; who ran crontab, whose crontab. */
    public static final String CRON_REPLACE = "^\\((\\S+)\\) REPLACE \\((\\S+)\\)";
    /** pam_unix: an authentication failure; rhost. Recognised for coverage only, never counted (sshd logs the same attempt). */
    public static final String PAM_FAILURE = "authentication failure;.*rhost=(\\S*)";
    /** Java only: a file line's header and program tag; group 1 the program. */
    private static final Pattern FILE_TAG = Pattern.compile(HEADER + "([A-Za-z][A-Za-z0-9_.-]{0,63})(?:\\[[0-9]+\\])?: ");
    private static final Pattern P_FAILURE_JOURNALD = Pattern.compile(FAILURE_JOURNALD);
    private static final Pattern P_FAILURE_FILE = Pattern.compile(FAILURE_FILE);
    private static final Pattern P_ACCEPTED = Pattern.compile(ACCEPTED);
    private static final Pattern P_NEW_USER = Pattern.compile(NEW_USER);
    private static final Pattern P_GROUP_ADD = Pattern.compile(GROUP_ADD);
    private static final Pattern P_GPASSWD_ADD = Pattern.compile(GPASSWD_ADD);
    private static final Pattern P_CRON_REPLACE = Pattern.compile(CRON_REPLACE);
    private static final Pattern P_PAM_FAILURE = Pattern.compile(PAM_FAILURE);
    private static final Pattern SAFE_USER = Pattern.compile("^[A-Za-z0-9_][A-Za-z0-9_.@-]{0,63}$");
    /**
     * Addresses a custom redaction rule is tried on: a public IPv4, one from each private IPv4 range (10/8, 172.16/12
     * including the AWS default VPC 172.31/16, 192.168/16) and an IPv6. Any sample masked means the IP rules cannot
     * judge the account.
     */
    static final List<String> IP_SAMPLES = List.of("203.0.113.7", "10.0.0.5", "172.16.0.5", "172.31.40.20", "192.168.1.10",
            "2001:db8::1");
    /** One failed SSH login. {@code port} is null when the line has none. */
    public record Failure(String ip, String port) {}
    public enum Kind { ACCEPTED, NEW_USER, GROUP_ADD, CRON_REPLACE, PAM_FAILURE }
    /**
     * One auth event, as read from the line (unvalidated). {@code user}: who logged in, was created, was added to a group,
     * or whose crontab was replaced; {@code actor}: who ran gpasswd or crontab; {@code method} for logins; {@code group}
     * for group changes; {@code ip} for logins and PAM failures.
     */
    public record Event(Kind kind, String program, String method, String user, String ip, String port, String group, String actor) {}
    /** The failed SSH login in a line, when it is one from sshd in a collected auth source. */
    public static Optional<Failure> failure(String source, String service, String path, String containerId, String body) {
        if (body == null) {
            return Optional.empty();
        }
        Matcher m;
        if ("journald".equals(source) && SSH_PROGRAMS.contains(service)) {
            m = P_FAILURE_JOURNALD.matcher(body);
        } else if (fileLine(source, service, path, containerId)) {
            m = P_FAILURE_FILE.matcher(body);
        } else {
            return Optional.empty();
        }
        if (!m.find()) {
            return Optional.empty();
        }
        String port = m.group(2);
        return Optional.of(new Failure(m.group(1), port == null || port.isEmpty() ? null : port));
    }
    /** The auth event in a line, when it is one from its own program in a collected auth source. */
    public static Optional<Event> event(String source, String service, String path, String containerId, String body) {
        if (body == null) {
            return Optional.empty();
        }
        String program;
        String message;
        if ("journald".equals(source) && service != null && EVENT_PROGRAMS.contains(service)) {
            program = service;
            message = body;
        } else if (fileLine(source, service, path, containerId)) {
            Matcher tag = FILE_TAG.matcher(body);
            if (!tag.find() || !EVENT_PROGRAMS.contains(tag.group(1))) {
                return Optional.empty();
            }
            program = tag.group(1);
            message = body.substring(tag.end());
        } else {
            return Optional.empty();
        }
        Matcher m;
        switch (program) {
            case "sshd", "sshd-session" -> {
                if ((m = P_ACCEPTED.matcher(message)).find()) {
                    return Optional.of(new Event(Kind.ACCEPTED, program, m.group(1), m.group(2), m.group(3), m.group(4), null, null));
                }
                if ((m = P_PAM_FAILURE.matcher(message)).find()) {
                    return Optional.of(new Event(Kind.PAM_FAILURE, program, null, null, m.group(1), null, null, null));
                }
            }
            case "useradd", "usermod" -> {
                if ("useradd".equals(program) && (m = P_NEW_USER.matcher(message)).find()) {
                    return Optional.of(new Event(Kind.NEW_USER, program, null, m.group(1), null, null, null, null));
                }
                if ((m = P_GROUP_ADD.matcher(message)).find()) {
                    return Optional.of(new Event(Kind.GROUP_ADD, program, null, m.group(1), null, null, m.group(2), null));
                }
            }
            case "gpasswd" -> {
                if ((m = P_GPASSWD_ADD.matcher(message)).find()) {
                    return Optional.of(new Event(Kind.GROUP_ADD, program, null, m.group(1), null, null, m.group(3), m.group(2)));
                }
            }
            case "crontab" -> {
                if ((m = P_CRON_REPLACE.matcher(message)).find()) {
                    return Optional.of(new Event(Kind.CRON_REPLACE, program, null, m.group(2), null, null, null, m.group(1)));
                }
            }
            default -> {
            }
        }
        return Optional.empty();
    }
    private static boolean fileLine(String source, String service, String path, String containerId) {
        return "file".equals(source) && (service == null || service.isEmpty()) && (containerId == null || containerId.isEmpty())
                && path != null && FILE_PATHS.contains(path);
    }
    /** An IPv4 or IPv6 literal (IPv4 octets at most 255). Never resolves a name. */
    public static boolean validIp(String s) {
        if (s == null || !ApmPeers.isIp(s)) {
            return false;
        }
        if (s.contains(":")) {
            return true;
        }
        for (String o : s.split("\\.")) {
            if (Integer.parseInt(o) > 255) {
                return false;
            }
        }
        return true;
    }
    /** A valid address on the internet: not private, link-local, loopback or unspecified. */
    public static boolean publicIp(String s) {
        return validIp(s) && !ApmPeers.isPrivate(s) && !ApmPeers.isLoopback(s) && !"0.0.0.0".equals(s) && !"::".equals(s);
    }
    /** The user name when it is a plain account name, else null (it is then never shown or stored). */
    public static String safeUser(String s) {
        return s != null && SAFE_USER.matcher(s).matches() ? s : null;
    }
    /** Whether any of the account's custom redaction patterns would mask an IP address (an invalid pattern masks nothing). */
    public static boolean maskIps(List<String> customPatterns) {
        if (customPatterns == null) {
            return false;
        }
        for (String p : customPatterns) {
            if (p == null || p.isEmpty()) {
                continue;
            }
            Pattern compiled;
            try {
                compiled = Pattern.compile(p);
            } catch (PatternSyntaxException e) {
                continue;
            }
            for (String ip : IP_SAMPLES) {
                if (compiled.matcher(ip).find()) {
                    return true;
                }
            }
        }
        return false;
    }
}

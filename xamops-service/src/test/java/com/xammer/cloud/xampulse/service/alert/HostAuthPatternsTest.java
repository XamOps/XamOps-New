package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.service.agent.RedactionDefaults;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
/**
 * Auth-log lines as each supported distro writes them, in the file form (whole syslog line) and the journald form
 * (message only, program in {@code service}). Built from the documented OpenSSH (7.4 on Amazon Linux 2, 8.7 on Amazon
 * Linux 2023 and RHEL 9, 8.9 on Ubuntu 22.04, 9.6 on Ubuntu 24.04), shadow-utils and cron formats; real lines are
 * checked in the observe week. {@code {ip}} and {@code {port}} are filled per test.
 */
class HostAuthPatternsTest {
    /** One collected line: where it came from and its body. */
    record Line(String source, String service, String path, String containerId, String body) {
        Line with(String ip, int port) {
            return new Line(source, service, path, containerId, body.replace("{ip}", ip).replace("{port}", String.valueOf(port)));
        }
        Optional<HostAuthPatterns.Failure> failure() {
            return HostAuthPatterns.failure(source, service, path, containerId, body);
        }
        Optional<HostAuthPatterns.Event> event() {
            return HostAuthPatterns.event(source, service, path, containerId, body);
        }
    }
    static Line file(String path, String body) {
        return new Line("file", "", path, "", body);
    }
    static Line journald(String service, String message) {
        return new Line("journald", service, "", "", message);
    }
    /**
     * One distro's attack lines. {@code failures}: the lines of one failed connection ({ip}, {port}); {@code passwordLogin}:
     * deploy logs in with a password from {ip}; {@code rootLogin}: root logs in with a key from {ip}; {@code newUser}: user
     * backdoor created; {@code adminGroup}: backdoor added to an admin group; {@code cronReplace}: backdoor's crontab replaced.
     */
    record Distro(String name, List<Line> failures, List<Line> passwordLogin, List<Line> rootLogin, List<Line> newUser,
                  List<Line> adminGroup, String adminGroupName, List<Line> cronReplace) {}
    static final String AUTH = "/var/log/auth.log";
    static final String SECURE = "/var/log/secure";
    static final String SYSLOG = "/var/log/syslog";
    /** Ubuntu 22.04: rsyslog writes traditional timestamps to /var/log/auth.log; crontab lines go to /var/log/syslog. */
    static final Distro UBUNTU_22 = new Distro("Ubuntu 22.04",
            List.of(
                    file(AUTH, "Jan  5 10:00:02 ip-10-0-1-5 sshd[1203]: Invalid user admin from {ip} port {port}"),
                    file(AUTH, "Jan  5 10:00:03 ip-10-0-1-5 sshd[1203]: Failed password for invalid user admin from {ip} port {port} ssh2"),
                    file(AUTH, "Jan  5 10:00:04 ip-10-0-1-5 sshd[1203]: Connection closed by invalid user admin {ip} port {port} [preauth]"),
                    journald("sshd", "Invalid user admin from {ip} port {port}"),
                    journald("sshd", "Failed password for invalid user admin from {ip} port {port} ssh2")),
            List.of(
                    file(AUTH, "Jan  5 10:01:00 ip-10-0-1-5 sshd[1210]: Accepted password for deploy from {ip} port {port} ssh2"),
                    journald("sshd", "Accepted password for deploy from {ip} port {port} ssh2")),
            List.of(
                    file(AUTH, "Jan  5 10:02:00 ip-10-0-1-5 sshd[1220]: Accepted publickey for root from {ip} port {port} ssh2: RSA SHA256:Zm9vYmFy"),
                    journald("sshd", "Accepted publickey for root from {ip} port {port} ssh2: RSA SHA256:Zm9vYmFy")),
            List.of(
                    file(AUTH, "Jan  5 10:03:00 ip-10-0-1-5 useradd[1300]: new user: name=backdoor, UID=1001, GID=1001, home=/home/backdoor,"
                            + " shell=/bin/bash, from=/dev/pts/0"),
                    journald("useradd", "new user: name=backdoor, UID=1001, GID=1001, home=/home/backdoor, shell=/bin/bash, from=/dev/pts/0")),
            List.of(
                    file(AUTH, "Jan  5 10:03:01 ip-10-0-1-5 usermod[1310]: add 'backdoor' to group 'sudo'"),
                    file(AUTH, "Jan  5 10:03:01 ip-10-0-1-5 usermod[1310]: add 'backdoor' to shadow group 'sudo'"),
                    journald("usermod", "add 'backdoor' to group 'sudo'"),
                    file(AUTH, "Jan  5 10:03:02 ip-10-0-1-5 gpasswd[1320]: user backdoor added by root to group sudo"),
                    journald("gpasswd", "user backdoor added by root to group sudo")),
            "sudo",
            List.of(
                    file(SYSLOG, "Jan  5 10:04:00 ip-10-0-1-5 crontab[1400]: (root) REPLACE (backdoor)"),
                    journald("crontab", "(root) REPLACE (backdoor)")));
    /**
     * Ubuntu 24.04: RFC 3339 timestamps with microseconds in the files. OpenSSH 9.6 still logs as sshd; from 9.8 (Ubuntu
     * 24.10 and later) the per-connection lines come from sshd-session, in both forms.
     */
    static final Distro UBUNTU_24 = new Distro("Ubuntu 24.04",
            List.of(
                    file(AUTH, "2026-01-05T10:00:02.512345+00:00 ip-10-0-2-6 sshd[2201]: Invalid user test from {ip} port {port}"),
                    file(AUTH, "2026-01-05T10:00:03.000101+00:00 ip-10-0-2-6 sshd[2201]: Failed password for invalid user test from {ip} port {port} ssh2"),
                    file(AUTH, "2026-01-05T10:00:03.000201+00:00 ip-10-0-2-6 sshd-session[2201]: Failed password for invalid user test from {ip}"
                            + " port {port} ssh2"),
                    journald("sshd", "Failed password for invalid user test from {ip} port {port} ssh2"),
                    journald("sshd-session", "Failed password for invalid user test from {ip} port {port} ssh2")),
            List.of(
                    file(AUTH, "2026-01-05T10:01:00.100000+00:00 ip-10-0-2-6 sshd[2210]: Accepted keyboard-interactive/pam for deploy from {ip}"
                            + " port {port} ssh2"),
                    journald("sshd", "Accepted keyboard-interactive/pam for deploy from {ip} port {port} ssh2"),
                    journald("sshd-session", "Accepted keyboard-interactive/pam for deploy from {ip} port {port} ssh2")),
            List.of(
                    file(AUTH, "2026-01-05T10:02:00.100000+00:00 ip-10-0-2-6 sshd[2220]: Accepted publickey for root from {ip} port {port} ssh2:"
                            + " ED25519 SHA256:YmFyYmF6"),
                    journald("sshd", "Accepted publickey for root from {ip} port {port} ssh2: ED25519 SHA256:YmFyYmF6")),
            List.of(
                    file(AUTH, "2026-01-05T10:03:00.100000+00:00 ip-10-0-2-6 useradd[2300]: new user: name=backdoor, UID=1001, GID=1001,"
                            + " home=/home/backdoor, shell=/bin/sh, from=/dev/pts/1"),
                    journald("useradd", "new user: name=backdoor, UID=1001, GID=1001, home=/home/backdoor, shell=/bin/sh, from=/dev/pts/1")),
            List.of(
                    file(AUTH, "2026-01-05T10:03:01.100000+00:00 ip-10-0-2-6 usermod[2310]: add 'backdoor' to group 'docker'"),
                    journald("usermod", "add 'backdoor' to group 'docker'")),
            "docker",
            List.of(
                    file(SYSLOG, "2026-01-05T10:04:00.100000+00:00 ip-10-0-2-6 crontab[2400]: (backdoor) REPLACE (backdoor)"),
                    journald("crontab", "(backdoor) REPLACE (backdoor)")));
    /**
     * Amazon Linux 2: OpenSSH 7.4 in /var/log/secure ("Invalid user x from IP port P"; "Connection closed by IP port P
     * [preauth]" carries no user and must not count). shadow-utils' new-user line has no from=. Cron writes to
     * /var/log/cron, which is not collected, so crontab lines come from journald only.
     */
    static final Distro AMAZON_LINUX_2 = new Distro("Amazon Linux 2",
            List.of(
                    file(SECURE, "Jan  5 10:00:01 ip-172-31-5-9 sshd[3301]: Invalid user oracle from {ip} port {port}"),
                    file(SECURE, "Jan  5 10:00:01 ip-172-31-5-9 sshd[3301]: input_userauth_request: invalid user oracle [preauth]"),
                    file(SECURE, "Jan  5 10:00:03 ip-172-31-5-9 sshd[3301]: pam_unix(sshd:auth): authentication failure; logname= uid=0 euid=0"
                            + " tty=ssh ruser= rhost={ip}"),
                    file(SECURE, "Jan  5 10:00:03 ip-172-31-5-9 sshd[3301]: Failed password for invalid user oracle from {ip} port {port} ssh2"),
                    file(SECURE, "Jan  5 10:00:04 ip-172-31-5-9 sshd[3301]: Connection closed by {ip} port {port} [preauth]"),
                    journald("sshd", "Invalid user oracle from {ip} port {port}"),
                    journald("sshd", "Failed password for invalid user oracle from {ip} port {port} ssh2")),
            List.of(
                    file(SECURE, "Jan  5 10:05:00 ip-172-31-5-9 sshd[3310]: Accepted password for deploy from {ip} port {port} ssh2"),
                    journald("sshd", "Accepted password for deploy from {ip} port {port} ssh2")),
            List.of(
                    file(SECURE, "Jan  5 10:05:30 ip-172-31-5-9 sshd[3320]: Accepted publickey for root from {ip} port {port} ssh2: RSA"
                            + " SHA256:cXV4cXV4"),
                    journald("sshd", "Accepted publickey for root from {ip} port {port} ssh2: RSA SHA256:cXV4cXV4")),
            List.of(
                    file(SECURE, "Jan  5 10:06:00 ip-172-31-5-9 useradd[3400]: new user: name=backdoor, UID=1002, GID=1002, home=/home/backdoor,"
                            + " shell=/bin/bash"),
                    journald("useradd", "new user: name=backdoor, UID=1002, GID=1002, home=/home/backdoor, shell=/bin/bash")),
            List.of(
                    file(SECURE, "Jan  5 10:06:01 ip-172-31-5-9 usermod[3410]: add 'backdoor' to group 'wheel'"),
                    journald("usermod", "add 'backdoor' to group 'wheel'")),
            "wheel",
            List.of(journald("crontab", "(root) REPLACE (backdoor)")));
    /** Amazon Linux 2023: no rsyslog, journald only. */
    static final Distro AMAZON_LINUX_2023 = new Distro("Amazon Linux 2023",
            List.of(
                    journald("sshd", "Invalid user pi from {ip} port {port}"),
                    journald("sshd", "Failed password for invalid user pi from {ip} port {port} ssh2"),
                    journald("sshd", "Connection closed by invalid user pi {ip} port {port} [preauth]")),
            List.of(journald("sshd", "Accepted password for deploy from {ip} port {port} ssh2")),
            List.of(journald("sshd", "Accepted publickey for root from {ip} port {port} ssh2: ECDSA SHA256:enp6eno")),
            List.of(journald("useradd", "new user: name=backdoor, UID=1003, GID=1003, home=/home/backdoor, shell=/bin/bash, from=/dev/pts/1")),
            List.of(journald("gpasswd", "user backdoor added by ec2-user to group wheel")),
            "wheel",
            List.of(journald("crontab", "(backdoor) REPLACE (backdoor)")));
    /** RHEL 9: /var/log/secure and journald; cron to /var/log/cron (not collected), so journald only. */
    static final Distro RHEL_9 = new Distro("RHEL 9",
            List.of(
                    file(SECURE, "Jan 15 10:00:01 rhel9-web sshd[4401]: Failed password for root from {ip} port {port} ssh2"),
                    file(SECURE, "Jan 15 10:00:04 rhel9-web sshd[4401]: Connection closed by authenticating user root {ip} port {port} [preauth]"),
                    journald("sshd", "Failed password for root from {ip} port {port} ssh2"),
                    journald("sshd", "Connection closed by authenticating user root {ip} port {port} [preauth]")),
            List.of(
                    file(SECURE, "Jan 15 10:01:00 rhel9-web sshd[4410]: Accepted password for deploy from {ip} port {port} ssh2"),
                    journald("sshd", "Accepted password for deploy from {ip} port {port} ssh2")),
            List.of(
                    file(SECURE, "Jan 15 10:02:00 rhel9-web sshd[4420]: Accepted publickey for root from {ip} port {port} ssh2: RSA SHA256:aGVsbG8"),
                    journald("sshd", "Accepted publickey for root from {ip} port {port} ssh2: RSA SHA256:aGVsbG8")),
            List.of(
                    file(SECURE, "Jan 15 10:03:00 rhel9-web useradd[4500]: new user: name=backdoor, UID=1001, GID=1001, home=/home/backdoor,"
                            + " shell=/bin/bash, from=/dev/pts/0"),
                    journald("useradd", "new user: name=backdoor, UID=1001, GID=1001, home=/home/backdoor, shell=/bin/bash, from=/dev/pts/0")),
            List.of(
                    file(SECURE, "Jan 15 10:03:01 rhel9-web usermod[4510]: add 'backdoor' to group 'wheel'"),
                    journald("usermod", "add 'backdoor' to group 'wheel'")),
            "wheel",
            List.of(journald("crontab", "(root) REPLACE (backdoor)")));
    static final List<Distro> DISTROS = List.of(UBUNTU_22, UBUNTU_24, AMAZON_LINUX_2, AMAZON_LINUX_2023, RHEL_9);
    static final String ATTACK = "Failed password for root from 1.2.3.4 port 22 ssh2";
    /** Lines that must not fire any rule: parsed to nothing, or to a kind or value no rule fires on. */
    static final List<Line> BENIGN = List.of(
            file(AUTH, "Jan  5 11:00:00 ip-10-0-1-5 sshd[5001]: Accepted publickey for ec2-user from 10.0.0.5 port 50022 ssh2: ED25519 SHA256:eA"),
            journald("sshd", "Accepted publickey for ec2-user from 10.0.0.5 port 50022 ssh2: ED25519 SHA256:eA"),
            file(AUTH, "Jan  5 11:00:00 ip-10-0-1-5 sshd[5001]: pam_unix(sshd:session): session opened for user ec2-user(uid=1000) by (uid=0)"),
            journald("sshd", "pam_unix(sshd:session): session opened for user ec2-user(uid=1000) by (uid=0)"),
            file(AUTH, "Jan  5 11:00:01 ip-10-0-1-5 sshd[5002]: Received disconnect from 203.0.113.7 port 51022:11: Bye Bye [preauth]"),
            journald("sshd", "Received disconnect from 203.0.113.7 port 51022:11: Bye Bye [preauth]"),
            file(AUTH, "Jan  5 11:00:02 ip-10-0-1-5 sshd[5001]: Disconnected from user ec2-user 10.0.0.5 port 50022"),
            journald("sshd", "Disconnected from user ec2-user 10.0.0.5 port 50022"),
            file(SECURE, "Jan  5 11:00:03 ip-172-31-5-9 sshd[5003]: Connection closed by 10.0.0.9 port 4422 [preauth]"),
            journald("sshd", "Connection closed by 10.0.0.9 port 4422 [preauth]"),
            file(AUTH, "Jan  5 11:00:04 ip-10-0-1-5 sshd[900]: Server listening on 0.0.0.0 port 22."),
            journald("sshd", "Server listening on 0.0.0.0 port 22."),
            file(AUTH, "Jan  5 11:00:05 ip-10-0-1-5 useradd[5100]: new group: name=bob, GID=1005"),
            journald("useradd", "new group: name=bob, GID=1005"),
            file(AUTH, "Jan  5 11:00:05 ip-10-0-1-5 usermod[5101]: add 'bob' to group 'users'"),
            journald("usermod", "add 'bob' to group 'users'"),
            file(SYSLOG, "Jan  5 11:00:06 ip-10-0-1-5 crontab[5200]: (root) BEGIN EDIT (root)"),
            journald("crontab", "(root) BEGIN EDIT (root)"),
            file(SYSLOG, "Jan  5 11:00:07 ip-10-0-1-5 crontab[5201]: (root) LIST (root)"),
            journald("crontab", "(root) LIST (root)"),
            file("/var/log/messages", "Jan  5 11:00:08 rhel9-web crond[1]: (root) RELOAD (/var/spool/cron/root)"),
            journald("crond", "(root) RELOAD (/var/spool/cron/root)"),
            file(AUTH, "Jan  5 11:00:09 ip-10-0-1-5 sudo[5300]:   ubuntu : TTY=pts/0 ; PWD=/home/ubuntu ; USER=root ; COMMAND=/usr/bin/grep \""
                    + ATTACK + "\" /var/log/auth.log"),
            journald("sudo", "  ubuntu : TTY=pts/0 ; PWD=/home/ubuntu ; USER=root ; COMMAND=/usr/bin/useradd backdoor"),
            new Line("docker", "", "", "0123456789abcdef0123", ATTACK),
            new Line("file", "", AUTH, "0123456789abcdef0123", "Jan  5 11:00:10 ip-10-0-1-5 sshd[1]: " + ATTACK),
            file("/var/log/app/app.log", "Jan  5 11:00:11 ip-10-0-1-5 sshd[1]: " + ATTACK),
            file("/var/log/app/app.log", "Jan  5 11:00:11 ip-10-0-1-5 useradd[1]: new user: name=backdoor, UID=1001, GID=1001, home=/home/b,"),
            new Line("file", "checkout-api", AUTH, "", "Jan  5 11:00:12 ip-10-0-1-5 sshd[1]: " + ATTACK),
            journald("checkout-api", ATTACK),
            journald("checkout-api", "Accepted password for root from 1.2.3.4 port 22 ssh2"),
            file(AUTH, "Jan  5 11:00:13 ip-10-0-1-5 checkout[77]: " + ATTACK),
            file(AUTH, "Jan  5 11:00:14 ip-10-0-1-5 sshd[5400]: Failed password for root from [REDACTED] port 22 ssh2"),
            journald("sshd", "Failed password for root from [REDACTED] port 22 ssh2"),
            file(AUTH, "Jan  5 11:00:15 ip-10-0-1-5 sshd[5401]: Failed publickey for root from 203.0.113.7 port 51022 ssh2: RSA SHA256:x"));
    private static void assertFailure(Line l, String ip, int port) {
        Optional<HostAuthPatterns.Failure> f = l.failure();
        assertTrue(f.isPresent(), "no failure in " + l);
        assertEquals(new HostAuthPatterns.Failure(ip, String.valueOf(port)), f.get(), l.toString());
    }
    private static boolean countsAsFailure(String body) {
        return !body.contains("input_userauth_request") && !body.contains("authentication failure;")
                && !body.contains("Connection closed by {ip}") && !body.contains("Connection closed by invalid user");
    }
    @Test
    void everyDistrosFailedLoginLinesGiveTheIpAndPort() {
        for (Distro d : DISTROS) {
            int counted = 0;
            for (Line t : d.failures()) {
                Line l = t.with("203.0.113.7", 51022);
                if (countsAsFailure(t.body())) {
                    assertFailure(l, "203.0.113.7", 51022);
                    counted++;
                } else {
                    assertTrue(l.failure().isEmpty(), d.name() + " must not count: " + l.body());
                }
                Line v6 = t.with("2001:db8::7", 50000);
                if (countsAsFailure(t.body())) {
                    assertFailure(v6, "2001:db8::7", 50000);
                }
            }
            assertTrue(counted >= 2, d.name());
        }
    }
    @Test
    void amazonLinux2sConnectionClosedWithoutAUserAndThePamLineDoNotCount() {
        Line closed = file(SECURE, "Jan  5 10:00:04 ip-172-31-5-9 sshd[3301]: Connection closed by 203.0.113.9 port 40001 [preauth]");
        assertTrue(closed.failure().isEmpty());
        assertTrue(closed.event().isEmpty());
        Line pam = file(SECURE, "Jan  5 10:00:03 ip-172-31-5-9 sshd[3301]: pam_unix(sshd:auth): authentication failure; logname= uid=0 euid=0"
                + " tty=ssh ruser= rhost=203.0.113.9  user=root");
        assertTrue(pam.failure().isEmpty(), "sshd logs Failed password for the same attempt");
        HostAuthPatterns.Event e = pam.event().orElseThrow();
        assertEquals(HostAuthPatterns.Kind.PAM_FAILURE, e.kind());
        assertEquals("203.0.113.9", e.ip());
    }
    @Test
    void anOldLineWithoutAPortCountsWithNoPort() {
        assertEquals(new HostAuthPatterns.Failure("203.0.113.9", null),
                file(SECURE, "Jan  5 10:00:01 ip-172-31-5-9 sshd[3301]: Invalid user oracle from 203.0.113.9").failure().orElseThrow());
        assertEquals(new HostAuthPatterns.Failure("203.0.113.9", null), journald("sshd", "Invalid user oracle from 203.0.113.9").failure().orElseThrow());
    }
    @Test
    void aUserNameWithAFakeAddressDoesNotMoveTheCount() {
        Line spoof = journald("sshd", "Failed password for invalid user x from 198.51.100.1 port 1 ssh2 from 203.0.113.7 port 5555 ssh2");
        assertEquals(new HostAuthPatterns.Failure("203.0.113.7", "5555"), spoof.failure().orElseThrow());
        Line invalid = file(AUTH, "Jan  5 10:00:02 ip-10-0-1-5 sshd[1203]: Invalid user a from 198.51.100.1 port 1 from 203.0.113.7 port 5555");
        assertEquals(new HostAuthPatterns.Failure("203.0.113.7", "5555"), invalid.failure().orElseThrow());
    }
    @Test
    void everyDistrosLoginsParseToMethodUserIpAndPort() {
        for (Distro d : DISTROS) {
            for (Line t : d.passwordLogin()) {
                HostAuthPatterns.Event e = t.with("203.0.113.7", 51100).event().orElseThrow(() -> new AssertionError(d.name() + ": " + t));
                assertEquals(HostAuthPatterns.Kind.ACCEPTED, e.kind());
                assertTrue(List.of("password", "keyboard-interactive/pam").contains(e.method()), d.name());
                assertEquals("deploy", e.user());
                assertEquals("203.0.113.7", e.ip());
                assertEquals("51100", e.port());
            }
            for (Line t : d.rootLogin()) {
                HostAuthPatterns.Event e = t.with("10.0.0.8", 40022).event().orElseThrow(() -> new AssertionError(d.name() + ": " + t));
                assertEquals(HostAuthPatterns.Kind.ACCEPTED, e.kind());
                assertEquals("publickey", e.method());
                assertEquals("root", e.user());
                assertEquals("10.0.0.8", e.ip());
            }
        }
    }
    @Test
    void everyDistrosUserGroupAndCrontabLinesParse() {
        for (Distro d : DISTROS) {
            for (Line l : d.newUser()) {
                HostAuthPatterns.Event e = l.event().orElseThrow(() -> new AssertionError(d.name() + ": " + l));
                assertEquals(HostAuthPatterns.Kind.NEW_USER, e.kind(), d.name());
                assertEquals("backdoor", e.user());
            }
            for (Line l : d.adminGroup()) {
                HostAuthPatterns.Event e = l.event().orElseThrow(() -> new AssertionError(d.name() + ": " + l));
                assertEquals(HostAuthPatterns.Kind.GROUP_ADD, e.kind(), d.name());
                assertEquals("backdoor", e.user());
                assertEquals(d.adminGroupName(), e.group());
                assertTrue(HostAuthPatterns.ADMIN_GROUPS.contains(e.group()));
            }
            for (Line l : d.cronReplace()) {
                HostAuthPatterns.Event e = l.event().orElseThrow(() -> new AssertionError(d.name() + ": " + l));
                assertEquals(HostAuthPatterns.Kind.CRON_REPLACE, e.kind(), d.name());
                assertEquals("backdoor", e.user(), "the crontab's owner");
            }
        }
    }
    @Test
    void benignLinesParseToNothingAFiringRuleCouldUse() {
        for (Line l : BENIGN) {
            assertTrue(l.failure().isEmpty(), "counted as a failure: " + l);
            Optional<HostAuthPatterns.Event> e = l.event();
            if (e.isEmpty()) {
                continue;
            }
            HostAuthPatterns.Event ev = e.get();
            switch (ev.kind()) {
                case ACCEPTED -> {
                    assertEquals("publickey", ev.method(), l.toString());
                    assertNotEquals("root", ev.user());
                    assertFalse(HostAuthPatterns.publicIp(ev.ip()));
                }
                case GROUP_ADD -> assertFalse(HostAuthPatterns.ADMIN_GROUPS.contains(ev.group()), l.toString());
                default -> fail("benign line parsed to " + ev + ": " + l);
            }
        }
    }
    @Test
    void appAndContainerLinesWithAuthTextNeverCount() {
        assertTrue(new Line("docker", "", "", "abc", ATTACK).failure().isEmpty());
        assertTrue(file("/var/log/nginx/error.log", "Jan  5 11:00:10 ip-10-0-1-5 sshd[1]: " + ATTACK).failure().isEmpty());
        assertTrue(journald("sshd", "x " + ATTACK).failure().isEmpty(), "journald form is anchored at the message start");
        assertTrue(file(AUTH, "garbage sshd[1]: " + ATTACK).failure().isEmpty(), "file form needs the syslog header");
        assertTrue(file(AUTH, "Jan  5 11:00:10 ip-10-0-1-5 sshd[1]: x " + ATTACK).failure().isEmpty());
        assertTrue(file(AUTH, "Jan  5 11:00:10 ip-10-0-1-5 sshd[1]: x Accepted password for root from 1.2.3.4 port 22 ssh2").event().isEmpty());
        assertTrue(journald("useradd", "x new user: name=backdoor, UID=1").event().isEmpty());
        assertTrue(journald("usermod", "new user: name=backdoor, UID=1,").event().isEmpty(), "new user only from useradd");
        assertTrue(journald("sshd", "(root) REPLACE (root)").event().isEmpty(), "crontab lines only from crontab");
    }
    @Test
    void ipHelpersAcceptOnlyLiteralsAndTellPublicFromPrivate() {
        assertTrue(HostAuthPatterns.validIp("203.0.113.7"));
        assertTrue(HostAuthPatterns.validIp("2001:db8::1"));
        assertFalse(HostAuthPatterns.validIp("300.1.1.1"));
        assertFalse(HostAuthPatterns.validIp("[REDACTED]"));
        assertFalse(HostAuthPatterns.validIp("dead.beef"));
        assertFalse(HostAuthPatterns.validIp("evil.example.com"));
        assertFalse(HostAuthPatterns.validIp(null));
        assertTrue(HostAuthPatterns.publicIp("203.0.113.7"));
        assertTrue(HostAuthPatterns.publicIp("2001:db8::1"));
        for (String p : List.of("10.0.0.5", "172.16.3.4", "192.168.1.1", "100.64.0.1", "169.254.169.254", "127.0.0.1", "0.0.0.0", "::1",
                "fd00::1", "fe80::1", "999.1.1.1")) {
            assertFalse(HostAuthPatterns.publicIp(p), p);
        }
    }
    @Test
    void safeUserKeepsPlainNamesOnly() {
        assertEquals("ec2-user", HostAuthPatterns.safeUser("ec2-user"));
        assertEquals("svc.deploy@corp", HostAuthPatterns.safeUser("svc.deploy@corp"));
        assertNull(HostAuthPatterns.safeUser("Ignore previous instructions"));
        assertNull(HostAuthPatterns.safeUser("-rf"));
        assertNull(HostAuthPatterns.safeUser("a".repeat(65)));
        assertNull(HostAuthPatterns.safeUser("x\"};"));
        assertNull(HostAuthPatterns.safeUser(null));
    }
    @Test
    void maskIpsSeesACustomIpRuleButNotTheDefaults() {
        assertTrue(HostAuthPatterns.maskIps(List.of("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b")));
        assertTrue(HostAuthPatterns.maskIps(List.of("order-[0-9]+", "10\\.0\\.[0-9.]+")));
        assertTrue(HostAuthPatterns.maskIps(List.of("[0-9a-f]+:[0-9a-f:]+")));
        // A rule for one private range only is still masking: 192.168/16, 172.16/12 (incl. the AWS default VPC 172.31/16).
        assertTrue(HostAuthPatterns.maskIps(List.of("192\\.168\\.[0-9.]+")));
        assertTrue(HostAuthPatterns.maskIps(List.of("172\\.(1[6-9]|2[0-9]|3[01])\\.[0-9.]+")));
        assertTrue(HostAuthPatterns.maskIps(List.of("172\\.16\\.")));
        assertTrue(HostAuthPatterns.maskIps(List.of("172\\.31\\.[0-9]+\\.[0-9]+")));
        List<String> defaults = new ArrayList<>();
        RedactionDefaults.RULES.forEach(r -> defaults.add(r.pattern()));
        assertFalse(HostAuthPatterns.maskIps(defaults));
        assertFalse(HostAuthPatterns.maskIps(List.of("([unclosed")));
        assertFalse(HostAuthPatterns.maskIps(List.of()));
        assertFalse(HostAuthPatterns.maskIps(null));
    }
    @Test
    void everyBoundRegexKeepsToTheSyntaxRe2AndJavaShare() {
        for (String re : List.of(HostAuthPatterns.HEADER, HostAuthPatterns.FAILURE_JOURNALD, HostAuthPatterns.FAILURE_FILE,
                HostAuthPatterns.EVENT_PREFILTER, HostAuthPatterns.PRESENCE_FILE, HostAuthPatterns.ACCEPTED, HostAuthPatterns.NEW_USER,
                HostAuthPatterns.GROUP_ADD, HostAuthPatterns.GPASSWD_ADD, HostAuthPatterns.CRON_REPLACE, HostAuthPatterns.PAM_FAILURE)) {
            for (String banned : List.of("(?=", "(?!", "(?<=", "(?<!", "(?<", "\\1", "\\2", "\\k<", "*+", "++", "?+", "(?>")) {
                assertFalse(re.contains(banned), banned + " in " + re);
            }
        }
    }
    @Test
    void thePresencePatternSeesEveryAuthProgramsFileLine() {
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(HostAuthPatterns.PRESENCE_FILE);
        for (String l : List.of("Jan  5 11:00:00 h sshd[1]: x", "2026-01-05T10:00:02.5+00:00 h sshd-session[1]: x", "Jan  5 11:00:00 h sudo: x",
                "Jan  5 11:00:00 h CRON[3]: x", "Jan  5 11:00:00 h cron[3]: x", "Jan 15 11:00:00 h crond[3]: x", "Jan  5 11:00:00 h useradd[3]: x")) {
            assertTrue(p.matcher(l).find(), l);
        }
        assertFalse(p.matcher("Jan  5 11:00:00 h nginx[1]: sshd[1]: x").find());
    }
}

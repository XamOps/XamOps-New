package com.xammer.cloud.xampulse.template;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The install script that runs on customers' hosts: order of operations, verification, hardening, and no secret. */
class SsmSnippetTest {

    private static final String LINUX = XamPulseTemplateTest.raw("xampulse/ssm-snippets/install-linux.sh");
    private static final String WINDOWS = XamPulseTemplateTest.raw("xampulse/ssm-snippets/install-windows.ps1");
    // Any PEM block but a public key: the release key the script pins is public by design.
    private static final Pattern SECRET = Pattern.compile("AKIA[A-Z0-9]{16}|ASIA[A-Z0-9]{16}|(?i)bearer\\s+[a-z0-9._-]{8,}|xak_|eyJ[A-Za-z0-9_-]{10,}|-----BEGIN(?! PUBLIC KEY-----)|password\\s*=\\s*\\S+");

    @Test
    void asksTheServerForTheDesiredStateBeforeDownloadingAnything() {
        // What runs, from the top: the functions defined above it (the tracer's) only run when called further down.
        int top = LINUX.indexOf("\nANSWER=\"$(curl");
        assertTrue(top > LINUX.lastIndexOf("\n}\n", top), "no function is defined after the desired-state question");
        int ask = LINUX.indexOf("--data-urlencode \"instanceId=", top);
        int download = LINUX.indexOf("\"${RELEASE_URL}/SHA256SUMS\"", top);
        int install = LINUX.indexOf("install -m 0755", top);
        int tracer = LINUX.indexOf("\napply_tracer ||", top);
        assertTrue(top > 0 && ask > top && download > ask && install > download && tracer > download,
                "desired-state check must come first");
        assertTrue(LINUX.contains("\"${ANSWER}\" = \"SKIP\""));
        assertTrue(LINUX.contains("\"${ANSWER}\" != \"INSTALL\""), "anything but INSTALL must not install");
    }

    @Test
    void honoursTheDisabledMarkerWhenTheServerCannotBeReached() {
        assertTrue(LINUX.contains("MARKER=\"${STATE_DIR}/disabled\""));
        assertTrue(LINUX.contains("[ -e \"${MARKER}\" ]"));
        int unreachable = LINUX.indexOf("# Server unreachable or unexpected answer");
        int removeMarker = LINUX.indexOf("rm -f \"${MARKER}\"");
        assertTrue(unreachable > 0 && removeMarker > unreachable, "the marker is removed only after the server said INSTALL");
        // SKIP writes the marker and removes an installed agent so the association cannot undo a disconnect.
        String skip = LINUX.substring(LINUX.indexOf("if [ \"${ANSWER}\" = \"SKIP\" ]"), unreachable);
        assertTrue(skip.contains(": > \"${MARKER}\"") && skip.contains("rm -rf \"${INSTALL_DIR}\"") && skip.contains("exit 0"));
    }

    @Test
    void verifiesTheSha256OfEveryDownloadedBinary() {
        assertTrue(LINUX.contains("sha256sum \"${TMP}/${f}\""));
        assertTrue(LINUX.contains("checksum mismatch"));
        int verify = LINUX.indexOf("checksum mismatch");
        int place = LINUX.indexOf("install -m 0755", LINUX.indexOf("\nANSWER=\"$(curl"));
        assertTrue(verify < place, "nothing is installed before it was verified");
    }

    // ------------------------------------------------------------------ signed releases, staged rollout

    @Test
    void refusesAReleaseWithoutAValidXamOpsSignatureBeforeTouchingAnything() {
        int top = LINUX.indexOf("\nANSWER=\"$(curl");
        int sums = LINUX.indexOf("\"${RELEASE_URL}/SHA256SUMS\"", top);
        int refuse = LINUX.indexOf("is not signed by XamOps (SHA256SUMS.sig missing or invalid); nothing installed or changed\"\n"
                + "  report failed \"release ${RELEASE} is not signed by XamOps\"\n  exit 1\n");
        int verified = LINUX.indexOf("log \"release ${RELEASE}: signature verified\"");
        assertTrue(sums > 0 && refuse > sums && verified > refuse, "the checksum list is checked as soon as it is downloaded");
        assertTrue(LINUX.contains("! verify_release \"${TMP}/SHA256SUMS\" \"${TMP}/SHA256SUMS.sig\""));
        assertTrue(LINUX.contains("\"${RELEASE_URL}/SHA256SUMS.sig\""), "the signature comes from the same release");
        // Everything that changes the host comes after: the tracer, the binaries, the unit.
        for (String after : new String[] {"\napply_tracer ||", "curl -fsS --max-time 300 -o \"${TMP}/${f}\"", "install -m 0755 \"${TMP}/${AGENT_FILE}\"",
                "cat > \"${UNIT}\" <<EOF"}) {
            assertTrue(LINUX.indexOf(after, top) > verified, after.trim() + " runs before the signature is checked");
        }
        assertTrue(LINUX.contains("openssl and base64 are needed to check the release signature; nothing installed or changed\"\n"
                + "  report failed \"openssl and base64 are needed to check the release signature\"\n  exit 1"),
                "no openssl means no install, never an unchecked one");
        assertFalse(LINUX.contains("cosign verify-blob") || LINUX.contains("WARNING: release signature not verified"), "there is no unsigned path");
    }

    @Test
    void theSignatureCheckAcceptsOnlyTheReleaseKeysAndAnUnchangedChecksumList(@TempDir Path dir) throws Exception {
        assumeTrue(onPath("bash") && onPath("openssl"), "needs bash and openssl");
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair release = gen.generateKeyPair();
        KeyPair stranger = gen.generateKeyPair();
        byte[] sums = ("7776ce0fd7733c833d361969ad777a04111d2a805c15e3180423bce929f2e1b3  xampulse-agent_linux_amd64\n"
                + "ac5947257c2bb636331cbe0df7e1522c2a4d26714814f19750ba6c53d80b45e1  xampulse-otelcol_linux_amd64\n").getBytes(StandardCharsets.US_ASCII);
        Files.write(dir.resolve("SHA256SUMS"), sums);
        Files.writeString(dir.resolve("SHA256SUMS.sig"), sign(release, sums)); // as AWS KMS returns it: base64 of DER
        Files.writeString(dir.resolve("tampered"), new String(sums, StandardCharsets.US_ASCII) + "0000  xampulse-agent_linux_arm64\n");

        assertEquals("VALID", verify(dir, pem(release), "SHA256SUMS"));
        assertEquals("VALID", verify(dir, pem(stranger) + pem(release), "SHA256SUMS"), "either key of a rotation pair");
        assertEquals("INVALID", verify(dir, pem(stranger), "SHA256SUMS"), "a key XamOps does not pin");
        assertEquals("INVALID", verify(dir, pem(release), "tampered"), "a changed checksum list");
        assertEquals("INVALID", verify(dir, "", "SHA256SUMS"), "no key pinned means nothing is trusted");
        Files.writeString(dir.resolve("SHA256SUMS.sig"), "not a signature");
        assertEquals("INVALID", verify(dir, pem(release), "SHA256SUMS"));
    }

    @Test
    void pinsAtLeastOneP256ReleaseKey() throws Exception {
        String keys = LINUX.substring(LINUX.indexOf("RELEASE_KEYS='") + 14, LINUX.indexOf("'\n", LINUX.indexOf("RELEASE_KEYS='") + 14));
        Matcher m = Pattern.compile("-----BEGIN PUBLIC KEY-----\\n([A-Za-z0-9+/=\\n]+?)\\n-----END PUBLIC KEY-----").matcher(keys);
        int found = 0;
        while (m.find()) {
            PublicKey k = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getMimeDecoder().decode(m.group(1))));
            assertEquals(256, ((ECPublicKey) k).getParams().getCurve().getField().getFieldSize(), "release keys are ECDSA P-256");
            found++;
        }
        assertTrue(found >= 1 && found <= 2, "pin the release key (two while rotating): see deploy/xampulse/release/README.md");
    }

    @Test
    void asksWhichReleaseToRunAndFallsBackToLatestOnAnyOtherAnswer() {
        int install = LINUX.indexOf("rm -f \"${MARKER}\"");
        int ask = LINUX.indexOf("--data-urlencode \"feature=version\"");
        int sums = LINUX.indexOf("\"${RELEASE_URL}/SHA256SUMS\"");
        assertTrue(install > 0 && ask > install && sums > ask, "only a server told INSTALL asks, and before downloading");
        // The answer becomes part of a URL: only a plain version name is used, never a path.
        assertTrue(LINUX.contains("  \"\"|UNKNOWN|*[!A-Za-z0-9._-]*|*..*) RELEASE=\"latest\" ;;\n"));
        assertTrue(LINUX.contains("if [ \"${#RELEASE}\" -gt 32 ]; then\n  RELEASE=\"latest\""));
        assertTrue(LINUX.contains("RELEASE_URL=\"${RELEASE_BASE_URL}/${RELEASE}\""));
        assertFalse(LINUX.contains("/latest/SHA256SUMS") || LINUX.contains("${RELEASE_BASE_URL}/latest/"),
                "every download comes from the chosen release");
        assertTrue(LINUX.contains("\"${RELEASE_URL}/${TRACER_FILE}\""), "the tracer comes from the same release");
    }

    @Test
    void theServersAnswerBecomesAFolderNameOnlyWhenItIsAPlainVersion(@TempDir Path dir) throws Exception {
        assumeTrue(onPath("bash"), "needs bash");
        int from = LINUX.indexOf("case \"${RELEASE}\" in");
        String check = LINUX.substring(from, LINUX.indexOf("\nfi\n", from) + 4);
        Path harness = Files.writeString(dir.resolve("release.sh"), "RELEASE=\"$1\"\n" + check + "printf '%s' \"${RELEASE}\"\n");
        String[][] cases = {{"1.7.0", "1.7.0"}, {"1.7.0-rc.1", "1.7.0-rc.1"}, {"", "latest"}, {"UNKNOWN", "latest"},
                {"../latest", "latest"}, {"..", "latest"}, {"1.7.0/../../x", "latest"}, {"$(id)", "latest"}, {"a;b", "latest"},
                {"x".repeat(33), "latest"}, {"x".repeat(32), "x".repeat(32)}};
        for (String[] c : cases) {
            Process p = new ProcessBuilder("bash", harness.toString(), c[0]).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(p.waitFor(10, TimeUnit.SECONDS));
            assertEquals(c[1], out, "answer " + c[0]);
        }
    }

    // ------------------------------------------------------------------ a server started from an image of another

    @Test
    void aServerStartedFromAnImageOfAConnectedServerRegistersAsItself() {
        int install = LINUX.indexOf("rm -f \"${MARKER}\"");
        int check = LINUX.indexOf("OWNER=\"$(login_owner || true)\"");
        int upToDate = LINUX.indexOf("log \"already up to date (release ${RELEASE})\"");
        assertTrue(install > 0 && check > install && check < upToDate,
                "checked on every run of a server told INSTALL, also when the binaries are up to date");
        String fresh = LINUX.substring(check, LINUX.indexOf("\nfi\n", check));
        assertTrue(fresh.contains("[ -n \"${OWNER}\" ] && [ \"${OWNER}\" != \"${INSTANCE_ID}\" ]"), "only another server's login");
        assertTrue(fresh.contains("systemctl stop xampulse-agent.service"));
        assertTrue(fresh.contains("rm -f \"${STATE_DIR}/agent-token.json\" \"${STATE_DIR}/access-token\""), "the copied login goes");
        assertTrue(fresh.contains("rm -rf \"${STATE_DIR}/queue\""), "data buffered on the original server is not sent as this one");
        // Stopped, the agent is not "up to date": the normal path starts it again and it registers as this server.
        assertTrue(LINUX.indexOf("systemctl is-active --quiet xampulse-agent.service; then", check) > check);
    }

    @Test
    void theLoginOwnerIsReadFromTheTokenWithoutTrustingIt(@TempDir Path dir) throws Exception {
        assumeTrue(onPath("bash"), "needs bash");
        String[] claims = {"{\"sub\":\"i-0061575fc3bbd5d40\",\"iss\":\"xamops\",\"tid\":69,\"iat\":1764670000,\"exp\":1764673600}",
                "{\"sub\":\"i-0061575fc3bbd5d40\",\"iss\":\"x\",\"tid\":69}", "{\"sub\":\"i-0061575fc3bbd5d40\",\"iss\":\"xx\",\"tid\":69}",
                "{\"sub\":\"i-0061575fc3bbd5d40\",\"iss\":\"xxx\",\"tid\":69}"};
        for (String c : claims) { // every padding a base64url payload can need
            Path state = Files.createTempDirectory(dir, "s");
            Files.writeString(state.resolve("access-token"), jwt(c));
            assertEquals("i-0061575fc3bbd5d40", owner(dir, state), c);
        }
        Path json = Files.createTempDirectory(dir, "j");
        Files.writeString(json.resolve("agent-token.json"), "{\"accessToken\":\"" + jwt("{\"sub\":\"i-08e3cb16ae4c3603d\",\"tid\":69}")
                + "\",\"refreshToken\":\"r\",\"expiresAt\":\"2026-12-03T10:00:00Z\"}");
        assertEquals("i-08e3cb16ae4c3603d", owner(dir, json), "the token file the agent writes, when access-token is missing");
        assertEquals("", owner(dir, Files.createTempDirectory(dir, "none")), "no login: nothing to compare");
        Path junk = Files.createTempDirectory(dir, "junk");
        Files.writeString(junk.resolve("access-token"), "not.a.jwt");
        assertEquals("", owner(dir, junk));
        Path hostile = Files.createTempDirectory(dir, "h");
        Files.writeString(hostile.resolve("access-token"), jwt("{\"sub\":\"i-00; rm -rf /\",\"tid\":1}"));
        assertEquals("", owner(dir, hostile), "only an instance ID is ever used");
    }

    private static String jwt(String claims) {
        Base64.Encoder b = Base64.getUrlEncoder().withoutPadding();
        return b.encodeToString("{\"alg\":\"ES256\",\"kid\":\"k1\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + b.encodeToString(claims.getBytes(StandardCharsets.UTF_8)) + "." + b.encodeToString("signature".getBytes(StandardCharsets.UTF_8));
    }

    private static String owner(Path dir, Path state) throws Exception {
        Path harness = dir.resolve("owner.sh");
        int from = LINUX.indexOf("login_owner() {");
        Files.writeString(harness, "set -eu\nSTATE_DIR=\"$1\"\n" + LINUX.substring(from, LINUX.indexOf("\n}\n", from) + 3)
                + "printf '%s' \"$(login_owner || true)\"\n");
        Process p = new ProcessBuilder("bash", harness.toString(), state.toString()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(10, TimeUnit.SECONDS));
        return out;
    }

    @Test
    void connectedTracesAddOnlyHttpHeadersAndOnlyWhereTheKernelCan(@TempDir Path dir) throws Exception {
        // Never TCP options ("tcp", "all"): they change every connection, and a proxy can drop them.
        assertFalse(LINUX.contains("PROPAGATION=all") || LINUX.contains("PROPAGATION=tcp") || LINUX.contains("headers,tcp"));
        assertTrue(LINUX.contains("PROPAGATION=\"disabled\"\n"), "off unless decided otherwise");
        // A server whose mode did not change keeps the marker it had, so the tracer is not restarted for nothing.
        assertTrue(LINUX.contains("TRACER_MARK=\"# xampulse-beyla-unit-version: ${TRACER_UNIT_VERSION}\"\n  if [ \"${PROPAGATION}\" != \"disabled\" ]; then"));
        assumeTrue(onPath("bash"), "needs bash");
        Path bin = Files.createDirectories(dir.resolve("bin"));
        int from = LINUX.indexOf("PROPAGATION=\"disabled\"\n");
        String fn = LINUX.substring(from, LINUX.indexOf("\n}\n", from) + 3);
        Path harness = Files.writeString(dir.resolve("run.sh"), "set -eu\nDESIRED_STATE_URL=x\nACCOUNT_ID=1\nINSTANCE_ID=i-1\n" + fn
                + "propagation_mode\nprintf '%s|%s' \"$PROPAGATION\" \"$PROPAGATION_NOTE\"\n");
        String[][] cases = {{"OFF", "6.1.119-129.201.amzn2023.x86_64", "disabled|"}, {"ON", "6.1.119-129.201.amzn2023.x86_64", "headers|"},
                {"ON", "5.17.0", "headers|"}, {"ON", "5.10.234-225.910.amzn2.x86_64", "disabled|connected traces need kernel 5.17 or later; this server runs 5.10.234"},
                {"ON", "4.14.336-257.562.amzn2.x86_64", "disabled|connected traces need kernel 5.17 or later; this server runs 4.14.336"},
                {"UNKNOWN", "6.1.0", "disabled|"}};
        for (String[] c : cases) {
            Files.writeString(bin.resolve("curl"), "#!/bin/bash\necho " + c[0] + "\n").toFile().setExecutable(true);
            Files.writeString(bin.resolve("uname"), "#!/bin/bash\necho " + c[1] + "\n").toFile().setExecutable(true);
            ProcessBuilder pb = new ProcessBuilder("bash", harness.toString()).redirectErrorStream(true);
            pb.environment().put("PATH", bin + java.io.File.pathSeparator + System.getenv("PATH"));
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(p.waitFor(10, TimeUnit.SECONDS));
            if (!java.nio.file.Files.exists(Path.of("/sys/kernel/security/lockdown"))) {
                assertEquals(c[2], out, c[0] + " on " + c[1]);
            }
        }
    }

    // ------------------------------------------------------------------ what each run reports to Setup

    @Test
    void everyWayOutOfTheTracerStepSaysWhy() {
        int from = LINUX.indexOf("apply_tracer() {");
        String body = LINUX.substring(from, LINUX.indexOf("\n}\n", from));
        String[] lines = body.split("\n");
        int returns = 0;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains("return 0")) {
                returns++;
                String before = String.join("\n", java.util.Arrays.copyOfRange(lines, Math.max(0, i - 4), i + 1));
                assertTrue(before.contains("tracer "), "a way out without a tracer state: " + lines[i].trim());
            }
        }
        assertTrue(returns >= 8, "expected to inspect every way out, found " + returns);
        assertTrue(body.contains("tracer running") && body.contains("tracer failed \"did not start; see journalctl -u xampulse-beyla\""),
                "a fresh install is checked after it starts");
    }

    @Test
    void eachRunIsReportedWithTheAgentsTokenOnStandardInputOnly() {
        assertTrue(LINUX.contains("printf 'header = \"X-Xp-Token: %s\"\\n' \"${XP_ACCESS}\" | curl -fsS --max-time 10 -K - -X POST"),
                "the token goes to curl on stdin, never on its command line");
        assertTrue(LINUX.contains("\"${DESIRED_STATE_URL%/desired-state}/install-report\""));
        assertTrue(LINUX.contains("log \"already up to date (release ${RELEASE})\"\n  report ok\n  exit 0"));
        assertTrue(LINUX.indexOf("report ok", LINUX.indexOf("log \"installed release ${RELEASE}\"")) > 0);
        for (String failure : new String[] {"report failed \"openssl and base64 are needed", "report failed \"could not download release",
                "report failed \"release ${RELEASE} is not signed by XamOps\"", "report failed \"checksum mismatch for ${f}\""}) {
            assertTrue(LINUX.contains(failure), failure);
        }
        // A report that cannot be sent must never fail the run.
        assertTrue(LINUX.contains("\"${DESIRED_STATE_URL%/desired-state}/install-report\" >/dev/null 2>&1 || true"));
    }

    @Test
    void theReportIsValidJsonAndTheTokenNeverReachesCurlsArguments(@TempDir Path dir) throws Exception {
        assumeTrue(onPath("bash"), "needs bash");
        Path bin = Files.createDirectories(dir.resolve("bin"));
        Path curl = Files.writeString(bin.resolve("curl"), "#!/bin/bash\nprintf '%s\\n' \"$@\" > \"" + dir.resolve("args") + "\"\ncat > \"" + dir.resolve("stdin") + "\"\n");
        curl.toFile().setExecutable(true);
        Path state = Files.createDirectories(dir.resolve("state"));
        Files.writeString(state.resolve("access-token"), "eyJhbGciOiJFUzI1NiJ9.eyJzdWIiOiJpLTEifQ.c2ln");
        int from = LINUX.indexOf("TRACER_STATE=\"\"");
        String fns = LINUX.substring(from, LINUX.indexOf("\n", LINUX.indexOf("tracer() {", from)) + 1);
        Path harness = Files.writeString(dir.resolve("run.sh"), "set -eu\nSTATE_DIR=\"$1\"\nDESIRED_STATE_URL=\"https://uat.xamops.com/api/v1/agent/xampulse/desired-state\"\nRELEASE=1.6.0\n"
                + fns + "tracer unsupported 'kernel 4.14 \"old\" has no BTF'\nreport ok\n");
        ProcessBuilder pb = new ProcessBuilder("bash", harness.toString(), state.toString()).redirectErrorStream(true);
        pb.environment().put("PATH", bin + java.io.File.pathSeparator + System.getenv("PATH"));
        Process p = pb.start();
        p.getInputStream().readAllBytes();
        assertTrue(p.waitFor(10, TimeUnit.SECONDS));
        String args = Files.readString(dir.resolve("args"));
        assertFalse(args.contains("eyJhbGci"), "the token is not in curl's arguments");
        assertTrue(Files.readString(dir.resolve("stdin")).contains("X-Xp-Token: eyJhbGciOiJFUzI1NiJ9.eyJzdWIiOiJpLTEifQ.c2ln"));
        assertTrue(args.contains("https://uat.xamops.com/api/v1/agent/xampulse/install-report"));
        String json = args.lines().filter(l -> l.startsWith("{")).findFirst().orElseThrow();
        var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json); // a quote in the reason must not break it
        assertEquals("ok", node.get("result").asText());
        assertEquals("unsupported", node.get("tracer").asText());
        assertEquals("1.6.0", node.get("release").asText());
    }

    @Test
    void restartsTheAgentOnlyWhenItsOwnBinariesChanged() {
        int skip = LINUX.indexOf("log \"already up to date (release ${RELEASE})\"");
        String check = LINUX.substring(LINUX.lastIndexOf("\nif ", skip), skip);
        assertTrue(check.contains("sha256sum \"${INSTALL_DIR}/xampulse-agent\"") && check.contains("= \"${AGENT_SHA}\""));
        assertTrue(check.contains("sha256sum \"${INSTALL_DIR}/xampulse-otelcol\"") && check.contains("= \"${COLLECTOR_SHA}\""));
        assertFalse(LINUX.contains("SUMS_DIGEST") || LINUX.contains("> \"${INSTALLED_SHA_FILE}\""),
                "a new line in SHA256SUMS (a tracer, a new architecture) must not restart every agent");
    }

    private static String verify(Path dir, String keys, String sums) throws Exception {
        Path harness = dir.resolve("harness.sh");
        Files.writeString(harness, "set -eu\nTMP=\"$(mktemp -d)\"\ntrap 'rm -rf \"$TMP\"' EXIT\n"
                + LINUX.substring(LINUX.indexOf("verify_release() {"), LINUX.indexOf("\n}\n", LINUX.indexOf("verify_release() {")) + 3)
                + "RELEASE_KEYS=\"$(cat \"$1\")\"\nif verify_release \"$2\" \"$3\"; then echo VALID; else echo INVALID; fi\n");
        Path keyFile = Files.writeString(dir.resolve("keys.pem"), keys);
        Process p = new ProcessBuilder("bash", harness.toString(), keyFile.toString(), dir.resolve(sums).toString(),
                dir.resolve("SHA256SUMS.sig").toString()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        return out;
    }

    private static String sign(KeyPair key, byte[] data) throws Exception {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(key.getPrivate());
        s.update(data);
        return Base64.getEncoder().encodeToString(s.sign());
    }

    private static String pem(KeyPair key) {
        return "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(key.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----\n";
    }

    private static boolean onPath(String tool) {
        for (String d : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
            if (Files.isExecutable(Path.of(d, tool))) {
                return true;
            }
        }
        return false;
    }

    @Test
    void usesImdsV2OnlyAndFailsClosedWithoutIt() {
        assertTrue(LINUX.contains("-X PUT \"http://169.254.169.254/latest/api/token\""));
        assertTrue(LINUX.contains("X-aws-ec2-metadata-token: ${IMDS_TOKEN}"));
        assertFalse(LINUX.contains("/latest/meta-data/iam/security-credentials"), "the installer never reads credentials");
        assertTrue(LINUX.indexOf("-z \"${IMDS_TOKEN}\"") > 0);
    }

    @Test
    void systemdUnitIsHardenedAndStopsWhenTheMarkerExists() {
        for (String line : new String[] {"User=xampulse", "NoNewPrivileges=true", "ProtectSystem=strict", "ProtectHome=true", "PrivateTmp=true",
                "ReadWritePaths=${STATE_DIR} ${LOG_DIR}", "ConditionPathExists=!${MARKER}", "RestartPreventExitStatus=78",
                // Exactly these three: reading logs and /proc, which process holds each socket (connections map), and DNS
                // answers (port 53 only) to name the APIs apps call.
                "\nCapabilityBoundingSet=CAP_DAC_READ_SEARCH CAP_SYS_PTRACE CAP_NET_RAW\n", "\nAmbientCapabilities=CAP_DAC_READ_SEARCH CAP_SYS_PTRACE CAP_NET_RAW\n"}) {
            assertTrue(LINUX.contains(line), "unit is missing " + line);
        }
        String agentUnit = heredoc("cat > \"${UNIT}\" <<EOF");
        assertTrue(agentUnit.contains("\nUser=xampulse\n"), "the agent's own unit runs as the xampulse user");
        assertFalse(agentUnit.contains("User=root"));
        assertFalse(LINUX.contains("CAP_SYS_ADMIN") || LINUX.contains("CAP_NET_ADMIN"), "no broader capability anywhere");
    }

    /** The text of the heredoc that starts at {@code opener}, up to its EOF line. */
    private static String heredoc(String opener) {
        int start = LINUX.indexOf(opener);
        assertTrue(start > 0, "missing " + opener);
        return LINUX.substring(start, LINUX.indexOf("\nEOF\n", start));
    }

    // ------------------------------------------------------------------ application tracing (Grafana Beyla)

    @Test
    void theTracerRunsInItsOwnBoundedUnitAndSendsTracesOnlyToTheAgentOnTheSameHost() {
        String unit = heredoc("cat > \"${TRACER_UNIT}\" <<EOF");
        for (String line : new String[] {"ExecStart=${INSTALL_DIR}/xampulse-beyla\n", "ConditionPathExists=!${MARKER}\n",
                "MemoryMax=512M\n", "CPUQuota=50%\n", "NoNewPrivileges=true\n", "StartLimitBurst=5\n",
                "Environment=BEYLA_CONFIG_PATH=${TRACER_CONFIG}\n",
                "Environment=OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://127.0.0.1:4318/v1/traces\n",
                // Off: with it Beyla would add headers and TCP options to the customer's outgoing traffic.
                "Environment=BEYLA_BPF_CONTEXT_PROPAGATION=${PROPAGATION}\n"}) {
            assertTrue(unit.contains(line), "tracer unit is missing " + line.trim());
        }
        assertFalse(unit.contains("User="), "eBPF needs root, which is why the tracer has its own unit");
        assertFalse(unit.contains("OTEL_EXPORTER_OTLP_ENDPOINT") || unit.contains("METRICS_ENDPOINT") || unit.contains("BEYLA_OPEN_PORT"),
                "traces only, to loopback; what is traced is set in the config file");
    }

    @Test
    void theTracerNeverTracesXamPulseItself() {
        String config = heredoc("cat > \"${TRACER_CONFIG}\" <<EOF");
        assertTrue(config.contains("    - open_ports: 1-65535\n"));
        // Tracing the collector's receiver would turn every export into new spans.
        assertTrue(config.contains("  exclude_instrument:\n    - exe_path: \"*xampulse-*\"\n"));
        assertTrue(config.contains("\nroutes:\n  unmatched: heuristic"), "paths are grouped, not one route per id");
    }

    @Test
    void theTracerKeepsProgramsThatCallPathsShapedLikeOpenTelemetryExports() {
        String config = heredoc("cat > \"${TRACER_CONFIG}\" <<EOF");
        // Beyla's default drops every span of a program once it calls a path ending /v1/traces or /v1/metrics: that hid
        // the gateway forwarding agents' data to the collector, and an app calling an API with such a path.
        int at = config.indexOf("\n  exclude_otel_instrumented_services: false\n");
        assertTrue(at > config.indexOf("discovery:") && at < config.indexOf("\nroutes:"), "a discovery setting, turned off");
        java.util.regex.Matcher v = java.util.regex.Pattern.compile("(?m)^TRACER_UNIT_VERSION=\"(\\d+)\"$").matcher(LINUX);
        assertTrue(v.find() && Integer.parseInt(v.group(1)) >= 2, "the config changed: servers set up before rewrite it only for a new unit version");
    }

    @Test
    void theTracerFollowsTheServerAndNeverBreaksTheAgentInstall() {
        int ask = LINUX.indexOf("--data-urlencode \"feature=ebpf\"");
        assertTrue(ask > 0);
        String answers = LINUX.substring(ask, LINUX.indexOf("esac", ask));
        assertTrue(answers.contains("OFF) remove_tracer;"), "OFF removes it");
        assertTrue(answers.contains("log \"application tracing: no answer from the server; left as it is\"; return 0"),
                "an older server or no answer changes nothing");
        String skip = LINUX.substring(LINUX.indexOf("if [ \"${ANSWER}\" = \"SKIP\" ]"), LINUX.indexOf("# Server unreachable or unexpected answer"));
        assertTrue(skip.contains("remove_tracer"), "a server XamPulse no longer watches loses the tracer too");
        assertTrue(LINUX.contains("\napply_tracer || log \"application tracing: not applied this time\"\n"), "never fails the install");
        assertTrue(LINUX.indexOf("log \"release ${RELEASE}: signature verified\"") < LINUX.indexOf("\napply_tracer ||"),
                "only after the checksum list is verified");
        assertTrue(LINUX.indexOf("\napply_tracer ||") < LINUX.indexOf("log \"already up to date (release ${RELEASE})\""), "also when the agent is up to date");
        assertTrue(LINUX.contains("pgrep -x beyla") && LINUX.contains("systemctl is-active --quiet beyla.service"),
                "a Beyla installed outside XamPulse is not doubled");
    }

    @Test
    void theTracerArchiveIsCheckedBeforeItIsUnpackedAndOnlyItsBinaryAndLicencesAreKept() {
        int verify = LINUX.indexOf("checksum mismatch for ${TRACER_FILE}");
        int unpack = LINUX.indexOf("tar -xzf \"${TMP}/${TRACER_FILE}\" -C \"${TMP}/tracer\" beyla LICENSE NOTICE");
        int place = LINUX.indexOf("install -m 0755 \"${TMP}/tracer/beyla\"");
        assertTrue(verify > 0 && verify < unpack && unpack < place, "verify, then unpack, then install");
        assertTrue(LINUX.contains("TRACER_FILE=\"xampulse-beyla_linux_${ARCH}.tar.gz\""));
        assertTrue(LINUX.contains("\"${INSTALL_DIR}/xampulse-beyla.LICENSE\"") && LINUX.contains("\"${INSTALL_DIR}/xampulse-beyla.NOTICE\""),
                "Apache-2.0: the licence and notice travel with the binary");
        String remove = LINUX.substring(LINUX.indexOf("remove_tracer() {"), LINUX.indexOf("\n}\n", LINUX.indexOf("remove_tracer() {")));
        for (String f : new String[] {"${INSTALL_DIR}/xampulse-beyla\"", "${TRACER_CONFIG}", "xampulse-beyla.LICENSE", "xampulse-beyla.NOTICE", "${TRACER_SHA_FILE}"}) {
            assertTrue(remove.contains(f), "removal leaves " + f);
        }
    }

    @Test
    void aChangedUnitIsRewrittenEvenWhenTheBinariesDidNot() {
        assertTrue(LINUX.contains("# xampulse-unit-version: ${UNIT_VERSION}\n[Unit]"), "the unit carries its version");
        int skip = LINUX.indexOf("log \"already up to date (release ${RELEASE})\"");
        int check = LINUX.indexOf("grep -qx \"# xampulse-unit-version: ${UNIT_VERSION}\" \"${UNIT}\"");
        assertTrue(check > 0 && check < skip, "an older unit is not 'up to date'");
    }

    @Test
    void containsNoTokenOrKeyAndPassesNoSecretOnTheCommandLine() {
        assertFalse(SECRET.matcher(LINUX).find(), "install script must contain no secret");
        assertFalse(SECRET.matcher(WINDOWS).find());
        assertFalse(LINUX.contains("--token") || LINUX.contains("--api-key") || LINUX.contains("agentApiKey"));
    }

    @Test
    void failsFastAndOnlyTouchesItsOwnPaths() {
        assertTrue(LINUX.contains("set -eu"));
        assertTrue(LINUX.contains("trap 'rm -rf \"${TMP}\"' EXIT"));
        assertFalse(LINUX.contains("rm -rf /"), "no broad deletes");
        assertTrue(LINUX.contains("{{ ReleaseBaseUrl }}") && LINUX.contains("{{ DesiredStateUrl }}"));
    }

    @Test
    void windowsIsAPlaceholderThatDoesNothing() {
        assertTrue(WINDOWS.contains("Windows support is planned"));
        assertTrue(WINDOWS.contains("exit 0"));
        assertFalse(WINDOWS.toLowerCase().contains("invoke-webrequest") || WINDOWS.toLowerCase().contains("new-service"));
    }

    @Test
    void theAgentScriptsFolderCarriesIdenticalCopiesOfTheSnippets() throws IOException {
        Path agentScripts = Path.of("..", "xamops-agent", "scripts");
        assertEquals(LINUX, Files.readString(agentScripts.resolve("xampulse_install_linux.sh"), StandardCharsets.UTF_8),
                "run scripts/xampulse/sync-snippets.sh");
        assertEquals(WINDOWS, Files.readString(agentScripts.resolve("xampulse_install_windows.ps1"), StandardCharsets.UTF_8),
                "run scripts/xampulse/sync-snippets.sh");
    }

    @Test
    void uninstallScriptLeavesTheMarkerAndNeverUsesAToken() throws IOException {
        String u = Files.readString(Path.of("..", "xamops-agent", "scripts", "xampulse_uninstall.sh"), StandardCharsets.UTF_8);
        assertTrue(u.contains(": > \"${STATE_DIR}/disabled\""));
        assertTrue(u.contains("systemctl stop xampulse-agent.service"));
        assertFalse(SECRET.matcher(u).find());
    }
}

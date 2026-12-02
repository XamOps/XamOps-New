package com.xammer.cloud.xampulse.template;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** The install script that runs on customers' hosts: order of operations, verification, hardening, and no secret. */
class SsmSnippetTest {

    private static final String LINUX = XamPulseTemplateTest.raw("xampulse/ssm-snippets/install-linux.sh");
    private static final String WINDOWS = XamPulseTemplateTest.raw("xampulse/ssm-snippets/install-windows.ps1");
    private static final Pattern SECRET = Pattern.compile("AKIA[A-Z0-9]{16}|ASIA[A-Z0-9]{16}|(?i)bearer\\s+[a-z0-9._-]{8,}|xak_|eyJ[A-Za-z0-9_-]{10,}|-----BEGIN|password\\s*=\\s*\\S+");

    @Test
    void asksTheServerForTheDesiredStateBeforeDownloadingAnything() {
        // What runs, from the top: the functions defined above it (the tracer's) only run when called further down.
        int top = LINUX.indexOf("\nANSWER=\"$(curl");
        assertTrue(top > LINUX.lastIndexOf("\n}\n", top), "no function is defined after the desired-state question");
        int ask = LINUX.indexOf("--data-urlencode \"instanceId=", top);
        int download = LINUX.indexOf("${RELEASE_BASE_URL}/latest/SHA256SUMS", top);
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
    void verifiesTheSha256OfEveryDownloadedBinaryAndTheSignatureWhenPossible() {
        assertTrue(LINUX.contains("sha256sum \"${TMP}/${f}\""));
        assertTrue(LINUX.contains("checksum mismatch"));
        assertTrue(LINUX.contains("cosign verify-blob --key"));
        assertTrue(LINUX.contains("WARNING: release signature not verified"), "checksum-only installs say so");
        int verify = LINUX.indexOf("checksum mismatch");
        int place = LINUX.indexOf("install -m 0755");
        assertTrue(verify < place, "nothing is installed before it was verified");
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
                "Environment=BEYLA_BPF_CONTEXT_PROPAGATION=disabled\n"}) {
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
    void theTracerFollowsTheServerAndNeverBreaksTheAgentInstall() {
        int ask = LINUX.indexOf("--data-urlencode \"feature=ebpf\"");
        assertTrue(ask > 0);
        String answers = LINUX.substring(ask, LINUX.indexOf("esac", ask));
        assertTrue(answers.contains("OFF) remove_tracer;"), "OFF removes it");
        assertTrue(answers.contains("*) log \"application tracing: no answer from the server; left as it is\"; return 0"),
                "an older server or no answer changes nothing");
        String skip = LINUX.substring(LINUX.indexOf("if [ \"${ANSWER}\" = \"SKIP\" ]"), LINUX.indexOf("# Server unreachable or unexpected answer"));
        assertTrue(skip.contains("remove_tracer"), "a server XamPulse no longer watches loses the tracer too");
        assertTrue(LINUX.contains("\napply_tracer || log \"application tracing: not applied this time\"\n"), "never fails the install");
        assertTrue(LINUX.indexOf("SUMS_DIGEST=") < LINUX.indexOf("\napply_tracer ||"), "only after the checksum list is verified");
        assertTrue(LINUX.indexOf("\napply_tracer ||") < LINUX.indexOf("log \"already up to date\""), "also when the agent is up to date");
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
        int skip = LINUX.indexOf("log \"already up to date\"");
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

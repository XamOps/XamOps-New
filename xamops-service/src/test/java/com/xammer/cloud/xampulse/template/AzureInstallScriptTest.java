package com.xammer.cloud.xampulse.template;

import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.service.setup.XamPulseTemplateService;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Azure VM installer. Everything it shares with the EC2 installer must stay the same text (the release signature
 * check, the tracer, the desired-state handling, the systemd unit), so a fix to one cannot miss the other; only its
 * identity, image and re-check sections are its own.
 */
class AzureInstallScriptTest {

    private static final String AZURE = XamPulseTemplateTest.raw("xampulse/azure/install-linux-azure.sh");
    private static final String EC2 = XamPulseTemplateTest.raw("xampulse/ssm-snippets/install-linux.sh");
    private static final Pattern SECRET = Pattern.compile("AKIA[A-Z0-9]{16}|ASIA[A-Z0-9]{16}|(?i)bearer\\s+[a-z0-9._-]{8,}|xak_|eyJ[A-Za-z0-9_-]{10,}|-----BEGIN(?! PUBLIC KEY-----)|password\\s*=\\s*\\S+");

    private static final String IMAGE = "a server started from an image of another connected server";
    private static final String EC2_IDENTITY = "instance identity from IMDSv2 only (no IMDSv1 fallback)";
    private static final String AZURE_IDENTITY = "VM identity from Azure's instance metadata";
    private static final String RECHECK = "re-check every 30 minutes (Azure has no Systems Manager)";
    private static final String GROUPS = "groups that appeared after the agent was installed";

    /** Title to text of each "# --- title ---" section, in order; key "" is the part before the first. */
    static Map<String, String> sections(String script) {
        Map<String, String> out = new LinkedHashMap<>();
        Matcher m = Pattern.compile("(?m)^# --- (.+?) -+$").matcher(script);
        int start = 0;
        String title = "";
        while (m.find()) {
            out.put(title, script.substring(start, m.start()));
            title = m.group(1);
            start = m.start();
        }
        out.put(title, script.substring(start));
        return out;
    }

    @Test
    void everySectionItSharesWithTheEc2InstallerIsTheSameText() {
        Map<String, String> azure = sections(AZURE);
        Map<String, String> ec2 = sections(EC2);
        List<String> shared = List.of("release signature", "what this run did, for Setup", "application tracing (Grafana Beyla, eBPF)",
                "ask the server whether this instance should have the agent (desired state)", "platform",
                "which release (staged rollout)", "install");
        for (String t : shared) {
            assertEquals(ec2.get(t), azure.get(t), "section '" + t + "' differs from the EC2 installer's");
        }
        assertEquals(List.of("", "release signature", "what this run did, for Setup", "application tracing (Grafana Beyla, eBPF)",
                        IMAGE, AZURE_IDENTITY, RECHECK, GROUPS, "ask the server whether this instance should have the agent (desired state)",
                        "platform", "which release (staged rollout)", "install"),
                List.copyOf(azure.keySet()), "a renamed or new section would escape the check above");
        Set<String> ec2Only = new java.util.HashSet<>(ec2.keySet());
        ec2Only.removeAll(azure.keySet());
        assertEquals(Set.of(EC2_IDENTITY), ec2Only);
        String head = ec2.get("");
        assertTrue(azure.get("").endsWith(head.substring(head.indexOf("set -eu\n"))), "the same settings and paths as the EC2 installer");
        assertTrue(AZURE.startsWith("#!/bin/bash\n# XamPulse agent installer for Azure VMs (Linux).\n"));
    }

    @Test
    void itNeverAsksAwsAndAsksAzureOnlyTheWayMicrosoftDocuments() {
        assertFalse(AZURE.contains("latest/api/token"), "no IMDSv2 token request");
        assertFalse(AZURE.contains("X-aws-ec2-metadata-token"));
        Matcher m = Pattern.compile("(?m)^.*169\\.254\\.169\\.254.*$").matcher(AZURE);
        int calls = 0;
        while (m.find()) {
            calls++;
            assertTrue(m.group().contains("/metadata/instance/compute/") && m.group().contains("format=text"), m.group());
        }
        assertEquals(1, calls, "one helper reads the metadata service");
        String identity = sections(AZURE).get(AZURE_IDENTITY);
        assertTrue(identity.contains("curl -fsS --max-time 3 --noproxy '*' -H \"Metadata: true\""), "no proxy, Metadata header");
        assertTrue(identity.contains("INSTANCE_ID=\"az-${VM_ID}\""), "asked about as az-<vmId>, the host id XamOps stores");
        assertTrue(identity.contains("ACCOUNT_ID=\"${SUBSCRIPTION_ID}\""));
        assertTrue(identity.contains("tr 'A-F' 'a-f'"), "Azure prints GUIDs in either case; XamOps stores them lower-cased");
        assertTrue(identity.contains("grep -Eq \"${GUID_RE}\""), "anything but two GUIDs stops the script");
    }

    @Test
    void theReCheckIsSetUpBeforeTheDesiredStateQuestionAndNeverDownloadsAScript() {
        int recheck = AZURE.indexOf("# --- " + RECHECK);
        int ask = AZURE.indexOf("\nANSWER=\"$(curl");
        assertTrue(recheck > 0 && recheck < ask, "a VM added to the plan later still installs within 30 minutes");
        String section = sections(AZURE).get(RECHECK);
        assertFalse(section.contains("curl"), "the copy it keeps is never replaced from the network");
        assertTrue(section.contains("install -m 0700 \"${SELF}\" \"${RECHECK}.new\""), "root-only copy of this very script");
        assertTrue(section.contains("OnUnitActiveSec=30min"), "the same cadence as the EC2 association");
        assertTrue(section.contains("OnActiveSec=30min"), "the first re-check comes 30 minutes after the timer starts");
        // OnBootSec fires at once when the timer starts on a VM that has been up longer than that: the first re-check
        // then ran while the command in Setup was still installing, and both runs failed (seen on the first real VMs).
        assertFalse(section.contains("\nOnBootSec="), "starting the timer must not start a re-check");
        assertTrue(section.contains("RECHECK_VERSION=\"2\""), "VMs set up with the old timer rewrite it");
        assertTrue(section.contains("systemctl restart xampulse-recheck.timer"), "a rewritten timer is restarted, or the old schedule stays");
        assertTrue(section.contains("grep -qxF '# XamPulse agent installer for Azure VMs (Linux).'"),
                "only a file that is this installer is kept");
        String skip = sections(AZURE).get("ask the server whether this instance should have the agent (desired state)");
        assertFalse(skip.contains("xampulse-recheck"), "SKIP removes the agent and keeps the re-check, so the VM can be added back");
    }

    @Test
    void onlyOneRunInstallsAtATime() {
        // Two runs at once (the re-check and the command in Setup) each removed the other's new files under /opt/xampulse.
        String section = sections(AZURE).get(RECHECK);
        int lock = section.indexOf("flock -w 900 9");
        assertTrue(section.contains("exec 9>\"${INSTALL_LOCK}\""), "the lock is held on fd 9 until the script ends");
        assertTrue(AZURE.contains("INSTALL_LOCK=\"/run/xampulse-install.lock\""));
        assertTrue(lock > 0 && lock < section.indexOf("mkdir -p \"${RECHECK_DIR}\""), "taken before this run writes anything");
        assertTrue(AZURE.indexOf("# --- " + RECHECK) < AZURE.indexOf("\nANSWER=\"$(curl"), "and before the install");
        assertEquals(1, count(AZURE, "9>"), "fd 9 is used for nothing else");
        for (String before : List.of("", "release signature", "what this run did, for Setup", "application tracing (Grafana Beyla, eBPF)",
                IMAGE, AZURE_IDENTITY)) {
            String top = topLevel(sections(AZURE).get(before));
            for (String write : List.of("mkdir ", "install -m", "mv -f", "rm -f", "rm -rf", "cat >", ": >", "systemctl ")) {
                assertFalse(top.contains(write), "section '" + before + "' writes outside a function before the lock: " + write);
            }
        }
    }

    @Test
    void groupsThatAppearAfterTheInstallReachARunningAgent() {
        // Docker installed after the agent: every later run found the agent up to date and stopped before the install
        // added its user to the docker group, so the agent never got the Docker socket (seen on the first real VMs).
        String groups = sections(AZURE).get(GROUPS);
        String loop = "for g in adm systemd-journal docker; do";
        assertTrue(sections(AZURE).get("install").contains(loop), "the groups the install adds");
        assertTrue(groups.contains(loop), "the same groups as the install");
        assertTrue(groups.contains("if id xampulse >/dev/null 2>&1; then"), "nothing to do before the agent's user exists");
        assertTrue(groups.contains("! id -nG xampulse | tr ' ' '\\n' | grep -qx \"${g}\""), "a whole group name, not a prefix");
        assertTrue(groups.contains("usermod -a -G \"${g}\" xampulse"), "added to, never replacing, the user's groups");
        int joined = groups.indexOf("if [ -n \"${JOINED}\" ]; then");
        int restart = groups.indexOf("systemctl try-restart xampulse-agent.service");
        assertTrue(joined > 0 && restart > joined, "restarted only when a group was added");
        assertFalse(groups.contains("systemctl restart"), "try-restart: an agent that is stopped stays stopped");
        int section = AZURE.indexOf("# --- " + GROUPS);
        assertTrue(AZURE.indexOf("flock -w 900 9") < section && section < AZURE.indexOf("\nANSWER=\"$(curl"),
                "after the lock, and before a run that finds the agent up to date stops");
    }

    /** The lines of a section outside function bodies (a body runs only when called, after the lock). */
    private static String topLevel(String section) {
        StringBuilder out = new StringBuilder();
        boolean inFunction = false;
        for (String line : section.split("\n", -1)) {
            if (!inFunction && line.matches("^[a-z_]+\\(\\) \\{.*")) {
                inFunction = !line.matches("^[a-z_]+\\(\\) \\{.*}\\s*$");
                continue;
            }
            if (inFunction) {
                inFunction = !line.equals("}");
                continue;
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    @Test
    void aCopiedLoginIsRecognisedForAzureVmsAndEc2Servers() {
        String image = sections(AZURE).get(IMAGE);
        assertTrue(image.contains("az-|az-*[!0-9a-f-]*|i-|i-*[!0-9a-f]*) ;;"));
        assertTrue(image.contains("az-*|i-*) printf '%s' \"${XP_OWNER}\" ;;"));
        assertTrue(image.contains("log \"must run as root\""), "the same start checks as the EC2 installer");
    }

    @Test
    void containsNoSecretAndOnlyTheTwoUrlPlaceholders() {
        assertFalse(SECRET.matcher(AZURE).find(), "the Azure installer must not contain a secret");
        assertEquals(1, count(AZURE, "{{ ReleaseBaseUrl }}"));
        assertEquals(1, count(AZURE, "{{ DesiredStateUrl }}"));
        assertFalse(AZURE.replace("{{ ReleaseBaseUrl }}", "").replace("{{ DesiredStateUrl }}", "").contains("{{"));
    }

    @Test
    void theServedScriptHasBothUrlsFilledIn() {
        XamPulseProperties props = new XamPulseProperties();
        XamPulseTemplateService templates = new XamPulseTemplateService(props);
        String served = templates.azureInstallScript("https://releases.example.com/xampulse/releases",
                "https://live.example.com/api/v1/agent/xampulse/desired-state");
        assertTrue(served.contains("RELEASE_BASE_URL=\"https://releases.example.com/xampulse/releases\""));
        assertTrue(served.contains("DESIRED_STATE_URL=\"https://live.example.com/api/v1/agent/xampulse/desired-state\""));
        assertThrows(RuntimeException.class, () -> templates.azureInstallScript("https://x\"; rm -rf /", "https://y"));
    }

    private static int count(String s, String part) {
        int n = 0;
        for (int i = s.indexOf(part); i >= 0; i = s.indexOf(part, i + 1)) {
            n++;
        }
        return n;
    }
}

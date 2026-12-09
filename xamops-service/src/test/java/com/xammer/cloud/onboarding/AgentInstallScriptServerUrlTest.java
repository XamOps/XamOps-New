package com.xammer.cloud.onboarding;

import com.xammer.cloud.controller.AgentInstallScriptController;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The served installer defaults to the server it was downloaded from. The connect command carries
 * no {@code --server-url}, so a script from UAT that defaulted to production would exchange a UAT
 * token with production and point the agent there.
 */
class AgentInstallScriptServerUrlTest {

    private static String served(String serverUrl) {
        AgentInstallScriptController c = new AgentInstallScriptController();
        ReflectionTestUtils.setField(c, "automationImage", "docker.io/xamops/automation:v2.1.0");
        ReflectionTestUtils.setField(c, "serverUrl", serverUrl);
        ResponseEntity<String> resp = c.eksInstallScript();
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        return resp.getBody();
    }

    @Test
    void defaultsToThisServer_andKeepsThePreflightSentinel() {
        String body = served("https://uat.xamops.com/");

        assertThat(body).contains("XAMOPS_SERVER_URL=\"${XAMOPS_SERVER_URL:-https://uat.xamops.com}\"");
        // The bare placeholder is preflight's "not served" case arm and must survive.
        assertThat(body).contains("__XAMOPS_SERVER_URL__|\"\")");
        assertThat(body).contains("PROVIDER=\"${PROVIDER:-eks}\"");
    }

    @Test
    void anythingButAPlainUrl_isNotSplicedIn() {
        String body = served("https://uat.xamops.com\"; rm -rf ~; echo \"");

        assertThat(body).contains("XAMOPS_SERVER_URL=\"${XAMOPS_SERVER_URL:-__XAMOPS_SERVER_URL__}\"");
        assertThat(body).doesNotContain("rm -rf ~");
    }

    @Test
    void unsetProperty_leavesThePlaceholder() {
        assertThat(served("")).contains("${XAMOPS_SERVER_URL:-__XAMOPS_SERVER_URL__}");
    }
}

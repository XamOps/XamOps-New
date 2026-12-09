package com.xammer.cloud.onboarding;

import com.xammer.cloud.domain.KubernetesClusterConfig;
import com.xammer.cloud.service.onboarding.AutomationIdentityVerifier;
import com.xammer.cloud.service.onboarding.AutomationIdentityVerifier.Outcome;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Design §3.4: only an ARN matching the write role keeps the automation identity fresh. */
class AutomationIdentityVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
    private static final String ACCOUNT = "123456789012";
    private static final String WRITE_ROLE =
            "arn:aws:iam::123456789012:role/xamops/xamops-cluster-c-WriteRolePodId-AbC";
    private static final String MATCHING =
            "arn:aws:sts::123456789012:assumed-role/xamops-cluster-c-WriteRolePodId-AbC/eks-c-xamops-aut-1";

    private static KubernetesClusterConfig config(String writeRole) {
        KubernetesClusterConfig c = new KubernetesClusterConfig();
        c.setClusterName("c");
        c.setWriteRoleArn(writeRole);
        return c;
    }

    @Test
    void matchingRole_verifiesAndStampsSeenAt() {
        KubernetesClusterConfig c = config(WRITE_ROLE);
        assertThat(AutomationIdentityVerifier.apply(c, ACCOUNT, Map.of("awsIdentityArn", MATCHING), NOW))
                .isEqualTo(Outcome.MATCH);
        assertThat(c.getAutomationVerifiedAt()).isEqualTo(NOW);
        assertThat(c.getAutomationIdentitySeenAt()).isEqualTo(NOW);
        assertThat(c.getAutomationIdentityArn()).isEqualTo(MATCHING);
    }

    @Test
    void nodeRoleFallback_isAMismatch_andClearsVerification() {
        KubernetesClusterConfig c = config(WRITE_ROLE);
        c.setAutomationVerifiedAt(NOW.minusSeconds(600));
        c.setAutomationIdentitySeenAt(NOW.minusSeconds(60));
        String nodeRole = "arn:aws:sts::123456789012:assumed-role/eks-node-group-role/i-0abc";

        assertThat(AutomationIdentityVerifier.apply(c, ACCOUNT, Map.of("awsIdentityArn", nodeRole), NOW))
                .isEqualTo(Outcome.MISMATCH);
        assertThat(c.getAutomationVerifiedAt()).isNull();
        assertThat(c.getAutomationIdentitySeenAt()).isNull();
    }

    @Test
    void sameRoleNameInAnotherAccount_isAMismatch() {
        KubernetesClusterConfig c = config(WRITE_ROLE);
        String otherAccount = MATCHING.replace("123456789012", "999999999999");
        assertThat(AutomationIdentityVerifier.apply(c, ACCOUNT, Map.of("awsIdentityArn", otherAccount), NOW))
                .isEqualTo(Outcome.MISMATCH);
        assertThat(AutomationIdentityVerifier.apply(c, "999999999999", Map.of("awsIdentityArn", MATCHING), NOW))
                .isEqualTo(Outcome.MISMATCH);
    }

    @Test
    void absentOrMalformed_writesNothing() {
        KubernetesClusterConfig c = config(WRITE_ROLE);
        c.setAutomationIdentitySeenAt(NOW.minusSeconds(60));
        assertThat(AutomationIdentityVerifier.apply(c, ACCOUNT, Map.of(), NOW)).isEqualTo(Outcome.ABSENT);
        assertThat(AutomationIdentityVerifier.apply(c, ACCOUNT, Map.of("awsIdentityArn", "not-an-arn"), NOW))
                .isEqualTo(Outcome.IGNORED);
        assertThat(c.getAutomationIdentitySeenAt()).isEqualTo(NOW.minusSeconds(60));
    }

    @Test
    void beforeTheWriteRoleIsReported_onlyTheArnIsKept() {
        KubernetesClusterConfig c = config(null);
        assertThat(AutomationIdentityVerifier.apply(c, ACCOUNT, Map.of("awsIdentityArn", MATCHING), NOW))
                .isEqualTo(Outcome.NO_WRITE_ROLE);
        assertThat(c.getAutomationIdentityArn()).isEqualTo(MATCHING);
        assertThat(c.getAutomationIdentitySeenAt()).isNull();
    }
}

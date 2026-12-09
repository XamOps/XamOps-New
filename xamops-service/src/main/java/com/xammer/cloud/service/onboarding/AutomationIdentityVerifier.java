package com.xammer.cloud.service.onboarding;

import com.xammer.cloud.domain.KubernetesClusterConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks the automation agent's reported AWS identity against the cluster's write role (design §3.4).
 *
 * <p>This is a configuration check, not authentication: the ARN is self-asserted by whoever holds
 * the automation key, which is the authentication. It catches a mis-wired role (no association,
 * node-role fallback, wrong account). Only a match keeps {@code automation_identity_seen_at} fresh,
 * which is what {@code K8sAutomationAccessService.clusterAutomationVerified} reads.</p>
 */
public final class AutomationIdentityVerifier {

    private static final Logger logger = LoggerFactory.getLogger(AutomationIdentityVerifier.class);

    static final Pattern STS_ARN =
            Pattern.compile("^arn:aws:sts::(\\d{12}):assumed-role/([\\w+=,.@-]+)/([\\w+=,.@-]+)$");
    static final Pattern ROLE_ARN =
            Pattern.compile("^arn:aws:iam::(\\d{12}):role/(?:[\\w+=,.@-]+/)*([\\w+=,.@-]+)$");

    public enum Outcome { ABSENT, IGNORED, NO_WRITE_ROLE, MATCH, MISMATCH }

    private AutomationIdentityVerifier() {
    }

    /**
     * Applies one heartbeat's identity to the config row (the caller saves it).
     *
     * @param ownerAccount the owning account's AWS number, from the authenticated principal
     */
    public static Outcome apply(KubernetesClusterConfig config, String ownerAccount,
                                Map<String, Object> body, Instant now) {
        Object raw = body == null ? null : body.get("awsIdentityArn");
        if (raw == null && body != null) {
            raw = body.get("identityArn"); // earlier field name
        }
        if (!(raw instanceof String s) || s.isBlank()) {
            return Outcome.ABSENT; // nothing is written; the 2-h freshness rule closes the gate
        }
        String arn = s.trim();
        Matcher reported = STS_ARN.matcher(arn);
        if (arn.length() > 512 || !reported.matches()) {
            logger.debug("Ignoring malformed awsIdentityArn for cluster {}", config.getClusterName());
            return Outcome.IGNORED;
        }
        config.setAutomationIdentityArn(arn);

        String writeRole = config.getWriteRoleArn();
        Matcher expected = writeRole == null ? null : ROLE_ARN.matcher(writeRole);
        if (expected == null || !expected.matches()) {
            return Outcome.NO_WRITE_ROLE; // the installer hasn't reported the role yet
        }
        String account = normalise(reported.group(1));
        boolean match = account.equals(normalise(expected.group(1)))
                && account.equals(normalise(ownerAccount))
                && reported.group(2).equals(expected.group(2));
        if (match) {
            if (config.getAutomationVerifiedAt() == null) {
                config.setAutomationVerifiedAt(now);
                logger.info("Automation identity verified for cluster {} (role {})",
                        config.getClusterName(), expected.group(2));
            }
            config.setAutomationIdentitySeenAt(now);
            return Outcome.MATCH;
        }
        if (config.getAutomationVerifiedAt() != null || config.getAutomationIdentitySeenAt() != null) {
            logger.warn("Automation identity mismatch for cluster {}: reported role {} in {}, expected {} in {}",
                    config.getClusterName(), reported.group(2), reported.group(1),
                    expected.group(2), expected.group(1));
        }
        config.setAutomationVerifiedAt(null);
        config.setAutomationIdentitySeenAt(null);
        return Outcome.MISMATCH;
    }

    private static String normalise(String id) {
        if (id == null) {
            return "";
        }
        String t = id.trim().replaceFirst("^0+", "");
        return t.isEmpty() ? "0" : t;
    }
}

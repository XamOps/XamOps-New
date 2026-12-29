package com.xammer.cloud.xampulse.service.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.service.security.IamPrivilegeAnalyzer;
import com.xammer.cloud.service.security.PrivilegeAuditOutcome;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.iam.IamClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One IAM user or role of a stored AWS account, scored by {@link IamPrivilegeAnalyzer}: its directly attached and
 * inline policies, MFA (users), and the analyzer's risks. Read only, with calls the read-only role grants
 * (ListAttached*Policies, List*Policies, ListMFADevices, and the analyzer's policy reads); never {@code iam:GetUser}.
 *
 * <p>Returns plain maps; no AWS SDK type leaves this class. A principal of another AWS account is refused. Failures
 * come back as {@code {"missingData": true, "note": ...}} with {@code missingData} first.
 */
@Service("xpIamIdentityLookupService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class IamIdentityLookupService {

    static final int MAX_POLICIES = 20;
    static final int MAX_RISKS = 10;
    /** Not a timestamp: the last sign-in is not read (no iam:GetUser), and the analyzer must not call it stale. */
    static final String LAST_USED_NOT_READ = "Not read";

    private static final Pattern ARN = Pattern.compile(
            "^arn:([a-z-]+):(?:iam|sts)::(\\d{12}):(user|role|assumed-role|root)(?:/(.*))?$");
    private static final Pattern BARE_NAME = Pattern.compile("^[\\w+=,.@-]{1,64}$");

    private final AwsClientProvider aws;
    private final IamPrivilegeAnalyzer analyzer;

    public IamIdentityLookupService(AwsClientProvider aws, IamPrivilegeAnalyzer analyzer) {
        this.aws = aws;
        this.analyzer = analyzer;
    }

    /** What IAM says about {@code principal} (a user, role or assumed-role ARN, or a bare user name) in {@code account}. */
    public Map<String, Object> describe(CloudAccount account, String principal) {
        if (account == null || !XpClouds.isAws(account) || XpClouds.isAzure(account)) {
            return missing("IAM identities can be read for AWS accounts only.");
        }
        if (principal == null || principal.isBlank()) {
            return missing("No principal was given.");
        }
        String p = principal.trim();
        String kind;
        String name;
        String arn = null;
        Matcher m = ARN.matcher(p);
        if (m.matches()) {
            if (!account.getAwsAccountId().equals(m.group(2))) {
                return missing("This principal belongs to another AWS account; only identities of this incident's account are read.");
            }
            String type = m.group(3);
            String path = m.group(4) == null ? "" : m.group(4);
            if ("root".equals(type)) {
                return missing("The account root user has no IAM policies to read.");
            }
            if ("assumed-role".equals(type)) {
                int slash = path.indexOf('/');
                name = slash > 0 ? path.substring(0, slash) : path;
                kind = "ROLE";
                arn = "arn:" + m.group(1) + ":iam::" + m.group(2) + ":role/" + name;
            } else {
                int slash = path.lastIndexOf('/');
                name = slash >= 0 ? path.substring(slash + 1) : path;
                kind = "user".equals(type) ? "USER" : "ROLE";
                arn = p;
            }
            if (name.isBlank()) {
                return missing("The principal's ARN names no user or role.");
            }
        } else if (!p.startsWith("arn:") && BARE_NAME.matcher(p).matches() && !looksLikeId(p)) {
            kind = "USER";
            name = p;
        } else {
            return missing("This principal is not an IAM user or role name or ARN, so its policies cannot be read.");
        }

        IamClient iam;
        try {
            iam = aws.getIamClient(account);
        } catch (RuntimeException e) {
            return missing(errorNote(e));
        }
        try {
            return "USER".equals(kind) ? user(iam, name, arn) : role(iam, name, arn);
        } catch (RuntimeException e) {
            return missing(errorNote(e));
        }
    }

    private Map<String, Object> user(IamClient iam, String name, String arn) {
        List<DashboardData.IamPolicyDetail> policies = new ArrayList<>();
        iam.listAttachedUserPolicies(r -> r.userName(name)).attachedPolicies()
                .forEach(x -> policies.add(new DashboardData.IamPolicyDetail(x.policyName(), x.policyArn(), "Managed")));
        iam.listUserPolicies(r -> r.userName(name)).policyNames()
                .forEach(x -> policies.add(new DashboardData.IamPolicyDetail(x, null, "Inline")));
        boolean mfa = !iam.listMFADevices(r -> r.userName(name)).mfaDevices().isEmpty();
        DashboardData.IamUserDetail user = new DashboardData.IamUserDetail(name, null, arn, null, LAST_USED_NOT_READ,
                List.of(), policies, mfa);
        PrivilegeAuditOutcome outcome = analyzer.analyze(iam, List.of(user), List.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "USER");
        out.put("name", name);
        out.put("arn", arn);
        out.put("mfaEnabled", mfa);
        putScored(out, policies, user.getRiskLevel(), user.getRiskScore(), user.getRisks(), outcome);
        return out;
    }

    private Map<String, Object> role(IamClient iam, String name, String arn) {
        List<DashboardData.IamPolicyDetail> policies = new ArrayList<>();
        iam.listAttachedRolePolicies(r -> r.roleName(name)).attachedPolicies()
                .forEach(x -> policies.add(new DashboardData.IamPolicyDetail(x.policyName(), x.policyArn(), "Managed")));
        iam.listRolePolicies(r -> r.roleName(name)).policyNames()
                .forEach(x -> policies.add(new DashboardData.IamPolicyDetail(x, null, "Inline")));
        DashboardData.IamRoleDetail role = new DashboardData.IamRoleDetail(name, null, arn, null, null, policies);
        PrivilegeAuditOutcome outcome = analyzer.analyze(iam, List.of(), List.of(role));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "ROLE");
        out.put("name", name);
        out.put("arn", arn);
        putScored(out, policies, role.getRiskLevel(), role.getRiskScore(), role.getRisks(), outcome);
        return out;
    }

    private static void putScored(Map<String, Object> out, List<DashboardData.IamPolicyDetail> policies, String level,
                                  int score, List<DashboardData.IamAccessRisk> risks, PrivilegeAuditOutcome outcome) {
        List<Map<String, Object>> ps = new ArrayList<>();
        for (DashboardData.IamPolicyDetail p : policies) {
            if (ps.size() >= MAX_POLICIES) break;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", p.getPolicyName());
            m.put("arn", p.getPolicyArn());
            m.put("type", p.getType());
            m.put("documentAnalyzed", p.isDocumentAnalyzed());
            ps.add(m);
        }
        out.put("policyCount", policies.size());
        out.put("attachedPolicies", ps);
        out.put("riskLevel", level);
        out.put("riskScore", score);
        List<Map<String, Object>> rs = new ArrayList<>();
        for (DashboardData.IamAccessRisk r : risks == null ? List.<DashboardData.IamAccessRisk>of() : risks) {
            if (rs.size() >= MAX_RISKS) break;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", r.getCode());
            m.put("severity", r.getSeverity());
            m.put("title", r.getTitle());
            m.put("description", r.getDescription());
            rs.add(m);
        }
        out.put("risks", rs);
        boolean degraded = outcome != null && outcome.degraded();
        out.put("degraded", degraded);
        String note = "Policies inherited from IAM groups and the last sign-in time are not read here.";
        out.put("note", degraded && outcome.note() != null ? outcome.note() + " " + note : note);
    }

    /** Ids (AIDA…, AROA…, AKIA…) are not names: IAM cannot be asked about them by name. */
    private static boolean looksLikeId(String p) {
        return p.matches("^(AIDA|AROA|AKIA|ASIA|AGPA|ANPA|AIPA)[A-Z0-9]{12,}$");
    }

    private static String errorNote(RuntimeException e) {
        if (e instanceof AwsServiceException ase) {
            String code = ase.awsErrorDetails() == null || ase.awsErrorDetails().errorCode() == null
                    ? "" : ase.awsErrorDetails().errorCode().toLowerCase(Locale.ROOT);
            if (ase.statusCode() == 403 || code.contains("accessdenied") || code.contains("unauthorized")) {
                return "The XamOps role is not allowed to read this identity's IAM policies.";
            }
            if (ase.statusCode() == 404 || code.contains("nosuchentity")) {
                return "IAM has no such user or role in this account now (it may have been deleted).";
            }
            if (ase.statusCode() == 429 || code.contains("throttl")) {
                return "IAM is rate-limiting reads for this account right now.";
            }
        }
        return "IAM could not be read just now.";
    }

    private static Map<String, Object> missing(String note) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("missingData", true);
        out.put("note", note);
        return out;
    }
}

package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.dto.XpSetupPlanRequest;
import com.xammer.cloud.xampulse.dto.XpStackApplyResult;
import com.xammer.cloud.xampulse.dto.XpStackLink;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudformation.model.Capability;
import software.amazon.awssdk.services.cloudformation.model.Change;
import software.amazon.awssdk.services.cloudformation.model.ChangeSetNotFoundException;
import software.amazon.awssdk.services.cloudformation.model.ChangeSetType;
import software.amazon.awssdk.services.cloudformation.model.CloudFormationException;
import software.amazon.awssdk.services.cloudformation.model.CreateChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.DeleteChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksRequest;
import software.amazon.awssdk.services.cloudformation.model.ExecuteChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeChangeSetResponse;
import software.amazon.awssdk.services.cloudformation.model.Parameter;
import software.amazon.awssdk.services.cloudformation.model.ResourceChange;
import software.amazon.awssdk.services.cloudformation.model.Stack;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Applies a region's saved target (which instances get the agent) to its AWS stack from XamOps, in one click, instead
 * of the customer opening the AWS console, replacing the template and retyping instance ids.
 *
 * <p>Works through a CloudFormation change set under the connection role, never with a service role, so the change
 * runs with exactly the permissions the stack's TargetUpdateManagedPolicy grants (install jobs only, only through
 * CloudFormation) and lands in the stack's own event history. That grant exists once the customer has approved the
 * home stack with {@code XamOpsConnectionRoleName} set; until then CloudFormation refuses and the customer gets the
 * console path, which carries that value, once.
 *
 * <p>Applied only when every change is an install job (AWS::SSM::Association). A change set that would also touch the
 * install document, the archive role, the bucket, the key or XamOps' own permission (typically the first update after
 * a XamPulse template upgrade) is removed unexecuted and sent to the customer to approve in AWS: what the agent
 * installer does, and what XamOps may do, is never changed without a person approving it there.
 */
@Service("xpStackApplyService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseStackApplyService {

    private static final Logger log = LoggerFactory.getLogger(XamPulseStackApplyService.class);

    /** The global template's parameter that grants target updates (TargetUpdateManagedPolicy). */
    public static final String GRANT_PARAMETER = "XamOpsConnectionRoleName";
    /** Change sets are named with this prefix; TargetUpdateManagedPolicy only lets XamOps describe, run and delete these. */
    static final String CHANGE_SET_PREFIX = "xamops-xampulse-";
    /** The only resource type XamOps applies itself. */
    static final String INSTALL_JOB = "AWS::SSM::Association";
    /** Sleeps per request while AWS prepares (about 8 s at 2 s each): one request stays inside the browser's 20 s. */
    static final int WAIT_POLLS = 4;
    /** A change set older than this is prepared again rather than run. */
    static final Duration MAX_CHANGE_SET_AGE = Duration.ofMinutes(15);
    private static final Pattern OUR_CHANGE_SET = Pattern.compile("^" + CHANGE_SET_PREFIX + "\\d{1,19}$");
    private static final Pattern ROLE_NAME = Pattern.compile("^[A-Za-z0-9+=,.@_-]{1,64}$");

    /** Pause between DescribeChangeSet calls; replaced in tests. */
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final XpAccountConfigRepository configs;
    private final XpAccountRegionRepository regions;
    private final AwsClientProvider aws;
    private final XamPulseTemplateService templates;
    private final AuditService audit;
    private final Clock clock;
    private final Sleeper sleeper;
    private final long pollMillis;

    @org.springframework.beans.factory.annotation.Autowired
    public XamPulseStackApplyService(XpAccountConfigRepository configs, XpAccountRegionRepository regions, AwsClientProvider aws,
                                     XamPulseTemplateService templates, AuditService audit) {
        this(configs, regions, aws, templates, audit, Clock.systemUTC(), Thread::sleep, 2000);
    }

    XamPulseStackApplyService(XpAccountConfigRepository configs, XpAccountRegionRepository regions, AwsClientProvider aws,
                              XamPulseTemplateService templates, AuditService audit, Clock clock, Sleeper sleeper, long pollMillis) {
        this.configs = configs;
        this.regions = regions;
        this.aws = aws;
        this.templates = templates;
        this.audit = audit;
        this.clock = clock;
        this.sleeper = sleeper;
        this.pollMillis = pollMillis;
    }

    /** The connection role's name (no path), from the account's role ARN; empty when there is no usable one. */
    public static String connectionRoleName(CloudAccount account) {
        String arn = account == null ? null : account.getRoleArn();
        if (arn == null || !arn.contains(":role/")) {
            return "";
        }
        String name = arn.substring(arn.lastIndexOf('/') + 1);
        return ROLE_NAME.matcher(name).matches() ? name : "";
    }

    /**
     * Applies the region's saved target, in steps short enough for one browser request each. Without
     * {@code changeSet} it prepares a change set and waits a few seconds for AWS; with one (from a {@code PREPARING}
     * answer) it carries on with that change set. Preparing alone can take a minute, so the caller asks again while the
     * answer is {@code PREPARING}.
     *
     * <p>Never throws for "XamOps may not do this"; that is {@code APPROVE_IN_AWS} with the console path. Throws for a
     * state the customer must fix first (no stack, stack busy or failed).
     */
    public XpStackApplyResult apply(CloudAccount account, String region, String changeSet, ClientUserDetails user, String ip) {
        String continuing = changeSet == null || changeSet.isBlank() ? null : changeSet;
        if (continuing != null && !OUR_CHANGE_SET.matcher(continuing).matches()) {
            throw XamPulseException.notFound();
        }
        XpAccountConfig cfg = configs.findByCloudAccountId(account.getId()).orElseThrow(XamPulseException::notSetUp);
        XpAccountRegion row = regions.findByCloudAccountIdAndRegion(account.getId(), region).orElseThrow(XamPulseException::notFound);
        String stackRef = row.getStackId() != null && !row.getStackId().isBlank() ? row.getStackId() : row.getStackName();
        CloudFormationClient cfn = aws.getCloudFormationClient(account, region);

        DescribeChangeSetResponse earlier = null;
        if (continuing != null && stackRef != null) {
            earlier = describeChangeSet(cfn, stackRef, continuing);
            if (earlier != null && executing(earlier)) {
                // Already started by an earlier call whose answer was lost: report it, never run it twice.
                return applying(region, row, changesOf(earlier));
            }
        }

        String rowState = XpTargetState.stackState(row.getState());
        if ("NONE".equals(rowState)) {
            throw XamPulseException.conflict("There is no XamPulse stack in " + region + " yet. Create it in AWS with the link first.");
        }
        if ("DEPLOYING".equals(rowState)) {
            throw XamPulseException.conflict("The AWS stack in " + region + " is still updating. Wait for it to finish and try again.");
        }
        if ("FAILED".equals(rowState)) {
            throw XamPulseException.conflict("The AWS stack in " + region + " failed. Repair or delete it in AWS, then try again.");
        }
        if ("TAG".equals(row.getTargetMode()) && (row.getObserveTagKey() == null || row.getObserveTagKey().isBlank())) {
            throw XamPulseException.conflict("The tag rule in " + region + " has no tag key. Set it in Manage existing first.");
        }

        boolean home = Objects.equals(region, cfg.getHomeRegion());
        XamPulseTemplateService.Template template = templates.template(!home);
        String templateUrl = templates.templateUrl(template);
        Map<String, String> desired = desiredTarget(row);
        String kind = home ? "GLOBAL" : "REGIONAL";
        String grantRole = connectionRoleName(account);

        Stack stack;
        try {
            List<Stack> found = cfn.describeStacks(DescribeStacksRequest.builder().stackName(stackRef).build()).stacks();
            if (found.isEmpty()) {
                throw XamPulseException.conflict("The XamPulse stack in " + region + " no longer exists. Refresh Setup.");
            }
            stack = found.get(0);
        } catch (CloudFormationException e) {
            throw awsError("read the stack", e);
        }
        String status = stack.stackStatusAsString();
        if (status == null || !status.endsWith("_COMPLETE") || status.startsWith("DELETE") || "ROLLBACK_COMPLETE".equals(status)) {
            throw XamPulseException.conflict("The AWS stack in " + region + " is " + status + ". Wait for it to finish, refresh Setup, and try again.");
        }
        XpStackLink consoleLink = consoleLink(region, kind, row.getStackName(), stack.stackId(), desired, home, grantRole, templateUrl);

        String changeSetName;
        DescribeChangeSetResponse described;
        if (continuing != null && earlier != null && preparedFor(earlier, desired)) {
            changeSetName = continuing;
            described = pending(earlier) ? awaitChangeSet(cfn, stack.stackId(), changeSetName) : earlier;
        } else {
            if (earlier != null) {
                // Too old, overtaken by another change, or prepared for a target that has changed since: never run it.
                deleteQuietly(cfn, stack.stackId(), continuing);
            }
            Prepared fresh = create(cfn, stack, template, desired, region, row, consoleLink, home, grantRole, templateUrl);
            if (fresh.refused() != null) {
                return fresh.refused();
            }
            changeSetName = fresh.changeSet();
            if (continuing != null) {
                // This call already spent its time reading the old one; the caller asks again for the new one.
                return preparing(region, row, changeSetName);
            }
            described = awaitChangeSet(cfn, stack.stackId(), changeSetName);
        }
        if (pending(described)) {
            return preparing(region, row, changeSetName);
        }

        if (noChanges(described)) {
            deleteQuietly(cfn, stack.stackId(), changeSetName);
            audit.record(user, account.getId(), "setup.stack-apply", "region=" + region + " result=already-applied", ip);
            return new XpStackApplyResult(XpStackApplyResult.ALREADY_APPLIED, region, row.getStackName(), List.of(),
                    "AWS already runs this target. Nothing needed changing.", null, null);
        }
        if (!"CREATE_COMPLETE".equals(described.statusAsString())) {
            deleteQuietly(cfn, stack.stackId(), changeSetName);
            String why = described.statusReason() == null || described.statusReason().isBlank()
                    ? "AWS could not prepare the change." : described.statusReason();
            return approveInAws(region, row, consoleLink, "AWS could not prepare this change: " + why);
        }

        List<XpStackApplyResult.Change> changes = changesOf(described);
        Set<String> needsApproval = new LinkedHashSet<>();
        for (Change c : described.changes()) {
            ResourceChange rc = c.resourceChange();
            if (rc != null && !INSTALL_JOB.equals(rc.resourceType())) {
                needsApproval.add(describe(rc.resourceType(), rc.logicalResourceId()));
            }
        }
        if (!needsApproval.isEmpty()) {
            deleteQuietly(cfn, stack.stackId(), changeSetName);
            return approveInAws(region, row, consoleLink, "This update also changes " + String.join(", ", needsApproval)
                    + ", usually after a XamPulse upgrade. Changes like that always come to you: approve this one in AWS."
                    + " Changes to which instances are monitored then apply here again.");
        }

        try {
            cfn.executeChangeSet(ExecuteChangeSetRequest.builder().stackName(stack.stackId()).changeSetName(changeSetName).build());
        } catch (CloudFormationException e) {
            deleteQuietly(cfn, stack.stackId(), changeSetName);
            if (denied(e)) {
                return approveInAws(region, row, consoleLink, notGrantedYet(home, grantRole));
            }
            throw awsError("apply the change", e);
        }
        log.info("XamPulse target applied from XamOps: account {} region {} changes {}", account.getId(), region, changes.size());
        audit.record(user, account.getId(), "setup.stack-apply", "region=" + region + " changes=" + changes.size(), ip);
        return applying(region, row, changes);
    }

    /** A new change set's name, or why XamOps may not prepare one ({@code refused}). */
    private record Prepared(String changeSet, XpStackApplyResult refused) {}

    private Prepared create(CloudFormationClient cfn, Stack stack, XamPulseTemplateService.Template template, Map<String, String> desired,
                            String region, XpAccountRegion row, XpStackLink consoleLink, boolean home, String grantRole, String templateUrl) {
        Map<String, String> existing = new LinkedHashMap<>();
        stack.parameters().forEach(p -> existing.put(p.parameterKey(), p.parameterValue()));
        List<Parameter> parameters = new ArrayList<>();
        for (Map.Entry<String, Boolean> declared : declaredParameters(template.content()).entrySet()) {
            String key = declared.getKey();
            if (desired.containsKey(key)) {
                parameters.add(Parameter.builder().parameterKey(key).parameterValue(desired.get(key)).build());
            } else if (existing.containsKey(key)) {
                // Everything that is not the target keeps the stack's value: the ExternalId, the bucket, the URLs, and
                // the grant itself, which only a person approving in AWS sets or clears.
                parameters.add(Parameter.builder().parameterKey(key).usePreviousValue(true).build());
            } else if (!declared.getValue()) {
                return new Prepared(null, approveInAws(region, row, consoleLink, "The current XamPulse template needs a value for " + key
                        + " that this stack does not have yet. Approve this update in AWS once."));
            }
        }
        String changeSetName = CHANGE_SET_PREFIX + clock.millis();
        try {
            // No roleARN, on purpose: the change runs with the connection role's own (TargetUpdateManagedPolicy) permissions.
            cfn.createChangeSet(CreateChangeSetRequest.builder().stackName(stack.stackId())
                    .changeSetName(changeSetName)
                    .changeSetType(ChangeSetType.UPDATE)
                    .templateURL(templateUrl)
                    .capabilities(Capability.CAPABILITY_NAMED_IAM)
                    .parameters(parameters)
                    .description("XamPulse: instances to monitor in " + region + ", applied from XamOps")
                    .build());
        } catch (CloudFormationException e) {
            if (denied(e)) {
                return new Prepared(null, approveInAws(region, row, consoleLink, notGrantedYet(home, grantRole)));
            }
            throw awsError("prepare the change", e);
        }
        return new Prepared(changeSetName, null);
    }

    /**
     * Whether a change set from an earlier call may still be run: recent, not overtaken by another change, and prepared
     * for the target saved now (the customer may have changed it in another tab since).
     */
    boolean preparedFor(DescribeChangeSetResponse d, Map<String, String> desired) {
        if (d.creationTime() != null && d.creationTime().isBefore(clock.instant().minus(MAX_CHANGE_SET_AGE))) {
            return false;
        }
        if ("OBSOLETE".equals(d.executionStatusAsString())) {
            return false;
        }
        Map<String, String> prepared = new LinkedHashMap<>();
        d.parameters().forEach(p -> {
            if (p.parameterValue() != null) {
                prepared.put(p.parameterKey(), p.parameterValue());
            }
        });
        for (Map.Entry<String, String> want : desired.entrySet()) {
            String got = prepared.get(want.getKey());
            if (got != null && !got.equals(want.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean pending(DescribeChangeSetResponse d) {
        String s = d.statusAsString();
        return "CREATE_PENDING".equals(s) || "CREATE_IN_PROGRESS".equals(s);
    }

    private static boolean executing(DescribeChangeSetResponse d) {
        String s = d.executionStatusAsString();
        return "EXECUTE_IN_PROGRESS".equals(s) || "EXECUTE_COMPLETE".equals(s) || "EXECUTE_FAILED".equals(s);
    }

    private static List<XpStackApplyResult.Change> changesOf(DescribeChangeSetResponse d) {
        List<XpStackApplyResult.Change> changes = new ArrayList<>();
        for (Change c : d.changes()) {
            ResourceChange rc = c.resourceChange();
            if (rc != null) {
                changes.add(new XpStackApplyResult.Change(rc.logicalResourceId(), rc.actionAsString(),
                        describe(rc.resourceType(), rc.logicalResourceId())));
            }
        }
        return changes;
    }

    private static XpStackApplyResult preparing(String region, XpAccountRegion row, String changeSetName) {
        return new XpStackApplyResult(XpStackApplyResult.PREPARING, region, row.getStackName(), List.of(), null, null, changeSetName);
    }

    private static XpStackApplyResult applying(String region, XpAccountRegion row, List<XpStackApplyResult.Change> changes) {
        return new XpStackApplyResult(XpStackApplyResult.APPLYING, region, row.getStackName(), changes, null, null, null);
    }

    /** The target parameters the region's saved rule needs; unused instance-id chunks are cleared. */
    static Map<String, String> desiredTarget(XpAccountRegion row) {
        XpSetupPlanRequest.RegionSelection selection = XamPulseSetupService.selectionOf(row);
        List<List<String>> chunks = "ALL_MANAGED".equals(selection.targetMode()) ? List.of()
                : XamPulseSetupService.chunk(selection.instanceIds());
        Map<String, String> params = new LinkedHashMap<>(XamPulseSetupService.targetParams(selection, chunks));
        for (int index = 0; index < 10; index++) {
            params.putIfAbsent(index == 0 ? "InstanceIds" : "InstanceIds" + (index + 1), "");
        }
        return params;
    }

    /** Parameter names the template declares, mapped to whether each has a default. */
    static Map<String, Boolean> declaredParameters(String templateBody) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        Object parameters = CfnYaml.parse(templateBody).get("Parameters");
        if (parameters instanceof Map<?, ?> map) {
            map.forEach((key, spec) -> out.put(String.valueOf(key), spec instanceof Map<?, ?> s && s.containsKey("Default")));
        }
        return out;
    }

    private XpStackLink consoleLink(String region, String kind, String stackName, String stackId, Map<String, String> desired,
                                    boolean home, String grantRole, String templateUrl) {
        Map<String, String> params = new LinkedHashMap<>(desired);
        if (home && !grantRole.isEmpty()) {
            params.put(GRANT_PARAMETER, grantRole);
        }
        return XpStackLink.update(region, kind, stackName, templates.updateStackUrl(region, stackId), params, templateUrl);
    }

    private static XpStackApplyResult approveInAws(String region, XpAccountRegion row, XpStackLink link, String reason) {
        return new XpStackApplyResult(XpStackApplyResult.APPROVE_IN_AWS, region, row.getStackName(), List.of(), reason, link, null);
    }

    private static String notGrantedYet(boolean home, String grantRole) {
        if (grantRole.isEmpty()) {
            return "XamOps cannot change this stack: the account has no connection role to grant it to. Approve the update in AWS.";
        }
        return home
                ? "XamOps cannot change this stack yet. Approve this update in AWS once, with " + GRANT_PARAMETER + " set to "
                        + grantRole + " as shown. After that, changes to which instances are monitored apply here in one click."
                : "XamOps cannot change this stack yet. Approve it in AWS this time. To apply later changes here in one click, "
                        + "update the home region's XamPulse stack once with " + GRANT_PARAMETER + " set to " + grantRole + ".";
    }

    static String describe(String type, String logicalId) {
        if (INSTALL_JOB.equals(type)) {
            if ("AssociationTag".equals(logicalId)) {
                return "the install job for the tag rule";
            }
            if ("AssociationAll".equals(logicalId)) {
                return "the install job for all managed instances";
            }
            if (logicalId != null && logicalId.startsWith("AssociationIds")) {
                return "the install job for instances added by ID (list " + logicalId.substring("AssociationIds".length()) + ")";
            }
            return "an install job (" + logicalId + ")";
        }
        if ("AWS::SSM::Document".equals(type)) {
            return "the install document (" + logicalId + ")";
        }
        // TargetUpdatePolicy is the inline policy of templates before TargetUpdateManagedPolicy; the first update to a
        // newer template removes it, and that change is XamOps' own permission too.
        if (("AWS::IAM::ManagedPolicy".equals(type) && "TargetUpdateManagedPolicy".equals(logicalId))
                || ("AWS::IAM::Policy".equals(type) && "TargetUpdatePolicy".equals(logicalId))) {
            return "XamOps' own permission (" + logicalId + ")";
        }
        if (type != null && type.startsWith("AWS::IAM::")) {
            return "the archive role (" + logicalId + ")";
        }
        if (type != null && type.startsWith("AWS::S3::")) {
            return "the log bucket (" + logicalId + ")";
        }
        if (type != null && type.startsWith("AWS::KMS::")) {
            return "the encryption key (" + logicalId + ")";
        }
        return logicalId + " (" + type + ")";
    }

    /**
     * Waits a few seconds for AWS to finish preparing, never longer than one request may take; returns the change set
     * as it stands, still pending if AWS needs longer.
     */
    private DescribeChangeSetResponse awaitChangeSet(CloudFormationClient cfn, String stackId, String changeSetName) {
        DescribeChangeSetResponse r = null;
        for (int attempt = 0; attempt <= WAIT_POLLS; attempt++) {
            if (attempt > 0) {
                try {
                    sleeper.sleep(pollMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            r = describeChangeSet(cfn, stackId, changeSetName);
            if (r == null) {
                throw XamPulseException.conflict("The prepared change is gone from AWS. Nothing was applied; try again.");
            }
            if (!pending(r)) {
                return r;
            }
        }
        return r;
    }

    /** The change set, or null when AWS no longer has it. */
    private static DescribeChangeSetResponse describeChangeSet(CloudFormationClient cfn, String stack, String changeSetName) {
        try {
            return cfn.describeChangeSet(DescribeChangeSetRequest.builder().stackName(stack).changeSetName(changeSetName).build());
        } catch (ChangeSetNotFoundException e) {
            return null;
        } catch (CloudFormationException e) {
            String code = e.awsErrorDetails() == null ? null : e.awsErrorDetails().errorCode();
            if ("ChangeSetNotFound".equals(code) || "ChangeSetNotFoundException".equals(code)) {
                return null;
            }
            throw awsError("read the prepared change", e);
        }
    }

    /** CloudFormation reports "nothing to change" as a FAILED change set; its wording has varied. */
    static boolean noChanges(DescribeChangeSetResponse r) {
        if (!"FAILED".equals(r.statusAsString())) {
            return false;
        }
        String reason = String.valueOf(r.statusReason());
        return reason.contains("didn't contain changes") || reason.contains("No updates are to be performed");
    }

    private static boolean denied(CloudFormationException e) {
        String code = e.awsErrorDetails() == null ? null : e.awsErrorDetails().errorCode();
        return e.statusCode() == 403 || "AccessDenied".equals(code) || "AccessDeniedException".equals(code)
                || (e.getMessage() != null && e.getMessage().contains("not authorized to perform"));
    }

    private static XamPulseException awsError(String what, CloudFormationException e) {
        String message = e.awsErrorDetails() != null && e.awsErrorDetails().errorMessage() != null
                ? e.awsErrorDetails().errorMessage() : e.getMessage();
        return new XamPulseException("XP_STACK_UPDATE_REFUSED", 409, "AWS refused to " + what + ": " + message);
    }

    private static void deleteQuietly(CloudFormationClient cfn, String stackId, String changeSetName) {
        try {
            cfn.deleteChangeSet(DeleteChangeSetRequest.builder().stackName(stackId).changeSetName(changeSetName).build());
        } catch (RuntimeException e) {
            log.debug("XamPulse: could not delete change set {}: {}", changeSetName, e.toString());
        }
    }
}

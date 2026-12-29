package com.xammer.cloud.service.autospotting.aws.connection;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.FeatureConnection;
import com.xammer.cloud.service.autospotting.aws.AwsErrors;
import com.xammer.cloud.service.autospotting.aws.AwsReadException;
import com.xammer.cloud.service.autospotting.aws.AwsReadOnlyView;
import com.xammer.cloud.service.autospotting.aws.AwsViewSource;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.stack.StackDiagnosisService;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksResponse;
import software.amazon.awssdk.services.cloudformation.model.Output;
import software.amazon.awssdk.services.cloudformation.model.Parameter;
import software.amazon.awssdk.services.cloudformation.model.Stack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds the customer's AutoSpotting stack through the read-only role (design 5.5 step 5): by recorded stack id, then
 * by the stack name the link carried, then (while no stack is recorded) by a bounded listing search that matches the
 * {@code AutoSpottingRoleArn} output. Everything read from the customer's account is pattern-checked before use.
 */
@Component
public class AsStackLookup {
    static final Pattern VERSION = Pattern.compile("^as-\\d{4}\\.\\d{2}\\.\\d{1,3}$");
    static final Pattern ROLE_ID = Pattern.compile("^[A-Z0-9]{16,128}$");
    static final int MAX_PAGES = 3;
    static final Set<String> HEALTHY = Set.of("CREATE_COMPLETE", "UPDATE_COMPLETE", "UPDATE_ROLLBACK_COMPLETE");
    static final String OUT_ROLE_ARN = "AutoSpottingRoleArn";
    static final String OUT_VERSION = "TemplateVersion";
    static final String OUT_FORWARDER = "AutoSpottingForwarderRoleId";

    /** A stack as read, with only the values XamOps uses. */
    public record StackInfo(String stackId, String region, String status, String templateVersion,
                            String forwarderRoleId, String roleArnOutput, Map<String, String> parameters) {
        public boolean inProgress() {
            return status != null && status.endsWith("_IN_PROGRESS") && !status.contains("ROLLBACK");
        }

        public boolean healthy() {
            return status != null && HEALTHY.contains(status);
        }
    }

    /** The lookup outcome: the stack, or {@code readFailed} when AWS could not be asked (not the same as absent). */
    public record Lookup(Optional<StackInfo> stack, boolean readFailed) {
        static Lookup found(StackInfo s) {
            return new Lookup(Optional.of(s), false);
        }

        static Lookup absent() {
            return new Lookup(Optional.empty(), false);
        }

        static Lookup failed() {
            return new Lookup(Optional.empty(), true);
        }
    }

    private final AwsViewSource views;

    public AsStackLookup(AwsViewSource views) {
        this.views = views;
    }

    public Lookup find(CloudAccount account, FeatureConnection c, String expectedRoleArn, String defaultRegion) {
        String region = c.getStackRegion() == null || c.getStackRegion().isBlank() ? defaultRegion : c.getStackRegion();
        boolean anyFailed = false;
        try {
            if (c.getStackId() != null && !c.getStackId().isBlank()) {
                Optional<StackInfo> byId = describe(account, region, c.getStackId());
                // A deleted stack is not the connection's stack any more: a recreated one is found by name.
                if (byId.isEmpty() || !"DELETE_COMPLETE".equals(byId.get().status())) {
                    return byId.map(Lookup::found).orElseGet(Lookup::absent);
                }
            }
            Optional<StackInfo> byName = describe(account, region, c.getStackName());
            if (byName.isPresent() && (matches(byName.get(), expectedRoleArn) || settingUp(byName.get()))) {
                return Lookup.found(byName.get());
            }
        } catch (AwsReadException e) {
            anyFailed = true;
        }
        Set<String> regions = new LinkedHashSet<>();
        regions.add(region);
        regions.addAll(StackDiagnosisService.PROBE_REGIONS);
        for (String r : regions) {
            try {
                Optional<StackInfo> hit = search(account, r, expectedRoleArn);
                if (hit.isPresent()) {
                    return Lookup.found(hit.get());
                }
            } catch (AwsReadException e) {
                // AccessDenied in one region is skipped; a transient failure makes the answer "unknown".
                if (e.kind() != ErrorKind.PERMISSION) {
                    anyFailed = true;
                }
            }
        }
        return anyFailed ? Lookup.failed() : Lookup.absent();
    }

    private Optional<StackInfo> describe(CloudAccount account, String region, String stackNameOrId) {
        AwsReadOnlyView view = views.view(account, region);
        try {
            List<Stack> stacks = AwsErrors.read("DescribeStacks", () -> view.cloudFormation()
                    .describeStacks(r -> r.stackName(stackNameOrId)).stacks());
            return stacks.isEmpty() ? Optional.empty() : Optional.of(info(stacks.get(0), region));
        } catch (AwsReadException e) {
            // CloudFormation answers a missing stack with a 400 ValidationError.
            if (e.kind() == ErrorKind.VALIDATION || e.kind() == ErrorKind.NOT_FOUND) {
                return Optional.empty();
            }
            throw e;
        }
    }

    private Optional<StackInfo> search(CloudAccount account, String region, String expectedRoleArn) {
        AwsReadOnlyView view = views.view(account, region);
        String token = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            String next = token;
            DescribeStacksResponse resp = AwsErrors.read("DescribeStacks", () -> view.cloudFormation()
                    .describeStacks(r -> r.nextToken(next)));
            for (Stack s : resp.stacks()) {
                StackInfo info = info(s, region);
                if (matches(info, expectedRoleArn) && info.healthy()) {
                    return Optional.of(info);
                }
            }
            token = resp.nextToken();
            if (token == null) {
                break;
            }
        }
        return Optional.empty();
    }

    /** A stack that is still being created has no outputs yet; by its name it is the one being set up. */
    private static boolean settingUp(StackInfo info) {
        return info.inProgress() && info.roleArnOutput() == null;
    }
    private static boolean matches(StackInfo info, String expectedRoleArn) {
        return expectedRoleArn != null && expectedRoleArn.equals(info.roleArnOutput());
    }

    static StackInfo info(Stack s, String region) {
        Map<String, String> out = new HashMap<>();
        for (Output o : s.outputs()) {
            out.put(o.outputKey(), o.outputValue());
        }
        Map<String, String> params = new HashMap<>();
        List<Parameter> list = new ArrayList<>(s.parameters());
        for (Parameter p : list) {
            params.put(p.parameterKey(), p.parameterValue());
        }
        String version = out.get(OUT_VERSION);
        if (version != null && !VERSION.matcher(version).matches()) {
            version = null;
        }
        String forwarder = out.get(OUT_FORWARDER);
        if (forwarder != null && !ROLE_ID.matcher(forwarder).matches()) {
            forwarder = null;
        }
        return new StackInfo(s.stackId(), region, s.stackStatusAsString(), version, forwarder,
                out.get(OUT_ROLE_ARN), params);
    }
}

package com.xammer.cloud.service.autospotting.aws.connection;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.FeatureConnection;
import com.xammer.cloud.dto.autospotting.v2.AsConnectionDto;
import com.xammer.cloud.dto.autospotting.v2.AsQuickCreateDto;
import com.xammer.cloud.dto.autospotting.v2.AsUpdateGuideDto;
import com.xammer.cloud.dto.autospotting.v2.StackCapabilityDto;
import com.xammer.cloud.repository.FeatureConnectionRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.service.autospotting.aws.AsOnlyCapabilities;
import com.xammer.cloud.service.autospotting.aws.AwsAutoSpottingClientFactory;
import com.xammer.cloud.service.autospotting.aws.AwsCoverageJob;
import com.xammer.cloud.service.autospotting.aws.AwsPlanReader;
import com.xammer.cloud.service.autospotting.aws.AwsPlanReader.PermissionCheck;
import com.xammer.cloud.service.autospotting.aws.AwsPlanReader.SimulationScope;
import com.xammer.cloud.service.autospotting.aws.AwsErrors;
import com.xammer.cloud.service.autospotting.aws.AwsReadException;
import com.xammer.cloud.service.autospotting.aws.AwsSessionPolicies;
import com.xammer.cloud.service.autospotting.aws.AwsViewSource;
import com.xammer.cloud.service.autospotting.aws.connection.AsStackLookup.Lookup;
import com.xammer.cloud.service.autospotting.aws.connection.AsStackLookup.StackInfo;
import com.xammer.cloud.service.autospotting.aws.events.AwsEventProperties;
import com.xammer.cloud.service.autospotting.core.AccountDeletionGuard;
import com.xammer.cloud.service.autospotting.core.AccountHasManagedGroupsException;
import com.xammer.cloud.service.autospotting.core.AsRoleMissingExit;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization.ConnectionAction;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization.Decision;
import com.xammer.cloud.service.autospotting.core.audit.AuditRedactor;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.Actor;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.AuditRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.AssumeRoleResponse;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The AutoSpotting-only connection of a read-only AWS account (design 5.4 to 5.7, amended by section 17).
 *
 * <p>Order of the checks in {@link #createQuickCreate}: feature flag, owner or write access, provider, account
 * status, access type, client allowlist and direct-account rule, state, configuration, events configuration, rate
 * limit. Tenancy ({@code requireAccess}) happens in the controller before any of them.
 *
 * <p>Logging: this package logs the exception class name and nothing from an SDK message. AWS reads go through
 * {@code AwsErrors.read}, which keeps only the {@code ErrorKind}.
 */
@Service
public class AsConnectionService {
    private static final Logger log = LoggerFactory.getLogger(AsConnectionService.class);
    static final String FEATURE = FeatureConnection.FEATURE_AUTOSPOTTING;
    static final String SESSION = AwsSessionPolicies.SESSION_NAME;
    /** Failure codes shown to the customer. */
    public static final String ROLE_NOT_ASSUMABLE = "ROLE_NOT_ASSUMABLE";
    public static final String PROBE_UNAVAILABLE = "PROBE_UNAVAILABLE";
    public static final String PERMISSIONS_MISSING = "PERMISSIONS_MISSING";
    public static final String LINK_EXPIRED = "LINK_EXPIRED";
    public static final String STACK_CREATING = "STACK_CREATING";
    public static final String STACK_FAILED = "STACK_FAILED";
    public static final String STACK_NOT_FOUND = "STACK_NOT_FOUND";
    public static final String STACK_READ_FAILED = "STACK_READ_FAILED";
    public static final String ROLE_EXPIRED = "ROLE_EXPIRED";
    /** The {@code reason} of an {@code AS_ROLE_UNUSABLE} notice for an unreadable stack. */
    static final String STACK_UNREADABLE_REASON = "STACK_UNREADABLE";
    static final String CAPABILITIES_NOTE = "The stack creates named IAM roles (CAPABILITY_NAMED_IAM), a small Lambda, "
            + "event rules and queues in your account; typically under USD 1/month. Spot needs the EC2 Spot "
            + "service-linked role (created automatically if missing). To keep XamOps away from a group, tag it "
            + "xamops:never-touch.";
    static final List<String> PROBE_ACTIONS = List.of("autoscaling:UpdateAutoScalingGroup",
            "autoscaling:CreateOrUpdateTags", "autoscaling:DeleteTags");

    /** What account deletion must check for this account (design 5.3 {@code AwsAccountService} row, OQ-27, OQ-49). */
    public enum DeletionRule {
        /** Not an AutoSpotting-only account: {@code assertDeletable} as today. */
        STANDARD,
        /** Connected: refuse while any group is converted. */
        NO_CONVERTED_GROUPS,
        /** The role has been missing past the grace period: XamOps can no longer change any group. */
        ROLE_GONE
    }

    private final FeatureConnectionRepository repository;
    private final AsConnectionProperties properties;
    private final StsClient sts;
    private final AsStackLookup stacks;
    private final AwsViewSource views;
    private final AwsPlanReader reader;
    private final AutoSpottingIdentityResolver resolver;
    private final AwsAutoSpottingClientFactory clientFactory;
    private final AwsClientProvider clientProvider;
    private final AwsCoverageJob coverageJob;
    private final AwsEventProperties eventProperties;
    private final AutoSpottingAuthorization authorization;
    private final AccountDeletionGuard deletionGuard;
    private final AutoSpottingAuditWriter auditWriter;
    private final AuditRedactor redactor;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final AsRoleMissingExit roleExit;
    private final AsControlGapRecorder gapRecorder;
    private final Clock clock;
    private volatile String derivedPrincipal;

    @Autowired
    public AsConnectionService(FeatureConnectionRepository repository, AsConnectionProperties properties,
                               StsClient sts, AsStackLookup stacks, AwsViewSource views, AwsPlanReader reader,
                               AutoSpottingIdentityResolver resolver, AwsAutoSpottingClientFactory clientFactory,
                               AwsClientProvider clientProvider, AwsCoverageJob coverageJob,
                               AwsEventProperties eventProperties, AutoSpottingAuthorization authorization,
                               AccountDeletionGuard deletionGuard, AutoSpottingAuditWriter auditWriter,
                               AuditRedactor redactor, ApplicationEventPublisher events,
                               PlatformTransactionManager txManager, AsRoleMissingExit roleExit,
                               AsControlGapRecorder gapRecorder) {
        this(repository, properties, sts, stacks, views, reader, resolver, clientFactory, clientProvider,
                coverageJob, eventProperties, authorization, deletionGuard, auditWriter, redactor, events,
                txManager, roleExit, gapRecorder, Clock.systemUTC());
    }

    AsConnectionService(FeatureConnectionRepository repository, AsConnectionProperties properties, StsClient sts,
                        AsStackLookup stacks, AwsViewSource views, AwsPlanReader reader,
                        AutoSpottingIdentityResolver resolver, AwsAutoSpottingClientFactory clientFactory,
                        AwsClientProvider clientProvider, AwsCoverageJob coverageJob,
                        AwsEventProperties eventProperties, AutoSpottingAuthorization authorization,
                        AccountDeletionGuard deletionGuard, AutoSpottingAuditWriter auditWriter,
                        AuditRedactor redactor, ApplicationEventPublisher events,
                        PlatformTransactionManager txManager, AsRoleMissingExit roleExit,
                        AsControlGapRecorder gapRecorder, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.sts = sts;
        this.stacks = stacks;
        this.views = views;
        this.reader = reader;
        this.resolver = resolver;
        this.clientFactory = clientFactory;
        this.clientProvider = clientProvider;
        this.coverageJob = coverageJob;
        this.eventProperties = eventProperties;
        this.authorization = authorization;
        this.deletionGuard = deletionGuard;
        this.auditWriter = auditWriter;
        this.redactor = redactor;
        this.events = events;
        this.tx = new TransactionTemplate(txManager);
        this.roleExit = roleExit;
        this.gapRecorder = gapRecorder;
        this.clock = clock;
    }

    // ---- describe ----

    /** The connection as the panel shows it. Needs only account access (already checked by the caller). */
    public AsConnectionDto describe(CloudAccount account, ClientUserDetails user) {
        requireEnabledOrLive(account);
        Optional<FeatureConnection> row = find(account.getId());
        boolean canManage = canManage(user, account);
        if (row.isPresent() && AsConnectionState.CONNECTED.name().equals(row.get().getState())
                && stale(row.get().getLastProbeAt(), Duration.ofMinutes(2))) {
            refreshStack(account, row.get());
            row = find(account.getId());
        }
        return toDto(account, row.orElse(null), canManage, false);
    }

    private boolean canManage(ClientUserDetails user, CloudAccount account) {
        try {
            authorization.authorizeConnectionManagement(user, account, ConnectionAction.ENABLE, null);
            return true;
        } catch (AutoSpottingApiException e) {
            return false;
        }
    }

    // ---- quick-create and rotate ----

    public AsQuickCreateDto createQuickCreate(CloudAccount account, ClientUserDetails user) {
        requireEnabled();
        Decision decision = authorization.authorizeConnectionManagement(user, account, ConnectionAction.ENABLE, null);
        requireEligibleAccount(account);
        Optional<FeatureConnection> existing = find(account.getId());
        AsConnectionState state = existing.map(c -> AsConnectionState.valueOf(c.getState())).orElse(null);
        if (state == AsConnectionState.CONNECTED || state == AsConnectionState.STACK_UNREADABLE) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_ONLY_ALREADY_CONNECTED",
                    "AutoSpotting is already connected for this account. Use Rotate to issue a new ExternalId, or "
                            + "Disconnect first.");
        }
        String principal = principalRoleArn();
        requireConfigured(principal);
        String queueUrl = requireEventsConfigured();
        Instant now = clock.instant();
        FeatureConnection c = existing.orElseGet(() -> newRow(account, user, now));
        enforceRateLimit(c, now);
        String stackName = AsQuickCreateLinkBuilder.stackName(account.getAccountName(), account.getAwsAccountId());
        if (state == null) {
            c.setExternalId(UUID.randomUUID().toString());
            c.setPendingExpiresAt(now.plus(properties.pendingTtl()));
        } else if (state == AsConnectionState.PENDING) {
            if (c.getPendingExpiresAt() == null || !c.getPendingExpiresAt().isAfter(now)) {
                c.setExternalId(UUID.randomUUID().toString());
                c.setPendingExpiresAt(now.plus(properties.pendingTtl()));
                c.setFailureCode(null);
            }
        } else if (state == AsConnectionState.DISCONNECTED) {
            resetForNewLink(c, now);
            c.setExternalId(UUID.randomUUID().toString());
            c.setState(AsConnectionState.PENDING.name());
            c.setPendingExpiresAt(now.plus(properties.pendingTtl()));
        }
        // ROLE_MISSING: the same link is returned so the recreated stack reconnects (OQ-46); its stored name stays.
        if (state != AsConnectionState.ROLE_MISSING) {
            c.setStackName(stackName);
        }
        c.setUpdatedAt(now);
        FeatureConnection saved = saveWithAudit(c, decision.actor(), "AS_QUICK_CREATE", account, "{\"state\":\""
                + c.getState() + "\"}");
        resolver.invalidate(account.getId());
        String url = AsQuickCreateLinkBuilder.url(new AsQuickCreateLinkBuilder.Params(properties.stackRegion(),
                properties.templateUrl(), account.getAccountName(), account.getAwsAccountId(), principal,
                saved.getExternalId(), properties.roleNameSuffix(), eventProperties.suffix().orElse(""), queueUrl,
                properties.eventsTemplateUrl(), properties.failureBusArn()));
        return new AsQuickCreateDto(url, saved.getStackName(), properties.stackRegion(), saved.getRoleName(),
                saved.getPendingExpiresAt(), CAPABILITIES_NOTE, null, properties.templateUrl());
    }

    /** Owner rotation (OQ-47): a new ExternalId that works once the customer updates the stack with it. */
    public AsQuickCreateDto rotate(CloudAccount account, ClientUserDetails user) {
        requireEnabledOrLive(account);
        Decision decision = authorization.authorizeConnectionManagement(user, account, ConnectionAction.ROTATE, null);
        FeatureConnection c = find(account.getId()).orElseThrow(AsConnectionService::notConnected);
        AsConnectionState state = AsConnectionState.valueOf(c.getState());
        if (state != AsConnectionState.CONNECTED && state != AsConnectionState.STACK_UNREADABLE
                && state != AsConnectionState.ROLE_MISSING) {
            throw notConnected();
        }
        Instant now = clock.instant();
        enforceRateLimit(c, now);
        String next = UUID.randomUUID().toString();
        c.setNextExternalId(next);
        c.setPendingExpiresAt(now.plus(properties.pendingTtl()));
        c.setUpdatedAt(now);
        saveWithAudit(c, decision.actor(), "AS_ROTATE", account, "{\"state\":\"" + c.getState() + "\"}");
        resolver.invalidate(account.getId());
        return new AsQuickCreateDto(AsQuickCreateLinkBuilder.updateStackUrl(
                c.getStackRegion() == null ? properties.stackRegion() : c.getStackRegion(), c.getStackId()),
                c.getStackName(), c.getStackRegion() == null ? properties.stackRegion() : c.getStackRegion(),
                c.getRoleName(), c.getPendingExpiresAt(), CAPABILITIES_NOTE, next, properties.templateUrl());
    }

    // ---- verify and probe ----

    /** The owner's (or a platform admin's, audited) "Check now". */
    public AsConnectionDto verify(CloudAccount account, ClientUserDetails user) {
        requireEnabledOrLive(account);
        Decision decision = authorization.authorizeConnectionManagement(user, account, ConnectionAction.VERIFY, null);
        FeatureConnection c = find(account.getId()).orElseThrow(AsConnectionService::notConnected);
        AsConnectionState state = AsConnectionState.valueOf(c.getState());
        if (state == AsConnectionState.DISCONNECTED) {
            throw notConnected();
        }
        Instant now = clock.instant();
        if (state == AsConnectionState.PENDING && expired(c, now)) {
            c.setFailureCode(LINK_EXPIRED);
            c.setUpdatedAt(now);
            persist(c);
            return toDto(account, c, true, false);
        }
        if (c.getLastProbeAt() != null && c.getLastProbeAt().plus(properties.probeMinInterval()).isAfter(now)) {
            return toDto(account, c, true, true);
        }
        FeatureConnection after = probe(account, c, decision.actor());
        return toDto(account, after, true, false);
    }

    /**
     * One probe (design 5.5). Public for the health job. Never throws for an AWS failure: that becomes a failure
     * code on the row.
     */
    public FeatureConnection probe(CloudAccount account, FeatureConnection c, Actor actor) {
        Instant now = clock.instant();
        AsConnectionState before = AsConnectionState.valueOf(c.getState());
        String roleArn = expectedRoleArn(account);
        c.setRoleArn(roleArn);
        c.setLastProbeAt(now);
        c.setUpdatedAt(now);
        String storedBefore = c.getExternalId();
        Assumed assumed = assume(account, c, roleArn);
        if (assumed == Assumed.OK && c.getExternalId() != null && !c.getExternalId().equals(storedBefore)
                && storedBefore != null) {
            // The customer's stack now trusts the rotated ExternalId and the probe adopted it (O-3). No ID in the row.
            saveWithAudit(c, actor, "AS_ROTATION_PROMOTED", account, "{\"state\":\"" + before + "\"}");
            resolver.invalidate(account.getId());
        }
        if (assumed == Assumed.UNAVAILABLE) {
            c.setFailureCode(PROBE_UNAVAILABLE);
            persist(c);
            return c;
        }
        if (assumed == Assumed.OK) {
            // The role works again: the run of failed checks ends here and its gap closes at this check.
            c.setCheckFailingSince(null);
        }
        Lookup lookup = stacks.find(account, c, roleArn, properties.stackRegion());
        Optional<StackInfo> stack = lookup.stack();
        if (assumed == Assumed.DENIED) {
            return afterNotAssumable(account, c, before, stack, actor, now);
        }
        // The role works. Decide what the stack says (finding 1: a stack still being created is "setting up").
        if (stack.isPresent() && stack.get().inProgress() && before == AsConnectionState.PENDING) {
            recordStack(c, stack.get());
            c.setFailureCode(STACK_CREATING);
            persist(c);
            return c;
        }
        if (lookup.readFailed() && stack.isEmpty()) {
            c.setFailureCode(before == AsConnectionState.PENDING ? PROBE_UNAVAILABLE : c.getFailureCode());
            persist(c);
            return c;
        }
        if (stack.isPresent() && stack.get().inProgress()) {
            // An update of a connected stack: leave the state alone until it settles.
            recordStack(c, stack.get());
            persist(c);
            return c;
        }
        if (stack.isEmpty() || !stack.get().healthy()) {
            return markUnreadable(account, c, before, stack, actor);
        }
        return connect(account, c, before, stack.get(), actor, now);
    }

    private FeatureConnection afterNotAssumable(CloudAccount account, FeatureConnection c,
                                                AsConnectionState before, Optional<StackInfo> stack, Actor actor,
                                                Instant now) {
        if (before == AsConnectionState.PENDING) {
            if (stack.isPresent()) {
                recordStack(c, stack.get());
                if (stack.get().inProgress()) {
                    c.setFailureCode(STACK_CREATING);
                    persist(c);
                    return c;
                }
                if (!stack.get().healthy()) {
                    c.setFailureCode(STACK_FAILED);
                    persist(c);
                    return c;
                }
            }
            c.setFailureCode(ROLE_NOT_ASSUMABLE);
            persist(c);
            return c;
        }
        c.setConsecutiveFailures(c.getConsecutiveFailures() + 1);
        if (c.getCheckFailingSince() == null) {
            // The control gap starts at the first failed check, not at the third (PD-21a: never overstate).
            c.setCheckFailingSince(now);
        }
        c.setFailureCode(ROLE_NOT_ASSUMABLE);
        AsConnectionState target = before;
        if ((before == AsConnectionState.CONNECTED || before == AsConnectionState.STACK_UNREADABLE)
                && c.getConsecutiveFailures() >= properties.failureThreshold()) {
            target = AsConnectionState.ROLE_MISSING;
            c.setState(target.name());
            c.setRoleMissingSince(now);
        }
        FeatureConnection saved = target != before
                ? saveWithAudit(c, actor, "AS_CONNECTION_ROLE_MISSING", account, "{\"from\":\"" + before + "\"}")
                : persist(c);
        if (target != before) {
            log.warn("AutoSpotting-only role is no longer assumable for account {}", account.getId());
            tx.executeWithoutResult(status -> roleExit.noticeRoleMissing(account, now));
            afterStateChange(account);
        }
        return saved;
    }

    private FeatureConnection markUnreadable(CloudAccount account, FeatureConnection c, AsConnectionState before,
                                             Optional<StackInfo> stack, Actor actor) {
        stack.ifPresent(s -> recordStack(c, s));
        c.setFailureCode(stack.isPresent() ? STACK_FAILED : STACK_NOT_FOUND);
        c.setState(AsConnectionState.STACK_UNREADABLE.name());
        c.setConsecutiveFailures(0);
        c.setCheckFailingSince(null);
        if (c.getConnectedAt() == null) {
            c.setConnectedAt(clock.instant());
        }
        if (c.getNextExternalId() == null) {
            c.setPendingExpiresAt(null);
        }
        FeatureConnection saved = before == AsConnectionState.STACK_UNREADABLE ? persist(c)
                : saveWithAudit(c, actor, "AS_CONNECTION_STACK_UNREADABLE", account, "{\"from\":\"" + before + "\"}");
        if (before != AsConnectionState.STACK_UNREADABLE) {
            afterStateChange(account);
            if (before != AsConnectionState.PENDING) {
                Instant at = clock.instant();
                notice(account, () -> roleExit.noticeRoleUnusable(account, at, STACK_UNREADABLE_REASON));
            }
        }
        return saved;
    }

    private FeatureConnection connect(CloudAccount account, FeatureConnection c, AsConnectionState before,
                                      StackInfo stack, Actor actor, Instant now) {
        recordStack(c, stack);
        boolean wasDenied = Boolean.FALSE.equals(c.getPermissionsVerified());
        PermissionCheck check = simulate(account, c, stack, roleScopeProbeGroup(c, stack));
        if (check.unavailable()) {
            c.setPermissionsVerified(null);
            c.setMissingActions(null);
            c.setFailureCode(null);
        } else if (check.missing().isEmpty()) {
            c.setPermissionsVerified(true);
            c.setMissingActions(null);
            c.setFailureCode(null);
        } else {
            c.setPermissionsVerified(false);
            c.setMissingActions(String.join(",", check.missing()));
            c.setFailureCode(PERMISSIONS_MISSING);
        }
        c.setState(AsConnectionState.CONNECTED.name());
        c.setConsecutiveFailures(0);
        if (c.getNextExternalId() == null) {
            c.setPendingExpiresAt(null);
        }
        // A connection that came back after its role went missing is RESTORED, also when it passed STACK_UNREADABLE.
        String action = before == AsConnectionState.ROLE_MISSING || c.getRoleMissingSince() != null
                ? "AS_CONNECTION_RESTORED" : "AS_CONNECTION_CONNECTED";
        c.setRoleMissingSince(null);
        c.setCheckFailingSince(null);
        c.setLastVerifiedAt(now);
        if (c.getConnectedAt() == null) {
            c.setConnectedAt(now);
        }
        boolean changed = before != AsConnectionState.CONNECTED;
        boolean restored = "AS_CONNECTION_RESTORED".equals(action);
        FeatureConnection saved = changed
                ? saveWithAudit(c, actor, action, account, "{\"from\":\"" + before + "\"}")
                : persist(c);
        afterStateChange(account);
        boolean denied = Boolean.FALSE.equals(c.getPermissionsVerified());
        if (denied && !wasDenied) {
            notice(account, () -> roleExit.noticeRoleUnusable(account, now, PERMISSIONS_MISSING));
        } else if (changed && !denied) {
            notice(account, () -> roleExit.noticeConnected(account, now, restored));
        }
        if (stack.forwarderRoleId() != null) {
            mirrorForwarder(account, stack.forwarderRoleId());
        }
        if (changed) {
            try {
                coverageJob.checkAccount(account);
            } catch (RuntimeException e) {
                log.debug("coverage check after connect failed for account {}: {}", account.getId(),
                        e.getClass().getSimpleName());
            }
            events.publishEvent(new AsConnectionConnectedEvent(account.getId()));
        }
        return saved;
    }

    private void mirrorForwarder(CloudAccount account, String roleId) {
        // The coverage job writes cloud_account.as_forwarder_role_id from the stack outputs it reads for the
        // identity's events stack, so the connection only keeps its own copy here.
        log.debug("forwarder role id recorded for account {}", account.getId());
    }

    /** The probe group the scope simulation uses (design 5.5 step 6). */
    private SimulationScope roleScopeProbeGroup(FeatureConnection c, StackInfo stack) {
        String allowed = stack.parameters().getOrDefault("AllowedRegions", "");
        String region = allowed.isBlank() ? stack.region() : allowed.split(",")[0].trim();
        Map<String, String> tags = new HashMap<>();
        if ("true".equalsIgnoreCase(stack.parameters().getOrDefault("RequireOptInTag", "false"))) {
            tags.put("xamops:autospotting", "enabled");
        }
        String arn = "arn:aws:autoscaling:" + region + ":" + accountIdOf(c.getRoleArn())
                + ":autoScalingGroup:00000000-0000-0000-0000-000000000000:autoScalingGroupName/xamops-probe";
        return new SimulationScope(arn, region, tags);
    }

    private PermissionCheck simulate(CloudAccount account, FeatureConnection c, StackInfo stack,
                                     SimulationScope scope) {
        try {
            return reader.checkPermissions(views.view(account, scope.region()), c.getRoleArn(), null, scope);
        } catch (AwsReadException e) {
            // Throttling or an outage: unknown, not denied.
            return PermissionCheck.notChecked();
        }
    }

    private enum Assumed { OK, DENIED, UNAVAILABLE }

    private Assumed assume(CloudAccount account, FeatureConnection c, String roleArn) {
        List<String> ids = new ArrayList<>();
        if (c.getNextExternalId() != null && c.getPendingExpiresAt() != null
                && !c.getPendingExpiresAt().isAfter(clock.instant())) {
            // The rotation window is over: the issued ExternalId is no longer accepted.
            c.setNextExternalId(null);
            c.setPendingExpiresAt(null);
        }
        if (c.getNextExternalId() != null) {
            ids.add(c.getNextExternalId());
        }
        if (c.getExternalId() != null) {
            ids.add(c.getExternalId());
        }
        if (ids.isEmpty()) {
            return Assumed.DENIED;
        }
        String expectedUser = "arn:aws:sts::" + account.getAwsAccountId() + ":assumed-role/"
                + properties.fullRoleName() + "/" + SESSION;
        for (String id : ids) {
            try {
                AssumeRoleResponse resp = sts.assumeRole(r -> r.roleArn(roleArn).externalId(id)
                        .roleSessionName(SESSION).durationSeconds(900));
                if (resp.assumedRoleUser() == null || !expectedUser.equals(resp.assumedRoleUser().arn())) {
                    return Assumed.DENIED;
                }
                if (id.equals(c.getNextExternalId())) {
                    c.setExternalId(id);
                    c.setNextExternalId(null);
                }
                return Assumed.OK;
            } catch (AwsServiceException e) {
                int status = e.statusCode();
                if (AwsErrors.isOwnCredentialError(e) || (status != 403 && status != 404)) {
                    log.warn("AutoSpotting-only probe could not reach STS ({})", e.getClass().getSimpleName());
                    return Assumed.UNAVAILABLE;
                }
            } catch (SdkException e) {
                log.warn("AutoSpotting-only probe could not reach STS ({})", e.getClass().getSimpleName());
                return Assumed.UNAVAILABLE;
            }
        }
        return Assumed.DENIED;
    }

    private static void recordStack(FeatureConnection c, StackInfo s) {
        c.setStackId(s.stackId());
        c.setStackRegion(s.region());
        c.setStackStatus(s.status());
        if (s.templateVersion() != null) {
            c.setTemplateVersion(s.templateVersion());
        }
        if (s.forwarderRoleId() != null) {
            c.setForwarderRoleId(s.forwarderRoleId());
        }
    }

    /** Refresh the stored stack facts of a connected account; failures leave the stored values. */
    public void refreshVersion(CloudAccount account) {
        find(account.getId()).filter(c -> AsConnectionState.CONNECTED.name().equals(c.getState()))
                .ifPresent(c -> refreshStack(account, c));
    }

    private void refreshStack(CloudAccount account, FeatureConnection c) {
        try {
            Lookup lookup = stacks.find(account, c, expectedRoleArn(account), properties.stackRegion());
            if (lookup.stack().isPresent()) {
                recordStack(c, lookup.stack().get());
                c.setLastProbeAt(clock.instant());
                persist(c);
            }
        } catch (RuntimeException e) {
            log.debug("stack refresh failed for account {}: {}", account.getId(), e.getClass().getSimpleName());
        }
    }

    // ---- disconnect ----

    public AsConnectionDto disconnect(CloudAccount account, ClientUserDetails user, String reason,
                                      boolean confirmRoleMissing) {
        requireEnabledOrLive(account);
        String cleanReason = cleanReason(reason);
        Decision decision = authorization.authorizeConnectionManagement(user, account, ConnectionAction.DISCONNECT,
                cleanReason);
        FeatureConnection c = find(account.getId()).orElseThrow(AsConnectionService::notConnected);
        AsConnectionState state = AsConnectionState.valueOf(c.getState());
        if (state == AsConnectionState.DISCONNECTED) {
            throw notConnected();
        }
        Instant now = clock.instant();
        boolean roleGone = state == AsConnectionState.ROLE_MISSING
                && (confirmRoleMissing || roleMissingExpired(c, now));
        if (state != AsConnectionState.PENDING && !roleGone) {
            AccountDeletionGuard.Check check = deletionGuard.check(account.getId());
            if (!check.blocking().isEmpty() || !check.stillConverted().isEmpty()) {
                throw new GroupsManagedException(check);
            }
        }
        if (roleGone) {
            releaseGroups(account, c, now);
        }
        String before = state.name();
        c.setState(AsConnectionState.DISCONNECTED.name());
        c.setExternalId(null);
        c.setNextExternalId(null);
        c.setFailureCode(null);
        c.setConsecutiveFailures(0);
        c.setPendingExpiresAt(null);
        c.setRoleMissingSince(null);
        c.setCheckFailingSince(null);
        c.setDisconnectedAt(now);
        c.setUpdatedAt(now);
        String details = "{\"from\":\"" + before + "\",\"reason\":" + jsonString(cleanReason) + "}";
        FeatureConnection saved = saveWithAudit(c, decision.actor(), "AS_CONNECTION_DISCONNECTED", account, details);
        afterStateChange(account);
        if (state != AsConnectionState.PENDING && !roleGone) {
            notice(account, () -> roleExit.noticeDisconnected(account, now));
        }
        AsConnectionDto dto = toDto(account, saved, true, false);
        return withDeleteUrl(dto, saved);
    }

    /** 409 {@code AS_ONLY_GROUPS_MANAGED} with the lists the dialog shows (same shape as the deletion guard). */
    public static class GroupsManagedException extends AutoSpottingApiException {
        private final AccountDeletionGuard.Check check;

        public GroupsManagedException(AccountDeletionGuard.Check check) {
            super(HttpStatus.CONFLICT, "AS_ONLY_GROUPS_MANAGED",
                    "Revert the AutoSpotting groups of this account before disconnecting.");
            this.check = check;
        }

        public AccountDeletionGuard.Check check() {
            return check;
        }
    }

    // ---- update guide ----

    public AsUpdateGuideDto updateGuide(CloudAccount account, ClientUserDetails user) {
        requireEnabledOrLive(account);
        authorization.authorizeConnectionManagement(user, account, ConnectionAction.UPDATE_GUIDE, null);
        FeatureConnection c = find(account.getId()).orElseThrow(AsConnectionService::notConnected);
        String region = c.getStackRegion() == null ? properties.stackRegion() : c.getStackRegion();
        return new AsUpdateGuideDto(AsQuickCreateLinkBuilder.updateStackUrl(region, c.getStackId()),
                properties.templateUrl(), c.getTemplateVersion(), AsOnlyCapabilities.latestVersion(),
                List.of("ExternalId", "RoleNameSuffix", "ResourceSuffix", "AllowedRegions", "RequireOptInTag",
                        "AutoSpottingPassRoleArns", "XamOpsPrincipalRoleArn", "XamOpsAutoSpottingQueueUrl",
                        "XamOpsAutoSpottingTemplateUrl"));
    }

    // ---- reads for other packages ----

    /** The access of one account; the only read path outside this package. */
    public AutoSpottingAccess accessFor(Long accountId) {
        return accessByAccountIds(List.of(accountId)).getOrDefault(accountId, AutoSpottingAccess.READ_ONLY);
    }

    /** The AutoSpotting-only part of the capability for a page of accounts, one query. */
    public Map<Long, AutoSpottingAccess> accessByAccountIds(Collection<Long> accountIds) {
        Map<Long, AutoSpottingAccess> out = new HashMap<>();
        if (accountIds == null || accountIds.isEmpty()) {
            return out;
        }
        for (FeatureConnection c : repository.findByCloudAccountIdInAndFeature(accountIds, FEATURE)) {
            boolean on = AsConnectionState.CONNECTED.name().equals(c.getState())
                    && !Boolean.FALSE.equals(c.getPermissionsVerified());
            out.put(c.getCloudAccountId(), on ? AutoSpottingAccess.AUTOSPOTTING_ONLY : AutoSpottingAccess.READ_ONLY);
        }
        return out;
    }

    /** Which deletion rule applies to the account (design 5.3, OQ-27 and OQ-49). */
    public DeletionRule deletionRule(Long accountId) {
        Optional<FeatureConnection> row = find(accountId);
        if (row.isEmpty()) {
            return DeletionRule.STANDARD;
        }
        FeatureConnection c = row.get();
        AsConnectionState state = AsConnectionState.valueOf(c.getState());
        if (state == AsConnectionState.ROLE_MISSING) {
            return roleMissingExpired(c, clock.instant()) ? DeletionRule.ROLE_GONE : DeletionRule.NO_CONVERTED_GROUPS;
        }
        return state == AsConnectionState.CONNECTED || state == AsConnectionState.STACK_UNREADABLE
                ? DeletionRule.NO_CONVERTED_GROUPS : DeletionRule.STANDARD;
    }

    /**
     * The account is being deleted while its role is gone (the {@link DeletionRule#ROLE_GONE} rule): its converted
     * groups become UNMANAGED from the day the role went missing, as Disconnect does, so no group stays ACTIVE under a
     * deleted connection (OQ-49). Needs the caller's transaction. A group that cannot be released fails the call
     * ({@code AS_ONLY_RELEASE_INCOMPLETE}) and the deletion is not done.
     */
    public void releaseGroupsForDeletion(CloudAccount account) {
        find(account.getId()).ifPresent(c -> releaseGroups(account, c, clock.instant()));
    }

    /** Called after an account is deleted: the row, the cached identity and the cached clients go. */
    public void onAccountDeleted(Long accountId, String awsAccountId) {
        gapRecorder.closeOnDeletion(accountId, FEATURE, clock.instant());
        repository.deleteByCloudAccountId(accountId);
        resolver.invalidate(accountId);
        if (awsAccountId != null) {
            clientFactory.evictAccount(awsAccountId);
            clientProvider.evictAccount(awsAccountId);
        }
    }

    // ---- health pass ----

    /** One health pass (design 5.6, amended): re-probe CONNECTED, STACK_UNREADABLE and ROLE_MISSING rows. */
    public int runHealthPass(Function<Collection<Long>, List<CloudAccount>> accountLookup, int batch) {
        Instant now = clock.instant();
        expirePending(now);
        List<FeatureConnection> due = new ArrayList<>(repository.findByFeatureAndStateIn(FEATURE, List.of(
                AsConnectionState.CONNECTED.name(), AsConnectionState.STACK_UNREADABLE.name(),
                AsConnectionState.ROLE_MISSING.name())));
        due.sort((a, b) -> {
            Instant x = a.getLastProbeAt() == null ? Instant.EPOCH : a.getLastProbeAt();
            Instant y = b.getLastProbeAt() == null ? Instant.EPOCH : b.getLastProbeAt();
            return x.compareTo(y);
        });
        Map<Long, CloudAccount> byId = new HashMap<>();
        accountLookup.apply(due.stream().map(FeatureConnection::getCloudAccountId).toList())
                .forEach(a -> byId.put(a.getId(), a));
        int probed = 0;
        for (FeatureConnection c : due) {
            if (probed >= batch) {
                break;
            }
            CloudAccount account = byId.get(c.getCloudAccountId());
            if (account == null) {
                continue;
            }
            try {
                if (AsConnectionState.ROLE_MISSING.name().equals(c.getState()) && roleMissingExpired(c, now)) {
                    expireRoleMissing(account, c, now);
                } else {
                    probe(account, c, Actor.system());
                }
                probed++;
            } catch (RuntimeException e) {
                log.warn("AutoSpotting-only health probe failed for account {} ({})", c.getCloudAccountId(),
                        e.getClass().getSimpleName());
            }
        }
        return probed;
    }

    private void expirePending(Instant now) {
        for (FeatureConnection c : repository.findByFeatureAndStateIn(FEATURE,
                List.of(AsConnectionState.PENDING.name()))) {
            try {
                if (expired(c, now) && c.getExternalId() != null) {
                    c.setExternalId(null);
                    c.setNextExternalId(null);
                    c.setState(AsConnectionState.DISCONNECTED.name());
                    c.setFailureCode(LINK_EXPIRED);
                    c.setDisconnectedAt(now);
                    c.setUpdatedAt(now);
                    persist(c);
                    resolver.invalidate(c.getCloudAccountId());
                }
            } catch (RuntimeException e) {
                log.warn("expiring pending link failed for account {} ({})", c.getCloudAccountId(),
                        e.getClass().getSimpleName());
            }
        }
    }

    private void expireRoleMissing(CloudAccount account, FeatureConnection c, Instant now) {
        releaseGroups(account, c, now);
        c.setExternalId(null);
        c.setNextExternalId(null);
        c.setState(AsConnectionState.DISCONNECTED.name());
        c.setFailureCode(ROLE_EXPIRED);
        c.setDisconnectedAt(now);
        c.setUpdatedAt(now);
        saveWithAudit(c, Actor.system(), "AS_CONNECTION_ROLE_MISSING_EXPIRED", account, "{}");
        afterStateChange(account);
    }

    /** The role stayed missing: the account's groups become UNMANAGED from the day it went missing, and the owner is told. */
    private void releaseGroups(CloudAccount account, FeatureConnection c, Instant now) {
        Instant since = c.getRoleMissingSince();
        int released = roleExit.releaseGroups(account, since, now);
        tx.executeWithoutResult(status -> roleExit.noticeExit(account, since, released));
    }
    // ---- helpers ----

    private Optional<FeatureConnection> find(Long accountId) {
        return repository.findByCloudAccountIdAndFeature(accountId, FEATURE);
    }

    private FeatureConnection newRow(CloudAccount account, ClientUserDetails user, Instant now) {
        FeatureConnection c = new FeatureConnection();
        c.setCloudAccountId(account.getId());
        c.setFeature(FEATURE);
        c.setState(AsConnectionState.PENDING.name());
        c.setRoleName(properties.fullRoleName());
        c.setRoleArn(expectedRoleArn(account));
        c.setStackName(AsQuickCreateLinkBuilder.stackName(account.getAccountName(), account.getAwsAccountId()));
        c.setCreatedByUserId(user == null ? null : user.getId());
        c.setCreatedAt(now);
        c.setUpdatedAt(now);
        return c;
    }

    private void resetForNewLink(FeatureConnection c, Instant now) {
        c.setStackId(null);
        c.setStackRegion(null);
        c.setStackStatus(null);
        c.setTemplateVersion(null);
        c.setForwarderRoleId(null);
        c.setPermissionsVerified(null);
        c.setMissingActions(null);
        c.setConnectedAt(null);
        c.setDisconnectedAt(null);
        c.setConsecutiveFailures(0);
        c.setFailureCode(null);
        c.setRoleMissingSince(null);
        c.setCheckFailingSince(null);
        c.setLastProbeAt(null);
        c.setRoleName(properties.fullRoleName());
        c.setUpdatedAt(now);
    }

    private void enforceRateLimit(FeatureConnection c, Instant now) {
        Instant start = c.getQuickCreateWindowStart();
        if (start == null || start.plus(Duration.ofHours(1)).isBefore(now)) {
            c.setQuickCreateWindowStart(now);
            c.setQuickCreateCount(0);
        }
        if (c.getQuickCreateCount() >= properties.quickCreateLimitPerHour()) {
            throw new AutoSpottingApiException(HttpStatus.TOO_MANY_REQUESTS, "AS_RATE_LIMITED",
                    "Too many AutoSpotting links were requested for this account. Try again in an hour.", true,
                    null, null);
        }
        c.setQuickCreateCount(c.getQuickCreateCount() + 1);
    }

    private FeatureConnection saveWithAudit(FeatureConnection c, Actor actor, String action, CloudAccount account,
                                            String details) {
        FeatureConnection result = tx.execute(status -> {
            FeatureConnection saved = repository.save(c);
            auditWriter.write(AuditRecord.builder("AS_CONNECTION", actor == null ? Actor.system() : actor, action,
                            "SUCCESS")
                    .provider("AWS")
                    .clientId(account.getClient() == null ? null : account.getClient().getId())
                    .cloudAccountId(account.getId())
                    .details(details)
                    .build());
            return saved;
        });
        gapRecorder.sync(c, clock.instant());
        return result;
    }

    /** Every plain save goes through here so the control-gap record follows the state (billing). */
    private FeatureConnection persist(FeatureConnection c) {
        FeatureConnection saved = repository.save(c);
        gapRecorder.sync(c, clock.instant());
        return saved;
    }

    /** A notice never fails the state change it describes: it runs in its own transaction and a failure is only logged. */
    private void notice(CloudAccount account, Runnable record) {
        try {
            tx.executeWithoutResult(status -> record.run());
        } catch (RuntimeException e) {
            log.warn("AutoSpotting-only notice not recorded for account {} ({})", account.getId(),
                    e.getClass().getSimpleName());
        }
    }

    /** Caches that hold the old identity or an old ExternalId-built client go on every state change. */
    private void afterStateChange(CloudAccount account) {
        resolver.invalidate(account.getId());
        if (account.getAwsAccountId() != null) {
            clientFactory.evictAccount(account.getAwsAccountId());
            clientProvider.evictAccount(account.getAwsAccountId());
        }
    }

    /**
     * With the flag off only new setup is closed (hide-only, not a kill switch): an existing connection can still be
     * viewed, checked, rotated and disconnected, and keeps working.
     */
    private void requireEnabledOrLive(CloudAccount account) {
        if (properties.enabled()) {
            return;
        }
        boolean live = find(account.getId()).map(c -> {
            AsConnectionState st = AsConnectionState.valueOf(c.getState());
            return st == AsConnectionState.CONNECTED || st == AsConnectionState.STACK_UNREADABLE
                    || st == AsConnectionState.ROLE_MISSING;
        }).orElse(false);
        if (!live) {
            requireEnabled();
        }
    }
    private void requireEnabled() {
        if (!properties.enabled()) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_ONLY_NOT_AVAILABLE",
                    "The AutoSpotting-only connection is not available.");
        }
    }

    private void requireEligibleAccount(CloudAccount account) {
        if (!"AWS".equalsIgnoreCase(account.getProvider())) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_PROVIDER_NOT_READY",
                    "The AutoSpotting-only connection is for AWS accounts.");
        }
        if (!"CONNECTED".equalsIgnoreCase(account.getStatus()) || isBlank(account.getRoleArn())) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AUTOSPOTTING_CONNECTION_NOT_VERIFIED",
                    "Finish connecting the account before enabling AutoSpotting.");
        }
        if (AutoSpottingIdentityResolver.isReadWrite(account)) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_ONLY_NOT_NEEDED",
                    "This account already has read-write access.");
        }
        if (account.isCspManaged() || !properties.clientAllowed(
                account.getClient() == null ? null : account.getClient().getId())) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_ONLY_NOT_AVAILABLE",
                    "The AutoSpotting-only connection is not available for this account.");
        }
    }

    private void requireConfigured(String principal) {
        if (isBlank(properties.templateUrl()) || isBlank(principal)) {
            throw new AutoSpottingApiException(HttpStatus.SERVICE_UNAVAILABLE, "AS_ONLY_NOT_CONFIGURED",
                    "The AutoSpotting-only connection is not configured in this environment.");
        }
    }

    private String requireEventsConfigured() {
        if (!eventProperties.enabled() || eventProperties.refusal().isPresent()
                || eventProperties.suffix().isEmpty() || isBlank(eventProperties.queueUrl())) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_ONLY_EVENTS_NOT_CONFIGURED",
                    "AutoSpotting events are not configured in this environment.");
        }
        return eventProperties.queueUrl();
    }

    /** The configured principal role, or the one derived once from the caller identity (design 5.1). */
    String principalRoleArn() {
        if (!isBlank(properties.principalRoleArn())) {
            return properties.principalRoleArn();
        }
        String cached = derivedPrincipal;
        if (cached != null) {
            return cached;
        }
        try {
            String arn = sts.getCallerIdentity().arn();
            String derived = derivePrincipal(arn);
            if (derived != null) {
                log.info("AutoSpotting-only principal role derived: {} (set autospotting.only.principal-role-arn "
                        + "if the backend role has a path)", derived);
                derivedPrincipal = derived;
            }
            return derived;
        } catch (SdkException e) {
            log.warn("Could not derive the AutoSpotting-only principal role ({})", e.getClass().getSimpleName());
            return null;
        }
    }

    /** {@code arn:aws:sts::<acct>:assumed-role/<NAME>/<session>} gives {@code arn:aws:iam::<acct>:role/<NAME>}. */
    static String derivePrincipal(String callerArn) {
        if (callerArn == null) {
            return null;
        }
        String[] parts = callerArn.split(":", 6);
        if (parts.length < 6 || !parts[2].equals("sts") || !parts[5].startsWith("assumed-role/")) {
            return null;
        }
        String[] resource = parts[5].split("/");
        if (resource.length < 3) {
            return null;
        }
        return "arn:" + parts[1] + ":iam::" + parts[4] + ":role/" + resource[1];
    }

    private String expectedRoleArn(CloudAccount account) {
        return "arn:aws:iam::" + account.getAwsAccountId() + ":role/" + properties.fullRoleName();
    }

    private static String accountIdOf(String arn) {
        String[] parts = arn == null ? new String[0] : arn.split(":");
        return parts.length > 4 ? parts[4] : "000000000000";
    }

    private boolean expired(FeatureConnection c, Instant now) {
        return c.getPendingExpiresAt() != null && !c.getPendingExpiresAt().isAfter(now);
    }

    private boolean roleMissingExpired(FeatureConnection c, Instant now) {
        return c.getRoleMissingSince() != null
                && c.getRoleMissingSince().plus(properties.roleMissingTtl()).isBefore(now);
    }

    private boolean stale(Instant at, Duration age) {
        return at == null || at.plus(age).isBefore(clock.instant());
    }

    private static AutoSpottingApiException notConnected() {
        return new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_ONLY_NOT_CONNECTED",
                "AutoSpotting is not connected for this account.");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private String cleanReason(String reason) {
        if (reason == null) {
            return null;
        }
        String clean = reason.replaceAll("\\p{Cntrl}", "").trim();
        if (clean.length() > 200) {
            clean = clean.substring(0, 200);
        }
        return clean.isEmpty() ? null : redactor.redactMessage(clean);
    }

    private static String jsonString(String s) {
        if (s == null) {
            return "null";
        }
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private AsConnectionDto withDeleteUrl(AsConnectionDto dto, FeatureConnection c) {
        String url = AsQuickCreateLinkBuilder.deleteStackUrl(
                c.getStackRegion() == null ? properties.stackRegion() : c.getStackRegion(), c.getStackName());
        return new AsConnectionDto(dto.available(), dto.access(), dto.state(), dto.canManage(),
                dto.templateVersion(), dto.latestVersion(), dto.updateRequired(), dto.missing(),
                dto.versionStatus(), dto.roleName(), dto.stackName(), dto.stackRegion(), dto.stackStatus(),
                dto.permissionsVerified(), dto.missingActions(), dto.failureCode(), dto.setupStatus(),
                dto.lastVerifiedAt(), dto.pendingExpiresAt(), dto.roleMissingSince(), dto.throttled(),
                dto.eventsEnabled(), dto.managedGroupCount(), dto.recheckAvailable(), url);
    }

    AsConnectionDto toDto(CloudAccount account, FeatureConnection c, boolean canManage, boolean throttled) {
        boolean live = c != null && (AsConnectionState.CONNECTED.name().equals(c.getState())
                || AsConnectionState.STACK_UNREADABLE.name().equals(c.getState())
                || AsConnectionState.ROLE_MISSING.name().equals(c.getState()));
        boolean available = (properties.enabled() || live) && !account.isCspManaged()
                && !AutoSpottingIdentityResolver.isReadWrite(account)
                && properties.clientAllowed(account.getClient() == null ? null : account.getClient().getId());
        AutoSpottingAccess access = AutoSpottingIdentityResolver.isReadWrite(account) ? AutoSpottingAccess.FULL
                : c != null && AsConnectionState.CONNECTED.name().equals(c.getState())
                        && !Boolean.FALSE.equals(c.getPermissionsVerified())
                        ? AutoSpottingAccess.AUTOSPOTTING_ONLY : AutoSpottingAccess.READ_ONLY;
        if (c == null) {
            return new AsConnectionDto(available, access.name(), null, canManage, null,
                    AsOnlyCapabilities.latestVersion(), false, List.of(), StackCapabilityDto.UNVERIFIED, null, null,
                    null, null, null, List.of(), null, null, null, null, null, throttled, true, 0, false, null);
        }
        String version = c.getTemplateVersion();
        List<StackCapabilityDto.Missing> missing = AsOnlyCapabilities.missingForUpdate(version).stream()
                .map(m -> new StackCapabilityDto.Missing(m.name(), m.label(), m.requiredForConversion())).toList();
        String versionStatus = version != null ? StackCapabilityDto.RECORDED : StackCapabilityDto.UNVERIFIED;
        List<String> missingActions = c.getMissingActions() == null || c.getMissingActions().isBlank() ? List.of()
                : List.of(c.getMissingActions().split(","));
        AccountDeletionGuard.Check check = deletionGuard.check(account.getId());
        int managed = check.blocking().size() + check.stillConverted().size();
        boolean connected = AsConnectionState.CONNECTED.name().equals(c.getState());
        String setup = STACK_CREATING.equals(c.getFailureCode()) ? "SETTING_UP" : null;
        return new AsConnectionDto(available, access.name(), c.getState(), canManage, version,
                AsOnlyCapabilities.latestVersion(), !missing.isEmpty(), missing, versionStatus, c.getRoleName(),
                c.getStackName(), c.getStackRegion(), c.getStackStatus(), c.getPermissionsVerified(), missingActions,
                c.getFailureCode(), setup, c.getLastVerifiedAt(), c.getPendingExpiresAt(), c.getRoleMissingSince(),
                throttled, true, managed, !AsConnectionState.DISCONNECTED.name().equals(c.getState()), null);
    }
}

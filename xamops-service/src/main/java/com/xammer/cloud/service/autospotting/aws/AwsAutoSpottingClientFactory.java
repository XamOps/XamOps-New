package com.xammer.cloud.service.autospotting.aws;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.permissions.AwsPermissionCatalog;
import com.xammer.cloud.permissions.AwsPermissionInterceptor;
import com.xammer.cloud.permissions.XamOpsExecutionAttributes;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentityResolver;
import com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingWriteCredentials;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.autoscaling.AutoScalingClient;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ecs.EcsClient;
import software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client;
import software.amazon.awssdk.services.eventbridge.EventBridgeClient;
import software.amazon.awssdk.services.iam.IamClient;
import software.amazon.awssdk.services.servicequotas.ServiceQuotasClient;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Builds the AutoSpotting AWS clients from the authorized {@link CloudAccount} (design-aws.md §2.2).
 *
 * <p><strong>Identity (Phase A fix).</strong> Credentials come from the stored {@code getRoleArn()}
 * and {@code getExternalId()} — the same pair the read path uses — through STS {@code AssumeRole}
 * with the fixed session name {@link AwsSessionPolicies#SESSION_NAME}. There is no hard-coded ARN and
 * no account-number ExternalId (AWS-04/05).
 *
 * <p><strong>Session policy.</strong> {@code READ} sessions pass the read-only session policy and
 * {@code WRITE} sessions the read-plus-write policy of {@link AwsSessionPolicies}. The effective
 * permission is the intersection of the role policy and the session policy, so a planning-path bug
 * fails with AccessDenied rather than mutating (defense in depth for AC-PLN-01), and the write
 * session can never touch a Kubernetes or Beanstalk group (§8.3 Deny statements).
 *
 * <p><strong>Timeouts and scheduler.</strong> Per core §4.3: 10 s attempt / 30 s call for reads,
 * 15 s / 45 s for writes, standard retry strategy. One shared, bounded
 * {@link ScheduledExecutorService} is passed through {@link ClientOverrideConfiguration}, so the SDK
 * doesn't spin a scheduler per client and per call (the trap {@code AwsClientProvider} documented).
 *
 * <p><strong>Caching.</strong> Clients are cached per (account, region, mode) in a bounded Caffeine
 * LRU whose removal listener closes every evicted {@link AutoCloseable}, so idle clients stop leaking
 * connections. The permission interceptor is reused (the same stamping {@code AwsClientProvider}
 * applies), so AccessDenied surfaces through the existing catalog and maps to {@code PERMISSION}.
 */
@Component
public class AwsAutoSpottingClientFactory implements AwsViewSource, AwsMutatingSource, AwsStatefulSource {

    private static final Logger log = LoggerFactory.getLogger(AwsAutoSpottingClientFactory.class);

    /** Read-path timeouts (core §4.3). */
    static final Duration READ_ATTEMPT_TIMEOUT = Duration.ofSeconds(10);
    static final Duration READ_CALL_TIMEOUT = Duration.ofSeconds(30);
    /** Write-path timeouts (core §4.3). */
    static final Duration WRITE_ATTEMPT_TIMEOUT = Duration.ofSeconds(15);
    static final Duration WRITE_CALL_TIMEOUT = Duration.ofSeconds(45);

    private final StsClient stsClient;
    private final AwsPermissionInterceptor permissionInterceptor;
    private final ScheduledExecutorService scheduler;
    private final long maxCachedClients;

    /** Per-(account, region, mode) LRU of built clients; evicted clients are closed. */
    private final Cache<String, Object> viewCache;
    private final Cache<String, Object> mutatingCache;
    /** Per (account, region, group) stateful clients (carryover finding 5); evicted clients are closed. */
    private final Cache<String, Object> statefulCache;
    /** Per (account, mode) assume-role credentials providers, reused across the regional clients. */
    private final Cache<String, AwsCredentialsProvider> credentialsCache;

    /** The identity decides which role signs a WRITE session; null keeps the stored read-write role (tests). */
    private final AutoSpottingIdentityResolver identityResolver;

    public AwsAutoSpottingClientFactory(StsClient stsClient, AwsPermissionInterceptor permissionInterceptor,
            long maxCachedClients) {
        this(stsClient, permissionInterceptor, maxCachedClients, null);
    }

    @Autowired
    public AwsAutoSpottingClientFactory(StsClient stsClient, AwsPermissionInterceptor permissionInterceptor,
            @Value("${autospotting.aws.client-cache.max-clients:256}") long maxCachedClients,
            AutoSpottingIdentityResolver identityResolver) {
        this.identityResolver = identityResolver;
        this.stsClient = stsClient;
        this.permissionInterceptor = permissionInterceptor;
        this.maxCachedClients = maxCachedClients;
        this.scheduler = Executors.newScheduledThreadPool(2, daemonThreadFactory());
        this.viewCache = closingCache(maxCachedClients);
        this.mutatingCache = closingCache(maxCachedClients);
        this.statefulCache = closingCache(maxCachedClients);
        this.credentialsCache = Caffeine.newBuilder()
                .maximumSize(maxCachedClients)
                .executor(Runnable::run)
                .removalListener((Object key, AwsCredentialsProvider value, com.github.benmanes.caffeine.cache.RemovalCause cause) -> {
                    if (value instanceof AutoCloseable c) {
                        closeQuietly(key, c);
                    }
                })
                .build();
        log.info("AwsAutoSpottingClientFactory initialized (max {} cached clients per surface)", maxCachedClients);
    }

    /**
     * A {@code READ}-mode view for the account and region. The returned view exposes only reads; its
     * session policy grants no write action.
     */
    public AwsReadOnlyView readOnlyView(CloudAccount account, String region) {
        String key = cacheKey(account, region, AwsSessionPolicies.Mode.READ);
        return (AwsReadOnlyView) viewCache.get(key, k -> buildView(account, region));
    }

    @Override
    public AwsReadOnlyView view(CloudAccount account, String region) {
        return readOnlyView(account, region);
    }

    /**
     * A {@code WRITE}-mode mutating client for the account and region. Has no caller until Phase 18;
     * built here so the two surfaces share one factory and one session-policy source.
     */
    @Override
    public AwsMutatingClient mutatingClient(CloudAccount account, String region) {
        String key = cacheKey(account, region, AwsSessionPolicies.Mode.WRITE);
        if (identityResolver != null) {
            // A role change never reuses a client: the signing role is part of the key.
            key = key + ":" + identityResolver.resolve(account).simulateTargetArn();
        }
        final String cacheKey = key;
        return (AwsMutatingClient) mutatingCache.get(cacheKey, k -> buildMutating(account, region));
    }

    /**
     * The stateful client for one group: five STS sessions, one per stateful mode, each with a session policy
     * limited to that group's Auto Scaling group, instances, slot volumes and target groups (design.md 8.5).
     */
    @Override
    public AwsStatefulClient statefulClient(CloudAccount account, String region, String groupName) {
        // Review #4: the HANDOFF_ASG session may drain only the group's own target groups, so they are part of the
        // session policy and of the cache key: a group whose target groups change gets a new client and session.
        // Round-2 review #4: the read is cached (TARGET_GROUP_TTL) and a failed read keeps the last good list; only a
        // group never read successfully gets an empty scope, and the client carries the read error so DRAIN and
        // REJOIN audit it.
        TargetGroupScope tg = targetGroupScope(account, region, groupName);
        String key = account.getAwsAccountId() + ":" + region + ":STATEFUL:" + groupName + ":" + String.join(",", tg.arns())
                + (tg.error() == null ? "" : ":ERR");
        return (AwsStatefulClient) statefulCache.get(key, k -> buildStateful(account, region, groupName, tg));
    }

    private static final com.xammer.cloud.service.autospotting.core.audit.AuditRedactor REDACTOR =
            new com.xammer.cloud.service.autospotting.core.audit.AuditRedactor(new com.fasterxml.jackson.databind.ObjectMapper());

    /** How long a read of a group's target groups is reused before the next DescribeAutoScalingGroups. */
    static final java.time.Duration TARGET_GROUP_TTL = java.time.Duration.ofMinutes(5);

    /** The target groups the HANDOFF_ASG session is built for, and the read error when the list is not fresh. */
    record TargetGroupScope(java.util.List<String> arns, String error) {
    }

    private final Cache<String, java.util.List<String>> targetGroupsFresh = Caffeine.newBuilder()
            .maximumSize(1024).expireAfterWrite(TARGET_GROUP_TTL).build();
    private final Cache<String, java.util.List<String>> targetGroupsLastGood = Caffeine.newBuilder()
            .maximumSize(1024).build();

    /** Test seam: forget the fresh reads, as if TARGET_GROUP_TTL had passed (the last good lists are kept). */
    void expireTargetGroupReads() {
        targetGroupsFresh.invalidateAll();
    }

    TargetGroupScope targetGroupScope(CloudAccount account, String region, String groupName) {
        String key = account.getAwsAccountId() + ":" + region + ":" + groupName;
        java.util.List<String> fresh = targetGroupsFresh.getIfPresent(key);
        if (fresh != null) {
            return new TargetGroupScope(fresh, null);
        }
        try {
            java.util.List<String> read = describeTargetGroups(account, region, groupName);
            targetGroupsFresh.put(key, read);
            targetGroupsLastGood.put(key, read);
            return new TargetGroupScope(read, null);
        } catch (RuntimeException e) {
            // Only the AWS error code is kept, scrubbed by the redactor (FR-SEC-06); never the message.
            String code = e instanceof software.amazon.awssdk.awscore.exception.AwsServiceException a && a.awsErrorDetails() != null
                    ? REDACTOR.redactMessage(a.awsErrorDetails().errorCode()) : null;
            String error = code != null ? "AWS_" + code.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(java.util.Locale.ROOT)
                    : e.getClass().getSimpleName();
            java.util.List<String> last = targetGroupsLastGood.getIfPresent(key);
            log.warn("could not read the target groups of {} in {} ({}); {}", groupName, region, error,
                    last == null ? "no ELB write in this session" : "using the last good list");
            return new TargetGroupScope(last == null ? java.util.List.of() : last, error);
        }
    }

    /** DescribeAutoScalingGroups for the group's target groups, through the HOOKS session (may describe the group). */
    java.util.List<String> describeTargetGroups(CloudAccount account, String region, String groupName) {
        AwsSessionPolicies.StatefulScope scope = new AwsSessionPolicies.StatefulScope(groupName, null);
        AwsSessionPolicies.Mode hooks = AwsSessionPolicies.Mode.HOOKS;
        String key = account.getAwsAccountId() + ":" + region + ":STATEFUL_TG_READ:" + groupName;
        AutoScalingClient asg = (AutoScalingClient) statefulCache.get(key, k -> client(AutoScalingClient.builder(),
                credentials(account, hooks, scope), Region.of(region), hooks, account, "AutoScalingClient", region));
        return asg.describeAutoScalingGroups(r -> r.autoScalingGroupNames(groupName)).autoScalingGroups().stream()
                .findFirst().map(g -> g.targetGroupARNs().stream().sorted().toList()).orElse(java.util.List.of());
    }

    private AwsStatefulClient buildStateful(CloudAccount account, String region, String groupName, TargetGroupScope tg) {
        AwsSessionPolicies.StatefulScope scope = new AwsSessionPolicies(account.getRoleArn())
                .fitted(new AwsSessionPolicies.StatefulScope(groupName, null, tg.arns()));
        Region r = Region.of(region);
        AwsSessionPolicies.Mode read = AwsSessionPolicies.Mode.STATEFUL_READ;
        AwsSessionPolicies.Mode hooks = AwsSessionPolicies.Mode.HOOKS;
        AwsSessionPolicies.Mode asg = AwsSessionPolicies.Mode.HANDOFF_ASG;
        AwsSessionPolicies.Mode vol = AwsSessionPolicies.Mode.HANDOFF_VOLUME;
        AwsSessionPolicies.Mode ssm = AwsSessionPolicies.Mode.HANDOFF_SSM;
        AwsCredentialsProvider cRead = credentials(account, read, scope);
        AwsCredentialsProvider cHooks = credentials(account, hooks, scope);
        AwsCredentialsProvider cAsg = credentials(account, asg, scope);
        AwsCredentialsProvider cVol = credentials(account, vol, scope);
        AwsCredentialsProvider cSsm = credentials(account, ssm, scope);
        return new AwsStatefulClient(region, scope.targetGroupArns(), tg.error(), new AwsStatefulClient.Sessions(
                client(AutoScalingClient.builder(), cRead, r, read, account, "AutoScalingClient", region),
                client(Ec2Client.builder(), cRead, r, read, account, "Ec2Client", region),
                client(software.amazon.awssdk.services.ssm.SsmClient.builder(), cRead, r, read, account, "SsmClient", region),
                client(EventBridgeClient.builder(), cRead, r, read, account, "EventBridgeClient", region),
                client(AutoScalingClient.builder(), cHooks, r, hooks, account, "AutoScalingClient", region),
                client(AutoScalingClient.builder(), cAsg, r, asg, account, "AutoScalingClient", region),
                client(Ec2Client.builder(), cVol, r, vol, account, "Ec2Client", region),
                client(software.amazon.awssdk.services.ssm.SsmClient.builder(), cSsm, r, ssm, account, "SsmClient", region),
                client(software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client.builder(), cAsg, r, asg,
                        account, "ElasticLoadBalancingV2Client", region)));
    }

    /** As {@link #credentials(CloudAccount, AwsSessionPolicies.Mode)}, for a stateful mode limited to one group. */
    AwsCredentialsProvider credentials(CloudAccount account, AwsSessionPolicies.Mode mode,
                                       AwsSessionPolicies.StatefulScope scope) {
        String roleArn = account.getRoleArn();
        String externalId = account.getExternalId();
        if (roleArn == null || roleArn.isBlank()) {
            throw new IllegalStateException("CloudAccount " + account.getId() + " has no stored role ARN");
        }
        String policy = new AwsSessionPolicies(roleArn).serialize(mode, scope);
        String key = account.getAwsAccountId() + ":" + mode + ":" + scope.groupName() + ":"
                + String.join(",", scope.targetGroupArns());
        return credentialsCache.get(key, k -> StsAssumeRoleCredentialsProvider.builder()
                .stsClient(stsClient)
                .refreshRequest(req -> {
                    req.roleArn(roleArn)
                            .roleSessionName(AwsSessionPolicies.SESSION_NAME)
                            .policy(policy);
                    if (externalId != null && !externalId.isBlank()) {
                        req.externalId(externalId);
                    }
                })
                .build());
    }

    private AwsReadOnlyView buildView(CloudAccount account, String region) {
        AwsSessionPolicies.Mode mode = AwsSessionPolicies.Mode.READ;
        AwsCredentialsProvider creds = credentials(account, mode);
        Region r = Region.of(region);
        AutoScalingClient asg = client(AutoScalingClient.builder(), creds, r, mode, account, "AutoScalingClient", region);
        Ec2Client ec2 = client(Ec2Client.builder(), creds, r, mode, account, "Ec2Client", region);
        ElasticLoadBalancingV2Client elbv2 = client(ElasticLoadBalancingV2Client.builder(), creds, r, mode,
                account, "ElasticLoadBalancingV2Client", region);
        CloudFormationClient cfn = client(CloudFormationClient.builder(), creds, r, mode, account,
                "CloudFormationClient", region);
        EventBridgeClient events = client(EventBridgeClient.builder(), creds, r, mode, account,
                "EventBridgeClient", region);
        ServiceQuotasClient quotas = client(ServiceQuotasClient.builder(), creds, r, mode, account,
                "ServiceQuotasClient", region);
        CloudWatchClient cw = client(CloudWatchClient.builder(), creds, r, mode, account, "CloudWatchClient", region);
        EcsClient ecs = client(EcsClient.builder(), creds, r, mode, account, "EcsClient", region);
        // IAM is global; a regional client still works and is keyed by this view.
        IamClient iam = client(IamClient.builder(), creds, Region.AWS_GLOBAL, mode, account, "IamClient", region);
        return new AwsReadOnlyView(region, asg, ec2, elbv2, cfn, events, quotas, cw, ecs, iam);
    }

    private AwsMutatingClient buildMutating(CloudAccount account, String region) {
        AwsSessionPolicies.Mode mode = AwsSessionPolicies.Mode.WRITE;
        AwsCredentialsProvider creds = credentials(account, mode);
        AutoScalingClient asg = client(AutoScalingClient.builder(), creds, Region.of(region), mode,
                account, "AutoScalingClient", region);
        return new AwsMutatingClient(region, asg);
    }

    /**
     * An assume-role credentials provider scoped to the {@code mode} session policy. The provider is
     * cached per (account, mode) so its background refresh thread isn't recreated per client.
     */
    AwsCredentialsProvider credentials(CloudAccount account, AwsSessionPolicies.Mode mode) {
        String roleArn = account.getRoleArn();
        String externalId = account.getExternalId();
        String sessionName = AwsSessionPolicies.SESSION_NAME;
        String fallbackExternalId = null;
        Instant fallbackExpires = null;
        if (mode == AwsSessionPolicies.Mode.WRITE && identityResolver != null) {
            // The resolver picks the role that signs writes: the read-write role, or the AutoSpotting role.
            // It throws the read-only refusal for an identity that may not write (design 5.3).
            AutoSpottingWriteCredentials write = identityResolver.writeCredentials(account);
            roleArn = write.roleArn();
            externalId = write.externalId();
            sessionName = write.sessionName();
            fallbackExternalId = write.fallbackExternalId();
            fallbackExpires = write.fallbackExpiresAt();
            if (externalId == null || externalId.isBlank()) {
                throw com.xammer.cloud.service.autospotting.AutoSpottingBlockedException.connectionNotVerified();
            }
        }
        if (roleArn == null || roleArn.isBlank()) {
            throw new IllegalStateException("CloudAccount " + account.getId() + " has no stored role ARN");
        }
        String finalRole = roleArn;
        String finalExternalId = externalId;
        String finalSession = sessionName;
        String fallbackId = fallbackExternalId;
        Instant fallbackExpiresAt = fallbackExpires;
        String policy = new AwsSessionPolicies(roleArn).serialize(mode);
        // The role ARN is part of the key so a role change never reuses a provider; a rotation fallback has its own.
        String key = account.getAwsAccountId() + ":" + mode + ":" + roleArn + (fallbackId != null
                ? ":rotating:" + Integer.toHexString(fallbackId.hashCode()) + ":" + fallbackExpiresAt.getEpochSecond()
                : "");
        return credentialsCache.get(key, k -> {
            StsAssumeRoleCredentialsProvider stored = assumeProvider(finalRole, finalSession, policy, finalExternalId);
            if (fallbackId == null) {
                return stored;
            }
            return new RotationFallbackCredentialsProvider(stored,
                    assumeProvider(finalRole, finalSession, policy, fallbackId), fallbackExpiresAt, Clock.systemUTC());
        });
    }

    private StsAssumeRoleCredentialsProvider assumeProvider(String role, String session, String policy,
                                                            String externalId) {
        return StsAssumeRoleCredentialsProvider.builder()
                .stsClient(stsClient)
                .refreshRequest(req -> {
                    req.roleArn(role)
                            .roleSessionName(session)
                            .policy(policy);
                    if (externalId != null && !externalId.isBlank()) {
                        req.externalId(externalId);
                    }
                })
                .build();
    }

    /**
     * The override configuration for one client, built from a fresh builder every time. The builder
     * returned by a built {@link ClientOverrideConfiguration}'s {@code toBuilder()} holds its execution
     * attributes as an unmodifiable copy, so adding the per-client IAM prefix to it threw
     * {@code UnsupportedOperationException} for every real client (phase 23 defect D-23-01).
     */
    ClientOverrideConfiguration overrideConfig(CloudAccount account, String region,
            AwsSessionPolicies.Mode mode, String clientSimpleName) {
        boolean write = mode == AwsSessionPolicies.Mode.WRITE
                || (mode.stateful() && mode != AwsSessionPolicies.Mode.STATEFUL_READ);
        ClientOverrideConfiguration.Builder b = ClientOverrideConfiguration.builder()
                .apiCallAttemptTimeout(write ? WRITE_ATTEMPT_TIMEOUT : READ_ATTEMPT_TIMEOUT)
                .apiCallTimeout(write ? WRITE_CALL_TIMEOUT : READ_CALL_TIMEOUT)
                .retryStrategy(RetryMode.STANDARD)
                .scheduledExecutorService(scheduler);
        return withPermissionTracking(b, account, region, clientSimpleName).build();
    }

    /**
     * Stamps the account/service/region attributes and attaches the permission interceptor, the same
     * way {@code AwsClientProvider#withPermissionTracking} does, so AccessDenied surfaces through the
     * existing catalog (§2.2).
     */
    private ClientOverrideConfiguration.Builder withPermissionTracking(ClientOverrideConfiguration.Builder builder,
            CloudAccount account, String region, String clientSimpleName) {
        String accountId = account != null ? account.getAwsAccountId() : null;
        if (accountId == null) {
            return builder;
        }
        return builder
                .putExecutionAttribute(XamOpsExecutionAttributes.ACCOUNT_ID, accountId)
                .putExecutionAttribute(XamOpsExecutionAttributes.IAM_SERVICE_PREFIX,
                        AwsPermissionCatalog.iamPrefixForClient(clientSimpleName, null))
                .putExecutionAttribute(XamOpsExecutionAttributes.REGION, region)
                .addExecutionInterceptor(permissionInterceptor);
    }

    private <BuilderT extends AwsClientBuilder<BuilderT, ClientT>, ClientT> ClientT client(
            BuilderT builder, AwsCredentialsProvider creds, Region region, AwsSessionPolicies.Mode mode,
            CloudAccount account, String clientSimpleName, String regionName) {
        return builder
                .credentialsProvider(creds)
                .region(region)
                .overrideConfiguration(overrideConfig(account, regionName, mode, clientSimpleName))
                .build();
    }

    private static String cacheKey(CloudAccount account, String region, AwsSessionPolicies.Mode mode) {
        return account.getAwsAccountId() + ":" + region + ":" + mode;
    }

    private Cache<String, Object> closingCache(long max) {
        return Caffeine.newBuilder()
                .maximumSize(max)
                .executor(Runnable::run) // close on the evicting thread, so eviction and close are not racy
                .removalListener((Object key, Object value, com.github.benmanes.caffeine.cache.RemovalCause cause) ->
                        closeClients(key, value))
                .build();
    }

    /** Close every SDK client held by an evicted cache value (the view holds several). */
    private void closeClients(Object key, Object value) {
        if (value instanceof AwsReadOnlyView view) {
            closeQuietly(key, view.autoScaling());
            closeQuietly(key, view.ec2());
            closeQuietly(key, view.elbv2());
            closeQuietly(key, view.cloudFormation());
            closeQuietly(key, view.eventBridge());
            closeQuietly(key, view.serviceQuotas());
            closeQuietly(key, view.cloudWatch());
            closeQuietly(key, view.ecs());
            closeQuietly(key, view.iam());
        } else if (value instanceof AwsMutatingClient mutating) {
            closeQuietly(key, mutating);
        } else if (value instanceof AwsStatefulClient stateful) {
            closeQuietly(key, stateful);
        } else if (value instanceof AutoCloseable c) {
            closeQuietly(key, c);
        }
    }

    private static void closeQuietly(Object key, AutoCloseable c) {
        try {
            c.close();
        } catch (Exception e) {
            log.warn("Failed to close evicted AutoSpotting AWS client for {}", key, e);
        }
    }

    /**
     * Drop every client and credentials provider built for an AWS account, so a state change of the AutoSpotting-only
     * connection (disconnect, reconnect with a new ExternalId, rotation) never reuses a provider that holds the old one.
     */
    public void evictAccount(String awsAccountId) {
        if (awsAccountId == null) {
            return;
        }
        String prefix = awsAccountId + ":";
        viewCache.asMap().keySet().removeIf(k -> k.startsWith(prefix));
        mutatingCache.asMap().keySet().removeIf(k -> k.startsWith(prefix));
        credentialsCache.asMap().keySet().removeIf(k -> k.startsWith(prefix));
    }

    /** Test seam: the configured LRU bound. */
    long maxCachedClientsForTest() {
        return maxCachedClients;
    }

    /** Test seam: insert a value so eviction/close can be asserted without wall-clock expiry. */
    void putViewForTest(CloudAccount account, String region, Object value) {
        viewCache.put(cacheKey(account, region, AwsSessionPolicies.Mode.READ), value);
    }

    /** Test seam: force eviction of everything (fires the close listeners). */
    void invalidateAllForTest() {
        viewCache.invalidateAll();
        viewCache.cleanUp();
        mutatingCache.invalidateAll();
        mutatingCache.cleanUp();
        statefulCache.invalidateAll();
        statefulCache.cleanUp();
        credentialsCache.invalidateAll();
        credentialsCache.cleanUp();
    }

    @PreDestroy
    void shutdown() {
        invalidateAllForTest();
        scheduler.shutdownNow();
    }

    private static ThreadFactory daemonThreadFactory() {
        AtomicLong n = new AtomicLong();
        return r -> {
            Thread t = new Thread(r, "autospotting-aws-sdk-sched-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}

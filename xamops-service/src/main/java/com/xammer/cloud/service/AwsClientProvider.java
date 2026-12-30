package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.permissions.AwsPermissionCatalog;
import com.xammer.cloud.permissions.AwsPermissionInterceptor;
import com.xammer.cloud.permissions.XamOpsExecutionAttributes;
import com.xammer.cloud.service.autospotting.AutoSpottingBlockedException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import software.amazon.awssdk.services.acm.AcmClient;
import software.amazon.awssdk.services.amplify.AmplifyClient;
import software.amazon.awssdk.services.apigateway.ApiGatewayClient;
import software.amazon.awssdk.services.athena.AthenaClient;
import software.amazon.awssdk.services.autoscaling.AutoScalingClient;
import software.amazon.awssdk.services.bedrock.BedrockClient;
import software.amazon.awssdk.services.backup.BackupClient;
import software.amazon.awssdk.services.budgets.BudgetsClient;
import software.amazon.awssdk.services.cloudfront.CloudFrontClient;
import com.xammer.cloud.service.cur.CostSourceContext;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient;
import software.amazon.awssdk.services.codebuild.CodeBuildClient;
import software.amazon.awssdk.services.codecommit.CodeCommitClient;
import software.amazon.awssdk.services.codepipeline.CodePipelineClient;
import software.amazon.awssdk.services.cognitoidentityprovider.CognitoIdentityProviderClient;
import software.amazon.awssdk.services.computeoptimizer.ComputeOptimizerClient;
import software.amazon.awssdk.services.costoptimizationhub.CostOptimizationHubClient;
import software.amazon.awssdk.services.config.ConfigClient;
import software.amazon.awssdk.services.controltower.ControlTowerClient;
import software.amazon.awssdk.services.costexplorer.CostExplorerClient;
import software.amazon.awssdk.services.resourceexplorer2.ResourceExplorer2Client;
import software.amazon.awssdk.services.datazone.DataZoneClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ecr.EcrClient;
import software.amazon.awssdk.services.ecs.EcsClient;
import software.amazon.awssdk.services.efs.EfsClient;
import software.amazon.awssdk.services.eks.EksClient;
import software.amazon.awssdk.services.elasticache.ElastiCacheClient;
import software.amazon.awssdk.services.elasticbeanstalk.ElasticBeanstalkClient;
import software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client;
import software.amazon.awssdk.services.eventbridge.EventBridgeClient;
import software.amazon.awssdk.services.glue.GlueClient;
import software.amazon.awssdk.services.iam.IamClient;
import software.amazon.awssdk.services.kinesis.KinesisClient;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.lightsail.LightsailClient;
import software.amazon.awssdk.services.organizations.OrganizationsClient;
import software.amazon.awssdk.services.pinpoint.PinpointClient;
import software.amazon.awssdk.services.pricing.PricingClient;
import software.amazon.awssdk.services.rds.RdsClient;
import software.amazon.awssdk.services.route53.Route53Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sagemaker.SageMakerClient;
import software.amazon.awssdk.services.securityhub.SecurityHubClient;
import software.amazon.awssdk.services.servicequotas.ServiceQuotasClient;
import software.amazon.awssdk.services.sfn.SfnClient;
import software.amazon.awssdk.services.shield.ShieldClient;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider;
import software.amazon.awssdk.services.textract.TextractClient;
import software.amazon.awssdk.services.wafv2.Wafv2Client;
import software.amazon.awssdk.services.savingsplans.SavingsplansClient;
import software.amazon.awssdk.services.redshift.RedshiftClient;
import software.amazon.awssdk.services.docdb.DocDbClient;
import software.amazon.awssdk.services.neptune.NeptuneClient;
import software.amazon.awssdk.services.memorydb.MemoryDbClient;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.opensearch.OpenSearchClient;
import software.amazon.awssdk.services.kafka.KafkaClient;
import software.amazon.awssdk.services.accessanalyzer.AccessAnalyzerClient;
import software.amazon.awssdk.services.guardduty.GuardDutyClient;
import software.amazon.awssdk.services.inspector2.Inspector2Client;
import software.amazon.awssdk.services.macie2.Macie2Client;
import software.amazon.awssdk.services.networkfirewall.NetworkFirewallClient;
import software.amazon.awssdk.services.mq.MqClient;
import software.amazon.awssdk.services.databasemigration.DatabaseMigrationClient;
import software.amazon.awssdk.services.fsx.FSxClient;
import software.amazon.awssdk.services.workspaces.WorkSpacesClient;
import software.amazon.awssdk.services.transfer.TransferClient;
import software.amazon.awssdk.services.globalaccelerator.GlobalAcceleratorClient;
import software.amazon.awssdk.services.emr.EmrClient;
import software.amazon.awssdk.services.route53resolver.Route53ResolverClient;
import software.amazon.awssdk.services.elasticloadbalancing.ElasticLoadBalancingClient;

@Service
public class AwsClientProvider {

    private static final Logger logger = LoggerFactory.getLogger(AwsClientProvider.class);

    /** Short timeout for FinOps clients (Cost Explorer, Budgets) — global services requiring NAT. */
    private static final Duration FINOPS_API_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration FINOPS_API_ATTEMPT_TIMEOUT = Duration.ofSeconds(10);

    private final StsClient stsClient;
    private final AwsPermissionInterceptor permissionInterceptor;

    /**
     * Idle-eviction cache for AWS SDK v2 clients (and ROLE_CREDS credentials providers).
     * expireAfterAccess reclaims a client only after it has sat unused for the configured
     * window, so a client in active use keeps resetting its timer and is never evicted
     * mid-use. The removal listener closes every evicted {@link AutoCloseable} value so idle
     * clients stop leaking connections and background refresh threads.
     */
    private final Cache<String, Object> clientCache;

    /** Configured idle-eviction window in minutes — retained only so tests can assert the bound value. */
    private final long expireAfterAccessMinutes;

    @Autowired
    public AwsClientProvider(StsClient stsClient, AwsPermissionInterceptor permissionInterceptor,
            @Value("${xamops.aws.client-cache.expire-after-access-minutes:240}") long expireAfterAccessMinutes) {
        this.stsClient = stsClient;
        this.permissionInterceptor = permissionInterceptor;
        this.expireAfterAccessMinutes = expireAfterAccessMinutes;
        this.clientCache = Caffeine.newBuilder()
                .expireAfterAccess(expireAfterAccessMinutes, TimeUnit.MINUTES)
                .removalListener((key, value, cause) -> {
                    if (value instanceof AutoCloseable c) {
                        try {
                            c.close();
                        } catch (Exception e) {
                            logger.warn("Failed to close cached AWS client for key {}", key, e);
                        }
                    }
                })
                .build();
        logger.info("AwsClientProvider initialized with Client Caching and permission tracking enabled");
    }

    /**
     * Two-arg constructor preserved for direct construction (e.g. unit tests). Delegates to
     * the {@code @Value}-injected constructor with the 4-hour (240-minute) default.
     */
    public AwsClientProvider(StsClient stsClient, AwsPermissionInterceptor permissionInterceptor) {
        this(stsClient, permissionInterceptor, 240L);
    }

    public void evictAccount(String awsAccountId) {
        String prefix = awsAccountId + ":";
        List<String> keysToEvict = new ArrayList<>();
        for (String key : clientCache.asMap().keySet()) {
            if (key.startsWith(prefix)) {
                keysToEvict.add(key);
            }
        }
        clientCache.invalidateAll(keysToEvict);
        clientCache.cleanUp();
        logger.info("Evicted cached clients for account {}", awsAccountId);
    }

    /**
     * Test-only seam: inserts a value directly into the cache so eviction/close behavior can be
     * asserted without relying on wall-clock expiry. Not used by production code paths.
     */
    void putForTest(String key, Object value) {
        clientCache.put(key, value);
    }

    /** Test-only seam: the idle-eviction window (minutes) that was bound into this instance. */
    long getExpireAfterAccessMinutesForTest() {
        return expireAfterAccessMinutes;
    }

    /**
     * Closes every cached AWS client on shutdown by invalidating the whole cache (which fires the
     * removal listener) and forcing pending removals to run.
     */
    @PreDestroy
    public void closeAllClients() {
        clientCache.invalidateAll();
        clientCache.cleanUp();
        logger.info("Closed all cached AWS clients on shutdown");
    }

    public AwsCredentialsProvider getCredentialsProvider(CloudAccount account) {
        String roleArn = account.getRoleArn();
        String externalId = account.getExternalId();
        String roleSessionName = "xamops-session-" + account.getAwsAccountId();

        logger.debug("Creating credentials provider for account {} with roleArn={}",
                account.getAwsAccountId(), roleArn);

        return StsAssumeRoleCredentialsProvider.builder()
                .stsClient(stsClient)
                .refreshRequest(req -> req
                        .roleArn(roleArn)
                        .externalId(externalId)
                        .roleSessionName(roleSessionName))
                .build();
    }

    /**
     * Get client override configuration.
     * NOTE: apiCallTimeout removed — it causes the SDK to create a ScheduledExecutorService
     * (1+ threads) per client AND per concurrent API call, exhausting OS thread limits at scale.
     * Timeout enforcement is handled by orTimeout() guards in CloudListService and
     * .get(90, SECONDS) in DashboardDataService.
     */
    private ClientOverrideConfiguration getClientOverrideConfig(CloudAccount account, String clientSimpleName,
            String region) {
        return withPermissionTracking(ClientOverrideConfiguration.builder(), account, clientSimpleName, region)
                .build();
    }

    /**
     * Stamps the account/service/region onto the client and attaches the permission
     * interceptor.
     *
     * Doing it here — once, where clients are built — is what lets XamOps tell a
     * customer "Rightsizing is empty because compute-optimizer:GetEc2InstanceRecommendations
     * is denied" without every service having to catch AccessDenied itself.
     */
    private ClientOverrideConfiguration.Builder withPermissionTracking(ClientOverrideConfiguration.Builder builder,
            CloudAccount account, String clientSimpleName, String region) {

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

    /**
     * Short-timeout override for Cost Explorer and Budgets clients.
     * These are global services (us-east-1) that require internet/NAT connectivity
     * from the EC2 host. If unreachable, calls should fail fast so the FinOps page
     * returns empty data (HTTP 200) rather than hanging 55s and returning 503.
     */
    private ClientOverrideConfiguration getFinOpsClientOverrideConfig(CloudAccount account, String clientSimpleName) {
        return withPermissionTracking(ClientOverrideConfiguration.builder(), account, clientSimpleName, "us-east-1")
                .apiCallTimeout(FINOPS_API_TIMEOUT)
                .apiCallAttemptTimeout(FINOPS_API_ATTEMPT_TIMEOUT)
                .build();
    }

    private <BuilderT extends AwsClientBuilder<BuilderT, ClientT>, ClientT> ClientT getClient(
            Class<ClientT> clientClass, BuilderT builder, CloudAccount account, String region) {

        String cacheKey = String.format("%s:%s:%s", account.getAwsAccountId(), clientClass.getSimpleName(), region);
        logCacheStatus(cacheKey, clientClass);
        return (ClientT) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW {} for account {} in region {} (Caching instance)",
                    clientClass.getSimpleName(), account.getAwsAccountId(), region);
            return builder
                    .credentialsProvider(getCredentialsProvider(account))
                    .region(Region.of(region))
                    .overrideConfiguration(getClientOverrideConfig(account, clientClass.getSimpleName(), region))
                    .build();
        });
    }

    private <ClientT> void logCacheStatus(String cacheKey, Class<ClientT> clientClass) {
        if (clientCache.asMap().containsKey(cacheKey)) {
            logger.info("♻️ [AwsClientProvider] Reusing CACHED {} for cache key: {}", clientClass.getSimpleName(),
                    cacheKey);
        }
    }

    // ================= AutoSpotting-specific clients =================

    /**
     * Auto Scaling client for AutoSpotting writes (tagging, MixedInstancesPolicy updates).
     *
     * <p>
     * Writes reuse the read-path credentials on purpose: the role ARN and ExternalId that
     * onboarding stored for this account, assumed through the cached
     * {@code StsAssumeRoleCredentialsProvider} with permission tracking. The old path
     * assumed a role name derived from the account number with the account number as the
     * ExternalId. That never matched the random UUID onboarding issues, so AssumeRole
     * failed, and a guessable ExternalId is the confused-deputy pattern ExternalId exists to
     * prevent (AWS-04/05, XC-13/25). Its clients were also built per call and never closed.
     *
     * <p>
     * The connection must be read-write and verified (CONNECTED, with a stored role ARN and
     * ExternalId). Otherwise this fails before any AWS call, with a typed error the
     * AutoSpotting controller maps to 409.
     *
     * @throws AutoSpottingBlockedException {@code AUTOSPOTTING_READ_ONLY_CONNECTION} or
     *                                      {@code AUTOSPOTTING_CONNECTION_NOT_VERIFIED}
     */
    public AutoScalingClient getAutoScalingWriteClient(CloudAccount account, String region) {
        if (account == null || !"read-write".equalsIgnoreCase(account.getAccessType())) {
            throw AutoSpottingBlockedException.readOnlyConnection();
        }
        if (!"CONNECTED".equalsIgnoreCase(account.getStatus())
                || isBlank(account.getRoleArn())
                || isBlank(account.getExternalId())) {
            throw AutoSpottingBlockedException.connectionNotVerified();
        }
        return getAutoScalingClient(account, region);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public DynamoDbClient getHostDynamoDbClient() {
        String hostRoleArn = "arn:aws:iam::982534352845:role/XamOps-AutoSpotting-HostRole";

        logger.info("Creating HOST DynamoDB client in region ap-south-1 using role {}", hostRoleArn);

        try {
            // HOST: key is not per customer account, so evictAccount does not evict it.
            // Build the client ONCE with an auto-refreshing credentials provider: caching static
            // assume-role creds would leave them to expire, so the provider refreshes them lazily
            // instead of doing a stsClient.assumeRole round-trip on every call.
            String cacheKey = "HOST:" + DynamoDbClient.class.getSimpleName() + ":ap-south-1";
            return (DynamoDbClient) clientCache.get(cacheKey, k -> {
                DynamoDbClient client = DynamoDbClient.builder()
                        .region(Region.AP_SOUTH_1)
                        .credentialsProvider(StsAssumeRoleCredentialsProvider.builder()
                                .stsClient(stsClient)
                                .refreshRequest(req -> req
                                        .roleArn(hostRoleArn)
                                        .roleSessionName("XamOps-AutoSpotting-HostDynamo"))
                                .build())
                        .build();

                logger.info("Successfully created HOST DynamoDB client in ap-south-1");
                return client;
            });
        } catch (Exception e) {
            logger.error("Failed to create HOST DynamoDB client via role {}: {}", hostRoleArn, e.getMessage(), e);
            throw new RuntimeException("Failed to create HOST DynamoDB client: " + e.getMessage(), e);
        }
    }

    /**
     * Creates a CloudWatch client for the HOST/main account to read AutoSpotting
     * metrics.
     */
    public CloudWatchClient getHostCloudWatchClient(String region) {
        logger.info("Creating HOST CloudWatch client in region {}", region);

        try {
            // HOST: key is region-only (not per customer account), so evictAccount does not evict it.
            String cacheKey = "HOST:" + CloudWatchClient.class.getSimpleName() + ":" + region;
            return (CloudWatchClient) clientCache.get(cacheKey, k -> {
                String hostAccount = getHostAccount();
                logger.info("Host account ID: {} for CloudWatch in region {}", hostAccount, region);

                CloudWatchClient client = CloudWatchClient.builder()
                        .region(Region.of(region))
                        .credentialsProvider(DefaultCredentialsProvider.create())
                        .build();

                logger.info("Successfully created HOST CloudWatch client");
                return client;
            });
        } catch (Exception e) {
            logger.error("Failed to create HOST CloudWatch client: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to create HOST CloudWatch client: " + e.getMessage(), e);
        }
    }

    /**
     * Athena client for the HOST account, used to query a CUR that lives in a
     * XamOps-owned bucket.
     *
     * <p>Separate from {@link #getAthenaClient(CloudAccount, String)} because an
     * MPA CUR is XamOps' own data: there is no customer role to assume and no
     * customer account to attribute the call to. The permission interceptor is
     * deliberately not attached — it exists to tell a customer which of *their*
     * grants is missing, and a denial here is a XamOps deployment problem, not a
     * customer one.
     */
    public AthenaClient getHostAthenaClient(String region) {
        String cacheKey = String.format("HOST:%s:%s", AthenaClient.class.getSimpleName(), region);
        return (AthenaClient) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW HOST AthenaClient in region {}", region);
            return AthenaClient.builder()
                    .region(Region.of(region))
                    .credentialsProvider(DefaultCredentialsProvider.create())
                    .build();
        });
    }

    /**
     * S3 client for the HOST account, used to read CUR manifests from a
     * XamOps-owned bucket. Same reasoning as {@link #getHostAthenaClient}.
     */
    public S3Client getHostS3Client(String region) {
        String cacheKey = String.format("HOST:%s:%s", S3Client.class.getSimpleName(), region);
        return (S3Client) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW HOST S3Client in region {}", region);
            return S3Client.builder()
                    .region(Region.of(region))
                    .credentialsProvider(DefaultCredentialsProvider.create())
                    .build();
        });
    }

    /**
     * Athena client for an arbitrary XamOps-controlled role.
     *
     * <p>Needed because XamOps can operate more than one management/payer account:
     * only the MPA the application itself runs in is reachable with host
     * credentials, and every other one is a separate AWS account requiring a role.
     * Distinct from {@link #getAthenaClient(CloudAccount, String)}, which is keyed
     * on a customer account and carries the permission interceptor — a denial here
     * is a XamOps configuration problem, not a customer's missing grant.
     */
    public AthenaClient getRoleAthenaClient(String roleArn, String externalId, String region) {
        // ROLE: key is per role ARN, not per customer account, so evictAccount does not evict it.
        String cacheKey = "ROLE:" + AthenaClient.class.getSimpleName() + ":" + roleArn + ":" + region;
        return (AthenaClient) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW ROLE AthenaClient for role {} in region {}", roleArn,
                    region);
            return AthenaClient.builder()
                    .region(Region.of(region))
                    .credentialsProvider(getRoleCredentialsProvider(roleArn, externalId))
                    .build();
        });
    }

    /** S3 client for an arbitrary XamOps-controlled role. See {@link #getRoleAthenaClient}. */
    public S3Client getRoleS3Client(String roleArn, String externalId, String region) {
        // ROLE: key is per role ARN, not per customer account, so evictAccount does not evict it.
        String cacheKey = "ROLE:" + S3Client.class.getSimpleName() + ":" + roleArn + ":" + region;
        return (S3Client) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW ROLE S3Client for role {} in region {}", roleArn, region);
            return S3Client.builder()
                    .region(Region.of(region))
                    .credentialsProvider(getRoleCredentialsProvider(roleArn, externalId))
                    .build();
        });
    }

    /**
     * Credentials for a role identified only by ARN, with no CloudAccount behind it.
     *
     * <p>Cached on the ARN because {@link StsAssumeRoleCredentialsProvider} starts a
     * background refresh thread per instance — building one per call would leak a
     * thread on every query.
     */
    public AwsCredentialsProvider getRoleCredentialsProvider(String roleArn, String externalId) {
        String cacheKey = "ROLE_CREDS:" + roleArn + ":" + (externalId == null ? "" : externalId);
        return (AwsCredentialsProvider) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating credentials provider for role {}", roleArn);
            return StsAssumeRoleCredentialsProvider.builder()
                    .stsClient(stsClient)
                    .refreshRequest(req -> {
                        req.roleArn(roleArn).roleSessionName("xamops-cur-session");
                        if (externalId != null && !externalId.isBlank()) {
                            req.externalId(externalId);
                        }
                    })
                    .build();
        });
    }

    /**
     * Returns the AWS Account ID of the host/main account where XamOps runs.
     */
    public String getHostAccount() {
        try {
            String account = stsClient.getCallerIdentity().account();
            logger.debug("Retrieved host account ID: {}", account);
            return account;
        } catch (Exception e) {
            logger.error("Failed to determine Host Account ID: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to determine Host Account ID", e);
        }
    }

    // ================= Standard client methods =================

    public EksClient getEksClientForTokenGeneration(CloudAccount account) {
        String region = System.getenv().getOrDefault("AWS_REGION", "us-east-1");
        // HOST_TOKEN: key is region-only (not per customer account), so evictAccount does not evict it.
        String cacheKey = "HOST_TOKEN:" + EksClient.class.getSimpleName() + ":" + region;
        return (EksClient) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW EksClient for token generation in region {}", region);
            return EksClient.builder()
                    .credentialsProvider(getCredentialsProvider(account))
                    .region(Region.of(region))
                    .overrideConfiguration(getClientOverrideConfig(account, "EksClient", region))
                    .build();
        });
    }

    public Ec2Client getEc2Client(CloudAccount account, String region) {
        return getClient(Ec2Client.class, Ec2Client.builder(), account, region);
    }

    public IamClient getIamClient(CloudAccount account) {
        return getClient(IamClient.class, IamClient.builder(), account, "aws-global");
    }

    public EksClient getEksClient(CloudAccount account, String region) {
        return getClient(EksClient.class, EksClient.builder(), account, region);
    }

    /**
     * @throws CostExplorerNotPermittedException when the current context is CUR_ONLY.
     *     The nightly refresh runs in that mode, and this is where it is enforced —
     *     every cost path funnels through here, whereas the fallback decision is made in
     *     roughly a dozen separate methods. Guarding the client is the one place a new
     *     cost method cannot forget to check.
     */
    public CostExplorerClient getCostExplorerClient(CloudAccount account) {
        if (CostSourceContext.current() == CostSourceContext.CUR_ONLY) {
            throw new CostExplorerNotPermittedException(account.getAwsAccountId());
        }
        String cacheKey = account.getAwsAccountId() + ":CostExplorerClient:us-east-1";
        return (CostExplorerClient) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW CostExplorerClient for account {} (short-timeout config)",
                    account.getAwsAccountId());
            return CostExplorerClient.builder()
                    .credentialsProvider(getCredentialsProvider(account))
                    .region(Region.of("us-east-1"))
                    .overrideConfiguration(getFinOpsClientOverrideConfig(account, "CostExplorerClient"))
                    .build();
        });
    }

    public ComputeOptimizerClient getComputeOptimizerClient(CloudAccount account, String region) {
        return getClient(ComputeOptimizerClient.class, ComputeOptimizerClient.builder(), account, region);
    }

    /**
     * Cost Optimization Hub client. The Hub is a global Billing &amp; Cost Management service,
     * so it is pinned to us-east-1 and built with the same short-timeout FinOps override
     * config as Cost Explorer / Budgets (global services reached over NAT that must fail fast
     * so pages degrade to empty data rather than hang).
     */
    public CostOptimizationHubClient getCostOptimizationHubClient(CloudAccount account) {
        String cacheKey = account.getAwsAccountId() + ":CostOptimizationHubClient:us-east-1";
        return (CostOptimizationHubClient) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW CostOptimizationHubClient for account {} (short-timeout config)",
                    account.getAwsAccountId());
            return CostOptimizationHubClient.builder()
                    .credentialsProvider(getCredentialsProvider(account))
                    .region(Region.of("us-east-1"))
                    .overrideConfiguration(getFinOpsClientOverrideConfig(account, "CostOptimizationHubClient"))
                    .build();
        });
    }

    /**
     * Resource Explorer client, used by the inventory plane to enumerate an entire
     * account in a handful of paginated calls instead of the ~1000 per-service
     * describes CloudListService fans out.
     *
     * <p>
     * The region matters here in a way it does not for most clients: a Search against
     * the region holding the account's <em>aggregator</em> index returns resources from
     * every region, while any other region returns only its own. The caller resolves
     * which region that is and passes it in, so this stays a plain regional client.
     */
    public ResourceExplorer2Client getResourceExplorerClient(CloudAccount account, String region) {
        return getClient(ResourceExplorer2Client.class, ResourceExplorer2Client.builder(), account, region);
    }

    public CloudWatchClient getCloudWatchClient(CloudAccount account, String region) {
        return getClient(CloudWatchClient.class, CloudWatchClient.builder(), account, region);
    }

    public ServiceQuotasClient getServiceQuotasClient(CloudAccount account, String region) {
        return getClient(ServiceQuotasClient.class, ServiceQuotasClient.builder(), account, region);
    }

    public BudgetsClient getBudgetsClient(CloudAccount account) {
        String cacheKey = account.getAwsAccountId() + ":BudgetsClient:us-east-1";
        return (BudgetsClient) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW BudgetsClient for account {} (short-timeout config)",
                    account.getAwsAccountId());
            return BudgetsClient.builder()
                    .credentialsProvider(getCredentialsProvider(account))
                    .region(Region.of("us-east-1"))
                    .overrideConfiguration(getFinOpsClientOverrideConfig(account, "BudgetsClient"))
                    .build();
        });
    }

    public EcsClient getEcsClient(CloudAccount account, String region) {
        return getClient(EcsClient.class, EcsClient.builder(), account, region);
    }

    public LambdaClient getLambdaClient(CloudAccount account, String region) {
        return getClient(LambdaClient.class, LambdaClient.builder(), account, region);
    }

    public RdsClient getRdsClient(CloudAccount account, String region) {
        return getClient(RdsClient.class, RdsClient.builder(), account, region);
    }

    public S3Client getS3Client(CloudAccount account, String region) {
        return getClient(S3Client.class, S3Client.builder(), account, region);
    }

    public ElasticLoadBalancingV2Client getElbv2Client(CloudAccount account, String region) {
        return getClient(ElasticLoadBalancingV2Client.class, ElasticLoadBalancingV2Client.builder(), account, region);
    }

    public AutoScalingClient getAutoScalingClient(CloudAccount account, String region) {
        return getClient(AutoScalingClient.class, AutoScalingClient.builder(), account, region);
    }

    public ElastiCacheClient getElastiCacheClient(CloudAccount account, String region) {
        return getClient(ElastiCacheClient.class, ElastiCacheClient.builder(), account, region);
    }

    public DynamoDbClient getDynamoDbClient(CloudAccount account, String region) {
        return getClient(DynamoDbClient.class, DynamoDbClient.builder(), account, region);
    }

    public EcrClient getEcrClient(CloudAccount account, String region) {
        return getClient(EcrClient.class, EcrClient.builder(), account, region);
    }

    public Route53Client getRoute53Client(CloudAccount account) {
        return getClient(Route53Client.class, Route53Client.builder(), account, "aws-global");
    }

    public CloudTrailClient getCloudTrailClient(CloudAccount account, String region) {
        return getClient(CloudTrailClient.class, CloudTrailClient.builder(), account, region);
    }

    public AcmClient getAcmClient(CloudAccount account, String region) {
        return getClient(AcmClient.class, AcmClient.builder(), account, region);
    }

    public CloudFormationClient getCloudFormationClient(CloudAccount account, String region) {
        return getClient(CloudFormationClient.class, CloudFormationClient.builder(), account, region);
    }

    public CloudWatchLogsClient getCloudWatchLogsClient(CloudAccount account, String region) {
        return getClient(CloudWatchLogsClient.class, CloudWatchLogsClient.builder(), account, region);
    }

    public SnsClient getSnsClient(CloudAccount account, String region) {
        return getClient(SnsClient.class, SnsClient.builder(), account, region);
    }

    public SqsClient getSqsClient(CloudAccount account, String region) {
        return getClient(SqsClient.class, SqsClient.builder(), account, region);
    }

    public PricingClient getPricingClient() {
        // HOST: key — not per customer account, so evictAccount (which removes
        // awsAccountId-prefixed keys) does not evict it. Acceptable: this is a shared HOST client.
        String cacheKey = "HOST:" + PricingClient.class.getSimpleName() + ":us-east-1";
        return (PricingClient) clientCache.get(cacheKey, k -> {
            logger.info("🚀 [AwsClientProvider] Creating NEW HOST PricingClient in region us-east-1");
            return PricingClient.builder()
                    .region(Region.US_EAST_1)
                    .build();
        });
    }

    public StsClient getStsClient(CloudAccount account, String region) {
        return getClient(StsClient.class, StsClient.builder(), account, region);
    }

    public KmsClient getKmsClient(CloudAccount account, String region) {
        return getClient(KmsClient.class, KmsClient.builder(), account, region);
    }

    public LightsailClient getLightsailClient(CloudAccount account, String region) {
        return getClient(LightsailClient.class, LightsailClient.builder(), account, region);
    }

    public AmplifyClient getAmplifyClient(CloudAccount account, String region) {
        return getClient(AmplifyClient.class, AmplifyClient.builder(), account, region);
    }

    public ConfigClient getConfigClient(CloudAccount account, String region) {
        return getClient(ConfigClient.class, ConfigClient.builder(), account, region);
    }

    public SecurityHubClient getSecurityHubClient(CloudAccount account, String region) {
        return getClient(SecurityHubClient.class, SecurityHubClient.builder(), account, region);
    }

    public GlueClient getGlueClient(CloudAccount account, String region) {
        return getClient(GlueClient.class, GlueClient.builder(), account, region);
    }

    public AthenaClient getAthenaClient(CloudAccount account, String region) {
        return getClient(AthenaClient.class, AthenaClient.builder(), account, region);
    }

    public CognitoIdentityProviderClient getCognitoIdentityProviderClient(CloudAccount account, String region) {
        return getClient(CognitoIdentityProviderClient.class, CognitoIdentityProviderClient.builder(), account, region);
    }

    public Wafv2Client getWafv2Client(CloudAccount account, String region) {
        return getClient(Wafv2Client.class, Wafv2Client.builder(), account, region);
    }

    public CloudFrontClient getCloudFrontClient(CloudAccount account) {
        return getClient(CloudFrontClient.class, CloudFrontClient.builder(), account, "aws-global");
    }

    public BedrockClient getBedrockClient(CloudAccount account, String region) {
        return getClient(BedrockClient.class, BedrockClient.builder(), account, region);
    }

    public SageMakerClient getSageMakerClient(CloudAccount account, String region) {
        return getClient(SageMakerClient.class, SageMakerClient.builder(), account, region);
    }

    public EfsClient getEfsClient(CloudAccount account, String region) {
        return getClient(EfsClient.class, EfsClient.builder(), account, region);
    }

    public SsmClient getSsmClient(CloudAccount account, String region) {
        return getClient(SsmClient.class, SsmClient.builder(), account, region);
    }

    public SfnClient getSfnClient(CloudAccount account, String region) {
        return getClient(SfnClient.class, SfnClient.builder(), account, region);
    }

    public PinpointClient getPinpointClient(CloudAccount account, String region) {
        return getClient(PinpointClient.class, PinpointClient.builder(), account, region);
    }

    public DataZoneClient getDataZoneClient(CloudAccount account, String region) {
        return getClient(DataZoneClient.class, DataZoneClient.builder(), account, region);
    }

    public TextractClient getTextractClient(CloudAccount account, String region) {
        return getClient(TextractClient.class, TextractClient.builder(), account, region);
    }

    public EventBridgeClient getEventBridgeClient(CloudAccount account, String region) {
        return getClient(EventBridgeClient.class, EventBridgeClient.builder(), account, region);
    }

    public KinesisClient getKinesisClient(CloudAccount account, String region) {
        return getClient(KinesisClient.class, KinesisClient.builder(), account, region);
    }

    public CodePipelineClient getCodePipelineClient(CloudAccount account, String region) {
        return getClient(CodePipelineClient.class, CodePipelineClient.builder(), account, region);
    }

    public CodeBuildClient getCodeBuildClient(CloudAccount account, String region) {
        return getClient(CodeBuildClient.class, CodeBuildClient.builder(), account, region);
    }

    public CodeCommitClient getCodeCommitClient(CloudAccount account, String region) {
        return getClient(CodeCommitClient.class, CodeCommitClient.builder(), account, region);
    }

    public ShieldClient getShieldClient(CloudAccount account) {
        return getClient(ShieldClient.class, ShieldClient.builder(), account, "us-east-1");
    }

    public OrganizationsClient getOrganizationsClient(CloudAccount account) {
        return getClient(OrganizationsClient.class, OrganizationsClient.builder(), account, "us-east-1");
    }

    public ControlTowerClient getControlTowerClient(CloudAccount account, String region) {
        return getClient(ControlTowerClient.class, ControlTowerClient.builder(), account, region);
    }

    public ElasticBeanstalkClient getElasticBeanstalkClient(CloudAccount account, String region) {
        return getClient(ElasticBeanstalkClient.class, ElasticBeanstalkClient.builder(), account, region);
    }

    public ApiGatewayClient getApiGatewayClient(CloudAccount account, String region) {
        return getClient(ApiGatewayClient.class, ApiGatewayClient.builder(), account, region);
    }

    public SavingsplansClient getSavingsplansClient(CloudAccount account, String region) {
        return getClient(SavingsplansClient.class, SavingsplansClient.builder(), account, region);
    }

    public RedshiftClient getRedshiftClient(CloudAccount account, String region) {
        return getClient(RedshiftClient.class, RedshiftClient.builder(), account, region);
    }

    public DocDbClient getDocDbClient(CloudAccount account, String region) {
        return getClient(DocDbClient.class, DocDbClient.builder(), account, region);
    }

    public NeptuneClient getNeptuneClient(CloudAccount account, String region) {
        return getClient(NeptuneClient.class, NeptuneClient.builder(), account, region);
    }

    public MemoryDbClient getMemoryDbClient(CloudAccount account, String region) {
        return getClient(MemoryDbClient.class, MemoryDbClient.builder(), account, region);
    }

    public SecretsManagerClient getSecretsManagerClient(CloudAccount account, String region) {
        return getClient(SecretsManagerClient.class, SecretsManagerClient.builder(), account, region);
    }

    public OpenSearchClient getOpenSearchClient(CloudAccount account, String region) {
        return getClient(OpenSearchClient.class, OpenSearchClient.builder(), account, region);
    }

    public KafkaClient getKafkaClient(CloudAccount account, String region) {
        return getClient(KafkaClient.class, KafkaClient.builder(), account, region);
    }

    public EmrClient getEmrClient(CloudAccount account, String region) {
        return getClient(EmrClient.class, EmrClient.builder(), account, region);
    }

    public Route53ResolverClient getRoute53ResolverClient(CloudAccount account, String region) {
        return getClient(Route53ResolverClient.class, Route53ResolverClient.builder(), account, region);
    }

    /** Classic Load Balancers; ELBv2 ({@link #getElbv2Client}) does not list them. */
    public ElasticLoadBalancingClient getElbClient(CloudAccount account, String region) {
        return getClient(ElasticLoadBalancingClient.class, ElasticLoadBalancingClient.builder(), account, region);
    }

    public MqClient getMqClient(CloudAccount account, String region) {
        return getClient(MqClient.class, MqClient.builder(), account, region);
    }

    public DatabaseMigrationClient getDatabaseMigrationClient(CloudAccount account, String region) {
        return getClient(DatabaseMigrationClient.class, DatabaseMigrationClient.builder(), account, region);
    }

    public FSxClient getFsxClient(CloudAccount account, String region) {
        return getClient(FSxClient.class, FSxClient.builder(), account, region);
    }

    public WorkSpacesClient getWorkSpacesClient(CloudAccount account, String region) {
        return getClient(WorkSpacesClient.class, WorkSpacesClient.builder(), account, region);
    }

    public TransferClient getTransferClient(CloudAccount account, String region) {
        return getClient(TransferClient.class, TransferClient.builder(), account, region);
    }

    public BackupClient getBackupClient(CloudAccount account, String region) {
        return getClient(BackupClient.class, BackupClient.builder(), account, region);
    }

    /** Global Accelerator's API lives only in us-west-2, whatever the accelerator's endpoints. */
    public GlobalAcceleratorClient getGlobalAcceleratorClient(CloudAccount account) {
        return getClient(GlobalAcceleratorClient.class, GlobalAcceleratorClient.builder(), account, "us-west-2");
    }

    // ================= WAR (Workload Attack-surface Review) clients =================
    // Threat-detection services. These answer "is this account already compromised?"
    // rather than "is this account configured correctly", which is why they live
    // behind their own comment block.

    public GuardDutyClient getGuardDutyClient(CloudAccount account, String region) {
        return getClient(GuardDutyClient.class, GuardDutyClient.builder(), account, region);
    }

    public AccessAnalyzerClient getAccessAnalyzerClient(CloudAccount account, String region) {
        return getClient(AccessAnalyzerClient.class, AccessAnalyzerClient.builder(), account, region);
    }

    public Inspector2Client getInspector2Client(CloudAccount account, String region) {
        return getClient(Inspector2Client.class, Inspector2Client.builder(), account, region);
    }

    public Macie2Client getMacie2Client(CloudAccount account, String region) {
        return getClient(Macie2Client.class, Macie2Client.builder(), account, region);
    }

    public NetworkFirewallClient getNetworkFirewallClient(CloudAccount account, String region) {
        return getClient(NetworkFirewallClient.class, NetworkFirewallClient.builder(), account, region);
    }

    /**
     * Thrown when cost work asks for Cost Explorer while the context forbids it.
     *
     * <p>Its own type so the nightly job can tell "this account has no usable report" from
     * a genuine AWS failure and skip it quietly, rather than logging every CUR-less
     * account as an error every night.
     */
    public static class CostExplorerNotPermittedException extends RuntimeException {
        public CostExplorerNotPermittedException(String awsAccountId) {
            super("Cost Explorer is not permitted for account " + awsAccountId
                    + ": this refresh runs CUR-only and the report could not answer");
        }
    }
}

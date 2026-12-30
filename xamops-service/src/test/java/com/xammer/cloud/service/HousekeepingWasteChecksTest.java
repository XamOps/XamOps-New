package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.dto.DashboardData.WastedResource;
import com.xammer.cloud.service.ManagedServiceWasteChecksTest.FakeCloudWatch;
import com.xammer.cloud.service.pricing.AwsPriceCatalog;
import com.xammer.cloud.service.pricing.FixturePriceListSource;
import com.xammer.cloud.service.pricing.InMemoryPriceCatalogStore;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.autoscaling.AutoScalingClient;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsRequest;
import software.amazon.awssdk.services.autoscaling.model.DescribeAutoScalingGroupsResponse;
import software.amazon.awssdk.services.backup.BackupClient;
import software.amazon.awssdk.services.backup.model.BackupVaultListMember;
import software.amazon.awssdk.services.backup.model.CalculatedLifecycle;
import software.amazon.awssdk.services.backup.model.ListBackupVaultsRequest;
import software.amazon.awssdk.services.backup.model.ListBackupVaultsResponse;
import software.amazon.awssdk.services.backup.model.ListRecoveryPointsByBackupVaultRequest;
import software.amazon.awssdk.services.backup.model.ListRecoveryPointsByBackupVaultResponse;
import software.amazon.awssdk.services.backup.model.RecoveryPointByBackupVault;
import software.amazon.awssdk.services.backup.model.RecoveryPointStatus;
import software.amazon.awssdk.services.backup.model.VaultType;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudtrail.model.Event;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsRequest;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsResponse;
import software.amazon.awssdk.services.cloudtrail.model.Resource;
import software.amazon.awssdk.services.cloudwatch.model.DescribeAlarmsRequest;
import software.amazon.awssdk.services.cloudwatch.model.DescribeAlarmsResponse;
import software.amazon.awssdk.services.cloudwatch.model.Dimension;
import software.amazon.awssdk.services.cloudwatch.model.Metric;
import software.amazon.awssdk.services.cloudwatch.model.MetricAlarm;
import software.amazon.awssdk.services.cloudwatch.model.MetricDataQuery;
import software.amazon.awssdk.services.cloudwatch.model.MetricStat;
import software.amazon.awssdk.services.cloudwatch.model.StateValue;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.InstanceState;
import software.amazon.awssdk.services.ec2.model.InstanceStateName;
import software.amazon.awssdk.services.ec2.model.Reservation;
import software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeLoadBalancersRequest;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeLoadBalancersResponse;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.LoadBalancer;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.AliasListEntry;
import software.amazon.awssdk.services.kms.model.DescribeKeyRequest;
import software.amazon.awssdk.services.kms.model.DescribeKeyResponse;
import software.amazon.awssdk.services.kms.model.KeyListEntry;
import software.amazon.awssdk.services.kms.model.KeyManagerType;
import software.amazon.awssdk.services.kms.model.KeyMetadata;
import software.amazon.awssdk.services.kms.model.KeySpec;
import software.amazon.awssdk.services.kms.model.KeyState;
import software.amazon.awssdk.services.kms.model.KmsInvalidStateException;
import software.amazon.awssdk.services.kms.model.ListAliasesRequest;
import software.amazon.awssdk.services.kms.model.ListAliasesResponse;
import software.amazon.awssdk.services.kms.model.ListKeyRotationsRequest;
import software.amazon.awssdk.services.kms.model.ListKeyRotationsResponse;
import software.amazon.awssdk.services.kms.model.ListKeysRequest;
import software.amazon.awssdk.services.kms.model.ListKeysResponse;
import software.amazon.awssdk.services.kms.model.MultiRegionConfiguration;
import software.amazon.awssdk.services.kms.model.MultiRegionKey;
import software.amazon.awssdk.services.kms.model.MultiRegionKeyType;
import software.amazon.awssdk.services.kms.model.RotationsListEntry;
import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.lambda.model.GetFunctionConfigurationRequest;
import software.amazon.awssdk.services.lambda.model.GetFunctionConfigurationResponse;
import software.amazon.awssdk.services.rds.RdsClient;
import software.amazon.awssdk.services.rds.model.DBInstance;
import software.amazon.awssdk.services.rds.model.DescribeDbInstancesRequest;
import software.amazon.awssdk.services.rds.model.DescribeDbInstancesResponse;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortIncompleteMultipartUpload;
import software.amazon.awssdk.services.s3.model.Bucket;
import software.amazon.awssdk.services.s3.model.ExpirationStatus;
import software.amazon.awssdk.services.s3.model.GetBucketLifecycleConfigurationRequest;
import software.amazon.awssdk.services.s3.model.GetBucketLifecycleConfigurationResponse;
import software.amazon.awssdk.services.s3.model.GetBucketLocationRequest;
import software.amazon.awssdk.services.s3.model.GetBucketLocationResponse;
import software.amazon.awssdk.services.s3.model.LifecycleRule;
import software.amazon.awssdk.services.s3.model.LifecycleRuleFilter;
import software.amazon.awssdk.services.s3.model.ListBucketsRequest;
import software.amazon.awssdk.services.s3.model.ListBucketsResponse;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsResponse;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.MultipartUpload;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.StorageClass;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.DescribeSecretRequest;
import software.amazon.awssdk.services.secretsmanager.model.DescribeSecretResponse;
import software.amazon.awssdk.services.secretsmanager.model.ListSecretsRequest;
import software.amazon.awssdk.services.secretsmanager.model.ListSecretsResponse;
import software.amazon.awssdk.services.secretsmanager.model.ReplicationStatusType;
import software.amazon.awssdk.services.secretsmanager.model.SecretListEntry;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link HousekeepingWasteChecks} against SDK clients answering like AWS and the real price catalog over
 * the Price List's products (a secret $0.40, a KMS key $1, an alarm metric $0.10 or $0.30 a month in
 * Mumbai; S3 Standard $0.025 and Standard-IA $0.0138 a GB-month). The clients run their real paginators;
 * only the AWS operations underneath are stubbed.
 */
class HousekeepingWasteChecksTest {

    private static final String ACCOUNT_ID = "111122223333";
    private static final String REGION = "ap-south-1";
    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");
    private static final Instant OLD = NOW.minus(200, ChronoUnit.DAYS);
    private static final Instant RECENT = NOW.minus(10, ChronoUnit.DAYS);
    private static final long GIB = 1024L * 1024 * 1024;

    private static FixturePriceListSource fixtures;

    private final AwsClientProvider aws = mock(AwsClientProvider.class);
    private CloudAccount account;
    private HousekeepingWasteChecks checks;

    /** EC2 instances that exist, by id, with their state; any other id is not found. */
    private final Map<String, InstanceStateName> instances = new HashMap<>();
    private final Ec2Client ec2 = client(Ec2Client.class);

    @BeforeAll
    static void load() {
        fixtures = new FixturePriceListSource();
    }

    @BeforeEach
    void setUp() {
        account = new CloudAccount();
        account.setAwsAccountId(ACCOUNT_ID);
        AwsPriceCatalog catalog = new AwsPriceCatalog(new InMemoryPriceCatalogStore(), fixtures,
                AwsPriceCatalog.Settings.defaults(), Clock.systemUTC());
        PricingService pricing = new PricingService(catalog, mock(AwsClientProvider.class), mock(CostMockService.class));
        checks = new HousekeepingWasteChecks(aws, pricing, () -> NOW);
        when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
        doAnswer(inv -> {
            DescribeInstancesRequest req = inv.getArgument(0);
            List<String> wanted = req.filters().stream().filter(f -> "instance-id".equals(f.name()))
                    .flatMap(f -> f.values().stream()).collect(Collectors.toList());
            List<Instance> found = wanted.stream().filter(instances::containsKey)
                    .map(id -> Instance.builder().instanceId(id)
                            .state(InstanceState.builder().name(instances.get(id)).build()).build())
                    .collect(Collectors.toList());
            return DescribeInstancesResponse.builder().reservations(Reservation.builder().instances(found).build()).build();
        }).when(ec2).describeInstances(any(DescribeInstancesRequest.class));
    }

    private static <T> T client(Class<T> type) {
        return mock(type, CALLS_REAL_METHODS);
    }

    private static Instant daysAgo(int days) {
        return NOW.minus(days, ChronoUnit.DAYS);
    }

    private static void assertPriced(WastedResource r, String type, double monthly) {
        assertThat(r.getResourceType()).isEqualTo(type);
        assertThat(r.isSavingsUnknown()).as("priced: " + r.getReason()).isFalse();
        assertThat(r.getMonthlySavings()).isCloseTo(monthly, within(1e-6));
        assertThat(r.isAdvisoryOnly()).as("recommendation only").isTrue();
    }

    private static void assertUnknown(WastedResource r, String type) {
        assertThat(r.getResourceType()).isEqualTo(type);
        assertThat(r.isSavingsUnknown()).isTrue();
        assertThat(r.getMonthlySavings()).isZero();
        assertThat(r.isAdvisoryOnly()).isTrue();
    }

    @Test
    @DisplayName("every type these checks report is a recommendation only, and no other tier reports it")
    void typesAreRecommendationOnly() {
        assertThat(DashboardData.WastedResource.RECOMMENDATION_ONLY_TYPES)
                .containsAll(HousekeepingWasteChecks.RESOURCE_TYPES);
        assertThat(HousekeepingWasteChecks.RESOURCE_TYPES).hasSize(5)
                .doesNotContainAnyElementsOf(ManagedServiceWasteChecks.RESOURCE_TYPES)
                .doesNotContainAnyElementsOf(ProvisionedServiceWasteChecks.RESOURCE_TYPES);
    }

    // ── Secrets Manager ─────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("Secrets Manager")
    class Secrets {
        private final SecretsManagerClient sm = client(SecretsManagerClient.class);
        private final List<SecretListEntry> listed = new ArrayList<>();
        private final Map<String, List<ReplicationStatusType>> replicas = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getSecretsManagerClient(any(), anyString())).thenReturn(sm);
            doAnswer(inv -> ListSecretsResponse.builder().secretList(listed).build())
                    .when(sm).listSecrets(any(ListSecretsRequest.class));
            doAnswer(inv -> {
                DescribeSecretRequest req = inv.getArgument(0);
                SecretListEntry s = listed.stream().filter(e -> e.arn().equals(req.secretId())).findFirst().orElseThrow();
                return DescribeSecretResponse.builder().arn(s.arn()).name(s.name()).createdDate(s.createdDate())
                        .lastAccessedDate(s.lastAccessedDate()).owningService(s.owningService())
                        .primaryRegion(s.primaryRegion()).replicationStatus(replicas.getOrDefault(s.arn(), List.of()))
                        .build();
            }).when(sm).describeSecret(any(DescribeSecretRequest.class));
        }

        private String secret(String name, Instant created, Instant lastAccessed) {
            String arn = "arn:aws:secretsmanager:ap-south-1:111122223333:secret:" + name + "-AbCdEf";
            listed.add(SecretListEntry.builder().arn(arn).name(name).createdDate(created).lastAccessedDate(lastAccessed)
                    .build());
            return arn;
        }

        @Test
        @DisplayName("a secret not read in 90 days is reported at Mumbai's $0.40 a month")
        void unread() {
            String arn = secret("app/old-db", OLD, daysAgo(120));
            List<WastedResource> out = checks.unusedSecrets(account, REGION);
            assertThat(out).hasSize(1);
            assertPriced(out.get(0), HousekeepingWasteChecks.SECRET, 0.40);
            assertThat(out.get(0).getResourceId()).isEqualTo(arn);
            assertThat(out.get(0).getResourceName()).isEqualTo("app/old-db");
            assertThat(out.get(0).getReason()).contains("last on 2026-09-01").contains("start-up");
        }

        @Test
        @DisplayName("one never read since it was created 200 days ago is reported as never retrieved")
        void neverRead() {
            secret("never", OLD, null);
            List<WastedResource> out = checks.unusedSecrets(account, REGION);
            assertThat(out).singleElement().satisfies(r ->
                    assertThat(r.getReason()).startsWith("Never retrieved since it was created on 2026-06-13"));
        }

        @Test
        @DisplayName("one read recently, one younger than the window, and one another service owns are not reported")
        void used() {
            secret("read", OLD, daysAgo(30));
            secret("young", daysAgo(60), null);
            listed.add(SecretListEntry.builder().arn("arn:rds").name("rds!db-1").createdDate(OLD).owningService("rds")
                    .build());
            assertThat(checks.unusedSecrets(account, REGION)).isEmpty();
            verify(sm, never()).describeSecret(any(DescribeSecretRequest.class));
        }

        @Test
        @DisplayName("the last-read date is midnight-truncated: the day it names must have ended 90 days ago")
        void truncatedDate() {
            Instant cutoffDay = Instant.parse("2026-10-01T00:00:00Z"); // NOW - 90 days is 2026-10-01T12:00Z
            secret("boundary", OLD, cutoffDay);
            secret("before", OLD, cutoffDay.minus(1, ChronoUnit.DAYS));
            assertThat(checks.unusedSecrets(account, REGION)).extracting(WastedResource::getResourceName)
                    .containsExactly("before");
        }

        @Test
        @DisplayName("a replica is judged with its primary, and a primary is reported only when no replica was read")
        void replicas() {
            listed.add(SecretListEntry.builder().arn("arn:replica").name("replica").createdDate(OLD)
                    .primaryRegion("us-east-1").build());
            String readElsewhere = secret("read-in-dr", OLD, null);
            replicas.put(readElsewhere, List.of(ReplicationStatusType.builder().region("eu-west-1")
                    .lastAccessedDate(daysAgo(5)).build()));
            String unread = secret("unread-everywhere", OLD, null);
            replicas.put(unread, List.of(ReplicationStatusType.builder().region("us-east-1").build()));
            List<WastedResource> out = checks.unusedSecrets(account, REGION);
            assertThat(out).singleElement().satisfies(r -> {
                assertThat(r.getResourceName()).isEqualTo("unread-everywhere");
                assertPriced(r, HousekeepingWasteChecks.SECRET, 0.80); // Mumbai's and N. Virginia's $0.40
                assertThat(r.getReason()).contains("1 replica (us-east-1)");
            });
        }

        @Test
        @DisplayName("a replica in a region with no listed price leaves the secret unpriced, not half-priced")
        void replicaUnpriced() {
            String arn = secret("sg", OLD, null);
            replicas.put(arn, List.of(ReplicationStatusType.builder().region("ap-southeast-1").build()));
            assertThat(checks.unusedSecrets(account, REGION)).singleElement().satisfies(r -> {
                assertThat(r.isSavingsUnknown()).isTrue();
                assertThat(r.getReason()).contains("could not be priced");
            });
        }
    }

    // ── KMS ──────────────────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("KMS")
    class Kms {
        private final KmsClient kms = client(KmsClient.class);
        private final CloudTrailClient trail = client(CloudTrailClient.class);
        private final Map<String, KeyMetadata> keys = new LinkedHashMap<>();
        private final Map<String, Integer> rotations = new HashMap<>();
        private final Set<String> rotationsUnreadable = new java.util.HashSet<>();
        private final List<Event> events = new ArrayList<>();
        private String nextToken;

        @BeforeEach
        void wire() {
            when(aws.getKmsClient(any(), anyString())).thenReturn(kms);
            when(aws.getCloudTrailClient(any(), anyString())).thenReturn(trail);
            doAnswer(inv -> ListKeysResponse.builder().truncated(false).keys(keys.keySet().stream()
                    .map(id -> KeyListEntry.builder().keyId(id).build()).collect(Collectors.toList())).build())
                    .when(kms).listKeys(any(ListKeysRequest.class));
            doAnswer(inv -> DescribeKeyResponse.builder()
                    .keyMetadata(keys.get(((DescribeKeyRequest) inv.getArgument(0)).keyId())).build())
                    .when(kms).describeKey(any(DescribeKeyRequest.class));
            doAnswer(inv -> {
                String id = ((ListKeyRotationsRequest) inv.getArgument(0)).keyId();
                if (rotationsUnreadable.contains(id)) {
                    throw KmsInvalidStateException.builder().message("invalid state").build();
                }
                List<RotationsListEntry> r = new ArrayList<>();
                for (int i = 0; i < rotations.getOrDefault(id, 0); i++) {
                    r.add(RotationsListEntry.builder().keyId(id).rotationDate(daysAgo(300 - i)).build());
                }
                return ListKeyRotationsResponse.builder().rotations(r).truncated(false).build();
            }).when(kms).listKeyRotations(any(ListKeyRotationsRequest.class));
            doAnswer(inv -> ListAliasesResponse.builder().truncated(false).aliases(
                    AliasListEntry.builder().aliasName("alias/legacy-payments").targetKeyId("k-aliased").build()).build())
                    .when(kms).listAliases(any(ListAliasesRequest.class));
            doAnswer(inv -> {
                LookupEventsRequest req = inv.getArgument(0);
                String name = req.lookupAttributes().get(0).attributeValue();
                return LookupEventsResponse.builder().nextToken(nextToken).events(events.stream()
                        .filter(e -> e.eventName().equals(name)).collect(Collectors.toList())).build();
            }).when(trail).lookupEvents(any(LookupEventsRequest.class));
        }

        private KeyMetadata.Builder key(String id) {
            return KeyMetadata.builder().keyId(id).arn("arn:aws:kms:ap-south-1:111122223333:key/" + id)
                    .keyManager(KeyManagerType.CUSTOMER).keyState(KeyState.DISABLED).creationDate(OLD)
                    .keySpec(KeySpec.SYMMETRIC_DEFAULT).multiRegion(false);
        }

        private void put(KeyMetadata.Builder b) {
            KeyMetadata m = b.build();
            keys.put(m.keyId(), m);
        }

        private void event(String name, String keyId, Instant at, String errorCode) {
            String arn = "arn:aws:kms:ap-south-1:111122223333:key/" + keyId;
            events.add(Event.builder().eventName(name).eventSource("kms.amazonaws.com").eventTime(at)
                    .resources(Resource.builder().resourceType("AWS::KMS::Key").resourceName(arn).build())
                    .cloudTrailEvent("{\"eventName\":\"" + name + "\"" + (errorCode == null ? ""
                            : ",\"errorCode\":\"" + errorCode + "\"") + "}").build());
        }

        @Test
        @DisplayName("a key disabled 45 days ago is reported at $1 a month, with the deletion warning")
        void disabled45Days() {
            put(key("k-1"));
            event("DisableKey", "k-1", daysAgo(45), null);
            List<WastedResource> out = checks.disabledKmsKeys(account, REGION);
            assertThat(out).singleElement().satisfies(r -> {
                assertPriced(r, HousekeepingWasteChecks.KMS_KEY, 1.0);
                assertThat(r.getResourceId()).isEqualTo("k-1");
                assertThat(r.getReason()).startsWith("Disabled since 2026-11-15").contains("can never be decrypted");
            });
        }

        @Test
        @DisplayName("disabled 10 days ago, or left disabled by a cancelled deletion 5 days ago, is too recent")
        void recentlyDisabled() {
            put(key("k-new"));
            event("DisableKey", "k-new", daysAgo(10), null);
            put(key("k-cancelled"));
            event("DisableKey", "k-cancelled", daysAgo(80), null);
            event("CancelKeyDeletion", "k-cancelled", daysAgo(5), null);
            assertThat(checks.disabledKmsKeys(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("a failed DisableKey call is not when the key was disabled")
        void failedCallIgnored() {
            put(key("k-1"));
            event("DisableKey", "k-1", daysAgo(3), "AccessDeniedException");
            event("DisableKey", "k-1", daysAgo(60), null);
            assertThat(checks.disabledKmsKeys(account, REGION)).hasSize(1);
        }

        @Test
        @DisplayName("with no event in the 90-day history, a key older than the history is reported, a younger one not")
        void beforeHistory() {
            put(key("k-ancient"));
            put(key("k-60").creationDate(daysAgo(60)));
            List<WastedResource> out = checks.disabledKmsKeys(account, REGION);
            assertThat(out).singleElement().satisfies(r -> {
                assertThat(r.getResourceId()).isEqualTo("k-ancient");
                assertThat(r.getReason()).startsWith("Disabled for more than 90 days");
            });
        }

        @Test
        @DisplayName("when the history could not be read to its end, a key with no event is not judged")
        void incompleteHistory() {
            put(key("k-ancient"));
            nextToken = "more"; // every page says there is another
            assertThat(checks.disabledKmsKeys(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("AWS managed, enabled, pending-deletion keys and a primary with replicas are not reported")
        void notCandidates() {
            put(key("k-aws").keyManager(KeyManagerType.AWS));
            put(key("k-on").keyState(KeyState.ENABLED));
            put(key("k-pending").keyState(KeyState.PENDING_DELETION));
            put(key("k-primary").multiRegion(true).multiRegionConfiguration(MultiRegionConfiguration.builder()
                    .multiRegionKeyType(MultiRegionKeyType.PRIMARY)
                    .replicaKeys(MultiRegionKey.builder().region("eu-west-1").build()).build()));
            assertThat(checks.disabledKmsKeys(account, REGION)).isEmpty();
            verify(trail, never()).lookupEvents(any(LookupEventsRequest.class));
        }

        @Test
        @DisplayName("a disabled replica key is reported on its own")
        void replicaKey() {
            put(key("k-replica").multiRegion(true).multiRegionConfiguration(MultiRegionConfiguration.builder()
                    .multiRegionKeyType(MultiRegionKeyType.REPLICA)
                    .primaryKey(MultiRegionKey.builder().region("us-east-1").build()).build()));
            assertThat(checks.disabledKmsKeys(account, REGION)).hasSize(1);
        }

        @Test
        @DisplayName("rotated key material adds $1 each for the first two rotations; unreadable rotations leave it unpriced")
        void rotations() {
            put(key("k-rot1"));
            rotations.put("k-rot1", 1);
            put(key("k-rot5"));
            rotations.put("k-rot5", 5);
            put(key("k-rsa").keySpec(KeySpec.RSA_2048));
            put(key("k-unknown"));
            rotationsUnreadable.add("k-unknown");
            Map<String, WastedResource> out = checks.disabledKmsKeys(account, REGION).stream()
                    .collect(Collectors.toMap(WastedResource::getResourceId, r -> r));
            assertPriced(out.get("k-rot1"), HousekeepingWasteChecks.KMS_KEY, 2.0);
            assertPriced(out.get("k-rot5"), HousekeepingWasteChecks.KMS_KEY, 3.0);
            assertPriced(out.get("k-rsa"), HousekeepingWasteChecks.KMS_KEY, 1.0);
            assertThat(out.get("k-unknown").isSavingsUnknown()).isTrue();
            verify(kms, never()).listKeyRotations(eq(ListKeyRotationsRequest.builder().keyId("k-rsa").build()));
        }

        @Test
        @DisplayName("a key is named by its alias, else its description, else its id")
        void names() {
            put(key("k-aliased"));
            put(key("k-described").description("old tenant key"));
            Map<String, String> names = checks.disabledKmsKeys(account, REGION).stream()
                    .collect(Collectors.toMap(WastedResource::getResourceId, WastedResource::getResourceName));
            assertThat(names).containsEntry("k-aliased", "alias/legacy-payments")
                    .containsEntry("k-described", "old tenant key");
        }

        @Test
        @DisplayName("key ids are read from ARNs and raw ids; aliases and other ARNs are not keys")
        void keyIds() {
            assertThat(HousekeepingWasteChecks.keyIdFromArnOrId("arn:aws:kms:ap-south-1:1:key/abc")).isEqualTo("abc");
            assertThat(HousekeepingWasteChecks.keyIdFromArnOrId("abc")).isEqualTo("abc");
            assertThat(HousekeepingWasteChecks.keyIdFromArnOrId("alias/x")).isNull();
            assertThat(HousekeepingWasteChecks.keyIdFromArnOrId("arn:aws:kms:ap-south-1:1:alias/x")).isNull();
            assertThat(HousekeepingWasteChecks.keyIdFromArnOrId(" ")).isNull();
        }
    }

    // ── CloudWatch alarms ────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("CloudWatch alarms")
    class Alarms {
        private final FakeCloudWatch cw = new FakeCloudWatch();
        private final List<MetricAlarm> alarms = new ArrayList<>();
        private final LambdaClient lambda = client(LambdaClient.class);
        private final ElasticLoadBalancingV2Client elbv2 = client(ElasticLoadBalancingV2Client.class);
        private final RdsClient rds = client(RdsClient.class);
        private final AutoScalingClient autoScaling = client(AutoScalingClient.class);
        private final Map<String, String> loadBalancers = new HashMap<>();
        private final Set<String> groups = new HashSet<>();

        @BeforeEach
        void wire() {
            when(aws.getCloudWatchClient(any(), anyString())).thenReturn(cw.client);
            when(aws.getLambdaClient(any(), anyString())).thenReturn(lambda);
            when(aws.getElbv2Client(any(), anyString())).thenReturn(elbv2);
            when(aws.getRdsClient(any(), anyString())).thenReturn(rds);
            when(aws.getAutoScalingClient(any(), anyString())).thenReturn(autoScaling);
            doAnswer(inv -> DescribeAutoScalingGroupsResponse.builder().autoScalingGroups(
                    ((DescribeAutoScalingGroupsRequest) inv.getArgument(0)).autoScalingGroupNames().stream()
                            .filter(groups::contains)
                            .map(n -> AutoScalingGroup.builder().autoScalingGroupName(n).build()).toList()).build())
                    .when(autoScaling).describeAutoScalingGroups(any(DescribeAutoScalingGroupsRequest.class));
            doAnswer(inv -> DescribeAlarmsResponse.builder().metricAlarms(alarms).build())
                    .when(cw.client).describeAlarms(any(DescribeAlarmsRequest.class));
            doAnswer(inv -> {
                String name = ((GetFunctionConfigurationRequest) inv.getArgument(0)).functionName();
                if (name.equals("live-fn")) {
                    return GetFunctionConfigurationResponse.builder().functionName(name).build();
                }
                throw software.amazon.awssdk.services.lambda.model.ResourceNotFoundException.builder()
                        .message("Function not found").build();
            }).when(lambda).getFunctionConfiguration(any(GetFunctionConfigurationRequest.class));
            doAnswer(inv -> {
                String name = ((DescribeLoadBalancersRequest) inv.getArgument(0)).names().get(0);
                String arn = loadBalancers.get(name);
                if (arn == null) {
                    throw software.amazon.awssdk.services.elasticloadbalancingv2.model.LoadBalancerNotFoundException
                            .builder().message("not found").build();
                }
                return DescribeLoadBalancersResponse.builder()
                        .loadBalancers(LoadBalancer.builder().loadBalancerArn(arn).build()).build();
            }).when(elbv2).describeLoadBalancers(any(DescribeLoadBalancersRequest.class));
            doAnswer(inv -> DescribeDbInstancesResponse.builder()
                    .dbInstances(DBInstance.builder().dbInstanceIdentifier("orders-db").build()).build())
                    .when(rds).describeDBInstances(any(DescribeDbInstancesRequest.class));
        }

        private static Dimension dim(String name, String value) {
            return Dimension.builder().name(name).value(value).build();
        }

        private MetricAlarm.Builder alarm(String name, String namespace, String metric, int period, Dimension... dims) {
            return MetricAlarm.builder().alarmName(name).alarmArn("arn:aws:cloudwatch:ap-south-1:111122223333:alarm:" + name)
                    .namespace(namespace).metricName(metric).period(period).dimensions(dims)
                    .stateValue(StateValue.INSUFFICIENT_DATA).stateTransitionedTimestamp(daysAgo(60))
                    .alarmConfigurationUpdatedTimestamp(daysAgo(90));
        }

        /** Alarms on API Gateway, which this check does not look up: they only count towards the free metrics. */
        private void others(int n) {
            for (int i = 0; i < n; i++) {
                alarms.add(alarm("api-" + i, "AWS/ApiGateway", "5XXError", 300, dim("ApiName", "api" + i)).build());
            }
        }

        @Test
        @DisplayName("an alarm on a terminated instance with no data for 30 days is reported at $0.10 a month")
        void terminatedInstance() {
            others(10);
            instances.put("i-gone", InstanceStateName.TERMINATED);
            alarms.add(alarm("cpu-high", "AWS/EC2", "CPUUtilization", 300, dim("InstanceId", "i-gone")).build());
            List<WastedResource> out = checks.orphanedAlarms(account, REGION);
            assertThat(out).singleElement().satisfies(r -> {
                assertPriced(r, HousekeepingWasteChecks.CLOUDWATCH_ALARM, 0.10);
                assertThat(r.getResourceName()).isEqualTo("cpu-high");
                assertThat(r.getReason()).startsWith("Watches EC2 instance i-gone, which no longer exists")
                        .contains("since 2026-10-31");
            });
        }

        @Test
        @DisplayName("an alarm whose metric has data, whose instance exists, or that changed recently is not reported")
        void notOrphaned() {
            others(10);
            alarms.add(alarm("has-data", "AWS/EC2", "CPUUtilization", 300, dim("InstanceId", "i-data")).build());
            cw.put("AWS/EC2", "CPUUtilization", Map.of("InstanceId", "i-data"), 5);
            instances.put("i-stopped", InstanceStateName.STOPPED);
            alarms.add(alarm("stopped", "AWS/EC2", "CPUUtilization", 300, dim("InstanceId", "i-stopped")).build());
            alarms.add(alarm("moved", "AWS/EC2", "CPUUtilization", 300, dim("InstanceId", "i-x"))
                    .stateTransitionedTimestamp(daysAgo(3)).build());
            alarms.add(alarm("edited", "AWS/EC2", "CPUUtilization", 300, dim("InstanceId", "i-y"))
                    .alarmConfigurationUpdatedTimestamp(daysAgo(3)).build());
            alarms.add(alarm("TargetTracking-table/orders-AlarmLow-1", "AWS/EC2", "CPUUtilization", 300,
                    dim("InstanceId", "i-z")).build());
            assertThat(checks.orphanedAlarms(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("with fewer than 10 other standard alarm metrics, deleting it may save nothing: unknown, and why")
        void freeTier() {
            others(9);
            alarms.add(alarm("cpu", "AWS/EC2", "CPUUtilization", 300, dim("InstanceId", "i-gone")).build());
            assertThat(checks.orphanedAlarms(account, REGION)).singleElement().satisfies(r -> {
                assertUnknown(r, HousekeepingWasteChecks.CLOUDWATCH_ALARM);
                assertThat(r.getReason()).contains("first 10 standard alarm metrics are free");
            });
        }

        @Test
        @DisplayName("a high-resolution alarm is billed $0.30 whatever the free standard metrics")
        void highResolution() {
            alarms.add(alarm("fast", "AWS/EC2", "CPUUtilization", 10, dim("InstanceId", "i-gone")).build());
            assertThat(checks.orphanedAlarms(account, REGION)).singleElement()
                    .satisfies(r -> assertPriced(r, HousekeepingWasteChecks.CLOUDWATCH_ALARM, 0.30));
        }

        private static MetricDataQuery stat(String id, String instance) {
            return MetricDataQuery.builder().id(id).returnData(false).metricStat(MetricStat.builder().period(300)
                    .stat("Average").metric(Metric.builder().namespace("AWS/EC2").metricName("CPUUtilization")
                            .dimensions(dim("InstanceId", instance)).build()).build()).build();
        }

        @Test
        @DisplayName("metric math is billed per metric and reported only when every instance it reads is gone")
        void metricMath() {
            others(10);
            instances.put("i-live", InstanceStateName.RUNNING);
            MetricDataQuery sum = MetricDataQuery.builder().id("e1").expression("m1+m2").returnData(true).build();
            alarms.add(MetricAlarm.builder().alarmName("pair-gone").alarmArn("arn:pair-gone")
                    .metrics(stat("m1", "i-a"), stat("m2", "i-b"), sum).stateTransitionedTimestamp(daysAgo(60))
                    .alarmConfigurationUpdatedTimestamp(daysAgo(90)).build());
            alarms.add(MetricAlarm.builder().alarmName("pair-half").alarmArn("arn:pair-half")
                    .metrics(stat("m1", "i-c"), stat("m2", "i-live"), sum).stateTransitionedTimestamp(daysAgo(60))
                    .alarmConfigurationUpdatedTimestamp(daysAgo(90)).build());
            assertThat(checks.orphanedAlarms(account, REGION)).singleElement().satisfies(r -> {
                assertThat(r.getResourceName()).isEqualTo("pair-gone");
                assertPriced(r, HousekeepingWasteChecks.CLOUDWATCH_ALARM, 0.20);
                assertThat(r.getReason()).contains("EC2 instance i-a, EC2 instance i-b, which no longer exist");
            });
        }

        @Test
        @DisplayName("an anomaly detection alarm is three alarm metrics: the metric and the band's two bounds")
        void anomalyBand() {
            others(10);
            MetricDataQuery band = MetricDataQuery.builder().id("ad1").expression("ANOMALY_DETECTION_BAND(m1, 2)")
                    .returnData(true).build();
            alarms.add(MetricAlarm.builder().alarmName("band").alarmArn("arn:band").metrics(stat("m1", "i-a"), band)
                    .thresholdMetricId("ad1").stateTransitionedTimestamp(daysAgo(60))
                    .alarmConfigurationUpdatedTimestamp(daysAgo(90)).build());
            assertThat(checks.orphanedAlarms(account, REGION)).singleElement()
                    .satisfies(r -> assertPriced(r, HousekeepingWasteChecks.CLOUDWATCH_ALARM, 0.30));
        }

        @Test
        @DisplayName("Metrics Insights, other namespaces and Lambda@Edge names are not judged")
        void notJudged() {
            others(10);
            alarms.add(MetricAlarm.builder().alarmName("insights").alarmArn("arn:insights")
                    .metrics(MetricDataQuery.builder().id("q").expression("SELECT AVG(CPUUtilization) FROM \"AWS/EC2\"")
                            .period(300).returnData(true).build())
                    .stateTransitionedTimestamp(daysAgo(60)).alarmConfigurationUpdatedTimestamp(daysAgo(90)).build());
            alarms.add(alarm("edge", "AWS/Lambda", "Errors", 300, dim("FunctionName", "us-east-1.edge-auth")).build());
            assertThat(checks.orphanedAlarms(account, REGION)).isEmpty();
            verify(lambda, never()).getFunctionConfiguration(any(GetFunctionConfigurationRequest.class));
        }

        @Test
        @DisplayName("a deleted function is gone and a live one is not; a load balancer recreated under the same name is a new one")
        void otherKinds() {
            others(10);
            alarms.add(alarm("fn-gone", "AWS/Lambda", "Errors", 300, dim("FunctionName", "old-fn")).build());
            alarms.add(alarm("fn-live", "AWS/Lambda", "Errors", 300, dim("FunctionName", "live-fn")).build());
            loadBalancers.put("web", "arn:aws:elasticloadbalancing:ap-south-1:111122223333:loadbalancer/app/web/new123");
            alarms.add(alarm("lb-old", "AWS/ApplicationELB", "HTTPCode_ELB_5XX_Count", 300,
                    dim("LoadBalancer", "app/web/old456")).build());
            alarms.add(alarm("lb-same", "AWS/ApplicationELB", "HTTPCode_ELB_5XX_Count", 300,
                    dim("LoadBalancer", "app/web/new123")).build());
            assertThat(checks.orphanedAlarms(account, REGION)).extracting(WastedResource::getResourceName)
                    .containsExactlyInAnyOrder("fn-gone", "lb-old");
        }

        @Test
        @DisplayName("an alarm on a deleted Auto Scaling group, by EC2 or Auto Scaling metric, is gone; a live group is not")
        void autoScalingGroups() {
            others(10);
            groups.add("web-asg");
            alarms.add(alarm("asg-cpu", "AWS/EC2", "CPUUtilization", 300, dim("AutoScalingGroupName", "old-asg")).build());
            alarms.add(alarm("asg-size", "AWS/AutoScaling", "GroupInServiceInstances", 300,
                    dim("AutoScalingGroupName", "old-asg")).build());
            alarms.add(alarm("web-cpu", "AWS/EC2", "CPUUtilization", 300, dim("AutoScalingGroupName", "web-asg")).build());
            List<WastedResource> out = checks.orphanedAlarms(account, REGION);
            assertThat(out).extracting(WastedResource::getResourceName).containsExactlyInAnyOrder("asg-cpu", "asg-size");
            assertThat(out).allSatisfy(r -> {
                assertPriced(r, HousekeepingWasteChecks.CLOUDWATCH_ALARM, 0.10);
                assertThat(r.getReason()).startsWith("Watches Auto Scaling group old-asg, which no longer exists");
            });
            verify(autoScaling).describeAutoScalingGroups(any(DescribeAutoScalingGroupsRequest.class));
        }

        @Test
        @DisplayName("RDS identifiers match without regard to case")
        void rdsCase() {
            others(10);
            alarms.add(alarm("db", "AWS/RDS", "CPUUtilization", 300, dim("DBInstanceIdentifier", "Orders-DB")).build());
            assertThat(checks.orphanedAlarms(account, REGION)).isEmpty();
        }
    }

    // ── S3 multipart uploads ────────────────────────────────────────────────────────

    @Nested
    @DisplayName("S3 multipart uploads")
    class Multipart {
        private final S3Client s3 = client(S3Client.class);
        private final List<Bucket> buckets = new ArrayList<>();
        private final Map<String, List<MultipartUpload>> uploads = new HashMap<>();
        private final Map<String, List<LifecycleRule>> lifecycles = new HashMap<>();
        private final Map<String, long[]> parts = new HashMap<>();
        private final Set<String> denied = new java.util.HashSet<>();
        private final Set<String> vanished = new java.util.HashSet<>();

        @BeforeEach
        void wire() {
            when(aws.getS3Client(any(), anyString())).thenReturn(s3);
            doAnswer(inv -> ListBucketsResponse.builder().buckets(buckets).build())
                    .when(s3).listBuckets(any(ListBucketsRequest.class));
            doAnswer(inv -> GetBucketLocationResponse.builder().locationConstraint("EU").build())
                    .when(s3).getBucketLocation(any(GetBucketLocationRequest.class));
            doAnswer(inv -> {
                String b = ((ListMultipartUploadsRequest) inv.getArgument(0)).bucket();
                if (denied.contains(b)) {
                    throw S3Exception.builder().statusCode(403)
                            .awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDenied").build()).build();
                }
                return ListMultipartUploadsResponse.builder().isTruncated(false)
                        .uploads(uploads.getOrDefault(b, List.of())).build();
            }).when(s3).listMultipartUploads(any(ListMultipartUploadsRequest.class));
            doAnswer(inv -> {
                String b = ((GetBucketLifecycleConfigurationRequest) inv.getArgument(0)).bucket();
                if (!lifecycles.containsKey(b)) {
                    throw S3Exception.builder().statusCode(404)
                            .awsErrorDetails(AwsErrorDetails.builder().errorCode("NoSuchLifecycleConfiguration").build())
                            .build();
                }
                return GetBucketLifecycleConfigurationResponse.builder().rules(lifecycles.get(b)).build();
            }).when(s3).getBucketLifecycleConfiguration(any(GetBucketLifecycleConfigurationRequest.class));
            doAnswer(inv -> {
                ListPartsRequest req = inv.getArgument(0);
                if (vanished.contains(req.uploadId())) {
                    throw NoSuchUploadException.builder().statusCode(404).message("gone").build();
                }
                List<Part> ps = new ArrayList<>();
                long[] sizes = parts.getOrDefault(req.uploadId(), new long[0]);
                for (int i = 0; i < sizes.length; i++) {
                    ps.add(Part.builder().partNumber(i + 1).size(sizes[i]).build());
                }
                return ListPartsResponse.builder().isTruncated(false).parts(ps).build();
            }).when(s3).listParts(any(ListPartsRequest.class));
        }

        private void bucket(String name, String region) {
            buckets.add(Bucket.builder().name(name).bucketRegion(region).build());
        }

        private void upload(String bucket, String key, String id, Instant initiated, StorageClass cls, long... sizes) {
            uploads.computeIfAbsent(bucket, k -> new ArrayList<>()).add(MultipartUpload.builder().key(key).uploadId(id)
                    .initiated(initiated).storageClass(cls).build());
            parts.put(id, sizes);
        }

        private static LifecycleRule abortRule(String prefix, ExpirationStatus status) {
            return LifecycleRule.builder().id("abort").status(status)
                    .filter(prefix == null ? LifecycleRuleFilter.builder().build()
                            : LifecycleRuleFilter.builder().prefix(prefix).build())
                    .abortIncompleteMultipartUpload(AbortIncompleteMultipartUpload.builder().daysAfterInitiation(7).build())
                    .build();
        }

        @Test
        @DisplayName("2 GiB of 20-day-old uploads with no abort rule are reported at Mumbai's Standard $0.025/GB")
        void staleUploads() {
            bucket("media", REGION);
            upload("media", "videos/a.mp4", "u1", daysAgo(20), StorageClass.STANDARD, GIB, GIB / 2);
            upload("media", "videos/b.mp4", "u2", daysAgo(12), StorageClass.STANDARD, GIB / 2);
            upload("media", "videos/c.mp4", "u3", daysAgo(2), StorageClass.STANDARD, GIB);
            List<WastedResource> out = checks.staleMultipartUploads(account);
            assertThat(out).singleElement().satisfies(r -> {
                assertPriced(r, HousekeepingWasteChecks.S3_MULTIPART_UPLOADS, 2 * 0.025);
                assertThat(r.getRegion()).isEqualTo(REGION);
                assertThat(r.getResourceId()).isEqualTo("media");
                assertThat(r.getReason()).startsWith("2 incomplete multipart uploads").contains("hold 2.0 GB")
                        .contains("the first on 2026-12-10").contains("lifecycle rule");
            });
        }

        @Test
        @DisplayName("an enabled abort rule over the bucket, or over the upload's prefix, keeps it out; a disabled one does not")
        void abortRules() {
            bucket("covered", REGION);
            lifecycles.put("covered", List.of(abortRule(null, ExpirationStatus.ENABLED)));
            upload("covered", "x", "c1", daysAgo(20), StorageClass.STANDARD, GIB);
            bucket("prefixed", REGION);
            lifecycles.put("prefixed", List.of(abortRule("logs/", ExpirationStatus.ENABLED)));
            upload("prefixed", "logs/a", "p1", daysAgo(20), StorageClass.STANDARD, GIB);
            upload("prefixed", "data/a", "p2", daysAgo(20), StorageClass.STANDARD, GIB);
            bucket("disabled", REGION);
            lifecycles.put("disabled", List.of(abortRule(null, ExpirationStatus.DISABLED)));
            upload("disabled", "x", "d1", daysAgo(20), StorageClass.STANDARD, GIB);
            Map<String, WastedResource> out = checks.staleMultipartUploads(account).stream()
                    .collect(Collectors.toMap(WastedResource::getResourceId, r -> r));
            assertThat(out).containsOnlyKeys("prefixed", "disabled");
            assertThat(out.get("prefixed").getReason()).startsWith("1 incomplete multipart upload ");
        }

        @Test
        @DisplayName("Standard-IA uploads are priced at its rate; other storage classes leave the saving unknown")
        void storageClasses() {
            bucket("ia", REGION);
            upload("ia", "a", "i1", daysAgo(20), StorageClass.STANDARD_IA, GIB);
            bucket("glacier", REGION);
            upload("glacier", "a", "g1", daysAgo(20), StorageClass.GLACIER_IR, GIB);
            Map<String, WastedResource> out = checks.staleMultipartUploads(account).stream()
                    .collect(Collectors.toMap(WastedResource::getResourceId, r -> r));
            assertPriced(out.get("ia"), HousekeepingWasteChecks.S3_MULTIPART_UPLOADS, 0.0138);
            assertUnknown(out.get("glacier"), HousekeepingWasteChecks.S3_MULTIPART_UPLOADS);
            assertThat(out.get("glacier").getReason()).contains("GLACIER_IR are not priced");
        }

        @Test
        @DisplayName("a bucket that refuses the role is skipped and the others are still read; empty uploads hold nothing")
        void deniedAndEmpty() {
            bucket("locked", REGION);
            denied.add("locked");
            bucket("empty", REGION);
            upload("empty", "a", "e1", daysAgo(20), StorageClass.STANDARD);
            bucket("gone", REGION);
            upload("gone", "a", "v1", daysAgo(20), StorageClass.STANDARD, GIB);
            vanished.add("v1");
            bucket("ok", REGION);
            upload("ok", "a", "o1", daysAgo(20), StorageClass.STANDARD, GIB);
            assertThat(checks.staleMultipartUploads(account)).extracting(WastedResource::getResourceId)
                    .containsExactly("ok");
        }

        @Test
        @DisplayName("a bucket listed without its region is read where GetBucketLocation says (EU is Ireland)")
        void legacyRegion() {
            bucket("old-eu", null);
            upload("old-eu", "a", "l1", daysAgo(20), StorageClass.STANDARD, GIB);
            assertThat(checks.staleMultipartUploads(account)).singleElement().satisfies(r -> {
                assertThat(r.getRegion()).isEqualTo("eu-west-1");
                assertPriced(r, HousekeepingWasteChecks.S3_MULTIPART_UPLOADS, 0.023);
            });
            verify(aws).getS3Client(any(), eq("eu-west-1"));
        }

        @Test
        @DisplayName("past the sizing cap the bucket is reported with an unknown saving and says so")
        void sizingCap() {
            bucket("huge", REGION);
            for (int i = 0; i <= HousekeepingWasteChecks.MAX_SIZED_UPLOADS_PER_BUCKET; i++) {
                upload("huge", "k" + i, "h" + i, daysAgo(20), StorageClass.STANDARD, 1024);
            }
            assertThat(checks.staleMultipartUploads(account)).singleElement().satisfies(r -> {
                assertUnknown(r, HousekeepingWasteChecks.S3_MULTIPART_UPLOADS);
                assertThat(r.getReason()).startsWith("501 incomplete").contains("the oldest 500 hold 0.5 MB")
                        .contains("Only the oldest 500 were sized");
            });
        }
    }

    // ── AWS Backup ──────────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("AWS Backup")
    class Backup {
        private final BackupClient backup = client(BackupClient.class);
        private final List<BackupVaultListMember> vaults = new ArrayList<>();
        private final Map<String, List<RecoveryPointByBackupVault>> points = new HashMap<>();

        @BeforeEach
        void wire() {
            when(aws.getBackupClient(any(), anyString())).thenReturn(backup);
            doAnswer(inv -> ListBackupVaultsResponse.builder().backupVaultList(vaults).build())
                    .when(backup).listBackupVaults(any(ListBackupVaultsRequest.class));
            doAnswer(inv -> ListRecoveryPointsByBackupVaultResponse.builder().recoveryPoints(points.getOrDefault(
                    ((ListRecoveryPointsByBackupVaultRequest) inv.getArgument(0)).backupVaultName(), List.of())).build())
                    .when(backup).listRecoveryPointsByBackupVault(any(ListRecoveryPointsByBackupVaultRequest.class));
        }

        private void vault(String name, VaultType type, boolean locked) {
            vaults.add(BackupVaultListMember.builder().backupVaultName(name)
                    .backupVaultArn("arn:aws:backup:ap-south-1:111122223333:backup-vault:" + name).vaultType(type)
                    .locked(locked).build());
        }

        private RecoveryPointByBackupVault.Builder point(String id, String resourceArn, String type, Instant created) {
            return RecoveryPointByBackupVault.builder().recoveryPointArn("arn:rp:" + id).resourceArn(resourceArn)
                    .resourceType(type).status(RecoveryPointStatus.COMPLETED).creationDate(created);
        }

        private void add(String vault, RecoveryPointByBackupVault.Builder p) {
            points.computeIfAbsent(vault, k -> new ArrayList<>()).add(p.build());
        }

        private static final String GONE_EC2 = "arn:aws:ec2:ap-south-1:111122223333:instance/i-gone";

        @Test
        @DisplayName("points kept forever of a terminated instance are reported, the newest left out as the last copy")
        void orphaned() {
            vault("Default", VaultType.BACKUP_VAULT, false);
            add("Default", point("a", GONE_EC2, "EC2", daysAgo(300)));
            add("Default", point("b", GONE_EC2, "EC2", daysAgo(200)));
            add("Default", point("c", GONE_EC2, "EC2", daysAgo(100)));
            List<WastedResource> out = checks.orphanedBackupRecoveryPoints(account, REGION);
            assertThat(out).singleElement().satisfies(r -> {
                assertUnknown(r, HousekeepingWasteChecks.BACKUP_RECOVERY_POINTS);
                assertThat(r.getResourceId()).isEqualTo(GONE_EC2);
                assertThat(r.getReason()).startsWith("2 recovery points of EC2 instance i-gone, which no longer exists")
                        .contains("from 2026-03-05 to 2026-06-13").contains("newest, from 2026-09-21, is left out");
            });
        }

        @Test
        @DisplayName("a single point, points that expire, young points and a live instance's are not reported")
        void notOrphaned() {
            vault("Default", VaultType.BACKUP_VAULT, false);
            add("Default", point("only", "arn:aws:ec2:ap-south-1:111122223333:instance/i-one", "EC2", daysAgo(300)));
            String expiring = "arn:aws:ec2:ap-south-1:111122223333:instance/i-exp";
            add("Default", point("e1", expiring, "EC2", daysAgo(300))
                    .calculatedLifecycle(CalculatedLifecycle.builder().deleteAt(NOW.plus(5, ChronoUnit.DAYS)).build()));
            add("Default", point("e2", expiring, "EC2", daysAgo(200))
                    .calculatedLifecycle(CalculatedLifecycle.builder().deleteAt(NOW.plus(50, ChronoUnit.DAYS)).build()));
            String young = "arn:aws:ec2:ap-south-1:111122223333:instance/i-young";
            add("Default", point("y1", young, "EC2", daysAgo(20)));
            add("Default", point("y2", young, "EC2", daysAgo(10)));
            instances.put("i-live", InstanceStateName.RUNNING);
            String live = "arn:aws:ec2:ap-south-1:111122223333:instance/i-live";
            add("Default", point("l1", live, "EC2", daysAgo(300)));
            add("Default", point("l2", live, "EC2", daysAgo(200)));
            assertThat(checks.orphanedBackupRecoveryPoints(account, REGION)).isEmpty();
        }

        @Test
        @DisplayName("locked, air-gapped vaults, EBS points and another account's resources are left out")
        void leftOut() {
            vault("locked", VaultType.BACKUP_VAULT, true);
            add("locked", point("a", GONE_EC2, "EC2", daysAgo(300)));
            add("locked", point("b", GONE_EC2, "EC2", daysAgo(200)));
            vault("airgap", VaultType.LOGICALLY_AIR_GAPPED_BACKUP_VAULT, false);
            add("airgap", point("c", GONE_EC2, "EC2", daysAgo(300)));
            add("airgap", point("d", GONE_EC2, "EC2", daysAgo(200)));
            vault("Default", VaultType.BACKUP_VAULT, false);
            String vol = "arn:aws:ec2:ap-south-1:111122223333:volume/vol-1";
            add("Default", point("e", vol, "EBS", daysAgo(300)));
            add("Default", point("f", vol, "EBS", daysAgo(200)));
            String foreign = "arn:aws:ec2:ap-south-1:444455556666:instance/i-theirs";
            add("Default", point("g", foreign, "EC2", daysAgo(300)));
            add("Default", point("h", foreign, "EC2", daysAgo(200)));
            assertThat(checks.orphanedBackupRecoveryPoints(account, REGION)).isEmpty();
            verify(backup, never()).listRecoveryPointsByBackupVault(
                    ListRecoveryPointsByBackupVaultRequest.builder().backupVaultName("locked").build());
        }

        @Test
        @DisplayName("points AWS Backup marks EXPIRED are reported per vault, of any type but EBS")
        void expired() {
            vault("Default", VaultType.BACKUP_VAULT, false);
            instances.put("i-live", InstanceStateName.RUNNING);
            add("Default", point("x1", "arn:aws:ec2:ap-south-1:111122223333:instance/i-live", "EC2", daysAgo(400))
                    .status(RecoveryPointStatus.EXPIRED));
            add("Default", point("x2", "arn:aws:s3:::media-bucket", "S3", daysAgo(400))
                    .status(RecoveryPointStatus.EXPIRED));
            add("Default", point("x3", "arn:aws:ec2:ap-south-1:111122223333:volume/vol-1", "EBS", daysAgo(400))
                    .status(RecoveryPointStatus.EXPIRED)); // an EBS snapshot: the snapshot check's
            assertThat(checks.orphanedBackupRecoveryPoints(account, REGION)).singleElement().satisfies(r -> {
                assertUnknown(r, HousekeepingWasteChecks.BACKUP_RECOVERY_POINTS);
                assertThat(r.getResourceName()).isEqualTo("Default");
                assertThat(r.getReason()).startsWith("2 recovery points are past the retention period")
                        .contains("status EXPIRED");
            });
        }

        @Test
        @DisplayName("a cross-region copy's source is looked up in the source's region")
        void crossRegionCopy() {
            vault("Default", VaultType.BACKUP_VAULT, false);
            String src = "arn:aws:ec2:us-east-1:111122223333:instance/i-gone";
            add("Default", point("a", src, "EC2", daysAgo(300)));
            add("Default", point("b", src, "EC2", daysAgo(200)));
            assertThat(checks.orphanedBackupRecoveryPoints(account, REGION)).hasSize(1);
            verify(aws).getEc2Client(any(), eq("us-east-1"));
        }

        @Test
        @DisplayName("source resources are read from each type's ARN")
        void sources() {
            assertThat(HousekeepingWasteChecks.backedUpResource("RDS", "arn:aws:rds:ap-south-1:111122223333:db:orders",
                    ACCOUNT_ID)).isEqualTo(new HousekeepingWasteChecks.Existence.Ref(
                    HousekeepingWasteChecks.Existence.Kind.RDS_INSTANCE, "ap-south-1", "orders"));
            assertThat(HousekeepingWasteChecks.backedUpResource("Aurora",
                    "arn:aws:rds:ap-south-1:111122223333:cluster:orders-cl", ACCOUNT_ID).kind())
                    .isEqualTo(HousekeepingWasteChecks.Existence.Kind.RDS_CLUSTER);
            assertThat(HousekeepingWasteChecks.backedUpResource("DynamoDB",
                    "arn:aws:dynamodb:ap-south-1:111122223333:table/orders", ACCOUNT_ID).id()).isEqualTo("orders");
            assertThat(HousekeepingWasteChecks.backedUpResource("EFS",
                    "arn:aws:elasticfilesystem:ap-south-1:111122223333:file-system/fs-1", ACCOUNT_ID).id())
                    .isEqualTo("fs-1");
            assertThat(HousekeepingWasteChecks.backedUpResource("S3", "arn:aws:s3:::bucket", ACCOUNT_ID)).isNull();
            assertThat(HousekeepingWasteChecks.backedUpResource("EC2", "not-an-arn", ACCOUNT_ID)).isNull();
        }
    }
}

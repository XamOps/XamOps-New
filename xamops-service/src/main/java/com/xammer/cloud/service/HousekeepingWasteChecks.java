package com.xammer.cloud.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData.WastedResource;
import com.xammer.cloud.service.ManagedServiceWasteChecks.Batch;
import com.xammer.cloud.service.ManagedServiceWasteChecks.MonthlyCost;
import com.xammer.cloud.service.pricing.AwsPriceQueries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.backup.BackupClient;
import software.amazon.awssdk.services.backup.model.BackupVaultListMember;
import software.amazon.awssdk.services.backup.model.RecoveryPointByBackupVault;
import software.amazon.awssdk.services.backup.model.RecoveryPointStatus;
import software.amazon.awssdk.services.backup.model.VaultState;
import software.amazon.awssdk.services.backup.model.VaultType;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudtrail.model.Event;
import software.amazon.awssdk.services.cloudtrail.model.LookupAttribute;
import software.amazon.awssdk.services.cloudtrail.model.LookupAttributeKey;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsResponse;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.AlarmType;
import software.amazon.awssdk.services.cloudwatch.model.Dimension;
import software.amazon.awssdk.services.cloudwatch.model.Metric;
import software.amazon.awssdk.services.cloudwatch.model.MetricAlarm;
import software.amazon.awssdk.services.cloudwatch.model.MetricDataQuery;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.KeyManagerType;
import software.amazon.awssdk.services.kms.model.KeyMetadata;
import software.amazon.awssdk.services.kms.model.KeySpec;
import software.amazon.awssdk.services.kms.model.KeyState;
import software.amazon.awssdk.services.kms.model.KmsInvalidStateException;
import software.amazon.awssdk.services.kms.model.MultiRegionKeyType;
import software.amazon.awssdk.services.rds.RdsClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Bucket;
import software.amazon.awssdk.services.s3.model.ExpirationStatus;
import software.amazon.awssdk.services.s3.model.LifecycleRule;
import software.amazon.awssdk.services.s3.model.LifecycleRuleFilter;
import software.amazon.awssdk.services.s3.model.MultipartUpload;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.DescribeSecretResponse;
import software.amazon.awssdk.services.secretsmanager.model.ReplicationStatusType;
import software.amazon.awssdk.services.secretsmanager.model.SecretListEntry;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.xammer.cloud.service.ManagedServiceWasteChecks.WINDOW_DAYS;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.finding;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.notBlank;
import static com.xammer.cloud.service.ManagedServiceWasteChecks.olderThan;

/**
 * Waste checks for things that cost a little each and pile up unnoticed: Secrets Manager secrets nobody
 * reads, disabled customer managed KMS keys, CloudWatch alarms left watching deleted resources,
 * incomplete S3 multipart uploads, and AWS Backup recovery points kept forever for resources that are
 * gone. {@link OptimizationService} runs them in the waste scan, each in every active region (the S3
 * check once per account, for every bucket in its own region).
 *
 * <p>Evidence is what AWS itself records, never a quiet metric alone:
 * <ul>
 *   <li>a secret's last retrieval date, kept by Secrets Manager for the secret and each replica;</li>
 *   <li>when a key was disabled, read from CloudTrail's 90-day event history ({@code DisableKey},
 *       {@code CancelKeyDeletion}); a key with no such event is judged only when it is older than that
 *       history and the history was read in full;</li>
 *   <li>for an alarm, that every resource it watches no longer exists, that none of its metrics has a
 *       data point in {@value ManagedServiceWasteChecks#WINDOW_DAYS} days, and that neither its state
 *       nor its configuration changed in that time;</li>
 *   <li>an upload's start time and the bucket's lifecycle rules;</li>
 *   <li>a recovery point's lifecycle and whether its source resource still exists.</li>
 * </ul>
 *
 * <p>Cost: every rate is the region's list price from the stored AWS price catalog. Alarm metrics count
 * only once the account is past its ten free standard alarm metrics; Backup storage is incremental and
 * is never priced. All findings are recommendations only: XamOps deletes none of these.
 */
final class HousekeepingWasteChecks {

    private static final Logger logger = LoggerFactory.getLogger(HousekeepingWasteChecks.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    static final String SECRET = "Secrets Manager Secret";
    static final String KMS_KEY = "KMS Key";
    static final String CLOUDWATCH_ALARM = "CloudWatch Alarm";
    static final String S3_MULTIPART_UPLOADS = "S3 Multipart Uploads";
    static final String BACKUP_RECOVERY_POINTS = "Backup Recovery Points";

    /** Every resource type these checks report. */
    static final Set<String> RESOURCE_TYPES = Set.of(SECRET, KMS_KEY, CLOUDWATCH_ALARM, S3_MULTIPART_UPLOADS,
            BACKUP_RECOVERY_POINTS);

    /** AWS Config's own rule for unused secrets ({@code secretsmanager-secret-unused}) defaults to 90 days. */
    static final int SECRET_UNUSED_DAYS = 90;
    static final int KMS_DISABLED_DAYS = 30;
    /** How far back CloudTrail's event history (LookupEvents) reaches. */
    static final int CLOUDTRAIL_HISTORY_DAYS = 90;
    static final int MULTIPART_STALE_DAYS = 7;
    static final int BACKUP_MIN_AGE_DAYS = 30;
    /** Standard-resolution alarm metrics each account gets free every month. */
    static final int FREE_STANDARD_ALARM_METRICS = 10;
    /** KMS bills the first two rotations of a key's material; later ones are free. */
    static final int MAX_BILLED_ROTATIONS = 2;
    /** Uploads sized (one ListParts each) per bucket; past this the bucket's total is not known. */
    static final int MAX_SIZED_UPLOADS_PER_BUCKET = 500;
    static final int MAX_TRAIL_PAGES = 20;
    /** Alarms with a period under a minute are high resolution and billed at that rate. */
    static final int HIGH_RESOLUTION_PERIOD_SECONDS = 60;

    private static final double BYTES_PER_GB = 1024.0 * 1024 * 1024;

    /** Calls that leave a KMS key disabled: disabling it, and cancelling its scheduled deletion. */
    static final List<String> KEY_DISABLING_EVENTS = List.of("DisableKey", "CancelKeyDeletion");

    /** Backup resource types whose source can be looked up. EBS is judged by the EBS snapshot check. */
    static final Set<String> BACKUP_RESOURCE_TYPES = Set.of("EC2", "RDS", "Aurora", "DocumentDB", "Neptune",
            "DynamoDB", "EFS");

    private final AwsClientProvider aws;
    private final PricingService pricing;
    private final Supplier<Instant> clock;

    HousekeepingWasteChecks(AwsClientProvider aws, PricingService pricing) {
        this(aws, pricing, Instant::now);
    }

    HousekeepingWasteChecks(AwsClientProvider aws, PricingService pricing, Supplier<Instant> clock) {
        this.aws = aws;
        this.pricing = pricing;
        this.clock = clock;
    }

    // ── Secrets Manager ─────────────────────────────────────────────────────────────

    /**
     * Secrets not retrieved in {@value #SECRET_UNUSED_DAYS} days, in this region or any replica's, and at
     * least that old. Secrets another service owns (RDS, Redshift, ...) are left out: that service
     * manages them. A replica is judged with its primary, which cannot be deleted while it has replicas;
     * a replica not read on its own is a standby, not waste.
     */
    List<WastedResource> unusedSecrets(CloudAccount account, String region) {
        SecretsManagerClient sm = aws.getSecretsManagerClient(account, region);
        Instant cutoff = clock.get().minus(SECRET_UNUSED_DAYS, ChronoUnit.DAYS);
        List<SecretListEntry> candidates = new ArrayList<>();
        sm.listSecretsPaginator(r -> r.includePlannedDeletion(false)).stream()
                .flatMap(page -> page.secretList().stream()).forEach(s -> {
            if (s.deletedDate() == null && !notBlank(s.owningService()) && primaryHere(s.primaryRegion(), region)
                    && olderThan(s.createdDate(), cutoff) && notReadSince(s.lastAccessedDate(), cutoff)) {
                candidates.add(s);
            }
        });
        if (candidates.isEmpty()) {
            return List.of();
        }
        Map<String, Double> rates = new HashMap<>();
        List<WastedResource> findings = new ArrayList<>();
        for (SecretListEntry s : candidates) {
            DescribeSecretResponse d;
            try {
                d = sm.describeSecret(r -> r.secretId(s.arn()));
            } catch (software.amazon.awssdk.services.secretsmanager.model.ResourceNotFoundException e) {
                continue; // deleted since it was listed
            }
            List<ReplicationStatusType> replicas = d.replicationStatus();
            if (d.deletedDate() != null || notBlank(d.owningService()) || !notReadSince(d.lastAccessedDate(), cutoff)
                    || replicas.stream().anyMatch(rep -> !notReadSince(rep.lastAccessedDate(), cutoff))) {
                continue;
            }
            MonthlyCost cost = new MonthlyCost().monthly(secretRate(rates, region), 1);
            for (ReplicationStatusType rep : replicas) {
                if (notBlank(rep.region())) {
                    cost.monthly(secretRate(rates, rep.region()), 1);
                } else {
                    cost.unpriced();
                }
            }
            findings.add(finding(s.arn(), s.name(), SECRET, region, cost, secretReason(d, replicas)));
        }
        return findings;
    }

    private double secretRate(Map<String, Double> rates, String region) {
        return rates.computeIfAbsent(region, r -> pricing.getListRate(AwsPriceQueries.secretsManagerSecret(r), SECRET));
    }

    static boolean primaryHere(String primaryRegion, String region) {
        return !notBlank(primaryRegion) || primaryRegion.equals(region);
    }

    /**
     * Whether a secret was last read before {@code cutoff}. Secrets Manager truncates the date to
     * midnight, so the day it names must have ended by then; null means never read.
     */
    static boolean notReadSince(Instant lastAccessed, Instant cutoff) {
        return lastAccessed == null || !lastAccessed.plus(1, ChronoUnit.DAYS).isAfter(cutoff);
    }

    private static String secretReason(DescribeSecretResponse d, List<ReplicationStatusType> replicas) {
        StringBuilder sb = new StringBuilder(d.lastAccessedDate() == null
                ? "Never retrieved since it was created on " + day(d.createdDate())
                : "Not retrieved in more than " + SECRET_UNUSED_DAYS + " days (last on " + day(d.lastAccessedDate()) + ")");
        if (!replicas.isEmpty()) {
            sb.append("; its ").append(replicas.size()).append(replicas.size() == 1 ? " replica (" : " replicas (")
                    .append(replicas.stream().map(ReplicationStatusType::region).collect(Collectors.joining(", ")))
                    .append(replicas.size() == 1 ? ") was not retrieved either and is billed too"
                            : ") were not retrieved either and are billed too");
        }
        return sb.append(". Secrets Manager bills each secret every month whether or not it is read. Confirm nothing "
                + "reads it only at start-up or on a rare schedule (an ECS task reads its secrets when it starts); "
                + "deletion can be scheduled with a recovery window of 7 to 30 days").toString();
    }

    // ── KMS ──────────────────────────────────────────────────────────────────────────

    /**
     * Customer managed keys disabled for at least {@value #KMS_DISABLED_DAYS} days. KMS bills a disabled
     * key every month; only keys pending deletion are free. A multi-Region primary that still has replicas
     * is left out: it cannot be deleted until they are, and they still work while it is disabled.
     */
    List<WastedResource> disabledKmsKeys(CloudAccount account, String region) {
        KmsClient kms = aws.getKmsClient(account, region);
        Instant now = clock.get();
        Instant cutoff = now.minus(KMS_DISABLED_DAYS, ChronoUnit.DAYS);
        Instant historyStart = now.minus(CLOUDTRAIL_HISTORY_DAYS, ChronoUnit.DAYS);
        List<KeyMetadata> candidates = new ArrayList<>();
        kms.listKeysPaginator(r -> { }).keys().forEach(k -> {
            KeyMetadata m;
            try {
                m = kms.describeKey(r -> r.keyId(k.keyId())).keyMetadata();
            } catch (software.amazon.awssdk.services.kms.model.NotFoundException e) {
                return; // deleted since it was listed
            }
            if (m != null && m.keyManager() == KeyManagerType.CUSTOMER && m.keyState() == KeyState.DISABLED
                    && olderThan(m.creationDate(), cutoff) && !primaryWithReplicas(m)) {
                candidates.add(m);
            }
        });
        if (candidates.isEmpty()) {
            return List.of();
        }
        DisableHistory history = disableHistory(aws.getCloudTrailClient(account, region), historyStart, now);
        Map<String, String> aliases = aliases(kms);
        double rate = pricing.getListRate(AwsPriceQueries.kmsKey(region), KMS_KEY);
        List<WastedResource> findings = new ArrayList<>();
        for (KeyMetadata m : candidates) {
            Instant since = history.latest().get(m.keyId());
            if (since != null ? since.isAfter(cutoff)
                    : !history.complete() || !olderThan(m.creationDate(), historyStart)) {
                continue; // disabled recently, or when cannot be shown
            }
            Integer rotations = billedRotations(kms, m);
            MonthlyCost cost = new MonthlyCost().monthly(rate, 1);
            if (rotations == null) {
                cost.unpriced();
            } else {
                cost.monthly(rate, rotations);
            }
            String name = aliases.getOrDefault(m.keyId(), notBlank(m.description()) ? m.description() : m.keyId());
            findings.add(finding(m.keyId(), name, KMS_KEY, region, cost, kmsReason(since, rotations)));
        }
        return findings;
    }

    static boolean primaryWithReplicas(KeyMetadata m) {
        var config = m.multiRegionConfiguration();
        return Boolean.TRUE.equals(m.multiRegion()) && config != null
                && config.multiRegionKeyType() == MultiRegionKeyType.PRIMARY && !config.replicaKeys().isEmpty();
    }

    /**
     * When each key was last left disabled, from CloudTrail's event history. {@code complete} is false
     * when the history could not be read to its end, or an event could not be tied to a key: then a key
     * with no event cannot be shown to have been disabled before the history starts.
     */
    record DisableHistory(Map<String, Instant> latest, boolean complete) { }

    static DisableHistory disableHistory(CloudTrailClient trail, Instant start, Instant end) {
        Map<String, Instant> latest = new HashMap<>();
        boolean complete = true;
        for (String name : KEY_DISABLING_EVENTS) {
            LookupAttribute attribute = LookupAttribute.builder().attributeKey(LookupAttributeKey.EVENT_NAME)
                    .attributeValue(name).build();
            String token = null;
            int pages = 0;
            do {
                String t = token;
                LookupEventsResponse page = trail.lookupEvents(r -> r.startTime(start).endTime(end).maxResults(50)
                        .lookupAttributes(attribute).nextToken(t));
                for (Event e : page.events()) {
                    JsonNode json = parse(e.cloudTrailEvent());
                    String source = notBlank(e.eventSource()) ? e.eventSource()
                            : json == null ? "" : json.path("eventSource").asText("");
                    if (!"kms.amazonaws.com".equals(source)) {
                        continue;
                    }
                    if (json != null && notBlank(json.path("errorCode").asText(""))) {
                        continue; // the call failed, so the key's state did not change
                    }
                    String keyId = keyIdOf(e, json);
                    if (keyId == null || e.eventTime() == null) {
                        complete = false;
                        continue;
                    }
                    latest.merge(keyId, e.eventTime(), (a, b) -> a.isAfter(b) ? a : b);
                }
                token = page.nextToken();
            } while (notBlank(token) && ++pages < MAX_TRAIL_PAGES);
            if (notBlank(token)) {
                complete = false;
            }
        }
        return new DisableHistory(latest, complete);
    }

    /** The key an event acted on: its resources first, then the request's key id (DisableKey takes no alias). */
    static String keyIdOf(Event e, JsonNode json) {
        for (var r : e.resources()) {
            String id = keyIdFromArnOrId(r.resourceName());
            if (id != null) {
                return id;
            }
        }
        if (json != null) {
            for (JsonNode r : json.path("resources")) {
                String id = keyIdFromArnOrId(r.path("ARN").asText(null));
                if (id != null) {
                    return id;
                }
            }
            return keyIdFromArnOrId(json.path("requestParameters").path("keyId").asText(null));
        }
        return null;
    }

    static String keyIdFromArnOrId(String value) {
        if (!notBlank(value)) {
            return null;
        }
        String v = value.trim();
        int key = v.indexOf(":key/");
        if (key >= 0) {
            return v.substring(key + ":key/".length());
        }
        return v.startsWith("arn:") || v.startsWith("alias/") ? null : v;
    }

    private static JsonNode parse(String json) {
        if (!notBlank(json)) {
            return null;
        }
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Rotated key materials KMS bills for (at most {@value #MAX_BILLED_ROTATIONS}), or null when they could
     * not be read. Only symmetric encryption keys rotate.
     */
    static Integer billedRotations(KmsClient kms, KeyMetadata m) {
        if (m.keySpec() != KeySpec.SYMMETRIC_DEFAULT) {
            return 0;
        }
        try {
            int n = 0;
            for (var ignored : kms.listKeyRotationsPaginator(r -> r.keyId(m.keyId())).rotations()) {
                if (++n >= MAX_BILLED_ROTATIONS) {
                    break;
                }
            }
            return n;
        } catch (software.amazon.awssdk.services.kms.model.UnsupportedOperationException e) {
            return 0; // keys in custom key stores do not rotate
        } catch (KmsInvalidStateException e) {
            return null;
        }
    }

    private static Map<String, String> aliases(KmsClient kms) {
        Map<String, String> out = new TreeMap<>();
        try {
            kms.listAliasesPaginator(r -> { }).aliases().forEach(a -> {
                if (notBlank(a.targetKeyId()) && notBlank(a.aliasName())) {
                    out.merge(a.targetKeyId(), a.aliasName(), (x, y) -> x.compareTo(y) <= 0 ? x : y);
                }
            });
        } catch (software.amazon.awssdk.services.kms.model.KmsException e) {
            logger.debug("KMS aliases unreadable, keys are named by id: {}", e.getMessage());
        }
        return out;
    }

    private static String kmsReason(Instant since, Integer rotations) {
        StringBuilder sb = new StringBuilder(since == null
                ? "Disabled for more than " + CLOUDTRAIL_HISTORY_DAYS + " days (before CloudTrail's event history starts)"
                : "Disabled since " + day(since));
        sb.append(". KMS bills a customer managed key every month while it is disabled");
        if (rotations == null) {
            sb.append("; its rotated key material could not be read, so the cost is not shown");
        } else if (rotations > 0) {
            sb.append(", and ").append(rotations == 1 ? "its rotated key material" : "its first two rotated key materials")
                    .append(" too");
        }
        return sb.append(". Before scheduling deletion, confirm no data encrypted under it is still needed: once the key "
                + "is deleted that data can never be decrypted. Deletion waits 7 to 30 days and can be cancelled "
                + "until then").toString();
    }

    // ── CloudWatch alarms ────────────────────────────────────────────────────────────

    /**
     * Metric alarms whose every watched resource no longer exists. An alarm qualifies only when each metric
     * it reads names a resource by a dimension this check can look up, none of those metrics has a data
     * point in {@value ManagedServiceWasteChecks#WINDOW_DAYS} days, and the alarm's state and configuration
     * have not changed in that time. Silence alone proves nothing: many metrics (load balancer errors, SQS
     * messages) are published only when something happens. Target-tracking alarms belong to their scaling
     * policy and are left out, as are composite, Metrics Insights, PromQL and cross-account alarms.
     */
    List<WastedResource> orphanedAlarms(CloudAccount account, String region) {
        CloudWatchClient cw = aws.getCloudWatchClient(account, region);
        Instant end = clock.get();
        Instant start = end.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        List<AlarmView> candidates = new ArrayList<>();
        int standardInRegion = 0;
        for (MetricAlarm a : cw.describeAlarmsPaginator(r -> r.alarmTypes(AlarmType.METRIC_ALARM)).metricAlarms()) {
            AlarmView v = AlarmView.of(a, region);
            if (v == null) {
                continue;
            }
            standardInRegion += v.standardMetrics();
            if (v.watched() != null && unchangedSince(a, start) && notBlank(a.alarmName())
                    && !a.alarmName().startsWith("TargetTracking-")) {
                candidates.add(v);
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        Batch batch = new Batch();
        List<List<String>> series = new ArrayList<>();
        for (AlarmView v : candidates) {
            series.add(v.metrics().stream().map(m -> batch.add(m, "SampleCount")).collect(Collectors.toList()));
        }
        Map<String, List<Double>> data = batch.run(cw, start, end);
        List<AlarmView> silent = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            if (series.get(i).stream().allMatch(id -> data.getOrDefault(id, List.of()).isEmpty())) {
                silent.add(candidates.get(i));
            }
        }
        if (silent.isEmpty()) {
            return List.of();
        }
        Existence existence = new Existence(aws, account);
        existence.resolve(silent.stream().flatMap(v -> v.watched().stream()).collect(Collectors.toList()));
        List<AlarmView> orphaned = silent.stream().filter(v -> v.watched().stream().allMatch(existence::gone))
                .collect(Collectors.toList());
        if (orphaned.isEmpty()) {
            return List.of();
        }
        int flaggedStandard = orphaned.stream().mapToInt(AlarmView::standardMetrics).sum();
        // The free metrics are the account's, across regions: deleting these saves their full price only when
        // the alarms left here alone keep the account past them.
        boolean standardBilled = standardInRegion - flaggedStandard >= FREE_STANDARD_ALARM_METRICS;
        double standardRate = pricing.getListRate(AwsPriceQueries.cloudWatchAlarmMetric(region, false), CLOUDWATCH_ALARM);
        double highRate = pricing.getListRate(AwsPriceQueries.cloudWatchAlarmMetric(region, true), CLOUDWATCH_ALARM);
        List<WastedResource> findings = new ArrayList<>();
        for (AlarmView v : orphaned) {
            MetricAlarm a = v.alarm();
            String reason = alarmReason(v);
            if (v.standardMetrics() > 0 && !standardBilled) {
                findings.add(WastedResource.withUnknownSavings(a.alarmArn(), a.alarmName(), CLOUDWATCH_ALARM, region,
                        reason + ". Each account's first " + FREE_STANDARD_ALARM_METRICS + " standard alarm metrics are "
                                + "free and this region has fewer than " + FREE_STANDARD_ALARM_METRICS
                                + " others, so deleting it may save nothing").advisory());
                continue;
            }
            MonthlyCost cost = new MonthlyCost().monthly(standardRate, v.standardMetrics())
                    .monthly(highRate, v.highResolutionMetrics());
            findings.add(finding(a.alarmArn(), a.alarmName(), CLOUDWATCH_ALARM, region, cost, reason));
        }
        return findings;
    }

    static boolean unchangedSince(MetricAlarm a, Instant start) {
        Instant transitioned = a.stateTransitionedTimestamp() != null ? a.stateTransitionedTimestamp()
                : a.stateUpdatedTimestamp();
        return olderThan(transitioned, start) && olderThan(a.alarmConfigurationUpdatedTimestamp(), start);
    }

    /**
     * One metric alarm as billed and as checked: the metrics it reads, how many alarm metrics it is billed
     * for at each resolution (an anomaly detection band adds two), and the resources it watches, or null
     * when any metric names none this check can look up.
     */
    record AlarmView(MetricAlarm alarm, List<Metric> metrics, int standardMetrics, int highResolutionMetrics,
                     List<Existence.Ref> watched) {

        /** Null for alarms read some other way: PromQL, Metrics Insights, or another account's metrics. */
        static AlarmView of(MetricAlarm a, String region) {
            if (a.evaluationCriteria() != null) {
                return null;
            }
            List<Metric> metrics = new ArrayList<>();
            List<Integer> periods = new ArrayList<>();
            boolean band = false;
            if (a.hasMetrics() && !a.metrics().isEmpty()) {
                for (MetricDataQuery q : a.metrics()) {
                    if (notBlank(q.accountId())) {
                        return null;
                    }
                    if (q.metricStat() != null && q.metricStat().metric() != null) {
                        metrics.add(q.metricStat().metric());
                        periods.add(q.metricStat().period());
                    } else if (notBlank(q.expression())) {
                        String e = q.expression().toUpperCase(Locale.ROOT);
                        if (e.contains("SELECT")) {
                            return null;
                        }
                        band |= e.contains("ANOMALY_DETECTION_BAND");
                    }
                }
            } else if (notBlank(a.namespace()) && notBlank(a.metricName())) {
                metrics.add(Metric.builder().namespace(a.namespace()).metricName(a.metricName())
                        .dimensions(a.dimensions()).build());
                periods.add(a.period());
            }
            if (metrics.isEmpty()) {
                return null;
            }
            int standard = 0;
            int high = 0;
            for (Integer p : periods) {
                if (p != null && p < HIGH_RESOLUTION_PERIOD_SECONDS) {
                    high++;
                } else {
                    standard++;
                }
            }
            if (band) {
                if (high > 0) {
                    high += 2;
                } else {
                    standard += 2;
                }
            }
            List<Existence.Ref> watched = new ArrayList<>();
            for (Metric m : metrics) {
                Existence.Ref ref = watchedResource(m, region);
                if (ref == null) {
                    watched = null;
                    break;
                }
                watched.add(ref);
            }
            return new AlarmView(a, List.copyOf(metrics), standard, high, watched);
        }
    }

    private static final java.util.regex.Pattern EDGE_FUNCTION =
            java.util.regex.Pattern.compile("^[a-z]{2}(-gov)?-[a-z]+-\\d+\\.");

    /** The resource a metric is about, for the namespaces and dimensions this check can look up. */
    static Existence.Ref watchedResource(Metric m, String region) {
        Map<String, String> d = new HashMap<>();
        for (Dimension dim : m.dimensions()) {
            d.put(dim.name(), dim.value());
        }
        String ns = m.namespace() == null ? "" : m.namespace();
        return switch (ns) {
            // EC2 metrics are per instance or summed over an Auto Scaling group's instances.
            case "AWS/EC2" -> d.containsKey("InstanceId")
                    ? Existence.Ref.of(Existence.Kind.EC2_INSTANCE, region, d.get("InstanceId"))
                    : Existence.Ref.of(Existence.Kind.AUTO_SCALING_GROUP, region, d.get("AutoScalingGroupName"));
            case "AWS/AutoScaling" ->
                    Existence.Ref.of(Existence.Kind.AUTO_SCALING_GROUP, region, d.get("AutoScalingGroupName"));
            case "AWS/EBS" -> Existence.Ref.of(Existence.Kind.EBS_VOLUME, region, d.get("VolumeId"));
            case "AWS/RDS" -> d.containsKey("DBInstanceIdentifier")
                    ? Existence.Ref.of(Existence.Kind.RDS_INSTANCE, region, d.get("DBInstanceIdentifier"))
                    : Existence.Ref.of(Existence.Kind.RDS_CLUSTER, region, d.get("DBClusterIdentifier"));
            // Lambda@Edge reports "us-east-1.name" where it ran: no function of that name exists in this region.
            case "AWS/Lambda" -> EDGE_FUNCTION.matcher(d.getOrDefault("FunctionName", "")).find() ? null
                    : Existence.Ref.of(Existence.Kind.LAMBDA_FUNCTION, region, d.get("FunctionName"));
            case "AWS/SQS" -> Existence.Ref.of(Existence.Kind.SQS_QUEUE, region, d.get("QueueName"));
            case "AWS/DynamoDB" -> Existence.Ref.of(Existence.Kind.DYNAMODB_TABLE, region, d.get("TableName"));
            case "AWS/ApplicationELB", "AWS/NetworkELB" ->
                    Existence.Ref.of(Existence.Kind.LOAD_BALANCER, region, d.get("LoadBalancer"));
            case "AWS/ELB" -> Existence.Ref.of(Existence.Kind.CLASSIC_LOAD_BALANCER, region, d.get("LoadBalancerName"));
            case "AWS/NATGateway" -> Existence.Ref.of(Existence.Kind.NAT_GATEWAY, region, d.get("NatGatewayId"));
            default -> null;
        };
    }

    private static String alarmReason(AlarmView v) {
        List<String> gone = v.watched().stream().distinct().map(Existence.Ref::describe).collect(Collectors.toList());
        Instant transitioned = v.alarm().stateTransitionedTimestamp() != null ? v.alarm().stateTransitionedTimestamp()
                : v.alarm().stateUpdatedTimestamp();
        return "Watches " + String.join(", ", gone) + (gone.size() == 1 ? ", which no longer exists" : ", which no longer exist")
                + ": no data in " + WINDOW_DAYS + " days, and the alarm has not changed state since " + day(transitioned)
                + ". CloudWatch bills each alarm metric every month while the alarm exists";
    }

    // ── S3 incomplete multipart uploads ─────────────────────────────────────────────

    /**
     * Buckets holding multipart uploads started more than {@value #MULTIPART_STALE_DAYS} days ago that no
     * lifecycle rule aborts. S3 bills an incomplete upload's parts as storage until it is completed or
     * aborted, and lists them in no object listing. Once per account; each bucket is read in its region.
     */
    List<WastedResource> staleMultipartUploads(CloudAccount account) {
        S3Client s3 = aws.getS3Client(account, "us-east-1");
        Instant cutoff = clock.get().minus(MULTIPART_STALE_DAYS, ChronoUnit.DAYS);
        List<WastedResource> findings = new ArrayList<>();
        int denied = 0;
        // A ListBuckets request with a parameter returns each bucket's region.
        for (Bucket b : s3.listBucketsPaginator(r -> r.maxBuckets(1000)).buckets()) {
            try {
                String region = notBlank(b.bucketRegion()) ? b.bucketRegion()
                        : OptimizationService.bucketRegionOf(
                                s3.getBucketLocation(r -> r.bucket(b.name())).locationConstraintAsString());
                WastedResource f = staleUploadsIn(aws.getS3Client(account, region), b.name(), region, cutoff);
                if (f != null) {
                    findings.add(f);
                }
            } catch (S3Exception e) {
                if (e.statusCode() != 403) {
                    throw e;
                }
                denied++; // a bucket policy that refuses the role: this bucket cannot be judged
            }
        }
        if (denied > 0) {
            logger.info("S3 multipart scan: {} bucket(s) of account {} refused access and were skipped", denied,
                    account.getAwsAccountId());
        }
        return findings;
    }

    WastedResource staleUploadsIn(S3Client s3, String bucket, String region, Instant cutoff) {
        List<MultipartUpload> stale = new ArrayList<>();
        for (MultipartUpload u : s3.listMultipartUploadsPaginator(r -> r.bucket(bucket)).uploads()) {
            if (olderThan(u.initiated(), cutoff)) {
                stale.add(u);
            }
        }
        if (stale.isEmpty()) {
            return null;
        }
        List<LifecycleRule> rules = lifecycleRules(s3, bucket);
        stale.removeIf(u -> abortRuleCovers(rules, u.key()));
        if (stale.isEmpty()) {
            return null;
        }
        stale.sort(Comparator.comparing(MultipartUpload::initiated));
        Map<String, Long> bytesByClass = new TreeMap<>();
        int sized = 0;
        int vanished = 0;
        boolean truncated = false;
        for (MultipartUpload u : stale) {
            if (sized >= MAX_SIZED_UPLOADS_PER_BUCKET) {
                truncated = true;
                break;
            }
            long bytes = 0;
            try {
                for (Part p : s3.listPartsPaginator(r -> r.bucket(bucket).key(u.key()).uploadId(u.uploadId())).parts()) {
                    bytes += p.size() == null ? 0 : p.size();
                }
            } catch (NoSuchUploadException e) {
                vanished++; // completed or aborted since it was listed
                continue;
            }
            sized++;
            String storageClass = notBlank(u.storageClassAsString()) ? u.storageClassAsString() : "STANDARD";
            bytesByClass.merge(storageClass, bytes, Long::sum);
        }
        int count = stale.size() - vanished;
        long totalBytes = bytesByClass.values().stream().mapToLong(Long::longValue).sum();
        if (count <= 0 || (totalBytes == 0 && !truncated)) {
            return null; // uploads with no parts hold nothing billable
        }
        Instant oldest = stale.get(0).initiated();
        String held = truncated ? "; the oldest " + MAX_SIZED_UPLOADS_PER_BUCKET + " hold " + gb(totalBytes)
                : " hold " + gb(totalBytes);
        String reason = count + (count == 1 ? " incomplete multipart upload" : " incomplete multipart uploads")
                + " started more than " + MULTIPART_STALE_DAYS + " days ago (the first on " + day(oldest) + ")" + held
                + ", billed as storage until completed or aborted, and no lifecycle rule aborts them. Add a lifecycle "
                + "rule that aborts incomplete multipart uploads (after " + MULTIPART_STALE_DAYS + " days, say), or "
                + "abort these; an upload still in progress would have to start again";
        if (truncated) {
            return WastedResource.withUnknownSavings(bucket, bucket, S3_MULTIPART_UPLOADS, region,
                    reason + ". Only the oldest " + MAX_SIZED_UPLOADS_PER_BUCKET + " were sized, so the saving is not "
                            + "known").advisory();
        }
        List<String> unpricedClasses = bytesByClass.entrySet().stream()
                .filter(e -> e.getValue() > 0 && s3StorageClassName(e.getKey()) == null)
                .map(Map.Entry::getKey).collect(Collectors.toList());
        if (!unpricedClasses.isEmpty()) {
            return WastedResource.withUnknownSavings(bucket, bucket, S3_MULTIPART_UPLOADS, region,
                    reason + ". Uploads to " + String.join(", ", unpricedClasses) + " are not priced, so the saving is "
                            + "not known").advisory();
        }
        MonthlyCost cost = new MonthlyCost();
        bytesByClass.forEach((storageClass, bytes) -> cost.monthly(
                pricing.getS3StorageClassGbMonthPrice(region, s3StorageClassName(storageClass)), bytes / BYTES_PER_GB));
        return finding(bucket, bucket, S3_MULTIPART_UPLOADS, region, cost, reason);
    }

    /** The name {@link PricingService#getS3StorageClassGbMonthPrice} prices a storage class under, or null. */
    static String s3StorageClassName(String storageClass) {
        return switch (storageClass) {
            case "STANDARD" -> "Standard";
            case "STANDARD_IA" -> "Standard-IA";
            default -> null;
        };
    }

    private static List<LifecycleRule> lifecycleRules(S3Client s3, String bucket) {
        try {
            return s3.getBucketLifecycleConfiguration(r -> r.bucket(bucket)).rules();
        } catch (S3Exception e) {
            if (e.awsErrorDetails() != null && "NoSuchLifecycleConfiguration".equals(e.awsErrorDetails().errorCode())) {
                return List.of();
            }
            throw e;
        }
    }

    /**
     * Whether an enabled rule aborts incomplete uploads of this key. A rule's prefix is read from its filter
     * (alone or in an And), or its legacy prefix; a rule with no prefix covers the bucket. Size or tag
     * conditions are not judged: such a rule is taken to cover the key, so nothing it may clean up is flagged.
     */
    static boolean abortRuleCovers(List<LifecycleRule> rules, String key) {
        for (LifecycleRule rule : rules) {
            if (rule.status() != ExpirationStatus.ENABLED || rule.abortIncompleteMultipartUpload() == null
                    || rule.abortIncompleteMultipartUpload().daysAfterInitiation() == null) {
                continue;
            }
            LifecycleRuleFilter f = rule.filter();
            String prefix = f == null ? rule.prefix()
                    : f.prefix() != null ? f.prefix()
                    : f.and() != null ? f.and().prefix()
                    : rule.prefix();
            if (prefix == null || (key != null && key.startsWith(prefix))) {
                return true;
            }
        }
        return false;
    }

    // ── AWS Backup ──────────────────────────────────────────────────────────────────

    /**
     * Two kinds of recovery point AWS Backup keeps billing for:
     * <ul>
     *   <li>points with no expiry date, at least {@value #BACKUP_MIN_AGE_DAYS} days old, of a resource that no
     *       longer exists. The newest is left out of each group: it may be the last copy of that data, as the
     *       EBS and RDS snapshot checks also keep. A resource with only one such point is not reported.</li>
     *   <li>points AWS Backup marks {@code EXPIRED}: past their retention, but it could not delete them. Any
     *       resource type but EBS.</li>
     * </ul>
     * Locked, logically air-gapped and restore-access vaults are left out, as are composite points and
     * points of other accounts' resources. EBS points are EBS snapshots, which the snapshot check judges.
     */
    List<WastedResource> orphanedBackupRecoveryPoints(CloudAccount account, String region) {
        BackupClient backup = aws.getBackupClient(account, region);
        Instant cutoff = clock.get().minus(BACKUP_MIN_AGE_DAYS, ChronoUnit.DAYS);
        String self = account.getAwsAccountId();
        Map<String, List<RecoveryPointByBackupVault>> keptForever = new LinkedHashMap<>();
        Map<String, Existence.Ref> sources = new HashMap<>();
        Map<String, List<RecoveryPointByBackupVault>> expired = new LinkedHashMap<>();
        Map<String, String> vaultNames = new HashMap<>();
        for (BackupVaultListMember v : backup.listBackupVaultsPaginator(r -> { }).backupVaultList()) {
            if (!ordinaryVault(v)) {
                continue;
            }
            vaultNames.put(v.backupVaultArn(), v.backupVaultName());
            for (RecoveryPointByBackupVault p : backup.listRecoveryPointsByBackupVaultPaginator(
                    r -> r.backupVaultName(v.backupVaultName())).recoveryPoints()) {
                if (Boolean.TRUE.equals(p.isParent()) || notBlank(p.parentRecoveryPointArn())
                        || "EBS".equals(p.resourceType())) {
                    continue;
                }
                if (p.status() == RecoveryPointStatus.EXPIRED) {
                    expired.computeIfAbsent(v.backupVaultArn(), k -> new ArrayList<>()).add(p);
                    continue;
                }
                if (!BACKUP_RESOURCE_TYPES.contains(p.resourceType()) || p.status() != RecoveryPointStatus.COMPLETED
                        || !olderThan(p.creationDate(), cutoff) || hasExpiry(p)) {
                    continue;
                }
                Existence.Ref source = backedUpResource(p.resourceType(), p.resourceArn(), self);
                if (source != null) {
                    keptForever.computeIfAbsent(p.resourceArn(), k -> new ArrayList<>()).add(p);
                    sources.put(p.resourceArn(), source);
                }
            }
        }
        List<WastedResource> findings = new ArrayList<>();
        if (!keptForever.isEmpty()) {
            Existence existence = new Existence(aws, account);
            existence.resolve(sources.values());
            for (Map.Entry<String, List<RecoveryPointByBackupVault>> e : keptForever.entrySet()) {
                Existence.Ref source = sources.get(e.getKey());
                List<RecoveryPointByBackupVault> points = new ArrayList<>(e.getValue());
                if (points.size() < 2 || !existence.gone(source)) {
                    continue;
                }
                points.sort(Comparator.comparing(RecoveryPointByBackupVault::creationDate).reversed());
                RecoveryPointByBackupVault newest = points.get(0);
                List<RecoveryPointByBackupVault> older = points.subList(1, points.size());
                String name = notBlank(newest.resourceName()) ? newest.resourceName() : source.id();
                findings.add(WastedResource.withUnknownSavings(e.getKey(), name, BACKUP_RECOVERY_POINTS, region,
                        backupReason(source, older, newest)).advisory());
            }
        }
        for (Map.Entry<String, List<RecoveryPointByBackupVault>> e : expired.entrySet()) {
            int n = e.getValue().size();
            findings.add(WastedResource.withUnknownSavings(e.getKey(), vaultNames.getOrDefault(e.getKey(), e.getKey()),
                    BACKUP_RECOVERY_POINTS, region, n + (n == 1 ? " recovery point is" : " recovery points are")
                            + " past the retention period but still kept (status EXPIRED): AWS Backup lacks permission or "
                            + "was otherwise unable to delete " + (n == 1 ? "it" : "them") + ", and "
                            + (n == 1 ? "it is" : "they are") + " billed until deleted. Delete "
                            + (n == 1 ? "it" : "them") + ", and check the vault's access policy and the backup role. "
                            + "Backup storage is incremental, so the saving cannot be measured").advisory());
        }
        return findings;
    }

    static boolean ordinaryVault(BackupVaultListMember v) {
        return (v.vaultType() == null || v.vaultType() == VaultType.BACKUP_VAULT) && !Boolean.TRUE.equals(v.locked())
                && (v.vaultState() == null || v.vaultState() == VaultState.AVAILABLE);
    }

    static boolean hasExpiry(RecoveryPointByBackupVault p) {
        return (p.calculatedLifecycle() != null && p.calculatedLifecycle().deleteAt() != null)
                || (p.lifecycle() != null && p.lifecycle().deleteAfterDays() != null);
    }

    /**
     * The resource a recovery point was taken of, from its ARN, when it is in this account and of a type
     * whose existence can be looked up; otherwise null. The region is the resource's, which for a
     * cross-region copy is not the vault's.
     */
    static Existence.Ref backedUpResource(String resourceType, String arn, String self) {
        if (!notBlank(arn) || !notBlank(self)) {
            return null;
        }
        String[] p = arn.split(":", 6);
        if (p.length < 6 || !"arn".equals(p[0]) || !self.equals(p[4]) || !notBlank(p[3])) {
            return null;
        }
        String region = p[3];
        String resource = p[5];
        return switch (resourceType) {
            case "EC2" -> resource.startsWith("instance/")
                    ? Existence.Ref.of(Existence.Kind.EC2_INSTANCE, region, resource.substring("instance/".length())) : null;
            case "RDS" -> resource.startsWith("db:")
                    ? Existence.Ref.of(Existence.Kind.RDS_INSTANCE, region, resource.substring("db:".length())) : null;
            case "Aurora", "DocumentDB", "Neptune" -> resource.startsWith("cluster:")
                    ? Existence.Ref.of(Existence.Kind.RDS_CLUSTER, region, resource.substring("cluster:".length())) : null;
            case "DynamoDB" -> resource.startsWith("table/")
                    ? Existence.Ref.of(Existence.Kind.DYNAMODB_TABLE, region, resource.substring("table/".length())) : null;
            case "EFS" -> resource.startsWith("file-system/")
                    ? Existence.Ref.of(Existence.Kind.EFS_FILE_SYSTEM, region, resource.substring("file-system/".length()))
                    : null;
            default -> null;
        };
    }

    private static String backupReason(Existence.Ref source, List<RecoveryPointByBackupVault> older,
                                       RecoveryPointByBackupVault newest) {
        int n = older.size();
        Instant first = older.get(n - 1).creationDate();
        Instant last = older.get(0).creationDate();
        String span = n == 1 ? "from " + day(first) : "from " + day(first) + " to " + day(last);
        return n + (n == 1 ? " recovery point" : " recovery points") + " of " + source.describe()
                + ", which no longer exists, " + (n == 1 ? "is" : "are") + " kept with no expiry date (" + span
                + "). The newest, from " + day(newest.creationDate()) + ", is left out: it may be the last copy of that "
                + "data. Delete the older ones if they are not needed, or give them a retention period. Backup storage "
                + "is incremental, so the saving cannot be measured";
    }

    // ── shared ──────────────────────────────────────────────────────────────────────

    static String day(Instant t) {
        return t == null ? "an unknown date" : LocalDate.ofInstant(t, ZoneOffset.UTC).toString();
    }

    /** A size in binary units, as S3 bills it: GB from a tenth of one, else MB, else KB. */
    static String gb(long bytes) {
        double gb = bytes / BYTES_PER_GB;
        if (gb >= 0.1) {
            return String.format(Locale.ROOT, "%.1f GB", gb);
        }
        double mb = bytes / (1024.0 * 1024);
        return mb >= 0.1 ? String.format(Locale.ROOT, "%.1f MB", mb)
                : String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
    }

    /**
     * Whether resources still exist, looked up once each. A resource is gone only when AWS says so: not
     * found, or terminated or deleted. A call that fails another way throws, so the check is recorded as
     * failed rather than read as "gone".
     */
    static final class Existence {

        enum Kind {
            EC2_INSTANCE("EC2 instance"), EBS_VOLUME("EBS volume"), RDS_INSTANCE("RDS instance"),
            RDS_CLUSTER("DB cluster"), LAMBDA_FUNCTION("Lambda function"), SQS_QUEUE("SQS queue"),
            DYNAMODB_TABLE("DynamoDB table"), LOAD_BALANCER("load balancer"),
            CLASSIC_LOAD_BALANCER("Classic Load Balancer"), NAT_GATEWAY("NAT gateway"),
            AUTO_SCALING_GROUP("Auto Scaling group"), EFS_FILE_SYSTEM("EFS file system");

            final String label;

            Kind(String label) {
                this.label = label;
            }
        }

        record Ref(Kind kind, String region, String id) {
            static Ref of(Kind kind, String region, String id) {
                return notBlank(id) && notBlank(region) ? new Ref(kind, region, id.trim()) : null;
            }

            String describe() {
                return kind.label + " " + id;
            }
        }

        private static final int FILTER_CHUNK = 50;

        private final AwsClientProvider aws;
        private final CloudAccount account;
        private final Map<Ref, Boolean> gone = new HashMap<>();

        Existence(AwsClientProvider aws, CloudAccount account) {
            this.aws = aws;
            this.account = account;
        }

        boolean gone(Ref ref) {
            Boolean g = gone.get(ref);
            if (g == null) {
                resolve(List.of(ref));
                g = gone.get(ref);
            }
            return Boolean.TRUE.equals(g);
        }

        void resolve(Collection<Ref> refs) {
            Map<Kind, Map<String, Set<String>>> todo = new LinkedHashMap<>();
            for (Ref r : refs) {
                if (r != null && !gone.containsKey(r)) {
                    todo.computeIfAbsent(r.kind(), k -> new TreeMap<>())
                            .computeIfAbsent(r.region(), k -> new java.util.TreeSet<>()).add(r.id());
                }
            }
            todo.forEach((kind, byRegion) -> byRegion.forEach((region, ids) -> {
                Set<String> present = present(kind, region, ids);
                for (String id : ids) {
                    gone.put(new Ref(kind, region, id), !present.contains(id));
                }
            }));
        }

        private Set<String> present(Kind kind, String region, Set<String> ids) {
            Set<String> out = new HashSet<>();
            switch (kind) {
                case EC2_INSTANCE -> {
                    Ec2Client ec2 = aws.getEc2Client(account, region);
                    for (List<String> chunk : chunks(ids)) {
                        ec2.describeInstancesPaginator(r -> r.filters(f -> f.name("instance-id").values(chunk)))
                                .reservations().forEach(res -> res.instances().forEach(i -> {
                                    if (!"terminated".equalsIgnoreCase(i.state() == null ? "" : i.state().nameAsString())) {
                                        out.add(i.instanceId());
                                    }
                                }));
                    }
                }
                case EBS_VOLUME -> {
                    Ec2Client ec2 = aws.getEc2Client(account, region);
                    for (List<String> chunk : chunks(ids)) {
                        ec2.describeVolumesPaginator(r -> r.filters(f -> f.name("volume-id").values(chunk))).volumes()
                                .forEach(v -> {
                                    if (!"deleted".equalsIgnoreCase(v.stateAsString())) {
                                        out.add(v.volumeId());
                                    }
                                });
                    }
                }
                case NAT_GATEWAY -> {
                    Ec2Client ec2 = aws.getEc2Client(account, region);
                    for (List<String> chunk : chunks(ids)) {
                        ec2.describeNatGatewaysPaginator(r -> r.filter(f -> f.name("nat-gateway-id").values(chunk)))
                                .natGateways().forEach(n -> {
                                    String state = n.stateAsString() == null ? "" : n.stateAsString().toLowerCase(Locale.ROOT);
                                    if (!state.equals("deleted") && !state.equals("failed")) {
                                        out.add(n.natGatewayId());
                                    }
                                });
                    }
                }
                case RDS_INSTANCE, RDS_CLUSTER -> {
                    // RDS keeps identifiers in lower case and matches them without regard to case.
                    RdsClient rds = aws.getRdsClient(account, region);
                    Set<String> found = new HashSet<>();
                    for (List<String> chunk : chunks(ids)) {
                        if (kind == Kind.RDS_INSTANCE) {
                            rds.describeDBInstancesPaginator(r -> r.filters(f -> f.name("db-instance-id").values(chunk)))
                                    .dbInstances().forEach(db -> found.add(db.dbInstanceIdentifier().toLowerCase(Locale.ROOT)));
                        } else {
                            rds.describeDBClustersPaginator(r -> r.filters(f -> f.name("db-cluster-id").values(chunk)))
                                    .dbClusters().forEach(c -> found.add(c.dbClusterIdentifier().toLowerCase(Locale.ROOT)));
                        }
                    }
                    ids.stream().filter(id -> found.contains(id.toLowerCase(Locale.ROOT))).forEach(out::add);
                }
                case AUTO_SCALING_GROUP -> {
                    // A group being deleted still exists; names match exactly.
                    var autoScaling = aws.getAutoScalingClient(account, region);
                    for (List<String> chunk : chunks(ids)) {
                        autoScaling.describeAutoScalingGroupsPaginator(r -> r.autoScalingGroupNames(chunk))
                                .autoScalingGroups().forEach(g -> out.add(g.autoScalingGroupName()));
                    }
                }
                case LAMBDA_FUNCTION -> {
                    var lambda = aws.getLambdaClient(account, region);
                    for (String id : ids) {
                        try {
                            lambda.getFunctionConfiguration(r -> r.functionName(id));
                            out.add(id);
                        } catch (software.amazon.awssdk.services.lambda.model.ResourceNotFoundException e) {
                            // gone
                        }
                    }
                }
                case SQS_QUEUE -> {
                    var sqs = aws.getSqsClient(account, region);
                    for (String id : ids) {
                        try {
                            sqs.getQueueUrl(r -> r.queueName(id));
                            out.add(id);
                        } catch (software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException e) {
                            // gone
                        }
                    }
                }
                case DYNAMODB_TABLE -> {
                    var ddb = aws.getDynamoDbClient(account, region);
                    for (String id : ids) {
                        try {
                            ddb.describeTable(r -> r.tableName(id));
                            out.add(id);
                        } catch (software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException e) {
                            // gone
                        }
                    }
                }
                case LOAD_BALANCER -> {
                    var elbv2 = aws.getElbv2Client(account, region);
                    for (String id : ids) {
                        String[] parts = id.split("/");
                        if (parts.length != 3) {
                            out.add(id); // not the app|net/name/id form: cannot be shown gone
                            continue;
                        }
                        try {
                            boolean same = elbv2.describeLoadBalancers(r -> r.names(parts[1])).loadBalancers().stream()
                                    .anyMatch(lb -> lb.loadBalancerArn() != null
                                            && lb.loadBalancerArn().endsWith(":loadbalancer/" + id));
                            if (same) {
                                out.add(id); // a load balancer of the same name with another id is a new one
                            }
                        } catch (software.amazon.awssdk.services.elasticloadbalancingv2.model.LoadBalancerNotFoundException e) {
                            // gone
                        }
                    }
                }
                case CLASSIC_LOAD_BALANCER -> {
                    var elb = aws.getElbClient(account, region);
                    for (String id : ids) {
                        try {
                            elb.describeLoadBalancers(r -> r.loadBalancerNames(id));
                            out.add(id);
                        } catch (software.amazon.awssdk.services.elasticloadbalancing.model.LoadBalancerNotFoundException e) {
                            // gone
                        }
                    }
                }
                case EFS_FILE_SYSTEM -> {
                    var efs = aws.getEfsClient(account, region);
                    for (String id : ids) {
                        try {
                            efs.describeFileSystems(r -> r.fileSystemId(id));
                            out.add(id);
                        } catch (software.amazon.awssdk.services.efs.model.FileSystemNotFoundException e) {
                            // gone
                        }
                    }
                }
            }
            return out;
        }

        private static List<List<String>> chunks(Set<String> ids) {
            List<String> all = new ArrayList<>(ids);
            List<List<String>> out = new ArrayList<>();
            for (int i = 0; i < all.size(); i += FILTER_CHUNK) {
                out.add(all.subList(i, Math.min(i + FILTER_CHUNK, all.size())));
            }
            return out;
        }
    }
}

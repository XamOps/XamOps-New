package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.Ec2RightsizingRealized;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.repository.Ec2RightsizingRealizedRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Filter;
import software.amazon.awssdk.services.ec2.model.Instance;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Records AWS EC2 rightsizing recommendations the customer applied, wherever they applied them.
 *
 * <p>Called when the recommendations are fetched fresh from AWS, with the previous snapshot and
 * the new list. For each EC2 recommendation that is no longer listed, the instance's live type is
 * read with {@code DescribeInstances}. A saving is recorded only when that type exactly equals the
 * recommended type. A recommendation that disappears for any other reason (usage changed, the
 * instance was terminated, a different type was chosen, the fetch failed) records nothing.
 */
@Service
public class Ec2RightsizingRealizationService {

    private static final Logger logger = LoggerFactory.getLogger(Ec2RightsizingRealizationService.class);

    /** Instance ids per {@code instance-id} filter; DescribeInstances accepts up to 200 values. */
    static final int DESCRIBE_BATCH_SIZE = 100;

    private final AwsClientProvider awsClientProvider;
    private final Ec2RightsizingRealizedRepository repository;
    private final Clock clock;

    @Autowired
    public Ec2RightsizingRealizationService(AwsClientProvider awsClientProvider,
                                            Ec2RightsizingRealizedRepository repository) {
        this(awsClientProvider, repository, Clock.systemUTC());
    }

    Ec2RightsizingRealizationService(AwsClientProvider awsClientProvider,
                                     Ec2RightsizingRealizedRepository repository, Clock clock) {
        this.awsClientProvider = awsClientProvider;
        this.repository = repository;
        this.clock = clock;
    }

    /** This month's realized savings for one account, as returned to the Rightsizing page. */
    public record MonthlyRealized(String month, double totalMonthlySavings, List<Item> items) {
    }

    /** One applied recommendation. {@code detectedAt} is ISO-8601 UTC. */
    public record Item(String instanceId, String instanceName, String region, String oldType, String newType,
                       double oldMonthlyCost, double newMonthlyCost, double monthlySavings, String detectedAt) {
    }

    /**
     * Compares the previous recommendations with the fresh ones and records every disappeared EC2
     * recommendation whose instance now runs exactly the recommended type. Never throws: a failure
     * in one region is logged and the other regions still run.
     *
     * @return the rows written by this call
     */
    public List<Ec2RightsizingRealized> recordRealized(CloudAccount account,
                                                       List<DashboardData.OptimizationRecommendation> previous,
                                                       List<DashboardData.OptimizationRecommendation> current) {
        if (account == null || account.getId() == null || previous == null || previous.isEmpty()) {
            return List.of();
        }
        Map<String, DashboardData.OptimizationRecommendation> disappeared = disappearedEc2(previous, current);
        if (disappeared.isEmpty()) {
            return List.of();
        }

        Map<String, List<DashboardData.OptimizationRecommendation>> byRegion = disappeared.values().stream()
                .filter(rec -> !repository.existsByCloudAccountIdAndInstanceIdAndOldTypeAndNewType(
                        account.getId(), rec.getResourceId(), rec.getCurrentType(), rec.getRecommendedType()))
                .collect(Collectors.groupingBy(DashboardData.OptimizationRecommendation::getRegion,
                        LinkedHashMap::new, Collectors.toList()));

        List<Ec2RightsizingRealized> written = new ArrayList<>();
        for (Map.Entry<String, List<DashboardData.OptimizationRecommendation>> entry : byRegion.entrySet()) {
            String region = entry.getKey();
            try {
                Map<String, Instance> live = describe(awsClientProvider.getEc2Client(account, region),
                        entry.getValue().stream().map(DashboardData.OptimizationRecommendation::getResourceId).toList());
                for (DashboardData.OptimizationRecommendation rec : entry.getValue()) {
                    Instance instance = live.get(rec.getResourceId());
                    if (isAppliedExactly(rec, instance)) {
                        save(account, rec).ifPresent(written::add);
                    }
                }
            } catch (Exception e) {
                logger.warn("[RealizedRightsizing] Could not check {} disappeared recommendation(s) in {} for account {}: {}",
                        entry.getValue().size(), region, account.getAwsAccountId(), e.getMessage());
            }
        }
        if (!written.isEmpty()) {
            logger.info("[RealizedRightsizing] Recorded {} applied recommendation(s) for account {}",
                    written.size(), account.getAwsAccountId());
        }
        return written;
    }

    /** The current calendar month (UTC) of realized savings for one account. */
    public MonthlyRealized getCurrentMonth(CloudAccount account) {
        YearMonth month = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        Instant from = month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant to = month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        List<Item> items = repository
                .findByCloudAccountIdAndDetectedAtGreaterThanEqualAndDetectedAtLessThanOrderByDetectedAtDesc(
                        account.getId(), from, to)
                .stream()
                .map(r -> new Item(r.getInstanceId(), r.getInstanceName(), r.getRegion(), r.getOldType(),
                        r.getNewType(), r.getOldMonthlyCost(), r.getNewMonthlyCost(), r.getMonthlySavings(),
                        r.getDetectedAt().toString()))
                .toList();
        double total = items.stream().mapToDouble(Item::monthlySavings).sum();
        return new MonthlyRealized(month.toString(), Math.round(total * 100.0) / 100.0, items);
    }

    /**
     * EC2 recommendations in {@code previous} whose instance is not in {@code current}, keyed by
     * instance id. Only recommendations that were actionable (a different type, a positive saving,
     * a known region) can be realized.
     */
    static Map<String, DashboardData.OptimizationRecommendation> disappearedEc2(
            List<DashboardData.OptimizationRecommendation> previous,
            List<DashboardData.OptimizationRecommendation> current) {
        Set<String> stillListed = (current == null ? List.<DashboardData.OptimizationRecommendation>of() : current)
                .stream()
                .filter(Ec2RightsizingRealizationService::isEc2)
                .map(DashboardData.OptimizationRecommendation::getResourceId)
                .collect(Collectors.toSet());
        Map<String, DashboardData.OptimizationRecommendation> disappeared = new LinkedHashMap<>();
        for (DashboardData.OptimizationRecommendation rec : previous) {
            if (isEc2(rec) && isActionable(rec) && !stillListed.contains(rec.getResourceId())) {
                disappeared.putIfAbsent(rec.getResourceId(), rec);
            }
        }
        return disappeared;
    }

    /** True only when the instance still exists and runs exactly the recommended type. */
    static boolean isAppliedExactly(DashboardData.OptimizationRecommendation rec, Instance instance) {
        if (instance == null || instance.instanceTypeAsString() == null) {
            return false;
        }
        String state = instance.state() != null ? instance.state().nameAsString() : null;
        if ("terminated".equalsIgnoreCase(state) || "shutting-down".equalsIgnoreCase(state)) {
            return false;
        }
        return instance.instanceTypeAsString().equalsIgnoreCase(rec.getRecommendedType());
    }

    private static boolean isEc2(DashboardData.OptimizationRecommendation rec) {
        return rec != null && "EC2".equalsIgnoreCase(rec.getService()) && rec.getResourceId() != null;
    }

    private static boolean isActionable(DashboardData.OptimizationRecommendation rec) {
        return rec.getRegion() != null && !rec.getRegion().isBlank()
                && rec.getCurrentType() != null && rec.getRecommendedType() != null
                && !rec.getCurrentType().equalsIgnoreCase(rec.getRecommendedType())
                && rec.getEstimatedMonthlySavings() > 0;
    }

    /**
     * Live instances by id. Uses an {@code instance-id} filter rather than {@code instanceIds},
     * because the latter fails the whole call when any one instance no longer exists.
     */
    private static Map<String, Instance> describe(Ec2Client ec2, List<String> instanceIds) {
        Map<String, Instance> byId = new HashMap<>();
        for (int i = 0; i < instanceIds.size(); i += DESCRIBE_BATCH_SIZE) {
            List<String> batch = instanceIds.subList(i, Math.min(i + DESCRIBE_BATCH_SIZE, instanceIds.size()));
            String nextToken = null;
            do {
                DescribeInstancesResponse response = ec2.describeInstances(DescribeInstancesRequest.builder()
                        .filters(Filter.builder().name("instance-id").values(batch).build())
                        .nextToken(nextToken)
                        .build());
                response.reservations().stream()
                        .flatMap(r -> r.instances().stream())
                        .forEach(inst -> byId.put(inst.instanceId(), inst));
                nextToken = response.nextToken();
            } while (nextToken != null && !nextToken.isBlank());
        }
        return byId;
    }

    private Optional<Ec2RightsizingRealized> save(CloudAccount account,
                                                  DashboardData.OptimizationRecommendation rec) {
        Ec2RightsizingRealized row = new Ec2RightsizingRealized();
        row.setCloudAccountId(account.getId());
        row.setInstanceId(rec.getResourceId());
        row.setInstanceName(rec.getInstanceName());
        row.setRegion(rec.getRegion());
        row.setOldType(rec.getCurrentType());
        row.setNewType(rec.getRecommendedType());
        row.setOldMonthlyCost(rec.getCurrentMonthlyCost());
        row.setNewMonthlyCost(rec.getRecommendedMonthlyCost());
        row.setMonthlySavings(rec.getEstimatedMonthlySavings());
        row.setDetectedAt(Instant.now(clock));
        try {
            return Optional.of(repository.save(row));
        } catch (DataIntegrityViolationException e) {
            // A concurrent refresh recorded the same change first: it is counted once.
            logger.debug("[RealizedRightsizing] {} {} -> {} already recorded", rec.getResourceId(),
                    rec.getCurrentType(), rec.getRecommendedType());
            return Optional.empty();
        }
    }
}

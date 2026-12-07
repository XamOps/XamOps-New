package com.xammer.cloud.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CachedData;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.XamOpsRightsizingRecommendation;
import com.xammer.cloud.dto.ResourceDto;
import com.xammer.cloud.repository.CachedDataRepository;
import com.xammer.cloud.util.Ec2RightsizingSafety;
import com.xammer.cloud.util.RightsizingOptionApplicability;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypeOfferingsRequest;
import software.amazon.awssdk.services.ec2.model.InstanceTypeOffering;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
public class XamOpsRightsizingService {

    private static final Logger logger = LoggerFactory.getLogger(XamOpsRightsizingService.class);
    private static final String CSV_FILE_PATH = "/RightSizing-XamOps - Instances.csv";
    // v3: results now carry the memory, credit-baseline and cost checks. Bumped so a cached v2
    // list (Redis 60 min, DB snapshot up to 48 h) is not served after deploy.
    private static final String CACHE_KEY_PREFIX = "xamops-rightsizing-v3-";

    /** CloudWatch lookback window for the peak-CPU signal. */
    private static final int LOOKBACK_DAYS = 14;

    /**
     * Minimum number of daily datapoints required before a resize is recommended.
     * Half the window, matching the coverage gate CloudSitter applies.
     */
    private static final int MIN_METRIC_DAYS = 7;

    private final CloudListService cloudListService;
    private final MetricsService metricsService;
    private final RedisCacheService redisCacheService;
    private final AwsClientProvider awsClientProvider; // Injected for AWS calls
    private final CachedDataRepository cachedDataRepository;
    private final ObjectMapper objectMapper;
    private final Map<String, List<XamOpsRightsizingRecommendation>> recommendationsMap;
    private final SnapshotFreshnessService snapshotFreshnessService;
    private final PricingService pricingService;

    // Local cache to store available instance types per region to avoid repeated
    // API calls
    private final Map<String, Set<String>> regionAvailabilityCache = new ConcurrentHashMap<>();

    /** vCPU and memory per instance type; an empty value records a type EC2 does not know. */
    private final Map<String, Optional<Ec2RightsizingSafety.InstanceSpec>> instanceSpecCache =
            new ConcurrentHashMap<>();

    /**
     * Optional: absent when the inventory plane is disabled, in which case the candidate
     * list keeps coming from {@code getAllResources} unchanged.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.xammer.cloud.service.inventory.InventoryProjectionService inventoryProjection;

    public XamOpsRightsizingService(
            CloudListService cloudListService,
            MetricsService metricsService,
            RedisCacheService redisCacheService,
            AwsClientProvider awsClientProvider,
            CachedDataRepository cachedDataRepository,
            ObjectMapper objectMapper,
            SnapshotFreshnessService snapshotFreshnessService,
            PricingService pricingService) {
        this.cloudListService = cloudListService;
        this.metricsService = metricsService;
        this.redisCacheService = redisCacheService;
        this.awsClientProvider = awsClientProvider;
        this.cachedDataRepository = cachedDataRepository;
        this.objectMapper = objectMapper;
        this.snapshotFreshnessService = snapshotFreshnessService;
        this.pricingService = pricingService;
        this.recommendationsMap = loadRecommendationsFromCsv();
    }

    public List<XamOpsRightsizingRecommendation> getLiveRecommendations(String accountId, boolean forceRefresh) {
        String cacheKey = CACHE_KEY_PREFIX + accountId;

        if (!forceRefresh) {
            Optional<List<XamOpsRightsizingRecommendation>> cachedData = redisCacheService.get(cacheKey,
                    new TypeReference<List<XamOpsRightsizingRecommendation>>() {
                    });

            if (cachedData.isPresent()) {
                logger.info("✅ Retrieved {} XamOps recommendations for account {} from Redis cache",
                        cachedData.get().size(), accountId);
                return cachedData.get();
            }

            // 2. Check DB snapshot (survives Redis restarts)
            try {
                Optional<CachedData> dbSnapshot = snapshotFreshnessService.ifFresh(
                        cachedDataRepository.findById(cacheKey), cacheKey);
                if (dbSnapshot.isPresent()) {
                    List<XamOpsRightsizingRecommendation> dbData = objectMapper.readValue(
                            dbSnapshot.get().getJsonData(),
                            new TypeReference<List<XamOpsRightsizingRecommendation>>() {});
                    if (dbData != null && !dbData.isEmpty()) {
                        logger.info("✅ Retrieved {} XamOps recommendations from DB cache for account {}",
                                dbData.size(), accountId);
                        redisCacheService.put(cacheKey, dbData, 60);
                        return dbData;
                    }
                }
            } catch (Exception e) {
                logger.warn("Failed to read XamOps rightsizing from DB cache: {}", e.getMessage());
            }
        }

        logger.info("🔄 Generating fresh XamOps recommendations for account {}", accountId);

        // Get the account object once
        CloudAccount account = cloudListService.getAccount(accountId);

        List<ResourceDto> ec2Instances = ec2InstancesFromPlane(account);
        if (ec2Instances == null) {
            ec2Instances = cloudListService.getAllResources(account, false)
                    .join()
                    .stream()
                    .filter(r -> "EC2 Instance".equalsIgnoreCase(r.getType()))
                    .collect(Collectors.toList());
        }

        if (ec2Instances.isEmpty()) {
            logger.info("No running EC2 instances found for account {}. No XamOps recommendations to generate.",
                    accountId);
            return Collections.emptyList();
        }

        // ✅ Use a Set to track processed instances and prevent duplicates
        Set<String> processedInstances = new HashSet<>();
        List<XamOpsRightsizingRecommendation> finalRecommendations = new ArrayList<>();

        for (ResourceDto instanceDto : ec2Instances) {
            String instanceId = instanceDto.getId();
            String region = instanceDto.getRegion();
            String instanceType = instanceDto.getDetails().get("Type");

            // ✅ Skip if already processed
            if (processedInstances.contains(instanceId)) {
                logger.debug("Instance {} already processed, skipping duplicate", instanceId);
                continue;
            }

            if (instanceType == null) {
                logger.warn("Instance type is null for instance {}. Skipping.", instanceId);
                continue;
            }

            Optional<MetricsService.CpuUtilizationSample> sample =
                    metricsService.getMaxCpuUtilizationSample(accountId, instanceId, region, LOOKBACK_DAYS);

            if (sample.isEmpty()) {
                logger.warn("Could not retrieve CPU utilization for instance {}. Skipping.", instanceId);
                continue;
            }

            // Require real observation coverage before recommending a downsize. Without this
            // an instance launched an hour ago yields a single datapoint that reads as a
            // 14-day peak, and a quiet first hour becomes a downsize recommendation.
            if (!sample.get().hasSufficientData(MIN_METRIC_DAYS)) {
                logger.info("Skipping instance {}: only {} of {} days of CPU data ({}% coverage), "
                                + "need at least {} days before recommending a resize.",
                        instanceId, sample.get().dataPoints(), LOOKBACK_DAYS,
                        Math.round(sample.get().coverage() * 100), MIN_METRIC_DAYS);
                continue;
            }

            double utilization = sample.get().maxCpuPercent();
            logger.info("Instance {} ({}) has max CPU utilization of {}% over {} days",
                    instanceId, instanceType, String.format("%.2f", utilization), sample.get().dataPoints());

            // ✅ Find matching recommendation and VALIDATE AVAILABILITY
            String instanceName = instanceDto.getName();
            String platform = instanceDto.getDetails().get("Platform");
            MetricsService.CpuUtilizationSample cpu = sample.get();
            findMatchingRecommendation(instanceType, utilization, instanceId, region)
                    .ifPresent(rec -> {
                        // Set the human-readable instance name
                        if (instanceName != null && !instanceName.isBlank()) {
                            rec.setInstanceName(instanceName);
                        }
                        // Validate if the recommended types exist in this region
                        validateRecommendationAvailability(account, region, rec);

                        // Replace the CSV's embedded prices with live regional ones for the
                        // instance's own operating system.
                        OptionPrices prices = repriceRecommendation(rec, instanceType, region, platform);

                        // Decide which columns can actually be applied in place. Must run after
                        // the two steps above because both rewrite the column text.
                        markApplicability(rec, instanceType);

                        // Check each target against what was measured, and count only the
                        // savings of targets that fit.
                        if (!applySafety(account, accountId, instanceId, region, instanceType, cpu, rec, prices)) {
                            logger.info("Skipping instance {}: no proposed size fits the measured workload "
                                    + "or saves money", instanceId);
                            return;
                        }

                        finalRecommendations.add(rec);
                        processedInstances.add(instanceId); // Mark as processed
                        logger.debug("Added recommendation for instance {}", instanceId);
                    });
        }

        // ✅ Additional deduplication check based on instanceId
        List<XamOpsRightsizingRecommendation> uniqueRecommendations = finalRecommendations.stream()
                .collect(Collectors.toMap(
                        XamOpsRightsizingRecommendation::getInstanceId,
                        rec -> rec,
                        (existing, replacement) -> existing // Keep first occurrence
                ))
                .values()
                .stream()
                .collect(Collectors.toList());

        logger.info("✅ Generated {} unique recommendations (removed {} duplicates)",
                uniqueRecommendations.size(),
                finalRecommendations.size() - uniqueRecommendations.size());

        if (!uniqueRecommendations.isEmpty()) {
            redisCacheService.put(cacheKey, uniqueRecommendations, 60);
            logger.info("✅ Cached {} XamOps recommendations for account {}",
                    uniqueRecommendations.size(), accountId);
        }

        // Save to DB so subsequent requests survive Redis restarts
        try {
            CachedData snapshot = cachedDataRepository.findById(cacheKey).orElse(new CachedData());
            snapshot.setCacheKey(cacheKey);
            snapshot.setJsonData(objectMapper.writeValueAsString(uniqueRecommendations));
            snapshot.setLastUpdated(LocalDateTime.now());
            cachedDataRepository.save(snapshot);
            logger.info("✅ Saved XamOps rightsizing snapshot to DB for account {}", accountId);
        } catch (Exception e) {
            logger.warn("Failed to save XamOps rightsizing to DB: {}", e.getMessage());
        }

        return uniqueRecommendations;
    }

    /**
     * EC2 instances from the inventory plane, or null when it cannot answer.
     *
     * <p>
     * One indexed query instead of materialising the whole account to filter it down to
     * instances. Requires {@code "Type"} to be present in the details map, because the loop
     * below skips any instance whose type is unknown — an instance-type-less list is not a
     * short list, it is an empty Rightsizing page. The reconciler harvests that attribute
     * from the {@code describeInstances} call it already makes for instance state, so a plane
     * that is fresh has it; the check below is a guard against that changing silently rather
     * than an expected condition.
     *
     * <p>
     * Event-created rows are a deliberate exception: they carry no attributes until the next
     * reconcile, so a just-launched instance is briefly absent here. That costs nothing real,
     * since a resize needs {@value #MIN_METRIC_DAYS} days of CPU history before it can be
     * recommended at all.
     */
    private List<ResourceDto> ec2InstancesFromPlane(CloudAccount account) {
        if (inventoryProjection == null || account.getId() == null) {
            return null;
        }
        try {
            if (!inventoryProjection.isFresh(account.getId())) {
                return null;
            }
            List<ResourceDto> instances = inventoryProjection.byType(account.getId(), "EC2 Instance");
            if (instances.isEmpty()) {
                return null;
            }
            long withType = instances.stream()
                    .filter(r -> r.getDetails() != null && r.getDetails().get("Type") != null)
                    .count();
            if (withType == 0) {
                logger.warn("[Inventory] Plane returned {} EC2 instance(s) for account {} but none carry a "
                        + "\"Type\" detail — falling back to describes so recommendations are not silently "
                        + "dropped. Check AwsInventoryReconciler's instance attribute capture.",
                        instances.size(), account.getAwsAccountId());
                return null;
            }
            logger.info("✅ Rightsizing candidates served from inventory plane for account {} "
                    + "({} instances, {} with instance type, 0 AWS calls)",
                    account.getAwsAccountId(), instances.size(), withType);
            return instances;
        } catch (Exception e) {
            logger.warn("[Inventory] EC2 plane read failed for account {} — falling back: {}",
                    account.getAwsAccountId(), e.getMessage());
            return null;
        }
    }

    /**
     * Replaces the CSV's embedded prices with live regional prices and computes a real
     * dollar saving.
     *
     * <p>The CSV carries prices inside its recommendation text, e.g.
     * {@code "t3.medium ($0.0416/h)"}. Those are static us-east-1 rates from when the sheet
     * was authored, and they were displayed verbatim to customers running in any region.
     * Its {@code Approx. Cost Savings} column is likewise a percentage range string such as
     * {@code "~87% / ~88%"}, which cannot be summed into any total.
     *
     * <p>This keeps the CSV as the curated decision matrix — which instance to move to at
     * which CPU band is legitimate domain knowledge — but sources every number from the
     * Pricing API for the instance's actual region.
     */
    private OptionPrices repriceRecommendation(XamOpsRightsizingRecommendation rec, String currentInstanceType,
                                               String region, String platform) {
        rec.setCurrency("USD");
        try {
            double currentMonthly = pricingService.getEc2InstanceMonthlyPrice(currentInstanceType, region, platform);
            rec.setCurrentMonthlyCost(PricingService.isPriceAvailable(currentMonthly) ? currentMonthly : null);

            // Intel and AMD columns are independent options; price whichever are actionable.
            PricedOption intel = repriceOption(rec.getIntelRecommendation(), currentMonthly, region, platform,
                    rec::setIntelRecommendation, rec::setIntelMonthlyCost);
            PricedOption amd = repriceOption(rec.getAmdRecommendation(), currentMonthly, region, platform,
                    rec::setAmdRecommendation, rec::setAmdMonthlyCost);
            return new OptionPrices(currentMonthly, intel, amd);
        } catch (Exception e) {
            logger.warn("Could not reprice recommendation for {} in {}: {}",
                    currentInstanceType, region, e.getMessage());
            PricedOption intel = PricedOption.resize(targetOf(rec.getIntelRecommendation()), null, null);
            PricedOption amd = PricedOption.resize(targetOf(rec.getAmdRecommendation()), null, null);
            return new OptionPrices(PricingService.PRICE_UNAVAILABLE, intel, amd);
        }
    }

    /** Both columns' prices, and the current instance's monthly cost (or PRICE_UNAVAILABLE). */
    record OptionPrices(double currentMonthly, PricedOption intel, PricedOption amd) {
    }

    /**
     * One column after repricing.
     *
     * @param targetType    the size the column proposes, or null when it is not a resize
     *                      ("Stay ...", "Not available in ...")
     * @param targetMonthly the target's monthly price, or null when it could not be priced
     * @param saving        the positive monthly saving, or null when it is unknown or not positive
     */
    record PricedOption(String targetType, Double targetMonthly, Double saving) {
        static final PricedOption NOT_A_RESIZE = new PricedOption(null, null, null);

        static PricedOption resize(String targetType, Double targetMonthly, Double saving) {
            return targetType == null ? NOT_A_RESIZE : new PricedOption(targetType, targetMonthly, saving);
        }

        /** True when both prices are known and the target is no cheaper. */
        boolean costsAtLeast(double currentMonthly) {
            return targetMonthly != null && PricingService.isPriceAvailable(currentMonthly)
                    && targetMonthly >= currentMonthly;
        }
    }

    /** The instance type a column proposes, or null when it is not a resize. */
    private String targetOf(String optionText) {
        if (optionText == null || optionText.isBlank()) {
            return null;
        }
        // "Stay ..." and "Not available in ..." are not resizes.
        String lower = optionText.toLowerCase();
        if (lower.startsWith("stay") || lower.startsWith("not available")) {
            return null;
        }
        String targetType = extractInstanceType(optionText);
        return targetType != null && targetType.matches("^[a-z0-9]+\\.[a-z0-9]+$") ? targetType : null;
    }

    /**
     * Rewrites one recommendation column with a live price.
     *
     * @param optionText     the CSV cell, e.g. {@code "t3.medium ($0.0416/h)"} or {@code "Stay t3.large"}
     * @param currentMonthly current instance monthly cost, or {@link PricingService#PRICE_UNAVAILABLE}
     * @param platform       the instance's EC2 PlatformDetails, so the target is priced for the same OS
     * @param setText        writes the rewritten display text back onto the recommendation
     * @param setCost        writes the resolved monthly cost back onto the recommendation
     */
    private PricedOption repriceOption(String optionText, double currentMonthly, String region, String platform,
                                       java.util.function.Consumer<String> setText,
                                       java.util.function.Consumer<Double> setCost) {
        String targetType = targetOf(optionText);
        if (targetType == null) {
            return PricedOption.NOT_A_RESIZE;
        }

        double targetMonthly = pricingService.getEc2InstanceMonthlyPrice(targetType, region, platform);
        if (!PricingService.isPriceAvailable(targetMonthly)) {
            // Strip the stale embedded price rather than presenting it as current.
            setText.accept(targetType + " (price unavailable)");
            return PricedOption.resize(targetType, null, null);
        }

        setCost.accept(targetMonthly);
        // Show the live monthly figure for the instance's own region.
        setText.accept(String.format("%s ($%.2f/mo)", targetType, targetMonthly));

        if (!PricingService.isPriceAvailable(currentMonthly)) {
            return PricedOption.resize(targetType, targetMonthly, null);
        }
        double saving = currentMonthly - targetMonthly;
        return PricedOption.resize(targetType, targetMonthly, saving > 0 ? saving : null);
    }

    /** How one column fares against the measurements. */
    enum OptionVerdict {
        /** Not a resize at all. */
        NONE,
        /** Fits the measured workload. */
        SAFE,
        /** May fit, but a metric needed to confirm it (usually memory) is missing. */
        UNVERIFIED,
        /** The measurements show it does not fit, or it costs more than the current size. */
        UNSAFE
    }

    /**
     * Checks each column's target against the measured workload, blocks the ones that do not
     * fit, and sets the headline saving from the ones that do.
     *
     * <p>A target that fits but needs an AMI rebuild still counts: the saving is real once the
     * image is rebuilt, and {@link #markApplicability} has already kept Apply off for it.
     *
     * @return false when neither column is a resize worth showing — both cost more, both are
     *         ruled out by the measurements, or neither proposes a different size
     */
    private boolean applySafety(CloudAccount account, String accountId, String instanceId, String region,
                                String currentType, MetricsService.CpuUtilizationSample cpu,
                                XamOpsRightsizingRecommendation rec, OptionPrices prices) {
        Ec2RightsizingSafety.InstanceSpec current = specOf(account, region, currentType);
        java.util.function.Supplier<Double> peakMemory = memoize(() -> current == null ? null
                : metricsService.getPeakMemoryUsedPercent(accountId, instanceId, region, LOOKBACK_DAYS,
                        current.memoryMiB(), MIN_METRIC_DAYS).orElse(null));

        OptionVerdict intel = assessOption(account, region, currentType, current, cpu, peakMemory, prices.intel(),
                prices.currentMonthly(), rec::getIntelBlockedReason, rec::setIntelApplicable,
                rec::setIntelBlockedReason);
        OptionVerdict amd = assessOption(account, region, currentType, current, cpu, peakMemory, prices.amd(),
                prices.currentMonthly(), rec::getAmdBlockedReason, rec::setAmdApplicable,
                rec::setAmdBlockedReason);

        // Headline saving: the better of the columns that fit.
        PricedOption best = null;
        if (intel == OptionVerdict.SAFE && prices.intel().saving() != null) best = prices.intel();
        if (amd == OptionVerdict.SAFE && prices.amd().saving() != null
                && (best == null || prices.amd().saving() > best.saving())) best = prices.amd();

        if (best != null) {
            rec.setEstimatedMonthlySavings(Math.round(best.saving() * 100.0) / 100.0);
            rec.setSavingsUnknown(false);
        } else {
            // Nothing that fits could be priced, or the only candidates still need a metric.
            rec.setEstimatedMonthlySavings(0.0);
            rec.setSavingsUnknown(true);
        }

        // The sheet's projected utilization is a static guess per band. Replace it with the
        // measured peak scaled to the headline target, when its size is known.
        PricedOption shown = best != null ? best
                : intel == OptionVerdict.SAFE || intel == OptionVerdict.UNVERIFIED ? prices.intel()
                : amd == OptionVerdict.SAFE || amd == OptionVerdict.UNVERIFIED ? prices.amd() : null;
        Ec2RightsizingSafety.InstanceSpec shownSpec = shown == null ? null
                : specOf(account, region, shown.targetType());
        if (current != null && shownSpec != null && shownSpec.vcpus() > 0) {
            double projected = cpu.maxCpuPercent() * current.vcpus() / shownSpec.vcpus();
            rec.setProjectedMaxUtil(String.format("~%.0f%%", projected));
        }

        return intel == OptionVerdict.SAFE || intel == OptionVerdict.UNVERIFIED
                || amd == OptionVerdict.SAFE || amd == OptionVerdict.UNVERIFIED;
    }

    private OptionVerdict assessOption(CloudAccount account, String region, String currentType,
                                       Ec2RightsizingSafety.InstanceSpec current,
                                       MetricsService.CpuUtilizationSample cpu,
                                       java.util.function.Supplier<Double> peakMemory,
                                       PricedOption option, double currentMonthly,
                                       java.util.function.Supplier<String> existingReason,
                                       java.util.function.Consumer<Boolean> setApplicable,
                                       java.util.function.Consumer<String> setReason) {
        if (option.targetType() == null) {
            return OptionVerdict.NONE;
        }
        if (option.costsAtLeast(currentMonthly)) {
            block(String.format("Costs more than the current instance ($%.2f vs $%.2f per month)",
                    option.targetMonthly(), currentMonthly), existingReason, setApplicable, setReason);
            return OptionVerdict.UNSAFE;
        }

        Ec2RightsizingSafety.InstanceSpec target = specOf(account, region, option.targetType());
        // Memory is read only when the target actually has less of it.
        Double memory = current != null && target != null && target.memoryMiB() < current.memoryMiB()
                ? peakMemory.get() : null;
        Optional<Ec2RightsizingSafety.Concern> concern = Ec2RightsizingSafety.concern(currentType,
                option.targetType(), current, target,
                new Ec2RightsizingSafety.Measurements(cpu.maxCpuPercent(), cpu.avgCpuPercent(), memory));
        if (concern.isEmpty()) {
            return OptionVerdict.SAFE;
        }
        block(concern.get().reason(), existingReason, setApplicable, setReason);
        return concern.get().missingEvidence() ? OptionVerdict.UNVERIFIED : OptionVerdict.UNSAFE;
    }

    private static void block(String reason, java.util.function.Supplier<String> existingReason,
                              java.util.function.Consumer<Boolean> setApplicable,
                              java.util.function.Consumer<String> setReason) {
        String existing = existingReason.get();
        setApplicable.accept(false);
        setReason.accept(existing == null || existing.isBlank() ? reason : reason + ". " + existing);
    }

    private static <T> java.util.function.Supplier<T> memoize(java.util.function.Supplier<T> supplier) {
        return new java.util.function.Supplier<>() {
            private boolean done;
            private T value;

            @Override
            public synchronized T get() {
                if (!done) {
                    value = supplier.get();
                    done = true;
                }
                return value;
            }
        };
    }

    /**
     * vCPUs and memory of an instance type, from EC2's own catalog. Specs do not vary by region,
     * so one lookup serves every instance of that type. A failed lookup is not cached.
     */
    private Ec2RightsizingSafety.InstanceSpec specOf(CloudAccount account, String region, String instanceType) {
        if (instanceType == null) {
            return null;
        }
        Optional<Ec2RightsizingSafety.InstanceSpec> cached = instanceSpecCache.get(instanceType);
        if (cached != null) {
            return cached.orElse(null);
        }
        try {
            Ec2Client ec2 = awsClientProvider.getEc2Client(account, region);
            Optional<Ec2RightsizingSafety.InstanceSpec> spec = ec2
                    .describeInstanceTypes(r -> r.instanceTypesWithStrings(instanceType))
                    .instanceTypes().stream()
                    .filter(t -> t.vCpuInfo() != null && t.memoryInfo() != null
                            && t.vCpuInfo().defaultVCpus() != null && t.memoryInfo().sizeInMiB() != null)
                    .findFirst()
                    .map(t -> new Ec2RightsizingSafety.InstanceSpec(t.vCpuInfo().defaultVCpus(),
                            t.memoryInfo().sizeInMiB()));
            instanceSpecCache.put(instanceType, spec);
            return spec.orElse(null);
        } catch (Exception e) {
            logger.warn("Could not read vCPU/memory for instance type {}: {}", instanceType, e.getMessage());
            return null;
        }
    }

    /**
     * Flags whether each column can be applied with a stop / modify-instance-type / start
     * sequence, and why not when it cannot.
     *
     * <p>Without this the UI offered an Apply button for every column, including ones that
     * are not resizes at all. Two cases failed in distinct ways:
     *
     * <ul>
     *   <li>A column reading {@code "Not available in ap-south-2"} was parsed for its first
     *       token, so Apply submitted the literal instance type {@code "Not"}.</li>
     *   <li>The curated matrix pairs some Graviton sources with x86 targets, e.g.
     *       {@code t4g.small -> t3.nano}. Changing architecture needs an AMI built for the
     *       target, so the resize is rejected by the apply-path preflight. The saving is
     *       genuine, but only after the image is rebuilt — hence
     *       {@link XamOpsRightsizingRecommendation#isRequiresArchitectureMigration()} rather
     *       than dropping the recommendation.</li>
     * </ul>
     */
    private void markApplicability(XamOpsRightsizingRecommendation rec, String currentInstanceType) {
        RightsizingOptionApplicability.Verdict intel =
                RightsizingOptionApplicability.evaluate(rec.getIntelRecommendation(), currentInstanceType);
        rec.setIntelApplicable(intel.applicable());
        rec.setIntelBlockedReason(intel.reason());

        RightsizingOptionApplicability.Verdict amd =
                RightsizingOptionApplicability.evaluate(rec.getAmdRecommendation(), currentInstanceType);
        rec.setAmdApplicable(amd.applicable());
        rec.setAmdBlockedReason(amd.reason());

        rec.setRequiresArchitectureMigration(intel.architectureChange() || amd.architectureChange());
    }

    /**
     * Checks if the recommended instances are available in the target AWS region.
     * Updates the recommendation object text if not available.
     */
    private void validateRecommendationAvailability(CloudAccount account, String region,
            XamOpsRightsizingRecommendation rec) {
        // Fetch available types for this region (cached)
        Set<String> availableTypes = getAvailableInstanceTypes(account, region);

        // Check Intel Recommendation
        String intelString = rec.getIntelRecommendation();
        if (intelString != null && !intelString.toLowerCase().startsWith("stay")) {
            String proposedType = extractInstanceType(intelString);
            if (proposedType != null && !availableTypes.contains(proposedType)) {
                rec.setIntelRecommendation("Not available in " + region);
            }
        }

        // Check AMD Recommendation
        String amdString = rec.getAmdRecommendation();
        if (amdString != null && !amdString.toLowerCase().startsWith("stay")) {
            String proposedType = extractInstanceType(amdString);
            if (proposedType != null && !availableTypes.contains(proposedType)) {
                rec.setAmdRecommendation("Not available in " + region);
            }
        }
    }

    /**
     * Extracts "t3.medium" from strings like "t3.medium ($0.04/h)" or "t3.medium"
     */
    private String extractInstanceType(String recommendationString) {
        if (recommendationString == null || recommendationString.isBlank())
            return null;
        // Split by space, comma or bracket to get the first clean token
        String[] parts = recommendationString.split("[\\s,(]+");
        if (parts.length > 0) {
            return parts[0].trim();
        }
        return null;
    }

    /**
     * Fetches all instance types offered in a specific region.
     * Uses a local cache to avoid spamming the AWS API for every instance.
     */
    private Set<String> getAvailableInstanceTypes(CloudAccount account, String region) {
        if (regionAvailabilityCache.containsKey(region)) {
            return regionAvailabilityCache.get(region);
        }

        logger.info("Fetching available instance types for region: {}", region);
        try {
            Ec2Client ec2 = awsClientProvider.getEc2Client(account, region);
            Set<String> availableTypes = new HashSet<>();
            String nextToken = null;

            do {
                var request = DescribeInstanceTypeOfferingsRequest.builder()
                        .locationType("region")
                        .filters(f -> f.name("location").values(region))
                        .nextToken(nextToken)
                        .build();

                var response = ec2.describeInstanceTypeOfferings(request);

                response.instanceTypeOfferings().stream()
                        .map(InstanceTypeOffering::instanceTypeAsString)
                        .forEach(availableTypes::add);

                nextToken = response.nextToken();
            } while (nextToken != null);

            regionAvailabilityCache.put(region, availableTypes);
            logger.info("Cached {} available instance types for region {}", availableTypes.size(), region);
            return availableTypes;

        } catch (Exception e) {
            logger.error("Failed to fetch instance type offerings for region {}", region, e);
            return Collections.emptySet(); // Fail safe
        }
    }

    public List<XamOpsRightsizingRecommendation> getLiveRecommendations(String accountId) {
        return getLiveRecommendations(accountId, false);
    }

    private Optional<XamOpsRightsizingRecommendation> findMatchingRecommendation(
            String instanceType, double utilization, String instanceId, String region) {

        if (!recommendationsMap.containsKey(instanceType.trim())) {
            logger.debug("No recommendations found for instance type: {}", instanceType);
            return Optional.empty();
        }

        // ✅ Return ONLY the first matching recommendation
        for (XamOpsRightsizingRecommendation rec : recommendationsMap.get(instanceType.trim())) {
            String[] range = rec.getLoadRange().replace("%", "").split("-");
            if (range.length == 2) {
                try {
                    double lowerBound = Double.parseDouble(range[0].trim());
                    double upperBound = Double.parseDouble(range[1].trim());

                    if (utilization >= lowerBound && utilization < upperBound) {
                        return Optional.of(XamOpsRightsizingRecommendation.builder()
                                .currentInstance(rec.getCurrentInstance())
                                .instanceId(instanceId)
                                .currentUtilization(String.format("%.2f%%", utilization))
                                .loadRange(rec.getLoadRange())
                                .intelRecommendation(rec.getIntelRecommendation())
                                .amdRecommendation(rec.getAmdRecommendation())
                                .projectedMaxUtil(rec.getProjectedMaxUtil())
                                .approxCostSavings(rec.getApproxCostSavings())
                                .reason(rec.getReason())
                                .region(region)
                                .build());
                    }
                } catch (NumberFormatException e) {
                    logger.error("Could not parse load range '{}' for instance type {}",
                            rec.getLoadRange(), instanceType, e);
                }
            }
        }
        return Optional.empty();
    }

    private Map<String, List<XamOpsRightsizingRecommendation>> loadRecommendationsFromCsv() {
        try (InputStream inputStream = getClass().getResourceAsStream(CSV_FILE_PATH)) {
            if (inputStream == null) {
                logger.error("❌ XamOps recommendations file not found at classpath: {}", CSV_FILE_PATH);
                return Collections.emptyMap();
            }

            try (
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(inputStream, StandardCharsets.UTF_8));
                    CSVParser csvParser = new CSVParser(reader,
                            CSVFormat.DEFAULT.withFirstRecordAsHeader().withIgnoreHeaderCase().withTrim())) {
                Map<String, List<XamOpsRightsizingRecommendation>> map = csvParser.getRecords().stream()
                        .map(this::parseRecordToRecommendation)
                        .filter(Objects::nonNull)
                        .collect(Collectors.groupingBy(XamOpsRightsizingRecommendation::getCurrentInstance));

                logger.info("✅ Loaded {} instance types with XamOps recommendations from CSV", map.size());
                return map;
            }
        } catch (Exception e) {
            logger.error("❌ Failed to read or parse XamOps recommendations CSV file.", e);
            return Collections.emptyMap();
        }
    }

    private XamOpsRightsizingRecommendation parseRecordToRecommendation(CSVRecord csvRecord) {
        try {
            return XamOpsRightsizingRecommendation.builder()
                    .currentInstance(csvRecord.get("Current Instance"))
                    .loadRange(csvRecord.get("Load Range (Max U%)"))
                    .intelRecommendation(csvRecord.get("Intel Recommendation"))
                    .amdRecommendation(csvRecord.get("AMD Recommendation"))
                    .projectedMaxUtil(csvRecord.get("Projected Max Util"))
                    .approxCostSavings(csvRecord.get("Approx. Cost Savings (Intel/AMD)"))
                    .reason(csvRecord.get("Reason (with AWS Best Practices)"))
                    .build();
        } catch (IllegalArgumentException e) {
            logger.warn("⚠️ Skipping record due to missing header. Record: {}", csvRecord.toString());
            return null;
        }
    }

    public void clearCache(String accountId) {
        String cacheKey = CACHE_KEY_PREFIX + accountId;
        redisCacheService.evict(cacheKey);
        logger.info("🗑️ Cleared XamOps recommendations cache for account {}", accountId);
    }
}
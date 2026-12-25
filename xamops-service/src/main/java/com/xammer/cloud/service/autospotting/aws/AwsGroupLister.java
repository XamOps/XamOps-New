package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.dto.autospotting.v2.GroupListDto;
import com.xammer.cloud.dto.autospotting.v2.GroupRowDto;
import com.xammer.cloud.service.autospotting.core.GroupLookup;
import com.xammer.cloud.service.autospotting.spi.EligibilityResult;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.EvalMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Builds the AWS group list in LIST mode (design-core.md §9.2, design-ux-ops.md §4.6). Read only.
 *
 * <p>Each enabled region is one task: one {@code DescribeAutoScalingGroups} sweep, then a LIST-mode
 * evaluation per group from that describe plus cached reads, so the cost is bounded by regions and
 * distinct templates, not groups (NFR-04). The whole list has a budget
 * ({@code autospotting.list.budget}, default 20 s). A region that is not finished by then is returned
 * in {@code failedLocations} with code {@code TIMEOUT} and the response is {@code partial=true}; a
 * region that cannot be read is reported with its error kind. Neither is ever read as "no groups"
 * (FR-OBS-06, NFR-03).
 */
@Component
public class AwsGroupLister {

    private static final Logger log = LoggerFactory.getLogger(AwsGroupLister.class);

    private final AwsViewSource views;
    private final AwsEligibilityEvaluator evaluator;
    private final AwsSpotProvider provider;
    private final AwsGroupStatusReader statusReader;
    private final GroupLookup groupLookup;
    private final Duration budget;
    private final Clock clock;
    private final ExecutorService executor;
    private final com.xammer.cloud.service.autospotting.cost.ManagedSinceReader managedSince;

    @Autowired
    public AwsGroupLister(AwsViewSource views, AwsEligibilityEvaluator evaluator, AwsSpotProvider provider,
                          AwsGroupStatusReader statusReader, GroupLookup groupLookup,
                          com.xammer.cloud.service.autospotting.cost.ManagedSinceReader managedSince,
                          @Value("${autospotting.list.budget:20s}") Duration budget) {
        this(views, evaluator, provider, statusReader, groupLookup, managedSince, budget, Clock.systemUTC());
    }

    AwsGroupLister(AwsViewSource views, AwsEligibilityEvaluator evaluator, AwsSpotProvider provider,
                   AwsGroupStatusReader statusReader, GroupLookup groupLookup,
                   com.xammer.cloud.service.autospotting.cost.ManagedSinceReader managedSince, Duration budget,
                   Clock clock) {
        this.managedSince = managedSince;
        this.views = views;
        this.evaluator = evaluator;
        this.provider = provider;
        this.statusReader = statusReader;
        this.groupLookup = groupLookup;
        this.budget = budget;
        this.clock = clock;
        AtomicInteger n = new AtomicInteger();
        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "as-list-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        this.executor = Executors.newFixedThreadPool(8, tf);
    }

    /** The list for an account, within the budget. */
    public GroupListDto list(CloudAccount account) {
        Instant start = clock.instant();
        List<SpotGroup> spine = groupLookup.forAccount(Provider.AWS, account.getId());
        Map<String, SpotGroup> rows = rowsByKey(spine);
        List<GroupListDto.FailedLocation> failed = new ArrayList<>();
        List<String> regions;
        try {
            regions = AwsRegions.enabled(views, account);
        } catch (RuntimeException e) {
            failed.add(new GroupListDto.FailedLocation("regions", AwsErrors.classify(e).name()));
            return assemble(List.of(), failed, start);
        }
        // One snapshot read for the whole list, not one per row (23b Low 7).
        java.util.Set<java.util.UUID> readable = provider.readableOriginals(rows.values());
        Map<String, CompletableFuture<List<GroupRowDto>>> futures = new HashMap<>();
        for (String region : regions) {
            futures.put(region, CompletableFuture.supplyAsync(() -> region(account, region, rows, readable), executor));
        }
        long deadline = System.nanoTime() + budget.toNanos();
        List<GroupRowDto> items = new ArrayList<>();
        java.util.Set<String> readRegions = new java.util.HashSet<>();
        for (String region : regions) {
            CompletableFuture<List<GroupRowDto>> f = futures.get(region);
            long remaining = Math.max(0, deadline - System.nanoTime());
            try {
                items.addAll(f.get(remaining, TimeUnit.NANOSECONDS));
                readRegions.add(region);
            } catch (TimeoutException e) {
                f.cancel(true);
                failed.add(new GroupListDto.FailedLocation(region, "TIMEOUT"));
            } catch (ExecutionException e) {
                failed.add(new GroupListDto.FailedLocation(region, AwsErrors.classify(e.getCause()).name()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failed.add(new GroupListDto.FailedLocation(region, "TIMEOUT"));
            }
        }
        items.addAll(removedRows(spine, items, readRegions));
        return assemble(items, failed, start);
    }

    /**
     * The groups XamOps managed whose Auto Scaling group is no longer in AWS, from the spine alone. Only a region that
     * was read in full can say a group is gone (a failed or timed-out region says nothing), a key that a live group
     * holds now is not listed (the live row is the group; a recreated ASG with the same name is a new group), and a row
     * that was never managed (no confirmed ENABLE or ADOPT plan) is not listed. State is the row's own.
     */
    private List<GroupRowDto> removedRows(List<SpotGroup> spine, List<GroupRowDto> live,
                                          java.util.Set<String> readRegions) {
        java.util.Set<String> liveKeys = new java.util.HashSet<>();
        live.forEach(r -> liveKeys.add(r.groupKey()));
        List<SpotGroup> candidates = new ArrayList<>();
        for (SpotGroup g : spine) {
            String key = g.getGroupKey();
            int slash = key == null ? -1 : key.indexOf('/');
            if (slash > 0 && readRegions.contains(key.substring(0, slash)) && !liveKeys.contains(key)
                    && g.getState() != com.xammer.cloud.domain.autospotting.GroupState.UNMANAGED) {
                candidates.add(g);
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        Map<java.util.UUID, Instant> managed = managedSince.forGroups(candidates.stream().map(SpotGroup::getId).toList());
        List<GroupRowDto> out = new ArrayList<>();
        for (SpotGroup g : candidates) {
            if (managed.containsKey(g.getId())) {
                out.add(GroupRowDto.fromSpine(g, true));
            }
        }
        return out;
    }

    /** One group's row in LIST mode (the detail view), or empty when the group no longer exists. */
    public Optional<GroupRowDto> row(CloudAccount account, String groupKey, SpotGroup spineRow) {
        String[] parts = AwsEligibilityEvaluator.split(groupKey);
        AwsReadOnlyView view = views.view(account, parts[0]);
        Optional<AutoScalingGroup> raw = statusReader.describeGroup(view, parts[1]);
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(buildRow(account, view, parts[0], raw.get(), spineRow, null).row());
    }
    /** A detail row with the live configuration the group has now ({@code config} is null when it could not be read). */
    public record RowAndConfig(GroupRowDto row, com.fasterxml.jackson.databind.JsonNode config) {
    }
    /** One group's row plus its live configuration (the keys the plan's {@code current} carries), or empty when gone. */
    public Optional<RowAndConfig> detailRow(CloudAccount account, String groupKey, SpotGroup spineRow) {
        String[] parts = AwsEligibilityEvaluator.split(groupKey);
        AwsReadOnlyView view = views.view(account, parts[0]);
        Optional<AutoScalingGroup> raw = statusReader.describeGroup(view, parts[1]);
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        Built built = buildRow(account, view, parts[0], raw.get(), spineRow, null);
        com.fasterxml.jackson.databind.JsonNode config = null;
        if (built.facts() != null) {
            try {
                config = detailConfig(built.facts());
            } catch (RuntimeException e) {
                log.debug("detail config of {} not built: {}", groupKey, AwsErrors.classify(e));
            }
        }
        return Optional.of(new RowAndConfig(built.row(), config));
    }
    /**
     * The live configuration the drawer's Settings tab shows, for any group, managed or not: the keys a plan's
     * {@code current} carries plus the read-only DescribeAutoScalingGroups fields it explains in words (launch
     * configuration, health check, instance maintenance policy). Display only; plans do not read it.
     */
    static com.fasterxml.jackson.databind.node.ObjectNode detailConfig(AwsGroupFacts g) {
        com.fasterxml.jackson.databind.node.ObjectNode n = AwsSpotProvider.currentNode(g, false);
        n.put("launchConfigurationName", g.launchConfigurationName());
        n.put("healthCheckType", g.healthCheckType());
        n.put("healthCheckGracePeriod", g.healthCheckGracePeriod());
        com.fasterxml.jackson.databind.node.ObjectNode policy = n.putObject(AwsMaintenancePolicy.KEY);
        policy.put("min", AwsMaintenancePolicy.normalize(g.minHealthyPercentage()));
        policy.put("max", AwsMaintenancePolicy.normalize(g.maxHealthyPercentage()));
        return n;
    }
    private record Built(GroupRowDto row, AwsGroupFacts facts) {
    }

    private List<GroupRowDto> region(CloudAccount account, String region, Map<String, SpotGroup> rows,
                                     java.util.Set<java.util.UUID> readable) {
        AwsReadOnlyView view = views.view(account, region);
        List<AutoScalingGroup> described = AwsGroupDiscovery.describeAll(view);
        List<GroupRowDto> out = new ArrayList<>();
        for (AutoScalingGroup raw : described) {
            out.add(buildRow(account, view, region, raw, rows.get(region + "/" + raw.autoScalingGroupName()), readable).row());
        }
        return out;
    }

    private Built buildRow(CloudAccount account, AwsReadOnlyView view, String region, AutoScalingGroup raw,
                                 SpotGroup storedRow, java.util.Set<java.util.UUID> readable) {
        // The row is matched by name; a group deleted and recreated under the same name has another ARN and is a new
        // group, not the old row's state (F-UAT-01).
        SpotGroup spineRow = storedRow != null && storedRow.getProviderStableId() != null
                && !storedRow.getProviderStableId().equals(raw.autoScalingGroupARN()) ? null : storedRow;
        AwsEligibilityEvaluator.Evaluation ev = evaluator.evaluate(account, region, raw.autoScalingGroupName(), raw,
                null, EvalMode.LIST, view);
        AwsGroupFacts g = ev.group();
        // Potential savings: the best non-blocked profile at the current size, priced from caches.
        Double savings = null;
        boolean applicable = false;
        if (g != null) {
            AwsProfiles.EvaluatedProfile chosen = AwsProfiles.evaluateNamed(g.desired()).stream()
                    .filter(p -> p.preselected()).findFirst()
                    .or(() -> AwsProfiles.evaluateNamed(g.desired()).stream().filter(p -> !p.blocked()).findFirst())
                    .orElse(null);
            if (chosen != null && ev.launch() != null) {
                applicable = true;
                try {
                    savings = provider.estimate(account, g, ev, chosen.name().name().toLowerCase(java.util.Locale.ROOT),
                            chosen.spotCount()).monthlySavings();
                } catch (RuntimeException e) {
                    log.debug("list estimate failed for {}: {}", g.groupKey(), AwsErrors.classify(e));
                }
            } else if (chosen != null) {
                applicable = true; // priceable in principle, but the template read did not complete
            }
        }
        boolean externalSpot = ev.result().blockers().stream().anyMatch(b -> "EXTERNAL_SPOT".equals(b.code()));
        String state = spineRow == null ? "UNMANAGED" : spineRow.getState().name();
        // The row shows the same CONFIG_STILL_ON_GROUP rule as plans and confirm (D-23b-03 review #1).
        EligibilityResult eligibility = readable == null ? provider.withRowBlockers(ev.result(), spineRow)
                : provider.withRowBlockers(ev.result(), spineRow, readable);
        return new Built(GroupRowDto.of(spineRow == null ? null : spineRow.getId(), "AWS", region + "/" + raw.autoScalingGroupName(),
                region, raw.autoScalingGroupName(), state, spineRow != null, externalSpot,
                g == null ? null : g.desired(), g == null ? null : g.min(), g == null ? null : g.max(),
                ev.launch() == null ? null : ev.launch().instanceType(), eligibility, savings, applicable)
                .withState(spineRow), g);
    }

    private GroupListDto assemble(List<GroupRowDto> items, List<GroupListDto.FailedLocation> failed, Instant start) {
        items = new ArrayList<>(items);
        items.sort((a, b) -> a.groupKey().compareTo(b.groupKey()));
        Map<String, Integer> counts = new TreeMap<>();
        int eligible = 0;
        int blocked = 0;
        int unknown = 0;
        double total = 0;
        boolean anyPriced = false;
        for (GroupRowDto r : items) {
            if (r.removedFromAws()) {
                continue; // a removed group is listed behind its own filter and is in no count or total
            }
            if (r.enableAllowed()) {
                eligible++;
            } else {
                blocked++;
            }
            r.blockers().forEach(b -> counts.merge(b.code(), 1, Integer::sum));
            if (r.stateView() != null && r.stateView().inFallback()) {
                continue; // F9: a group on fallback shows no current savings and is left out of the totals
            }
            if (r.savingsUnknown()) {
                unknown++;
            } else if (r.monthlySavings() != null) {
                total += r.monthlySavings();
                anyPriced = true;
            }
        }
        GroupListDto.Kpis kpis = new GroupListDto.Kpis(eligible + blocked, eligible, blocked,
                anyPriced ? Math.round(total * 100.0) / 100.0 : null, unknown);
        return new GroupListDto(items, !failed.isEmpty(), failed, clock.instant(), counts, kpis);
    }

    private static Map<String, SpotGroup> rowsByKey(List<SpotGroup> spine) {
        Map<String, SpotGroup> rows = new HashMap<>();
        for (SpotGroup r : spine) {
            if (r.getState() != com.xammer.cloud.domain.autospotting.GroupState.GONE) {
                rows.put(r.getGroupKey(), r);
            }
        }
        return rows;
    }
    /** Whether a failed location's error kind is a permission problem (the UI shows guidance, never "no groups"). */
    static boolean isPermission(ErrorKind kind) {
        return kind == ErrorKind.PERMISSION;
    }
}

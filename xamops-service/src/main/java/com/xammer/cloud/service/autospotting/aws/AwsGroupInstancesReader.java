package com.xammer.cloud.service.autospotting.aws;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.GroupInstancesDto;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Filter;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.Reservation;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The instances of one Auto Scaling group with their purchase option (read only). Two calls the customer role
 * already grants: {@code autoscaling:DescribeAutoScalingGroups} for the members and their state, and
 * {@code ec2:DescribeInstances} for {@code InstanceLifecycle} and the launch time. Cached 15 s per group.
 * A failed EC2 read fails the whole call, so the list never has silent gaps.
 */
@Component
public class AwsGroupInstancesReader {

    static final Duration TTL = Duration.ofSeconds(15);
    private static final int CHUNK = 100;

    private final AwsViewSource views;
    private final AwsGroupStatusReader statusReader;
    private final Clock clock;
    private final Cache<String, GroupInstancesDto> cache = Caffeine.newBuilder()
            .maximumSize(2_000).expireAfterWrite(TTL).build();

    @org.springframework.beans.factory.annotation.Autowired
    public AwsGroupInstancesReader(AwsViewSource views, AwsGroupStatusReader statusReader) {
        this(views, statusReader, Clock.systemUTC());
    }

    AwsGroupInstancesReader(AwsViewSource views, AwsGroupStatusReader statusReader, Clock clock) {
        this.views = views;
        this.statusReader = statusReader;
        this.clock = clock;
    }

    /** The group's instances; {@code refresh} bypasses the cache. 404 NOT_FOUND, 502 CLOUD_READ_FAILED. */
    public GroupInstancesDto read(CloudAccount account, String groupKey, boolean refresh) {
        String key = account.getAwsAccountId() + "|" + account.getId() + "|" + groupKey;
        if (!refresh) {
            GroupInstancesDto cached = cache.getIfPresent(key);
            if (cached != null) {
                return cached;
            }
        }
        String[] parts = AwsEligibilityEvaluator.split(groupKey);
        GroupInstancesDto out;
        try {
            AwsReadOnlyView view = views.view(account, parts[0]);
            AutoScalingGroup g = statusReader.describeGroup(view, parts[1]).orElseThrow(() ->
                    new AutoSpottingApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Group not found."));
            out = build(groupKey, g, describe(view, g));
        } catch (AutoSpottingApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new AutoSpottingApiException(HttpStatus.BAD_GATEWAY, "CLOUD_READ_FAILED",
                    "XamOps couldn't read this group's instances right now (" + AwsErrors.classify(e).name() + ").",
                    true, null, null);
        }
        cache.put(key, out);
        return out;
    }

    private Map<String, Instance> describe(AwsReadOnlyView view, AutoScalingGroup g) {
        List<String> ids = g.instances().stream()
                .map(software.amazon.awssdk.services.autoscaling.model.Instance::instanceId).toList();
        Map<String, Instance> byId = new HashMap<>();
        for (int i = 0; i < ids.size(); i += CHUNK) {
            List<String> chunk = ids.subList(i, Math.min(ids.size(), i + CHUNK));
            String token = null;
            do {
                final String next = token;
                DescribeInstancesResponse resp = AwsErrors.read("DescribeInstances", () ->
                        view.ec2().describeInstances(DescribeInstancesRequest.builder()
                                .filters(Filter.builder().name("instance-id").values(chunk).build())
                                .nextToken(next).build()));
                for (Reservation r : resp.reservations()) {
                    for (Instance inst : r.instances()) {
                        byId.put(inst.instanceId(), inst);
                    }
                }
                token = resp.nextToken();
            } while (token != null);
        }
        return byId;
    }

    private GroupInstancesDto build(String groupKey, AutoScalingGroup g, Map<String, Instance> ec2) {
        List<GroupInstancesDto.Item> items = new ArrayList<>();
        int spot = 0;
        int onDemand = 0;
        int unknown = 0;
        for (var a : g.instances()) {
            Instance e = ec2.get(a.instanceId());
            String lifecycle;
            if (e == null) {
                lifecycle = "UNKNOWN";
                unknown++;
            } else if ("spot".equals(e.instanceLifecycleAsString())) {
                lifecycle = "SPOT";
                spot++;
            } else {
                lifecycle = "ON_DEMAND";
                onDemand++;
            }
            String type = a.instanceType() != null ? a.instanceType() : e == null ? null : e.instanceTypeAsString();
            items.add(new GroupInstancesDto.Item(a.instanceId(), type, lifecycle, a.availabilityZone(),
                    a.lifecycleStateAsString(), a.healthStatus(), e == null ? null : e.launchTime(),
                    a.protectedFromScaleIn()));
        }
        return new GroupInstancesDto(groupKey, clock.instant(),
                new GroupInstancesDto.Summary(items.size(), onDemand, spot, unknown), items);
    }
}

package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.service.autospotting.aws.AwsLaunchEventRecorder.InstanceFact;
import com.xammer.cloud.service.autospotting.aws.AwsLaunchEventRecorder.InstanceFactsLookup;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Filter;
import software.amazon.awssdk.services.ec2.model.Reservation;

import java.util.HashMap;
import java.util.Map;

/** Builds the EC2 facts lookup of a read-only view: one {@code DescribeInstances} by instance id (read only). */
public final class AwsInstanceFactsLookup {
    private AwsInstanceFactsLookup() {
    }

    public static InstanceFactsLookup of(AwsReadOnlyView view) {
        return ids -> {
            Map<String, InstanceFact> out = new HashMap<>();
            String token = null;
            do {
                final String next = token;
                DescribeInstancesResponse resp = view.ec2().describeInstances(DescribeInstancesRequest.builder()
                        .filters(Filter.builder().name("instance-id").values(ids).build()).nextToken(next).build());
                for (Reservation r : resp.reservations()) {
                    for (software.amazon.awssdk.services.ec2.model.Instance i : r.instances()) {
                        String zone = i.placement() == null ? null : i.placement().availabilityZone();
                        String lifecycle = i.instanceLifecycleAsString();
                        // An On-Demand instance has no lifecycle value; record it as such so it is priced On-Demand.
                        out.put(i.instanceId(), new InstanceFact(i.instanceTypeAsString(),
                                lifecycle == null || lifecycle.isBlank() ? "on-demand" : lifecycle, zone));
                    }
                }
                token = resp.nextToken();
            } while (token != null);
            return out;
        };
    }
}

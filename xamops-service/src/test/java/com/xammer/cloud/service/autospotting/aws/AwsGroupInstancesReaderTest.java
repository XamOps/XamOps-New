package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.GroupInstancesDto;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;
import software.amazon.awssdk.services.autoscaling.model.Instance;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;
import software.amazon.awssdk.services.ec2.model.Reservation;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

/** The group instances read: purchase option per instance, counts, chunking, cache and errors. */
class AwsGroupInstancesReaderTest {

    private static final Instant LAUNCH = Instant.parse("2026-11-17T08:00:00Z");
    private final CloudAccount account = FakeAws.account();
    private FakeAws aws;
    private AwsGroupInstancesReader reader;

    private void setUp(AutoScalingGroup g, Set<String> spot, Set<String> missing) {
        aws = new FakeAws().happyPath(g);
        doAnswer(inv -> {
            DescribeInstancesRequest r = inv.getArgument(0);
            List<software.amazon.awssdk.services.ec2.model.Instance> out = new ArrayList<>();
            for (String id : r.filters().get(0).values()) {
                if (missing.contains(id)) {
                    continue;
                }
                var b = software.amazon.awssdk.services.ec2.model.Instance.builder().instanceId(id)
                        .instanceType("m5.large").launchTime(LAUNCH);
                if (spot.contains(id)) {
                    b.instanceLifecycle("spot");
                }
                out.add(b.build());
            }
            return DescribeInstancesResponse.builder().reservations(Reservation.builder().instances(out).build()).build();
        }).when(aws.ec2).describeInstances(any(DescribeInstancesRequest.class));
        reader = new AwsGroupInstancesReader((a, region) -> aws.view(), new AwsGroupStatusReader(),
                Clock.fixed(Instant.parse("2026-11-17T10:00:00Z"), ZoneOffset.UTC));
    }

    private static Instance member(String id, String state, String health) {
        return Instance.builder().instanceId(id).instanceType("m5.large").availabilityZone(FakeAws.AZ_A)
                .lifecycleState(state).healthStatus(health).protectedFromScaleIn(false).build();
    }

    @Test
    void oneOnDemandAndOneSpotGiveTheSummaryAndTheLifecyclePerRow() {
        setUp(FakeAws.asg("web-asg").instances(member("i-1", "InService", "Healthy"), member("i-2", "InService", "Healthy"))
                .build(), Set.of("i-2"), Set.of());
        GroupInstancesDto dto = reader.read(account, "ap-south-1/web-asg", false);
        assertThat(dto.summary()).isEqualTo(new GroupInstancesDto.Summary(2, 1, 1, 0));
        assertThat(dto.items()).extracting(GroupInstancesDto.Item::lifecycle).containsExactly("ON_DEMAND", "SPOT");
        GroupInstancesDto.Item first = dto.items().get(0);
        assertThat(first.instanceType()).isEqualTo("m5.large");
        assertThat(first.availabilityZone()).isEqualTo(FakeAws.AZ_A);
        assertThat(first.lifecycleState()).isEqualTo("InService");
        assertThat(first.healthStatus()).isEqualTo("Healthy");
        assertThat(first.launchTime()).isEqualTo(LAUNCH);
        assertThat(dto.groupKey()).isEqualTo("ap-south-1/web-asg");
        aws.assertReadOnly();
    }

    @Test
    void aLaunchConfigurationGroupWithPendingAndTerminatingInstancesIsListed() {
        setUp(FakeAws.asg("web-asg").launchTemplate((software.amazon.awssdk.services.autoscaling.model.LaunchTemplateSpecification) null)
                .launchConfigurationName("lc-1")
                .instances(member("i-1", "Pending", "Healthy"), member("i-2", "Terminating", "Unhealthy")).build(),
                Set.of(), Set.of());
        GroupInstancesDto dto = reader.read(account, "ap-south-1/web-asg", false);
        assertThat(dto.items()).extracting(GroupInstancesDto.Item::lifecycleState).containsExactly("Pending", "Terminating");
        assertThat(dto.items()).extracting(GroupInstancesDto.Item::healthStatus).containsExactly("Healthy", "Unhealthy");
    }

    @Test
    void anInstanceEc2DidNotReturnIsUnknown() {
        setUp(FakeAws.asg("web-asg").instances(member("i-1", "InService", "Healthy"), member("i-9", "Pending", "Healthy"))
                .build(), Set.of(), Set.of("i-9"));
        GroupInstancesDto dto = reader.read(account, "ap-south-1/web-asg", false);
        assertThat(dto.summary()).isEqualTo(new GroupInstancesDto.Summary(2, 1, 0, 1));
        assertThat(dto.items().get(1).lifecycle()).isEqualTo("UNKNOWN");
        assertThat(dto.items().get(1).launchTime()).isNull();
    }

    @Test
    void moreThanOneHundredInstancesAreReadInChunks() {
        List<Instance> members = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            members.add(member("i-" + i, "InService", "Healthy"));
        }
        setUp(FakeAws.asg("web-asg").instances(members).build(), Set.of("i-3"), Set.of());
        GroupInstancesDto dto = reader.read(account, "ap-south-1/web-asg", false);
        assertThat(dto.summary()).isEqualTo(new GroupInstancesDto.Summary(150, 149, 1, 0));
        assertThat(aws.calls("describeInstances")).isEqualTo(2);
    }

    @Test
    void aMissingGroupIsNotFound() {
        setUp(FakeAws.asg("web-asg").build(), Set.of(), Set.of());
        assertThatThrownBy(() -> reader.read(account, "ap-south-1/other", false))
                .isInstanceOfSatisfying(AutoSpottingApiException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("NOT_FOUND");
                    assertThat(e.getStatus().value()).isEqualTo(404);
                });
    }

    @Test
    void anEc2FailureFailsTheWholeCallWithCloudReadFailed() {
        setUp(FakeAws.asg("web-asg").build(), Set.of(), Set.of());
        doThrow(Ec2Exception.builder().statusCode(403).message("denied").build())
                .when(aws.ec2).describeInstances(any(DescribeInstancesRequest.class));
        assertThatThrownBy(() -> reader.read(account, "ap-south-1/web-asg", false))
                .isInstanceOfSatisfying(AutoSpottingApiException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("CLOUD_READ_FAILED");
                    assertThat(e.getStatus().value()).isEqualTo(502);
                    assertThat(e.getMessage()).contains("PERMISSION");
                });
    }

    @Test
    void aSecondReadWithinTheTtlIsCachedAndRefreshBypassesIt() {
        setUp(FakeAws.asg("web-asg").build(), Set.of(), Set.of());
        reader.read(account, "ap-south-1/web-asg", false);
        reader.read(account, "ap-south-1/web-asg", false);
        assertThat(aws.calls("describeInstances")).isEqualTo(1);
        reader.read(account, "ap-south-1/web-asg", true);
        assertThat(aws.calls("describeInstances")).isEqualTo(2);
    }
}

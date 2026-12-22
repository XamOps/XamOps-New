package com.xammer.cloud.service.autospotting.aws;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.autoscaling.model.InstanceRequirements;
import software.amazon.awssdk.services.autoscaling.model.InstancesDistribution;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplate;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplateOverrides;
import software.amazon.awssdk.services.autoscaling.model.LaunchTemplateSpecification;
import software.amazon.awssdk.services.autoscaling.model.MixedInstancesPolicy;
import static org.assertj.core.api.Assertions.assertThat;
/** Verification of a plan target for an attribute-based group (PD-20a): it is checked, never skipped. */
class AwsOwnedFieldsAttributeBasedTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static LaunchTemplateOverrides requirements(int vcpu) {
        return LaunchTemplateOverrides.builder().instanceRequirements(InstanceRequirements.builder()
                .vCpuCount(r -> r.min(vcpu).max(vcpu)).memoryMiB(r -> r.min(8192).max(16384)).build()).build();
    }
    private static AwsGroupFacts group(LaunchTemplateOverrides... overrides) {
        return AwsGroupFacts.from(FakeAws.REGION, FakeAws.asg("web-asg").launchTemplate((LaunchTemplateSpecification) null)
                .capacityRebalance(true)
                .mixedInstancesPolicy(MixedInstancesPolicy.builder().launchTemplate(LaunchTemplate.builder()
                        .launchTemplateSpecification(LaunchTemplateSpecification.builder().launchTemplateId("lt-0abc")
                                .version("$Default").build()).overrides(overrides).build())
                        .instancesDistribution(InstancesDistribution.builder().onDemandAllocationStrategy("prioritized")
                                .onDemandBaseCapacity(1).onDemandPercentageAboveBaseCapacity(50).build()).build()).build());
    }
    private static JsonNode target(String key, String types) throws Exception {
        return JSON.readTree("{\"shape\":\"MIXED_INSTANCES_POLICY\",\"overrides\":" + types + ",\"capacityRebalance\":true,"
                + "\"instancesDistribution\":{\"onDemandBaseCapacity\":1,\"onDemandPercentageAboveBaseCapacity\":50},"
                + "\"instanceRequirements\":\"" + key + "\"}");
    }
    private static final LaunchTemplateOverrides M5 = LaunchTemplateOverrides.builder().instanceType("m5.large").build();
    private static final LaunchTemplateOverrides M6A = LaunchTemplateOverrides.builder().instanceType("m6a.large").build();
    @Test
    void anUnchangedGroupMatches() throws Exception {
        AwsGroupFacts live = group(M5, requirements(2));
        assertThat(AwsOwnedFields.mismatches(live, target(live.instanceRequirementsKey(), "[\"m5.large\"]"))).isEmpty();
    }
    @Test
    void changedRequirementsAndAnAddedConcreteTypeAreMismatches() throws Exception {
        String planned = group(M5, requirements(2)).instanceRequirementsKey();
        assertThat(AwsOwnedFields.mismatches(group(M5, requirements(4)), target(planned, "[\"m5.large\"]")))
                .containsExactly("instanceRequirements");
        assertThat(AwsOwnedFields.mismatches(group(M5, M6A, requirements(2)), target(planned, "[\"m5.large\"]")))
                .containsExactly("overrides");
    }
}

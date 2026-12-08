package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.service.inventory.InventoryProjectionService;
import com.xammer.cloud.xampulse.dto.XpInstanceCandidate;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeRegionsResponse;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.InstanceState;
import software.amazon.awssdk.services.ec2.model.InstanceStateName;
import software.amazon.awssdk.services.ec2.model.Region;
import software.amazon.awssdk.services.ec2.model.Reservation;
import software.amazon.awssdk.services.ec2.paginators.DescribeInstancesIterable;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.SsmException;
import software.amazon.awssdk.services.ssm.paginators.DescribeInstanceInformationIterable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InstanceCandidateSsmCompletenessTest {

    private static final String REGION = "ap-south-1";
    private static final String INSTANCE = "i-0123456789abcdef0";
    private final InventoryProjectionService inventory = mock(InventoryProjectionService.class);
    private final AwsClientProvider aws = mock(AwsClientProvider.class);
    private final Ec2Client ec2 = mock(Ec2Client.class);
    private final SsmClient ssm = mock(SsmClient.class);
    private final XpAgentRepository agents = mock(XpAgentRepository.class);
    private final XpAccountRegionRepository regions = mock(XpAccountRegionRepository.class);
    private final CloudAccount account = new CloudAccount();

    @BeforeEach
    void setUp() {
        account.setId(7L);
        when(inventory.isFresh(7L)).thenReturn(false);
        when(aws.getEc2Client(any(), any())).thenReturn(ec2);
        when(aws.getSsmClient(any(), eq(REGION))).thenReturn(ssm);
        when(ec2.describeRegions()).thenReturn(DescribeRegionsResponse.builder()
                .regions(Region.builder().regionName(REGION).build()).build());
        DescribeInstancesIterable pages = mock(DescribeInstancesIterable.class);
        when(ec2.describeInstancesPaginator()).thenReturn(pages);
        Instance instance = Instance.builder().instanceId(INSTANCE)
                .state(InstanceState.builder().name(InstanceStateName.RUNNING).build()).build();
        when(pages.reservations()).thenReturn(() -> List.of(
                Reservation.builder().instances(instance).build()).iterator());
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of());
        when(regions.findByCloudAccountId(7L)).thenReturn(List.of());
    }

    @Test
    void anSsmDescribeDenialProducesUnknownInsteadOfAFalseOfflineClaim() {
        when(ssm.describeInstanceInformationPaginator()).thenThrow(SsmException.builder()
                .statusCode(403).message("AccessDenied: ssm:DescribeInstanceInformation").build());
        InstanceCandidateService service = new InstanceCandidateService(inventory, aws, agents, regions);

        XpInstanceCandidate candidate = service.candidates(account).get(0);

        assertEquals(INSTANCE, candidate.instanceId());
        assertNull(candidate.ssmManaged());
    }

    @Test
    void aCompleteSsmLookupWithNoOnlineNodeStillProducesFalse() {
        DescribeInstanceInformationIterable pages = mock(DescribeInstanceInformationIterable.class);
        when(ssm.describeInstanceInformationPaginator()).thenReturn(pages);
        when(pages.instanceInformationList()).thenReturn(() -> List.<software.amazon.awssdk.services.ssm.model.InstanceInformation>of().iterator());
        InstanceCandidateService service = new InstanceCandidateService(inventory, aws, agents, regions);

        XpInstanceCandidate candidate = service.candidates(account).get(0);

        assertEquals(Boolean.FALSE, candidate.ssmManaged());
    }
}

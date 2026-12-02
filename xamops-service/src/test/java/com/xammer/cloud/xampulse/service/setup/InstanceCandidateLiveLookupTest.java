package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.service.inventory.InventoryProjectionService;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.InstanceState;
import software.amazon.awssdk.services.ec2.model.InstanceStateName;
import software.amazon.awssdk.services.ec2.model.Reservation;
import software.amazon.awssdk.services.ec2.model.Tag;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The direct AWS lookup behind tag targeting: it sees what the inventory has not yet, and it is cached and capped. */
class InstanceCandidateLiveLookupTest {

    private static final String TAGGED = "i-0123456789abcdef0";
    private final AwsClientProvider aws = mock(AwsClientProvider.class);
    private final Ec2Client ec2 = mock(Ec2Client.class);
    private final CloudAccount account = new CloudAccount();
    private InstanceCandidateService service;

    @BeforeEach
    void setUp() {
        account.setId(7L);
        when(aws.getEc2Client(any(), eq("ap-south-1"))).thenReturn(ec2);
        when(ec2.describeInstances(org.mockito.ArgumentMatchers.<Consumer<DescribeInstancesRequest.Builder>>any())).thenAnswer(inv -> {
            DescribeInstancesRequest.Builder b = DescribeInstancesRequest.builder();
            inv.<Consumer<DescribeInstancesRequest.Builder>>getArgument(0).accept(b);
            if (!b.build().instanceIds().contains(TAGGED)) {
                throw Ec2Exception.builder().message("The instance ID does not exist (InvalidInstanceID.NotFound)").build();
            }
            Instance i = Instance.builder().instanceId(TAGGED).state(InstanceState.builder().name(InstanceStateName.RUNNING).build())
                    .tags(Tag.builder().key("Name").value("xamops-prod-app-10jun").build(), Tag.builder().key("xamops:observe").value("true").build())
                    .build();
            return DescribeInstancesResponse.builder().reservations(Reservation.builder().instances(i).build()).build();
        });
        service = new InstanceCandidateService(mock(InventoryProjectionService.class), aws, mock(XpAgentRepository.class),
                mock(XpAccountRegionRepository.class));
    }

    @Test
    void seesTheInstanceAndItsTagsAsAwsHasThemNowAndAsksOnlyOnce() {
        var found = service.liveLookup(account, TAGGED, "ap-south-1", false);
        assertTrue(found.isPresent());
        assertEquals("true", found.get().seen().tags().get("xamops:observe"));
        assertEquals("xamops-prod-app-10jun", found.get().seen().name());
        assertEquals("ap-south-1", found.get().seen().region());
        service.liveLookup(account, TAGGED, "ap-south-1", false);
        verify(ec2, times(1)).describeInstances(org.mockito.ArgumentMatchers.<Consumer<DescribeInstancesRequest.Builder>>any());
    }

    @Test
    void anUnknownInstanceIsNotCoveredAndMadeUpIdsCannotDriveMoreThanTheBudget() {
        assertFalse(service.liveLookup(account, "i-0ffffffffffffffff", "ap-south-1", false).isPresent());
        for (int n = 1; n < InstanceCandidateService.LIVE_LOOKUPS_PER_MINUTE + 10; n++) {
            service.liveLookup(account, String.format("i-0%016x", n), "ap-south-1", false);
        }
        verify(ec2, times(InstanceCandidateService.LIVE_LOOKUPS_PER_MINUTE))
                .describeInstances(org.mockito.ArgumentMatchers.<Consumer<DescribeInstancesRequest.Builder>>any());
    }
}

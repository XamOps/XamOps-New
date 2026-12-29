package com.xammer.cloud.service;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.ResourceDetailDto;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.service.aws.CloudTrailLookupService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudtrail.model.Event;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsRequest;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsResponse;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The resource page's CloudTrail read shares the XamPulse LookupEvents budget, and never breaks for it. */
class ResourceDetailServiceCloudTrailPermitTest {

    private AwsClientProvider aws;
    private CloudTrailClient client;
    private ResourceDetailService service;
    private CloudAccount account;

    @BeforeEach
    void setUp() {
        aws = mock(AwsClientProvider.class);
        client = mock(CloudTrailClient.class);
        when(aws.getCloudTrailClient(any(), anyString())).thenReturn(client);
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(LookupEventsResponse.builder()
                .events(Event.builder().eventId("e1").eventName("StartInstances").eventTime(Instant.now())
                        .username("alice").readOnly("false").build())
                .build());
        service = new ResourceDetailService(mock(CloudAccountRepository.class), aws, mock(CloudListService.class),
                mock(MetricsService.class));
        account = new CloudAccount();
        account.setId(42L);
        account.setAwsAccountId("123456789012");
    }

    @SuppressWarnings("unchecked")
    private List<ResourceDetailDto.CloudTrailEventDto> events() throws Exception {
        Method m = ResourceDetailService.class.getDeclaredMethod("getCloudTrailEventsForResource",
                CloudAccount.class, String.class, String.class);
        m.setAccessible(true);
        return ((CompletableFuture<List<ResourceDetailDto.CloudTrailEventDto>>) m.invoke(service, account, "i-0abc", "eu-west-1")).join();
    }

    @Test
    void takesAPermitAndStillCallsWhenNoneIsFree() throws Exception {
        CloudTrailLookupService lookup = mock(CloudTrailLookupService.class);
        when(lookup.acquire(anyString(), anyString(), any())).thenReturn(false);
        service.setCloudTrailLookup(lookup);
        service.setShareCloudTrailBudget(true);

        assertThat(events()).hasSize(1);

        verify(lookup).acquire("123456789012", "eu-west-1", Duration.ofSeconds(2));
        verify(client).lookupEvents(any(LookupEventsRequest.class));
    }

    @Test
    void withTheSecurityFlagOffTakesNoPermit() throws Exception {
        CloudTrailLookupService lookup = mock(CloudTrailLookupService.class);
        service.setCloudTrailLookup(lookup);
        assertThat(events()).hasSize(1);
        org.mockito.Mockito.verifyNoInteractions(lookup);
        verify(client).lookupEvents(any(LookupEventsRequest.class));
    }

    @Test
    void worksWithoutTheBean() throws Exception {
        assertThat(events()).hasSize(1);
        verify(client).lookupEvents(any(LookupEventsRequest.class));
    }
}

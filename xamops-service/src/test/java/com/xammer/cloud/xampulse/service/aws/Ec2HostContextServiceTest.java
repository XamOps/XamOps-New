package com.xammer.cloud.xampulse.service.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.alert.AlertValueText;
import com.xammer.cloud.xampulse.service.alert.HostNames;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstanceStatusRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstanceStatusResponse;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;
import software.amazon.awssdk.services.ec2.model.EventCode;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.InstanceState;
import software.amazon.awssdk.services.ec2.model.InstanceStateName;
import software.amazon.awssdk.services.ec2.model.InstanceStatus;
import software.amazon.awssdk.services.ec2.model.InstanceStatusDetails;
import software.amazon.awssdk.services.ec2.model.InstanceStatusEvent;
import software.amazon.awssdk.services.ec2.model.InstanceStatusSummary;
import software.amazon.awssdk.services.ec2.model.Reservation;
import software.amazon.awssdk.services.ec2.model.StatusName;
import software.amazon.awssdk.services.ec2.model.StatusType;
import software.amazon.awssdk.services.ec2.model.SummaryStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class Ec2HostContextServiceTest {

    private static final String HOST = "i-0123456789abcdef0";
    private static final Instant NOW = Instant.parse("2026-12-26T10:45:00Z");

    private AwsClientProvider aws;
    private Ec2FactsService facts;
    private CloudAccountRepository accounts;
    private IncidentService incidents;
    private Ec2Client ec2;
    private CloudAccount mine;
    private CloudAccount other;
    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);
    private Ec2HostContextService service;

    @BeforeEach
    void setUp() {
        aws = mock(AwsClientProvider.class);
        facts = mock(Ec2FactsService.class);
        accounts = mock(CloudAccountRepository.class);
        incidents = mock(IncidentService.class);
        ec2 = mock(Ec2Client.class);
        mine = account(7L, "111111111111");
        other = account(8L, "222222222222");
        when(accounts.findById(7L)).thenReturn(Optional.of(mine));
        when(accounts.findById(8L)).thenReturn(Optional.of(other));
        when(facts.regionOf(any(), anyString(), any())).thenReturn("ap-south-1");
        when(aws.getEc2Client(any(), anyString())).thenReturn(ec2);
        Clock clock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        service = new Ec2HostContextService(aws, facts, accounts, incidents, clock);
        service.useExecutor(Runnable::run);
    }

    private static CloudAccount account(Long id, String awsId) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setAwsAccountId(awsId);
        a.setProvider("AWS");
        return a;
    }

    private void instance(String state, String reason) {
        Instance i = Instance.builder().instanceId(HOST).state(InstanceState.builder().name(state).build())
                .stateTransitionReason(reason).build();
        when(ec2.describeInstances(any(DescribeInstancesRequest.class))).thenReturn(DescribeInstancesResponse.builder()
                .reservations(Reservation.builder().instances(i).build()).build());
    }

    private void status(String system, String inst, Instant impairedSince, InstanceStatusEvent... events) {
        InstanceStatusSummary sys = InstanceStatusSummary.builder().status(system).details(InstanceStatusDetails.builder()
                .name(StatusName.REACHABILITY).status("impaired".equals(system) ? StatusType.FAILED : StatusType.PASSED)
                .impairedSince("impaired".equals(system) ? impairedSince : null).build()).build();
        InstanceStatusSummary os = InstanceStatusSummary.builder().status(inst).details(InstanceStatusDetails.builder()
                .name(StatusName.REACHABILITY).status("impaired".equals(inst) ? StatusType.FAILED : StatusType.PASSED)
                .impairedSince("impaired".equals(inst) ? impairedSince : null).build()).build();
        when(ec2.describeInstanceStatus(any(DescribeInstanceStatusRequest.class))).thenReturn(DescribeInstanceStatusResponse.builder()
                .instanceStatuses(InstanceStatus.builder().instanceId(HOST).systemStatus(sys).instanceStatus(os).events(events).build()).build());
    }

    private String recorded() {
        var text = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(incidents).recordContext(eq(7L), eq(42L), eq(HOST), text.capture());
        return text.getValue();
    }

    private static Ec2Exception ec2Error(String code, int status) {
        return (Ec2Exception) Ec2Exception.builder().statusCode(status)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).errorMessage(code).build()).build();
    }

    @Test
    void stoppedByAUserIsLikelyIntentionalAndSaysWhen() {
        instance("stopped", "User initiated (2026-12-26 10:42:00 GMT)");
        service.onHostDown(7L, 42L, HOST);
        String text = recorded();
        assertTrue(text.startsWith("EC2 status for " + HOST + ": stopped (User initiated (2026-12-26 10:42:00 GMT))"), text);
        assertTrue(text.contains("stopped on purpose"), text);
        verify(ec2, never()).describeInstanceStatus(any(DescribeInstanceStatusRequest.class));
        assertEquals(Ec2HostContext.STOPPED, service.lookup(mine, HOST).outcome());
    }

    @Test
    void stoppingIsTreatedAsStopped() {
        instance("stopping", null);
        assertEquals(Ec2HostContext.STOPPED, service.lookup(mine, HOST).outcome());
    }

    @Test
    void terminatedAndShuttingDownAndMissingSayTheHostIsGone() {
        instance("terminated", "User initiated (2026-12-26 09:00:00 GMT)");
        service.onHostDown(7L, 42L, HOST);
        String text = recorded();
        assertTrue(text.contains("terminated"), text);
        assertTrue(text.contains("The host is gone"), text);

        assertEquals(Ec2HostContext.GONE, Ec2HostContextService.classify(HOST, Instance.builder()
                .state(InstanceState.builder().name(InstanceStateName.SHUTTING_DOWN).build()).build(), null, NOW).outcome());

        reset(ec2);
        when(ec2.describeInstances(any(DescribeInstancesRequest.class))).thenThrow(ec2Error("InvalidInstanceID.NotFound", 400));
        now.set(NOW.plus(Duration.ofMinutes(11)));
        Ec2HostContext gone = service.lookup(mine, HOST);
        assertEquals(Ec2HostContext.GONE, gone.outcome());
        assertTrue(AlertValueText.ec2Status(gone).startsWith("the instance no longer exists"));
    }

    @Test
    void systemCheckFailedIsAnAwsHostProblemFixedByStopAndStart() {
        instance("running", "");
        status("impaired", "ok", Instant.parse("2026-12-26T10:41:00Z"));
        service.onHostDown(7L, 42L, HOST);
        String text = recorded();
        assertTrue(text.contains("running, system status check failed since 10:41 UTC"), text);
        assertTrue(text.contains("AWS hardware or host problem"), text);
        assertTrue(text.contains("Stop and start the instance"), text);
    }

    @Test
    void instanceCheckFailedMeansTheOsIsNotRespondingTryAReboot() {
        instance("running", "");
        status("ok", "impaired", Instant.parse("2026-12-26T10:41:00Z"));
        service.onHostDown(7L, 42L, HOST);
        String text = recorded();
        assertTrue(text.contains("running, instance status check failed since 10:41 UTC"), text);
        assertTrue(text.contains("The OS is not responding"), text);
        assertTrue(text.contains("Try a reboot and check the system log"), text);
        assertEquals(" EC2 says: running, instance status check failed since 10:41 UTC. The OS is not responding (hung or crashed)"
                + " or its network config is broken. Try a reboot and check the system log.", service.knownSentence(7L, 42L, HOST));
    }

    @Test
    void bothChecksOkMeansTheAgentCannotReport() {
        instance("running", "");
        status("ok", "ok", null);
        service.onHostDown(7L, 42L, HOST);
        String text = recorded();
        assertTrue(text.contains("running, both status checks ok"), text);
        assertTrue(text.contains("agent cannot report"), text);
        assertTrue(text.contains("Check the agent service and outbound network"), text);
        verify(ec2).describeInstanceStatus(argThat((DescribeInstanceStatusRequest r) ->
                Boolean.TRUE.equals(r.includeAllInstances()) && r.instanceIds().equals(java.util.List.of(HOST))));
    }

    @Test
    void scheduledEventsSayWhichAndWhenAndFinishedOnesAreLeftOut() {
        instance("running", "");
        status("ok", "ok", null,
                InstanceStatusEvent.builder().code(EventCode.SYSTEM_MAINTENANCE).description("Scheduled host maintenance")
                        .notBefore(Instant.parse("2026-12-28T02:00:00Z")).build(),
                InstanceStatusEvent.builder().code(EventCode.INSTANCE_REBOOT).description("[Completed] Reboot").build());
        service.onHostDown(7L, 42L, HOST);
        String text = recorded();
        assertTrue(text.contains("Scheduled: host maintenance from 2026-12-28 02:00 UTC (Scheduled host maintenance)."), text);
        assertFalse(text.contains("Completed"), text);
    }

    @Test
    void accessDeniedIsSaidAndNothingElseChanges() {
        when(ec2.describeInstances(any(DescribeInstancesRequest.class))).thenThrow(ec2Error("UnauthorizedOperation", 403));
        service.onHostDown(7L, 42L, HOST);
        String text = recorded();
        assertTrue(text.startsWith("EC2 status could not be read for " + HOST + ": the account's role is not allowed"), text);
        assertEquals(" EC2 status could not be read: the account's role is not allowed to read it"
                + " (ec2:DescribeInstances, ec2:DescribeInstanceStatus).", service.knownSentence(7L, 42L, HOST));
        verify(incidents, only()).recordContext(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void throttledIsSaid() {
        when(ec2.describeInstances(any(DescribeInstancesRequest.class))).thenThrow(ec2Error("RequestLimitExceeded", 503));
        service.onHostDown(7L, 42L, HOST);
        assertTrue(recorded().endsWith(": AWS throttled the request."));
    }

    @Test
    void unknownRegionAndARoleThatCannotBeAssumedAreSaid() {
        when(facts.regionOf(any(), anyString(), any())).thenThrow(XamPulseException.notFound());
        service.onHostDown(7L, 42L, HOST);
        assertTrue(recorded().endsWith(": the instance's region is not known."));
        verifyNoInteractions(aws);

        reset(facts);
        when(facts.regionOf(any(), anyString(), any())).thenReturn("ap-south-1");
        when(aws.getEc2Client(any(), anyString())).thenThrow(new IllegalStateException("sts"));
        now.set(NOW.plus(Duration.ofMinutes(11)));
        Ec2HostContext c = service.lookup(mine, HOST);
        assertEquals(Ec2HostContext.UNREADABLE, c.outcome());
        assertTrue(c.error().startsWith("could not connect to the account"));
    }

    @Test
    void oncePerInstancePerIncidentAndNotAgainWithinTenMinutes() {
        instance("running", "");
        status("ok", "ok", null);
        service.onHostDown(7L, 42L, HOST);
        service.onHostDown(7L, 42L, HOST); // the next host-down minute on the same incident
        service.onHostDown(7L, 42L, HOST);
        verify(ec2, times(1)).describeInstances(any(DescribeInstancesRequest.class));
        verify(incidents, times(1)).recordContext(eq(7L), eq(42L), eq(HOST), anyString());

        // A flapping host opens a new incident 5 minutes later: the read is reused, EC2 is not asked again.
        now.set(NOW.plus(Duration.ofMinutes(5)));
        service.onHostDown(7L, 43L, HOST);
        verify(ec2, times(1)).describeInstances(any(DescribeInstancesRequest.class));
        verify(incidents).recordContext(eq(7L), eq(43L), eq(HOST), anyString());

        // After ten minutes a new incident reads EC2 again, once.
        now.set(NOW.plus(Duration.ofMinutes(11)));
        service.onHostDown(7L, 44L, HOST);
        service.onHostDown(7L, 44L, HOST);
        verify(ec2, times(2)).describeInstances(any(DescribeInstancesRequest.class));
    }

    @Test
    void aSlowEc2CallNeverHoldsUpTheCaller() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch recordedLatch = new CountDownLatch(1);
        when(ec2.describeInstances(any(DescribeInstancesRequest.class))).thenAnswer(inv -> {
            release.await(10, TimeUnit.SECONDS);
            return DescribeInstancesResponse.builder().reservations(Reservation.builder().instances(Instance.builder()
                    .instanceId(HOST).state(InstanceState.builder().name("stopped").build()).build()).build()).build();
        });
        when(incidents.recordContext(anyLong(), anyLong(), anyString(), anyString())).thenAnswer(inv -> {
            recordedLatch.countDown();
            return true;
        });
        Ec2HostContextService pooled = new Ec2HostContextService(aws, facts, accounts, incidents);
        try {
            long start = System.nanoTime();
            pooled.onHostDown(7L, 42L, HOST);
            long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(tookMs < 1000, "onHostDown waited for EC2: " + tookMs + " ms");
            verify(incidents, never()).recordContext(anyLong(), anyLong(), anyString(), anyString());
            release.countDown();
            assertTrue(recordedLatch.await(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pooled.shutdown();
        }
    }

    @Test
    void insideATransactionTheReadWaitsForTheCommit() {
        instance("stopped", null);
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service.onHostDown(7L, 42L, HOST);
            verifyNoInteractions(aws, incidents);
            for (var s : org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()) {
                s.afterCommit();
            }
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        assertTrue(recorded().contains("stopped"));
    }

    @Test
    void azureHostsAndAzureAccountsAreLeftAlone() {
        service.onHostDown(7L, 42L, "azure-vm-3f2504e0-4f89-11d3-9a0c-0305e82c3301");
        CloudAccount azure = new CloudAccount();
        azure.setId(9L);
        azure.setProvider("Azure");
        azure.setAzureSubscriptionId("sub-1");
        when(accounts.findById(9L)).thenReturn(Optional.of(azure));
        service.onHostDown(9L, 50L, HOST);
        assertNull(service.statusFor(9L, HOST));
        assertNull(service.knownSentence(9L, 50L, HOST));
        verifyNoInteractions(aws, facts, incidents);
    }

    @Test
    void readsOnlyWithTheIncidentsOwnAccount() {
        instance("running", "");
        status("ok", "ok", null);
        service.onHostDown(7L, 42L, HOST);
        verify(aws).getEc2Client(same(mine), eq("ap-south-1"));
        verify(facts).regionOf(same(mine), eq(HOST), isNull());
        verify(aws, never()).getEc2Client(same(other), anyString());
        verify(facts, never()).regionOf(same(other), anyString(), any());
        verify(incidents, never()).recordContext(eq(8L), anyLong(), anyString(), anyString());

        // The other account's read of the same instance id is its own: a separate read with its own credentials,
        // never the first account's cached answer.
        service.onHostDown(8L, 99L, HOST);
        verify(aws).getEc2Client(same(other), eq("ap-south-1"));
        verify(ec2, times(2)).describeInstances(any(DescribeInstancesRequest.class));
    }

    @Test
    void theEventNamesTheHost() {
        HostNames names = mock(HostNames.class);
        when(names.nameOf(7L, HOST)).thenReturn("web-prod-1");
        service.setHostNames(names);
        instance("running", "");
        status("ok", "impaired", Instant.parse("2026-12-26T10:41:00Z"));
        service.onHostDown(7L, 42L, HOST);
        assertTrue(recorded().startsWith("EC2 status for web-prod-1 (" + HOST + "): running, instance status check failed"));
    }
}

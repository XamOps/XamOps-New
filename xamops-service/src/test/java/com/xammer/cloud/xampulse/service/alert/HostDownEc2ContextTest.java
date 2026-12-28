package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import com.xammer.cloud.xampulse.service.aws.Ec2HostContextService;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The host-down path with the EC2 context: the incident, its severity and its email are as without it. */
class HostDownEc2ContextTest {
    private static final String HOST = "i-0123456789abcdef0";
    private final Instant start = Instant.parse("2026-02-01T10:00:00Z");
    private XpAccountConfigRepository configs;
    private ConditionEvaluator conditions;
    private XpPredefinedAlertStateRepository states;
    private IncidentService incidents;
    private ChannelService channels;
    private NotificationRouter router;
    private PredefinedAlertCatalog catalog;
    private final Map<String, XpPredefinedAlertState> stateStore = new HashMap<>();
    private final AtomicLong stateIds = new AtomicLong();
    private XpIncident incident;
    private boolean cpuToo;

    @BeforeEach
    void setUp() {
        configs = mock(XpAccountConfigRepository.class);
        conditions = mock(ConditionEvaluator.class);
        ChangeIntelligenceService changes = mock(ChangeIntelligenceService.class);
        states = mock(XpPredefinedAlertStateRepository.class);
        incidents = mock(IncidentService.class);
        channels = mock(ChannelService.class);
        router = mock(NotificationRouter.class);
        catalog = new PredefinedAlertCatalog(new HealthScoreService());
        XpAccountConfig connected = new XpAccountConfig();
        connected.setCloudAccountId(7L);
        connected.setState("CONNECTED");
        when(configs.findAll()).thenReturn(List.of(connected));
        when(changes.predefinedContainerFacts(anyLong(), any(), any())).thenReturn(List.of());
        when(conditions.observe(anyLong(), any(), any())).thenAnswer(invocation -> {
            com.xammer.cloud.xampulse.dto.XpAlertRule rule = invocation.getArgument(1);
            if ("Host down or unreachable".equals(rule.name())) {
                return List.of(new ConditionEvaluator.Observation(HOST, 420.0, true, null));
            }
            if (cpuToo && "High CPU usage".equals(rule.name())) {
                return List.of(new ConditionEvaluator.Observation(HOST, 0.04, true, null));
            }
            return List.of();
        });
        when(states.findByCloudAccountIdAndConditionKeyAndResourceKey(anyLong(), anyString(), anyString()))
                .thenAnswer(i -> Optional.ofNullable(stateStore.get(i.getArgument(1) + "|" + i.getArgument(2))));
        when(states.save(any(XpPredefinedAlertState.class))).thenAnswer(i -> {
            XpPredefinedAlertState s = i.getArgument(0);
            if (s.getId() == null) s.setId(stateIds.incrementAndGet());
            stateStore.put(s.getConditionKey() + "|" + s.getResourceKey(), s);
            return s;
        });
        incident = new XpIncident();
        incident.setId(42L);
        incident.setCloudAccountId(7L);
        incident.setState("OPEN");
        when(incidents.openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(i -> {
                    incident.setTitle(i.getArgument(2));
                    incident.setSeverity(i.getArgument(1));
                    return incident;
                });
        when(incidents.claimPredefinedEmail(eq(7L), eq(42L), any())).thenReturn(true);
        when(router.primaryAddresses(7L)).thenReturn(List.of());
        when(channels.firstEmailChannelId(7L)).thenReturn(Optional.of(5L));
        when(router.routePredefined(eq(7L), eq(5L), any())).thenReturn(new NotificationRouter.Result(NotificationRouter.Status.SENT, 1, 0));
    }

    private PredefinedAlertEvaluator evaluator(Ec2HostContextService ec2) {
        PredefinedAlertEvaluator e = new PredefinedAlertEvaluator(configs, catalog, conditions,
                mock(ChangeIntelligenceService.class, inv -> List.of()), states, new PredefinedAlertStateMachine(), incidents, channels, router);
        if (ec2 != null) e.setEc2HostContext(ec2);
        return e;
    }

    private String firstText(PredefinedAlertEvaluator e) {
        e.evaluateAll(start);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(incidents).openOrJoinPredefined(eq(7L), eq("CRITICAL"), eq("Host down or unreachable"),
                eq(PredefinedAlertCatalog.HOST_UNREACHABLE), eq(HOST), eq(HOST), text.capture(), eq(start));
        return text.getValue();
    }

    @Test
    void theEc2ReadIsQueuedOnlyAfterTheIncidentIsWrittenAndTheIncidentAndEmailAreUnchanged() {
        String without = firstText(evaluator(null));
        verify(router, times(1)).routePredefined(eq(7L), eq(5L), any());

        stateStore.clear();
        setUp(); // fresh mocks and state: the same first minute again, now with the EC2 context
        Ec2HostContextService ec2 = mock(Ec2HostContextService.class);
        String with = firstText(evaluator(ec2));
        assertEquals(without, with, "the opening text is not held back for EC2");
        assertEquals("CRITICAL", incident.getSeverity());
        InOrder order = inOrder(incidents, ec2);
        order.verify(incidents).openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any());
        order.verify(ec2).onHostDown(7L, 42L, HOST);
        verify(router, times(1)).routePredefined(eq(7L), eq(5L), any());
    }

    @Test
    void aFailingEc2ContextChangesNothing() {
        Ec2HostContextService ec2 = mock(Ec2HostContextService.class);
        doThrow(new IllegalStateException("boom")).when(ec2).onHostDown(anyLong(), anyLong(), anyString());
        when(ec2.knownSentence(anyLong(), any(), anyString())).thenThrow(new IllegalStateException("boom"));
        firstText(evaluator(ec2));
        verify(router, times(1)).routePredefined(eq(7L), eq(5L), any());
        assertEquals(42L, stateStore.get(PredefinedAlertCatalog.HOST_UNREACHABLE + "|" + HOST).getActiveIncidentId());
    }

    @Test
    void aSlowEc2CallDoesNotDelayTheIncidentOrItsEmail() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AwsClientProvider aws = mock(AwsClientProvider.class);
        Ec2Client client = mock(Ec2Client.class);
        when(aws.getEc2Client(any(), anyString())).thenReturn(client);
        when(client.describeInstances(any(DescribeInstancesRequest.class))).thenAnswer(inv -> {
            release.await(10, TimeUnit.SECONDS);
            throw software.amazon.awssdk.core.exception.SdkClientException.create("timeout");
        });
        Ec2FactsService facts = mock(Ec2FactsService.class);
        when(facts.regionOf(any(), anyString(), any())).thenReturn("us-east-1");
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        CloudAccount a = new CloudAccount();
        a.setId(7L);
        a.setAwsAccountId("111111111111");
        a.setProvider("AWS");
        when(accounts.findById(7L)).thenReturn(Optional.of(a));
        Ec2HostContextService ec2 = new Ec2HostContextService(aws, facts, accounts, incidents);
        try {
            long t0 = System.nanoTime();
            firstText(evaluator(ec2));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) < 3000, "the evaluation waited for EC2");
            verify(router, times(1)).routePredefined(eq(7L), eq(5L), any());
            verify(incidents, never()).recordContext(anyLong(), anyLong(), anyString(), anyString());
        } finally {
            release.countDown();
        }
        verify(incidents, timeout(5000)).recordContext(eq(7L), eq(42L), eq(HOST), contains("EC2 status could not be read"));
    }

    @Test
    void laterHostDownTextCarriesWhatEc2Said() {
        Ec2HostContextService ec2 = mock(Ec2HostContextService.class);
        when(ec2.knownSentence(7L, 42L, HOST)).thenReturn(" EC2 says: stopped.");
        PredefinedAlertEvaluator e = evaluator(ec2);
        e.evaluateAll(start);
        e.evaluateAll(start.plusSeconds(60));
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(incidents, times(2)).openOrJoinPredefined(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString(), text.capture(), any());
        assertFalse(text.getAllValues().get(0).contains("EC2 says"));
        assertTrue(text.getAllValues().get(1).endsWith("(threshold 5 min) EC2 says: stopped."), text.getAllValues().get(1));
    }

    @Test
    void otherAlertsOnTheSameHostDoNotAskEc2() {
        cpuToo = true;
        Ec2HostContextService ec2 = mock(Ec2HostContextService.class);
        evaluator(ec2).evaluateAll(start);
        verify(ec2, times(1)).onHostDown(7L, 42L, HOST);
        verify(ec2, times(1)).knownSentence(anyLong(), any(), anyString());
    }
}

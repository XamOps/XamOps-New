package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

/**
 * An Azure connection has no stack to follow: it is PLANNED until a VM enrols, VERIFYING until that VM's data lands,
 * then CONNECTED, and DEGRADED when its agents fall silent. Nothing is ever asked of AWS for it.
 */
class AzureAccountStateTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
    private static final String VM = "az-0a1b2c3d-0000-4000-8000-00000000abcd";

    private final XpAccountConfigRepository configs = mock(XpAccountConfigRepository.class);
    private final XpAgentRepository agents = mock(XpAgentRepository.class);
    private final StackReader stacks = mock(StackReader.class);
    private final List<XpAgent> agentRows = new ArrayList<>();
    private TelemetryProbe.Landed landed = new TelemetryProbe.Landed(Set.of(), Set.of(), true);
    private XamPulseStackWatcher watcher;
    private XpAccountConfig cfg;
    private CloudAccount azure;

    @BeforeEach
    void setUp() {
        watcher = new XamPulseStackWatcher(configs, mock(XpAccountRegionRepository.class), agents, mock(CloudAccountRepository.class),
                stacks, mock(SchedulingEnvironmentConfig.class), id -> landed, Clock.fixed(NOW, ZoneOffset.UTC));
        cfg = new XpAccountConfig();
        cfg.setCloudAccountId(8L);
        cfg.setState("PLANNED");
        when(configs.findByCloudAccountIdForUpdate(8L)).thenReturn(Optional.of(cfg));
        when(agents.findByCloudAccountId(8L)).thenReturn(agentRows);
        azure = new CloudAccount();
        azure.setId(8L);
        azure.setProvider("Azure");
        azure.setAzureSubscriptionId("11111111-2222-4333-8444-555555555555");
    }

    private XpAgent agent(Instant seen) {
        XpAgent a = new XpAgent();
        a.setInstanceId(VM);
        a.setRegion("centralindia");
        a.setState("ACTIVE");
        a.setLastSeenAt(seen);
        agentRows.add(a);
        return a;
    }

    private String refresh() {
        watcher.refresh(azure, 8L);
        return cfg.getState();
    }

    @Test
    void plannedUntilAVmEnrolsThenVerifyingUntilItsDataLandsThenConnected() {
        assertEquals("PLANNED", refresh(), "nothing installed yet: no stack to wait for, no agent either");
        XpAgent a = agent(NOW.minusSeconds(20));
        assertEquals("VERIFYING", refresh());
        assertEquals("VERIFYING", refresh(), "no data yet");
        landed = new TelemetryProbe.Landed(Set.of(), Set.of(VM), true);
        assertEquals("CONNECTED", refresh());
        a.setLastSeenAt(NOW.minus(Duration.ofMinutes(20)));
        assertEquals("DEGRADED", refresh(), "every agent silent");
        a.setLastSeenAt(NOW.minusSeconds(5));
        assertEquals("CONNECTED", refresh());
        verifyNoInteractions(stacks);
    }

    @Test
    void anAgentThatNeverCheckedInIsNotAnEnrolment() {
        agent(null).setState("PENDING");
        assertEquals("PLANNED", refresh());
    }

    @Test
    void aDisconnectedConnectionStaysDisconnected() {
        cfg.setState("DISCONNECTED");
        agent(NOW.minusSeconds(5));
        assertEquals("DISCONNECTED", refresh());
    }
}

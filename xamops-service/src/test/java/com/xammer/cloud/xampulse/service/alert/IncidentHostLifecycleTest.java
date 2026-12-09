package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.dto.ResourceDto;
import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.service.inventory.InventoryProjectionService;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IncidentHostLifecycleTest {
    private static final String GONE = "i-0aaaaaaaaaaaaaaaa";
    private static final String LIVE = "i-0bbbbbbbbbbbbbbbb";
    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private XpIncidentRepository repo;
    private IncidentService service;
    private InventoryProjectionService inventory;
    private IncidentHostLifecycleJob job;

    @BeforeEach
    void setUp() {
        repo = mock(XpIncidentRepository.class);
        service = new IncidentService(repo, mock(XpIncidentEventRepository.class), mock(XamPulseAccessGuard.class),
                new ObjectMapper().findAndRegisterModules());
        inventory = mock(InventoryProjectionService.class);
        job = new IncidentHostLifecycleJob(mock(XpAccountConfigRepository.class), service, inventory,
                mock(SchedulingEnvironmentConfig.class));
        when(inventory.isFresh(7L)).thenReturn(true);
        when(inventory.isPartial(7L)).thenReturn(false);
    }

    private XpIncident incident(long id, String state, String hostsJson) {
        XpIncident i = new XpIncident();
        i.setId(id);
        i.setCloudAccountId(7L);
        i.setState(state);
        i.setOpenedAt(now.minusSeconds(86_400));
        i.setSummaryJson("{\"ruleIds\":[1],\"instanceIds\":" + hostsJson + ",\"text\":\"t\"}");
        return i;
    }

    private ResourceDto ec2(String id, String state) {
        ResourceDto r = mock(ResourceDto.class);
        when(r.getType()).thenReturn("EC2 Instance");
        when(r.getId()).thenReturn(id);
        when(r.getState()).thenReturn(state);
        return r;
    }

    @Test
    void resolvesIncidentWhenAllHostsAreGone() {
        XpIncident gone = incident(1, "OPEN", "[\"" + GONE + "\"]");
        XpIncident mixed = incident(2, "OPEN", "[\"" + GONE + "\",\"" + LIVE + "\"]");
        XpIncident noHost = incident(3, "OPEN", "[]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(gone, mixed, noHost));
        assertEquals(1, service.autoResolveGoneHosts(7L, Set.of(GONE), now));
        assertEquals("RESOLVED", gone.getState());
        assertEquals(now, gone.getResolvedAt());
        assertEquals("OPEN", mixed.getState());
        assertEquals("OPEN", noHost.getState());
    }

    @Test
    void terminatedHostIsResolvedStoppedHostIsNot() {
        XpIncident terminated = incident(1, "OPEN", "[\"" + GONE + "\"]");
        XpIncident stopped = incident(2, "OPEN", "[\"" + LIVE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(terminated, stopped));
        List<ResourceDto> rows = List.of(ec2(GONE, "terminated"), ec2(LIVE, "stopped"));
        when(inventory.flatList(7L)).thenReturn(rows);
        assertEquals(1, job.runForAccount(7L, now));
        assertEquals("RESOLVED", terminated.getState());
        assertEquals("OPEN", stopped.getState());
    }

    @Test
    void missingHostNeedsSeveralChecksInARow() {
        XpIncident missing = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(missing));
        List<ResourceDto> rows = List.of(ec2(LIVE, "running"));
        when(inventory.flatList(7L)).thenReturn(rows);
        for (int n = 1; n < IncidentHostLifecycleJob.MISSES_REQUIRED; n++) {
            assertEquals(0, job.runForAccount(7L, now));
        }
        assertEquals("OPEN", missing.getState());
        assertEquals(1, job.runForAccount(7L, now));
        assertEquals("RESOLVED", missing.getState());
    }

    @Test
    void staleOrPartialOrEmptyInventoryChangesNothing() {
        XpIncident open = incident(1, "OPEN", "[\"" + GONE + "\"]");
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenReturn(List.of(open));
        List<ResourceDto> rows = List.of(ec2(GONE, "terminated"));
        when(inventory.flatList(7L)).thenReturn(rows);
        when(inventory.isFresh(7L)).thenReturn(false);
        assertEquals(0, job.runForAccount(7L, now));
        when(inventory.isFresh(7L)).thenReturn(true);
        when(inventory.isPartial(7L)).thenReturn(true);
        assertEquals(0, job.runForAccount(7L, now));
        when(inventory.isPartial(7L)).thenReturn(false);
        when(inventory.flatList(7L)).thenReturn(List.of());
        assertEquals(0, job.runForAccount(7L, now));
        assertEquals("OPEN", open.getState());
    }
}

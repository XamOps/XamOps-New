package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.domain.XpAlertRule;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.event.XpIncidentStateChangedEvent;
import com.xammer.cloud.xampulse.repository.XpAlertRuleRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IncidentStateNotifierTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private XpIncidentRepository incidents;
    private IncidentService incidentService;
    private XpAlertRuleRepository rules;
    private SilenceService silences;
    private NotificationRouter router;
    private HostNames hostNames;
    private IncidentStateNotifier notifier;

    @BeforeEach
    void setUp() {
        incidents = mock(XpIncidentRepository.class);
        incidentService = mock(IncidentService.class);
        rules = mock(XpAlertRuleRepository.class);
        silences = mock(SilenceService.class);
        router = mock(NotificationRouter.class);
        hostNames = mock(HostNames.class);
        notifier = new IncidentStateNotifier(incidents, incidentService, rules, silences, router, mapper);
        notifier.setHostNames(hostNames);
        when(hostNames.nameOf(7L, "i-1")).thenReturn("web-prod-1");
        when(rules.findByIdAndCloudAccountId(anyLong(), anyLong())).thenReturn(Optional.empty());
        when(rules.findByIdAndCloudAccountId(5L, 7L)).thenReturn(Optional.of(rule(5L, 7L, "[1,2]", "30m")));
        when(rules.findByIdAndCloudAccountId(6L, 7L)).thenReturn(Optional.of(rule(6L, 7L, "[2,3]", null)));
    }

    private XpIncident incident(Long id, Long accountId, List<Long> ruleIds) {
        XpIncident i = new XpIncident();
        i.setId(id);
        i.setCloudAccountId(accountId);
        i.setTitle("High CPU");
        i.setSeverity("HIGH");
        i.setState("ACKED");
        when(incidents.findByIdAndCloudAccountId(id, accountId)).thenReturn(Optional.of(i));
        IncidentService.Summary s = new IncidentService.Summary();
        s.ruleIds.addAll(ruleIds);
        s.instanceIds.add("i-1");
        when(incidentService.summaryOf(i)).thenReturn(s);
        return i;
    }

    private static XpAlertRule rule(Long id, Long accountId, String channels, String dedupe) {
        XpAlertRule e = new XpAlertRule();
        e.setId(id);
        e.setCloudAccountId(accountId);
        e.setName("CPU rule");
        e.setSeverity("HIGH");
        e.setEnabled(true);
        String grouping = dedupe == null ? "" : ",\"grouping\":{\"dedupeWindow\":\"" + dedupe + "\"}";
        e.setDefinitionJson("{\"routing\":{\"channelIds\":" + channels + "}" + grouping + "}");
        return e;
    }

    @Test
    void ackRoutesAckedToTheRulesChannels() {
        incident(42L, 7L, List.of(5L, 6L));
        notifier.onStateChanged(new XpIncidentStateChangedEvent(7L, 42L, "ACKED", "alice"));
        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(router).routeIncidentUpdate(eq(7L), eq(5L), eq(42L), eq(Duration.ofMinutes(30)), eq(List.of(1L, 2L, 3L)),
                n.capture(), eq(false), any());
        Notification sent = n.getValue();
        assertEquals("ACKED", sent.kind());
        assertEquals("High CPU", sent.title());
        assertEquals("alice acknowledged the incident", sent.body());
        assertEquals("HIGH", sent.severity());
        assertEquals(7L, sent.accountId());
        assertEquals("i-1", sent.instanceId());
        assertEquals(42L, sent.incidentId());
        assertEquals("/xampulse/alerts?incident=42", sent.deepLink());
        assertEquals("web-prod-1", sent.hostName());
    }

    @Test
    void resolveRoutesIncidentResolvedWithTheDefaultDedupe() {
        incident(43L, 7L, List.of(6L));
        notifier.onStateChanged(new XpIncidentStateChangedEvent(7L, 43L, "INCIDENT_RESOLVED", "bob"));
        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(router).routeIncidentUpdate(eq(7L), eq(6L), eq(43L), eq(Duration.ofMinutes(15)), eq(List.of(2L, 3L)),
                n.capture(), eq(false), any());
        assertEquals("INCIDENT_RESOLVED", n.getValue().kind());
        assertEquals("bob resolved the incident", n.getValue().body());
    }

    @Test
    void aPredefinedIncidentRoutesNothing() {
        incident(44L, 7L, List.of());
        notifier.onStateChanged(new XpIncidentStateChangedEvent(7L, 44L, "ACKED", "alice"));
        verifyNoInteractions(router);
    }

    @Test
    void aSilencedRuleRoutesNothing() {
        incident(45L, 7L, List.of(5L));
        when(silences.isSilenced(eq(7L), eq(5L), eq("i-1"), eq("HIGH"), any())).thenReturn(true);
        notifier.onStateChanged(new XpIncidentStateChangedEvent(7L, 45L, "ACKED", "alice"));
        verifyNoInteractions(router);
    }

    @Test
    void anotherAccountsRuleOrIncidentIsNeverUsed() {
        // Incident of account 7 naming rule 9, which exists only in account 8.
        when(rules.findByIdAndCloudAccountId(9L, 8L)).thenReturn(Optional.of(rule(9L, 8L, "[77]", null)));
        incident(46L, 7L, List.of(9L));
        notifier.onStateChanged(new XpIncidentStateChangedEvent(7L, 46L, "ACKED", "alice"));
        verify(rules).findByIdAndCloudAccountId(9L, 7L);
        verify(rules, never()).findByIdAndCloudAccountId(9L, 8L);
        // An event naming account 8 for account 7's incident finds no incident.
        notifier.onStateChanged(new XpIncidentStateChangedEvent(8L, 42L, "ACKED", "mallory"));
        verifyNoInteractions(router);
    }

    @Test
    void failuresNeverEscape() {
        when(incidents.findByIdAndCloudAccountId(47L, 7L)).thenThrow(new IllegalStateException("db down"));
        assertDoesNotThrow(() -> notifier.onStateChanged(new XpIncidentStateChangedEvent(7L, 47L, "ACKED", "alice")));
        verifyNoInteractions(router);
    }
}

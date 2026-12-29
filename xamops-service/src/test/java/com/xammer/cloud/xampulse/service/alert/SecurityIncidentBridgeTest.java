package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.domain.CloudSecurityFinding;
import com.xammer.cloud.repository.CloudSecurityFindingRepository;
import com.xammer.cloud.service.security.SecurityFindingChangedEvent;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SecurityIncidentBridgeTest {

    private InMemoryIncidents mem;
    private CloudSecurityFindingRepository findings;
    private XpAccountConfigRepository configs;
    private NotificationRouter router;
    private ChannelService channels;
    private PlatformTransactionManager txManager;
    private SecurityIncidentBridge bridge;
    private static final NotificationRouter.Result SENT = new NotificationRouter.Result(NotificationRouter.Status.SENT, 1, 0);
    private static final NotificationRouter.Result FAILED = new NotificationRouter.Result(NotificationRouter.Status.FAILED, 0, 1);
    private final List<CloudSecurityFinding> rows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        mem = new InMemoryIncidents();
        findings = mock(CloudSecurityFindingRepository.class);
        when(findings.findByCloudAccountIdAndIdIn(anyLong(), anyCollection())).thenAnswer(inv -> {
            Long account = inv.getArgument(0);
            Collection<Long> ids = inv.getArgument(1);
            return rows.stream().filter(r -> account.equals(r.getCloudAccountId()) && ids.contains(r.getId())).toList();
        });
        when(findings.linkIncident(anyLong(), anyLong(), anyLong())).thenAnswer(inv -> {
            Long account = inv.getArgument(0);
            Long id = inv.getArgument(1);
            int n = 0;
            for (CloudSecurityFinding r : rows) {
                if (account.equals(r.getCloudAccountId()) && id.equals(r.getId())) {
                    r.setXpIncidentId(inv.getArgument(2));
                    n++;
                }
            }
            return n;
        });
        configs = mock(XpAccountConfigRepository.class);
        XpAccountConfig seven = new XpAccountConfig();
        seven.setCloudAccountId(7L);
        when(configs.findByCloudAccountId(anyLong())).thenReturn(Optional.empty());
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.of(seven));
        router = mock(NotificationRouter.class);
        when(router.routePredefinedTo(anyList(), any())).thenReturn(SENT);
        when(router.routePredefined(anyLong(), anyLong(), any())).thenReturn(SENT);
        channels = mock(ChannelService.class);
        txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        bridge = new SecurityIncidentBridge(mem.service, findings, configs, router, channels, txManager);
        bridge.setEnabled(true);
        bridge.setMinSeverity("HIGH");
    }

    private CloudSecurityFinding row(Long id, Long account, String severity, String host) {
        CloudSecurityFinding f = new CloudSecurityFinding();
        f.setId(id);
        f.setCloudAccountId(account);
        f.setAwsAccountId("123456789012");
        f.setFindingId("gd-" + id);
        f.setSource(CloudSecurityFinding.SOURCE_GUARDDUTY);
        f.setSeverity(severity);
        f.setTitle("Bitcoin tool " + id);
        f.setResourceArn(host);
        f.setInstanceId(host);
        f.setPrincipal("deploy-bot");
        f.setSourceIp("198.51.100.7");
        f.setStatus(CloudSecurityFinding.STATUS_ACTIVE);
        f.setFirstSeenAt(Instant.now());
        f.setLastSeenAt(Instant.now());
        rows.add(f);
        return f;
    }

    private void created(Long account, Long rowId) {
        bridge.onFindingChanged(new SecurityFindingChangedEvent(account, rowId, SecurityFindingChangedEvent.CREATED));
    }

    private List<XpIncident> security() {
        return mem.stored.stream().filter(i -> "SECURITY".equals(i.getOrigin())).toList();
    }

    @Test
    void aCreatedHighFindingOpensOneSecurityIncident() {
        CloudSecurityFinding f = row(501L, 7L, "HIGH", "i-0123456789abcdef0");
        created(7L, 501L);
        assertEquals(1, security().size());
        XpIncident i = security().get(0);
        assertEquals("Security: Bitcoin tool 501", i.getTitle());
        assertEquals("HIGH", i.getSeverity());
        assertEquals(i.getId(), f.getXpIncidentId());
        assertEquals("GuardDuty HIGH: Bitcoin tool 501 on i-0123456789abcdef0 by deploy-bot from 198.51.100.7",
                mem.eventsOf(i.getId()).get(0).getPayloadJson());
        verify(txManager).getTransaction(argThat(d -> d.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW));
    }

    @Test
    void aReplayedCreatedEventForALinkedFindingAddsNothingAndSendsNoSecondEmail() {
        when(router.primaryAddresses(7L)).thenReturn(List.of("ops@example.com"));
        row(501L, 7L, "CRITICAL", "i-0123456789abcdef0");
        created(7L, 501L);
        created(7L, 501L);
        assertEquals(1, security().size());
        assertEquals(1, mem.eventsOf(security().get(0).getId()).size());
        verify(router, times(1)).routePredefinedTo(anyList(), any(Notification.class));
    }

    @Test
    void anAccountWithoutXamPulseConfigGetsNoIncident() {
        row(601L, 8L, "CRITICAL", "i-0123456789abcdef0");
        created(8L, 601L);
        assertTrue(mem.stored.isEmpty());
        verify(findings, never()).linkIncident(anyLong(), anyLong(), anyLong());
        verifyNoInteractions(router);
    }

    @Test
    void aFindingBelowTheMinimumSeverityGetsNoIncident() {
        row(501L, 7L, "MEDIUM", "i-0123456789abcdef0");
        created(7L, 501L);
        assertTrue(mem.stored.isEmpty());
        bridge.setMinSeverity("medium");
        created(7L, 501L);
        assertEquals(1, security().size());
    }

    @Test
    void anInvalidMinimumSeverityMeansHigh() {
        assertEquals("HIGH", SecurityIncidentBridge.minSeverity("bogus"));
        assertEquals("HIGH", SecurityIncidentBridge.minSeverity(" "));
        assertEquals("CRITICAL", SecurityIncidentBridge.minSeverity("critical"));
    }

    @Test
    void aFindingNoLongerActiveGetsNoIncident() {
        row(501L, 7L, "HIGH", "i-0123456789abcdef0").setStatus(CloudSecurityFinding.STATUS_SUPPRESSED);
        created(7L, 501L);
        assertTrue(mem.stored.isEmpty());
    }

    @Test
    void aRowOfAnotherAccountIsIgnored() {
        row(601L, 8L, "CRITICAL", "i-0123456789abcdef0");
        created(7L, 601L);
        assertTrue(mem.stored.isEmpty());
        assertNull(rows.get(0).getXpIncidentId());
    }

    @Test
    void withTheFlagOffNothingHappens() {
        bridge.setEnabled(false);
        row(501L, 7L, "CRITICAL", "i-0123456789abcdef0");
        created(7L, 501L);
        bridge.onFindingChanged(new SecurityFindingChangedEvent(7L, 501L, SecurityFindingChangedEvent.RESOLVED));
        assertTrue(mem.stored.isEmpty());
        verifyNoInteractions(findings, configs, router, channels, txManager);
    }

    @Test
    void oneEmailPerOpenPhaseEvenWhenASecondFindingJoins() {
        when(router.primaryAddresses(7L)).thenReturn(List.of("ops@example.com"));
        row(501L, 7L, "HIGH", "i-0123456789abcdef0");
        row(502L, 7L, "CRITICAL", "i-0123456789abcdef0");
        created(7L, 501L);
        created(7L, 502L);
        assertEquals(1, security().size());
        XpIncident i = security().get(0);
        assertEquals("CRITICAL", i.getSeverity());
        assertEquals(i.getId(), rows.get(1).getXpIncidentId());
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(router, times(1)).routePredefinedTo(eq(List.of("ops@example.com")), sent.capture());
        assertEquals("/sre/incidents/" + i.getId(), sent.getValue().deepLink());
        assertEquals(i.getId(), sent.getValue().incidentId());
        assertEquals("i-0123456789abcdef0", sent.getValue().instanceId());
        assertEquals("FIRED", sent.getValue().kind());
    }

    @Test
    void usesThePrimaryUserThenTheFirstEmailChannel() {
        when(channels.firstEmailChannelId(7L)).thenReturn(Optional.of(33L));
        row(501L, 7L, "HIGH", "i-0123456789abcdef0");
        created(7L, 501L);
        verify(router).routePredefined(eq(7L), eq(33L), any(Notification.class));
        verify(router, never()).routePredefinedTo(anyList(), any());

        when(router.primaryAddresses(7L)).thenReturn(List.of("primary@example.com"));
        row(502L, 7L, "HIGH", "i-0fedcba9876543210").setPrincipal("someone-else"); // unrelated: opens its own incident
        created(7L, 502L);
        assertEquals(2, security().size());
        verify(router).routePredefinedTo(eq(List.of("primary@example.com")), any(Notification.class));
        verify(router, times(1)).routePredefined(anyLong(), anyLong(), any());
    }

    @Test
    void withNowhereToSendTheClaimIsNotUsedUp() {
        row(501L, 7L, "HIGH", "i-0123456789abcdef0");
        created(7L, 501L);
        assertNull(security().get(0).getPredefinedEmailSentAt());
        verify(router, never()).routePredefined(anyLong(), anyLong(), any());
        verify(router, never()).routePredefinedTo(anyList(), any());
    }

    @Test
    void aFailedEmailGivesTheClaimBackSoSecurityCenterEmailsTheFinding() {
        when(router.primaryAddresses(7L)).thenReturn(List.of("ops@example.com"));
        when(router.routePredefinedTo(anyList(), any())).thenReturn(FAILED);
        row(501L, 7L, "HIGH", "i-0123456789abcdef0");
        created(7L, 501L);
        assertNull(security().get(0).getPredefinedEmailSentAt(), "a failed send releases the claim");
        verify(mem.repo).releaseSecurityEmail(eq(7L), eq(security().get(0).getId()), any());
    }

    @Test
    void aFailedChannelSendGivesTheClaimBackAndASentOneKeepsIt() {
        when(channels.firstEmailChannelId(7L)).thenReturn(Optional.of(33L));
        when(router.routePredefined(anyLong(), anyLong(), any())).thenReturn(FAILED);
        row(501L, 7L, "HIGH", "i-0123456789abcdef0");
        created(7L, 501L);
        assertNull(security().get(0).getPredefinedEmailSentAt());

        when(router.routePredefined(anyLong(), anyLong(), any())).thenReturn(SENT);
        row(502L, 7L, "HIGH", "i-0123456789abcdef0");
        created(7L, 502L); // joins the same incident, whose claim is free again
        assertEquals(1, security().size());
        assertNotNull(security().get(0).getPredefinedEmailSentAt(), "a sent email keeps its claim");
        verify(router, times(2)).routePredefined(eq(7L), eq(33L), any(Notification.class));
    }

    @Test
    void aResolvedFindingAddsATimelineNote() {
        CloudSecurityFinding f = row(501L, 7L, "HIGH", "i-0123456789abcdef0");
        created(7L, 501L);
        f.setStatus(CloudSecurityFinding.STATUS_RESOLVED);
        bridge.onFindingChanged(new SecurityFindingChangedEvent(7L, 501L, SecurityFindingChangedEvent.RESOLVED));
        XpIncident i = security().get(0);
        assertEquals(List.of("OPENED", "RECOVERED"), mem.eventsOf(i.getId()).stream().map(e -> e.getKind()).toList());
        assertEquals("GuardDuty finding resolved at the source: Bitcoin tool 501", mem.eventsOf(i.getId()).get(1).getPayloadJson());
        assertEquals("OPEN", i.getState(), "the auto-resolver decides when it closes");
    }

    @Test
    void anExceptionNeverEscapes() {
        when(findings.findByCloudAccountIdAndIdIn(anyLong(), anyCollection())).thenThrow(new IllegalStateException("db down"));
        assertDoesNotThrow(() -> created(7L, 501L));
        assertDoesNotThrow(() -> bridge.onFindingChanged(new SecurityFindingChangedEvent(7L, 501L, SecurityFindingChangedEvent.RESOLVED)));
        assertDoesNotThrow(() -> bridge.onFindingChanged(null));
    }

    // ── Host security rules: the observe period ────────────────────────────

    private CloudSecurityFinding hostRow(Long id) {
        CloudSecurityFinding f = row(id, 7L, "HIGH", "i-0123456789abcdef0");
        f.setSource(CloudSecurityFinding.SOURCE_XAMOPS_HOST);
        f.setFindingId("xamops-host:ssh-brute-force:" + id);
        return f;
    }

    @Test
    void aHostFindingInTheObservePeriodOpensAndLinksTheIncidentButSendsNoEmail() {
        when(router.primaryAddresses(7L)).thenReturn(List.of("ops@example.com"));
        when(channels.firstEmailChannelId(7L)).thenReturn(Optional.of(33L));
        CloudSecurityFinding f = hostRow(701L);
        created(7L, 701L);
        assertEquals(1, security().size());
        XpIncident i = security().get(0);
        assertEquals(i.getId(), f.getXpIncidentId());
        verify(findings).linkIncident(7L, 701L, i.getId());
        assertEquals("XamOps host rules HIGH: Bitcoin tool 701 on i-0123456789abcdef0 by deploy-bot from 198.51.100.7",
                mem.eventsOf(i.getId()).get(0).getPayloadJson());
        verify(mem.repo, never()).claimSecurityEmail(anyLong(), anyLong(), any());
        verify(router, never()).routePredefinedTo(anyList(), any());
        verify(router, never()).routePredefined(anyLong(), anyLong(), any());
        assertNull(i.getPredefinedEmailSentAt());
    }

    @Test
    void aHostFindingIsEmailedOnceHostNotificationsAreOn() {
        bridge.setHostRuleNotifications(true);
        when(router.primaryAddresses(7L)).thenReturn(List.of("ops@example.com"));
        hostRow(701L);
        created(7L, 701L);
        verify(router, times(1)).routePredefinedTo(eq(List.of("ops@example.com")), any(Notification.class));
        assertNotNull(security().get(0).getPredefinedEmailSentAt());
    }

    @Test
    void aGuardDutyFindingIsEmailedAsBeforeWhileHostNotificationsAreOff() {
        bridge.setHostRuleNotifications(false);
        when(router.primaryAddresses(7L)).thenReturn(List.of("ops@example.com"));
        row(501L, 7L, "HIGH", "i-0123456789abcdef0");
        created(7L, 501L);
        verify(router, times(1)).routePredefinedTo(eq(List.of("ops@example.com")), any(Notification.class));
        assertNotNull(security().get(0).getPredefinedEmailSentAt());
    }
}

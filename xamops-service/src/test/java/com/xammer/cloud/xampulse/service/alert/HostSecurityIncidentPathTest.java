package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.CloudSecurityFinding;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.CloudSecurityFindingRepository;
import com.xammer.cloud.repository.SecurityFindingResolutionRepository;
import com.xammer.cloud.service.security.SecurityFindingChangedEvent;
import com.xammer.cloud.service.security.SecurityFindingIngestService;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpLogSourceRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import com.xammer.cloud.xampulse.service.security.HostSecurityAllowListService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import static com.xammer.cloud.xampulse.service.alert.HostAuthPatternsTest.journald;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
/**
 * Host rules through the real ingest and the real security incident bridge: rows in, Security Center findings and
 * SECURITY incidents out, with the observe period's no-email rule.
 */
class HostSecurityIncidentPathTest {
    private static final Instant NOW = Instant.parse("2026-01-05T10:30:20Z");
    private static final String HOST = "i-0aaa1111bbbb2222c";
    private final Map<String, CloudSecurityFinding> stored = new LinkedHashMap<>();
    private final AtomicLong ids = new AtomicLong(900);
    private final List<SecurityFindingChangedEvent> published = new ArrayList<>();
    private final List<Map<String, Object>> failures = new ArrayList<>();
    private final List<Map<String, Object>> events = new ArrayList<>();
    private InMemoryIncidents mem;
    private NotificationRouter router;
    private SecurityIncidentBridge bridge;
    private HostSecuritySignals signals;
    @BeforeEach
    void setUp() {
        CloudSecurityFindingRepository findings = mock(CloudSecurityFindingRepository.class);
        when(findings.findByCloudAccountIdAndFindingId(anyLong(), anyString())).thenAnswer(inv -> Optional.ofNullable(stored.get((String) inv.getArgument(1)))
                .filter(r -> r.getCloudAccountId().equals(inv.getArgument(0))));
        when(findings.save(any(CloudSecurityFinding.class))).thenAnswer(inv -> {
            CloudSecurityFinding row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId(ids.incrementAndGet());
            }
            stored.put(row.getFindingId(), row);
            return row;
        });
        when(findings.findByCloudAccountIdAndIdIn(anyLong(), anyCollection())).thenAnswer(inv -> {
            Long account = inv.getArgument(0);
            Collection<Long> wanted = inv.getArgument(1);
            return stored.values().stream().filter(r -> account.equals(r.getCloudAccountId()) && wanted.contains(r.getId())).toList();
        });
        when(findings.linkIncident(anyLong(), anyLong(), anyLong())).thenAnswer(inv -> {
            int n = 0;
            for (CloudSecurityFinding r : stored.values()) {
                if (r.getCloudAccountId().equals(inv.getArgument(0)) && r.getId().equals(inv.getArgument(1))) {
                    r.setXpIncidentId(inv.getArgument(2));
                    n++;
                }
            }
            return n;
        });
        SecurityFindingIngestService ingest = new SecurityFindingIngestService(findings, mock(SecurityFindingResolutionRepository.class));
        ReflectionTestUtils.invokeMethod(ingest, "setSecurityIncidentsEnabled", true);
        ingest.setEventPublisher(e -> published.add((SecurityFindingChangedEvent) e));
        mem = new InMemoryIncidents();
        XpAccountConfigRepository configs = mock(XpAccountConfigRepository.class);
        XpAccountConfig seven = new XpAccountConfig();
        seven.setCloudAccountId(7L);
        seven.setState("CONNECTED");
        when(configs.findAll()).thenReturn(List.of(seven));
        when(configs.findByCloudAccountId(anyLong())).thenReturn(Optional.empty());
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.of(seven));
        router = mock(NotificationRouter.class);
        when(router.primaryAddresses(7L)).thenReturn(List.of("ops@example.com"));
        when(router.routePredefinedTo(anyList(), any())).thenReturn(new NotificationRouter.Result(NotificationRouter.Status.SENT, 1, 0));
        when(router.routePredefined(anyLong(), anyLong(), any())).thenReturn(new NotificationRouter.Result(NotificationRouter.Status.SENT, 1, 0));
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        when(tx.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        bridge = new SecurityIncidentBridge(mem.service, findings, configs, router, mock(ChannelService.class), tx);
        bridge.setEnabled(true);
        bridge.setMinSeverity("HIGH");
        bridge.setHostRuleNotifications(false);
        ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
        when(executor.query(any(ScopedSql.class))).thenAnswer(inv -> ((ScopedSql) inv.getArgument(0)).sql().contains("extractGroups") ? failures : events);
        XpAgentRepository agents = mock(XpAgentRepository.class);
        XpAgent agent = new XpAgent();
        agent.setCloudAccountId(7L);
        agent.setInstanceId(HOST);
        agent.setRegion("ap-south-1");
        agent.setState("ACTIVE");
        agent.setCollectionLevel("T1");
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent));
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        CloudAccount account = new CloudAccount();
        account.setId(7L);
        account.setAwsAccountId("123456789012");
        account.setProvider("AWS");
        when(accounts.findById(7L)).thenReturn(Optional.of(account));
        HostSecurityAllowListService allow = mock(HostSecurityAllowListService.class);
        when(allow.matcher(anyLong())).thenReturn(HostSecurityAllowListService.AllowList.EMPTY);
        signals = new HostSecuritySignals(executor, configs, agents, accounts, mock(XpLogSourceRepository.class), allow, ingest);
        signals.setRulesEnabled(true);
    }
    /** One evaluation, then the committed events delivered to the bridge (it listens after commit). */
    private void tick(Instant now) {
        signals.evaluateAll(now);
        List<SecurityFindingChangedEvent> batch = new ArrayList<>(published);
        published.clear();
        batch.forEach(bridge::onFindingChanged);
    }
    private List<XpIncident> security() {
        return mem.stored.stream().filter(i -> "SECURITY".equals(i.getOrigin())).toList();
    }
    private void failedConnections(int n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("instance_id", HOST);
        m.put("source", "journald");
        m.put("ip", "10.0.0.50");
        m.put("minute_ms", NOW.minus(20, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MINUTES).toEpochMilli());
        m.put("c", (long) n);
        failures.add(m);
    }
    private void line(Instant ts, HostAuthPatternsTest.Line l) {
        events.add(HostSecuritySignalsTest.eventRow(HOST, ts, l));
    }
    private CloudSecurityFinding only() {
        assertEquals(1, stored.size(), String.valueOf(stored.keySet()));
        return stored.values().iterator().next();
    }
    @Test
    void aCriticalHostFindingOpensACriticalSecurityIncidentWithoutEmailInTheObservePeriod() {
        failedConnections(5);
        line(NOW.minusSeconds(60), journald("sshd", "Accepted publickey for deploy from 10.0.0.50 port 5000 ssh2: RSA SHA256:x"));
        tick(NOW);
        CloudSecurityFinding f = only();
        assertEquals(CloudSecurityFinding.SOURCE_XAMOPS_HOST, f.getSource());
        assertEquals("CRITICAL", f.getSeverity());
        assertEquals(HostSecuritySignals.SSH_LOGIN_AFTER_FAILURES, f.getControlId());
        assertNotNull(f.getNotifiedAt(), "observe period: the Security Center sweep skips it");
        assertEquals(1, security().size());
        XpIncident i = security().get(0);
        assertEquals("CRITICAL", i.getSeverity());
        assertEquals(i.getId(), f.getXpIncidentId());
        verify(mem.repo, never()).claimSecurityEmail(anyLong(), anyLong(), any());
        verify(router, never()).routePredefinedTo(anyList(), any());
        verify(router, never()).routePredefined(anyLong(), anyLong(), any());
    }
    @Test
    void aHighHostFindingOpensAHighSecurityIncidentAndTheSameLinesNextMinuteChangeNothing() {
        line(NOW.minusSeconds(60), journald("useradd", "new user: name=backdoor, UID=1001, GID=1001, home=/home/backdoor, shell=/bin/bash"));
        tick(NOW);
        CloudSecurityFinding f = only();
        assertEquals("HIGH", f.getSeverity());
        assertEquals(HostSecuritySignals.LOCAL_USER_CREATED, f.getControlId());
        assertEquals("backdoor", f.getPrincipal());
        assertEquals(1, security().size());
        assertEquals("HIGH", security().get(0).getSeverity());
        tick(NOW.plusSeconds(60));
        assertEquals(1, stored.size(), "updated, not repeated");
        assertEquals(1, security().size());
        assertEquals(1, mem.eventsOf(security().get(0).getId()).size());
        verify(router, never()).routePredefinedTo(anyList(), any());
    }
    @Test
    void aMediumHostFindingIsSavedButOpensNoIncidentUnderMinimumSeverityHigh() {
        line(NOW.minusSeconds(60), journald("sshd", "Accepted password for deploy from 203.0.113.7 port 5000 ssh2"));
        tick(NOW);
        CloudSecurityFinding f = only();
        assertEquals("MEDIUM", f.getSeverity());
        assertEquals(HostSecuritySignals.SSH_PASSWORD_LOGIN_INTERNET, f.getControlId());
        assertNotNull(f.getNotifiedAt());
        assertTrue(security().isEmpty());
    }
    @Test
    void withHostNotificationsOnTheIncidentEmailIsSentAndTheFindingIsLeftForTheSweep() {
        signals.setNotificationsEnabled(true);
        bridge.setHostRuleNotifications(true);
        line(NOW.minusSeconds(60), journald("gpasswd", "user backdoor added by root to group sudo"));
        tick(NOW);
        CloudSecurityFinding f = only();
        assertEquals(HostSecuritySignals.ADMIN_GROUP_ADDED, f.getControlId());
        assertNull(f.getNotifiedAt());
        verify(router, times(1)).routePredefinedTo(eq(List.of("ops@example.com")), any());
    }
    // ---- a repeat attack on an ACTIVE finding ----
    /** 25 failed logins from 10.0.0.50 in the minute before {@code tickAt}: an ssh-brute-force hit (HIGH). */
    private void bruteForceBefore(Instant tickAt) {
        failures.clear();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("instance_id", HOST);
        m.put("source", "journald");
        m.put("ip", "10.0.0.50");
        m.put("minute_ms", tickAt.minusSeconds(60).truncatedTo(ChronoUnit.MINUTES).toEpochMilli());
        m.put("c", 25L);
        failures.add(m);
    }
    private void assertNothingSent() {
        verify(mem.repo, never()).claimSecurityEmail(anyLong(), anyLong(), any());
        verify(router, never()).routePredefinedTo(anyList(), any());
        verify(router, never()).routePredefined(anyLong(), anyLong(), any());
    }
    @Test
    void newEvidenceAfterThePersonResolvedTheIncidentOpensANewOneWithoutEmailInTheObservePeriod() {
        bruteForceBefore(NOW);
        tick(NOW);
        CloudSecurityFinding f = only();
        assertEquals(HostSecuritySignals.SSH_BRUTE_FORCE, f.getControlId());
        XpIncident first = security().get(0);
        assertEquals(first.getId(), f.getXpIncidentId());
        first.setState("RESOLVED"); // resolved by a person; the finding stays ACTIVE
        assertEquals(CloudSecurityFinding.STATUS_ACTIVE, f.getStatus());
        Instant later = NOW.plus(5, ChronoUnit.MINUTES);
        bruteForceBefore(later);
        tick(later);
        assertEquals(1, stored.size(), "still one finding per host, rule and source IP");
        assertEquals(2, security().size(), "the same attacker again opens a new incident");
        XpIncident second = security().get(1);
        assertEquals("OPEN", second.getState());
        assertEquals("HIGH", second.getSeverity());
        assertEquals(second.getId(), only().getXpIncidentId());
        assertNothingSent();
    }
    @Test
    void continuousEvidenceWithinTheGapStaysInTheOpenIncident() {
        for (int m = 0; m <= 30; m += 5) {
            Instant at = NOW.plus(m, ChronoUnit.MINUTES);
            bruteForceBefore(at);
            tick(at);
        }
        CloudSecurityFinding f = only();
        assertEquals(1, security().size());
        XpIncident i = security().get(0);
        assertEquals(i.getId(), f.getXpIncidentId());
        assertEquals(1, mem.eventsOf(i.getId()).size(), "only the OPENED event: continuous evidence adds nothing");
        assertNothingSent();
    }
    @Test
    void newEvidenceMoreThan60MinutesAfterThePreviousHitOpensANewIncidentEvenWhileTheOldOneIsOpen() {
        bruteForceBefore(NOW);
        tick(NOW);
        XpIncident first = security().get(0);
        // The old incident has been quiet for two hours (event times are wall-clock in the incident service).
        mem.timeline.forEach(e -> e.setTs(Instant.now().minus(2, ChronoUnit.HOURS)));
        Instant later = NOW.plus(90, ChronoUnit.MINUTES);
        bruteForceBefore(later);
        tick(later);
        assertEquals(1, stored.size());
        assertEquals(2, security().size(), "a new attack after a 60+ minute gap is a new incident");
        assertEquals("OPEN", first.getState());
        assertEquals(security().get(1).getId(), only().getXpIncidentId());
        assertNothingSent();
    }
    @Test
    void withHostNotificationsOnARepeatAfterAResolvedIncidentIsEmailedOnce() {
        signals.setNotificationsEnabled(true);
        bridge.setHostRuleNotifications(true);
        bruteForceBefore(NOW);
        tick(NOW);
        verify(router, times(1)).routePredefinedTo(eq(List.of("ops@example.com")), any());
        security().get(0).setState("RESOLVED");
        Instant later = NOW.plus(5, ChronoUnit.MINUTES);
        bruteForceBefore(later);
        tick(later);
        Instant again = NOW.plus(6, ChronoUnit.MINUTES);
        bruteForceBefore(again);
        tick(again);
        assertEquals(2, security().size());
        verify(router, times(2)).routePredefinedTo(eq(List.of("ops@example.com")), any());
    }
}

package com.xammer.cloud.xampulse.service.security;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.domain.XpHostSecurityRun;
import com.xammer.cloud.xampulse.domain.XpLogSource;
import com.xammer.cloud.xampulse.dto.XpHostSecurity;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpHostSecurityRunRepository;
import com.xammer.cloud.xampulse.repository.XpLogSourceRepository;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.repository.AwsInventorySyncStateRepository;
import com.xammer.cloud.service.security.DetectorCoverageService;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Host-rule coverage: a host or account the rules cannot judge is reported as such, never as covered.
 */
class HostSecurityCoverageTest {

    private static final Instant NOW = Instant.parse("2026-01-05T10:30:00Z");

    private XpAgentRepository agents;
    private CloudAccountRepository accounts;
    private XpLogSourceRepository logSources;
    private ClickHouseExecutor executor;
    private HostSecurityCoverage coverage;
    private final List<ScopedSql> executed = new ArrayList<>();
    private final Map<String, Long> presence = new HashMap<>();

    @BeforeEach
    void setUp() {
        agents = mock(XpAgentRepository.class);
        accounts = mock(CloudAccountRepository.class);
        logSources = mock(XpLogSourceRepository.class);
        executor = mock(ClickHouseExecutor.class);
        when(accounts.findById(7L)).thenReturn(Optional.of(aws(7L)));
        when(logSources.findByCloudAccountId(any())).thenReturn(List.of());
        when(executor.query(any(ScopedSql.class))).thenAnswer(inv -> {
            executed.add(inv.getArgument(0));
            List<Map<String, Object>> rows = new ArrayList<>();
            presence.forEach((id, c) -> rows.add(Map.of("instance_id", id, "c", c)));
            return rows;
        });
        coverage = new HostSecurityCoverage(agents, accounts, logSources, executor, Clock.fixed(NOW, ZoneOffset.UTC));
        coverage.setRulesEnabled(true);
    }

    private static CloudAccount aws(Long id) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setAwsAccountId("123456789012");
        a.setProvider("AWS");
        return a;
    }

    private static XpAgent agent(String instanceId, String state, String level, Instant goneAt) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(7L);
        a.setInstanceId(instanceId);
        a.setRegion("ap-south-1");
        a.setState(state);
        a.setCollectionLevel(level);
        a.setGoneAt(goneAt);
        return a;
    }

    private static Map<String, String> statuses(XpHostSecurity.Coverage c) {
        return c.hosts().stream().collect(Collectors.toMap(XpHostSecurity.Host::instanceId, XpHostSecurity.Host::status));
    }

    @Test
    void eachHostGetsItsOwnStatusAndOnlyJudgeableHostsAreReadUnderTheAccount() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-covered", "ACTIVE", "T1", null),
                agent("i-quiet", "ACTIVE", null, null), agent("i-t0", "ACTIVE", "T0", null), agent("i-stopped", "STOPPED", "T1", null),
                agent("i-gone", "ACTIVE", "T2", NOW.minusSeconds(60))));
        presence.put("i-covered", 12L);
        presence.put("i-other-account", 40L);
        XpHostSecurity.Coverage c = coverage.coverageFor(7L);
        Map<String, String> s = statuses(c);
        assertEquals(HostSecurityCoverage.COVERED, s.get("i-covered"));
        assertEquals(HostSecurityCoverage.NO_AUTH_LOGS, s.get("i-quiet"));
        assertEquals(HostSecurityCoverage.NOT_COVERED_T0, s.get("i-t0"));
        assertEquals(HostSecurityCoverage.AGENT_NOT_REPORTING, s.get("i-stopped"));
        assertEquals(HostSecurityCoverage.AGENT_NOT_REPORTING, s.get("i-gone"));
        assertEquals(5, c.hosts().size(), "a row of another host is not added");
        assertEquals(5, c.hostCount());
        assertEquals(1, c.coveredCount());
        assertEquals(4, c.notCoveredCount());
        assertEquals("PARTIAL", c.status());
        assertEquals(HostSecurityCoverage.JUDGED, c.ipRules());
        assertNull(c.ipRulesMessage());
        assertEquals(1, executed.size());
        ScopedSql q = executed.get(0);
        assertEquals(List.of(7L), q.tenantIds());
        assertEquals(List.of(7L, NOW.minus(Duration.ofHours(24)).toEpochMilli(), NOW.toEpochMilli(), "i-covered", "i-quiet"),
                q.params().subList(0, 5), "the account, a 24 hour window and only the judgeable hosts");
        assertTrue(!q.params().contains("i-t0") && !q.params().contains("i-stopped") && !q.params().contains("i-gone"));
    }

    @Test
    void aT0HostIsNeverCovered() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-t0", "ACTIVE", "T0", null)));
        presence.put("i-t0", 100L);
        XpHostSecurity.Coverage c = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.NOT_COVERED_T0, statuses(c).get("i-t0"));
        assertTrue(c.hosts().get(0).message().startsWith("Not covered"));
        assertEquals("NOT_COVERED", c.status());
        assertEquals(0, executed.size(), "a T0 host is not read");
    }

    @Test
    void aHostWithoutAuthLinesIsNoAuthLogs() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-quiet", "ACTIVE", "T1", null)));
        XpHostSecurity.Coverage c = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.NO_AUTH_LOGS, statuses(c).get("i-quiet"));
        assertEquals("NOT_COVERED", c.status());
    }

    @Test
    void aMaskedIpAccountCannotJudgeTheIpRulesAndIsNotAllClear() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-covered", "ACTIVE", "T1", null)));
        presence.put("i-covered", 3L);
        XpLogSource src = new XpLogSource();
        src.setCloudAccountId(7L);
        src.setEnabled(true);
        src.setRedactionJson("[{\"rule\":\"ips\",\"pattern\":\"\\\\b\\\\d{1,3}(\\\\.\\\\d{1,3}){3}\\\\b\"}]");
        when(logSources.findByCloudAccountId(7L)).thenReturn(List.of(src));
        XpHostSecurity.Coverage c = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.CANNOT_JUDGE, c.ipRules());
        assertEquals(HostSecurityCoverage.IP_RULES_MASKED, c.ipRulesMessage());
        assertEquals(HostSecurityCoverage.COVERED, statuses(c).get("i-covered"));
        assertNotEquals(HostSecurityCoverage.COVERED, c.status());
        assertTrue(c.message().contains("IP-based rules cannot be judged"));
        assertEquals(HostSecurityCoverage.CANNOT_JUDGE, coverage.summaryFor(7L).get("ipRules"));
    }

    @Test
    void aFailedReadIsUnknownAndNotCached() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-1", "ACTIVE", "T1", null)));
        when(executor.query(any(ScopedSql.class))).thenThrow(new IllegalStateException("clickhouse down"))
                .thenReturn(List.of(Map.of("instance_id", "i-1", "c", 5L)));
        XpHostSecurity.Coverage first = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.UNKNOWN, statuses(first).get("i-1"));
        assertEquals(HostSecurityCoverage.UNKNOWN, first.status());
        assertEquals(1, first.unknownCount());
        XpHostSecurity.Coverage second = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.COVERED, statuses(second).get("i-1"));
        assertEquals(HostSecurityCoverage.COVERED, second.status());
    }

    @Test
    void aGoodResultIsCachedFor15Minutes() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-1", "ACTIVE", "T1", null)));
        presence.put("i-1", 1L);
        coverage.coverageFor(7L);
        coverage.coverageFor(7L);
        verify(executor, times(1)).query(any(ScopedSql.class));
        verify(agents, times(1)).findByCloudAccountId(7L);
    }

    @Test
    void anAzureAccountsHostsAreNotAwsAndNothingIsRead() {
        CloudAccount azure = new CloudAccount();
        azure.setId(7L);
        azure.setProvider("AZURE");
        when(accounts.findById(7L)).thenReturn(Optional.of(azure));
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("vm-1", "ACTIVE", "T1", null)));
        XpHostSecurity.Coverage c = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.NOT_AWS, statuses(c).get("vm-1"));
        assertEquals("NOT_COVERED", c.status());
        verifyNoInteractions(executor);
    }

    @Test
    void noAgentsIsNoHosts() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of());
        XpHostSecurity.Coverage c = coverage.coverageFor(7L);
        assertEquals("NO_HOSTS", c.status());
        assertEquals(0, c.hostCount());
        verifyNoInteractions(executor);
    }

    @Test
    void summaryIsEmptyWithTheRulesFlagOffAndReadsNothing() {
        coverage.setRulesEnabled(false);
        assertTrue(coverage.summaryFor(7L).isEmpty());
        verifyNoInteractions(executor, agents, logSources);
    }

    @Test
    void summaryCarriesCountsAndTheMessage() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-1", "ACTIVE", "T1", null), agent("i-t0", "ACTIVE", "T0", null)));
        presence.put("i-1", 1L);
        Map<String, Object> s = coverage.summaryFor(7L);
        assertEquals("PARTIAL", s.get("status"));
        assertEquals(2, s.get("hostCount"));
        assertEquals(1, s.get("coveredCount"));
        assertEquals(1, s.get("notCoveredCount"));
        assertEquals(HostSecurityCoverage.JUDGED, s.get("ipRules"));
        assertEquals("1 of 2 hosts are judged by the host rules. 1 host is not covered.", s.get("message"));
    }

    private static ApplicationContextRunner runner(boolean xampulse, boolean hostRules) {
        return new ApplicationContextRunner()
                .withPropertyValues("xampulse.enabled=" + xampulse, "xampulse.security.host-rules.enabled=" + hostRules)
                .withBean("objectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean("redisObjectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean(XpAgentRepository.class, () -> mock(XpAgentRepository.class))
                .withBean(CloudAccountRepository.class, () -> mock(CloudAccountRepository.class))
                .withBean(XpLogSourceRepository.class, () -> mock(XpLogSourceRepository.class))
                .withBean(ClickHouseExecutor.class, () -> mock(ClickHouseExecutor.class))
                .withBean(AwsInventorySyncStateRepository.class, () -> mock(AwsInventorySyncStateRepository.class))
                .withUserConfiguration(HostSecurityCoverage.class, DetectorCoverageService.class);
    }

    @Test
    void theBeanExistsOnlyWithXamPulseOnAndReadsTheRulesFlag() {
        runner(true, true).run(ctx -> {
            assertThat(ctx).hasNotFailed().hasBean("xpHostSecurityCoverage");
            assertTrue(ctx.getBean(HostSecurityCoverage.class).rulesEnabled());
        });
        runner(true, false).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertTrue(ctx.getBean(HostSecurityCoverage.class).summaryFor(7L).isEmpty());
            assertTrue(!ctx.getBean(DetectorCoverageService.class).coverageFor(7L).containsKey("hostRules"));
        });
        runner(false, true).run(ctx -> {
            assertThat(ctx).hasNotFailed().doesNotHaveBean(HostSecurityCoverage.class);
            assertTrue(!ctx.getBean(DetectorCoverageService.class).coverageFor(7L).containsKey("hostRules"));
        });
    }
    // ---- the latest rule run ----
    private XpHostSecurityRunRepository runs(XpHostSecurityRun row) {
        XpHostSecurityRunRepository runs = mock(XpHostSecurityRunRepository.class);
        when(runs.findById(7L)).thenReturn(Optional.ofNullable(row));
        coverage.setRuns(runs);
        return runs;
    }
    private static XpHostSecurityRun run(Instant at, String failedReads, String reason) {
        XpHostSecurityRun r = new XpHostSecurityRun();
        r.setCloudAccountId(7L);
        r.setLastRunAt(at);
        r.setFailedReads(failedReads);
        r.setReason(reason);
        return r;
    }
    @Test
    void aRecentCleanRunKeepsCoveredAndSaysTheRulesRan() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-covered", "ACTIVE", "T1", null)));
        presence.put("i-covered", 3L);
        runs(run(NOW.minusSeconds(60), null, null));
        XpHostSecurity.Coverage c = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.COVERED, c.status());
        assertEquals(HostSecurityCoverage.COVERED, statuses(c).get("i-covered"));
        assertEquals(HostSecurityCoverage.RUN_OK, c.rulesRun());
        assertEquals(NOW.minusSeconds(60), c.lastRunAt());
        assertEquals(HostSecurityCoverage.RUN_OK, coverage.summaryFor(7L).get("rulesRun"));
    }
    @Test
    void aFailedLatestRunIsRulesCouldNotRunAndNeverCovered() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-covered", "ACTIVE", "T1", null),
                agent("i-t0", "ACTIVE", "T0", null)));
        presence.put("i-covered", 3L);
        runs(run(NOW.minusSeconds(60), "failures", "ClickHouseException"));
        XpHostSecurity.Coverage c = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.RULES_NOT_RUN, c.status());
        assertEquals(HostSecurityCoverage.RUN_FAILED, c.rulesRun());
        assertEquals(HostSecurityCoverage.RULES_NOT_RUN, statuses(c).get("i-covered"));
        assertEquals(HostSecurityCoverage.NOT_COVERED_T0, statuses(c).get("i-t0"));
        assertEquals(0, c.coveredCount());
        assertEquals(2, c.notCoveredCount());
        assertTrue(c.rulesRunMessage().contains("SSH failure read failed") && c.rulesRunMessage().contains("ClickHouseException"),
                c.rulesRunMessage());
        assertTrue(c.message().startsWith("The host rules could not run"), c.message());
        assertEquals(HostSecurityCoverage.RULES_NOT_RUN, coverage.summaryFor(7L).get("status"));
        assertEquals(HostSecurityCoverage.RUN_FAILED, coverage.summaryFor(7L).get("rulesRun"));
    }
    @Test
    void noRunInTheLast10MinutesOrNoneAtAllIsRulesCouldNotRun() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-covered", "ACTIVE", "T1", null)));
        presence.put("i-covered", 3L);
        XpHostSecurityRunRepository runs = runs(run(NOW.minus(Duration.ofMinutes(11)), null, null));
        XpHostSecurity.Coverage stale = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.RULES_NOT_RUN, stale.status());
        assertEquals(HostSecurityCoverage.RUN_NOT_RUN, stale.rulesRun());
        assertEquals(HostSecurityCoverage.RULES_NOT_RUN, statuses(stale).get("i-covered"));
        when(runs.findById(7L)).thenReturn(Optional.empty());
        assertEquals(HostSecurityCoverage.RUN_NOT_RUN, coverage.coverageFor(7L).rulesRun(), "never ran (read fresh, not cached)");
        when(runs.findById(7L)).thenThrow(new IllegalStateException("db"));
        XpHostSecurity.Coverage unreadable = coverage.coverageFor(7L);
        assertEquals(HostSecurityCoverage.UNKNOWN, unreadable.rulesRun());
        assertEquals(HostSecurityCoverage.RULES_NOT_RUN, unreadable.status());
    }
    @Test
    void theRunOutcomeIsReadOnEveryCallWhileThePresenceIsCached() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-covered", "ACTIVE", "T1", null)));
        presence.put("i-covered", 3L);
        XpHostSecurityRunRepository runs = runs(run(NOW.minusSeconds(60), null, null));
        assertEquals(HostSecurityCoverage.COVERED, coverage.coverageFor(7L).status());
        when(runs.findById(7L)).thenReturn(Optional.of(run(NOW, "events", "IllegalStateException")));
        assertEquals(HostSecurityCoverage.RULES_NOT_RUN, coverage.coverageFor(7L).status());
        assertEquals(1, executed.size(), "presence read once");
    }
    @Test
    void aRedactionRuleForOnePrivateRangeMakesTheIpRulesCannotJudge() {
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent("i-covered", "ACTIVE", "T1", null)));
        presence.put("i-covered", 3L);
        for (String pattern : List.of("192\\\\.168\\\\.[0-9.]+", "172\\\\.(1[6-9]|2[0-9]|3[01])\\\\.[0-9.]+")) {
            XpLogSource src = new XpLogSource();
            src.setCloudAccountId(7L);
            src.setEnabled(true);
            src.setRedactionJson("[{\"rule\":\"internal\",\"pattern\":\"" + pattern + "\"}]");
            when(logSources.findByCloudAccountId(7L)).thenReturn(List.of(src));
            HostSecurityCoverage fresh = new HostSecurityCoverage(agents, accounts, logSources, executor, Clock.fixed(NOW, ZoneOffset.UTC));
            fresh.setRulesEnabled(true);
            XpHostSecurity.Coverage c = fresh.coverageFor(7L);
            assertEquals(HostSecurityCoverage.CANNOT_JUDGE, c.ipRules(), pattern);
            assertEquals(HostSecurityCoverage.IP_RULES_MASKED, c.ipRulesMessage());
            assertNotEquals(HostSecurityCoverage.COVERED, c.status());
        }
    }
}

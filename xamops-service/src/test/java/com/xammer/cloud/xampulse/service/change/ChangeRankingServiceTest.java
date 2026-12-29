package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import com.xammer.cloud.xampulse.service.insight.TopologyService;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService;
import com.xammer.cloud.xampulse.service.insight.WhatChangedService.RankedChange;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.QueryScope;
import com.xammer.cloud.xampulse.service.query.QueryScopeFactory;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ChangeRankingService: placement of each change, history from the same account only, and account-scoped reads. */
class ChangeRankingServiceTest {

    private static final long ACCOUNT = 7L;
    private static final Instant T = Instant.parse("2026-03-01T12:00:00Z");
    private static final Instant NOW = T.plus(Duration.ofHours(1));
    private static final String ASG_ARN = "arn:aws:autoscaling:us-east-1:123456789012:autoScalingGroup:9a1b:autoScalingGroupName/web-asg";

    private final ClickHouseExecutor executor = mock(ClickHouseExecutor.class);
    private final XpAgentRepository agents = mock(XpAgentRepository.class);
    private final XpIncidentRepository incidents = mock(XpIncidentRepository.class);
    private final List<ScopedSql> seen = new ArrayList<>();
    private final List<Map<String, Object>> changeRows = new ArrayList<>();
    private final List<Map<String, Object>> historyRows = new ArrayList<>();
    /** Service name to the hosts its spans ran on. */
    private final Map<String, List<String>> places = new HashMap<>();
    private ChangeRankingService svc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        QueryScopeFactory scopes = new QueryScopeFactory(
                new XamPulseAccessGuard(mock(CloudAccountAccessService.class), mock(CloudAccountRepository.class)), new XamPulseProperties());
        when(executor.query(any())).thenAnswer(inv -> respond(inv.getArgument(0)));
        when(executor.queryEach(any(), any())).thenAnswer(inv -> {
            QueryScope s = inv.getArgument(0);
            Function<QueryScope, ScopedSql> f = inv.getArgument(1);
            List<ClickHouseExecutor.TenantRows> out = new ArrayList<>();
            for (Long id : s.accountIds()) {
                out.add(new ClickHouseExecutor.TenantRows(id, respond(f.apply(s.forTenant(id)))));
            }
            return out;
        });
        XpAgent agent = new XpAgent();
        agent.setCloudAccountId(ACCOUNT);
        agent.setInstanceId("i-1");
        agent.setRegion("us-east-1");
        when(agents.findByCloudAccountId(ACCOUNT)).thenReturn(List.of(agent));
        when(incidents.findByCloudAccountIdIn(anyCollection(), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));
        ChangeQueryService query = new ChangeQueryService(scopes, executor);
        svc = new ChangeRankingService(query, new WhatChangedService(), scopes, executor, agents, incidents, 120);
    }

    private List<Map<String, Object>> respond(ScopedSql q) {
        seen.add(q);
        if (q.sql().contains("FROM xp_spans")) {
            for (var e : places.entrySet()) {
                if (q.params().contains(e.getKey())) {
                    return e.getValue().stream().map(h -> Map.<String, Object>of("instance_id", h, "container_id", "", "n", 5L)).toList();
                }
            }
            return List.of();
        }
        if (q.sql().contains("FROM xp_changes FINAL") && q.sql().contains(" source,")) {
            return changeRows;
        }
        if (q.sql().contains("FROM xp_changes FINAL")) {
            return historyRows;
        }
        throw new AssertionError("unexpected statement: " + q.sql());
    }

    private void change(String id, Instant ts, String category, String service, String region, String... resources) {
        Map<String, Object> r = new HashMap<>();
        r.put("change_id", id);
        r.put("ts_ms", ts.toEpochMilli());
        r.put("source", "DEPLOY_API");
        r.put("category", category);
        r.put("status", "SUCCEEDED");
        r.put("title", id);
        r.put("service", service);
        r.put("region", region);
        r.put("resources_txt", String.join("\n", resources));
        changeRows.add(r);
    }

    private void history(String id, Instant ts, String category, String service, String... resources) {
        historyRows.add(Map.of("change_id", id, "ts_ms", ts.toEpochMilli(), "category", category, "service", service,
                "resources_txt", String.join("\n", resources)));
    }

    private static XpIncident incident(long id, long account, Instant openedAt) {
        XpIncident i = new XpIncident();
        i.setId(id);
        i.setCloudAccountId(account);
        i.setOpenedAt(openedAt);
        return i;
    }

    private Map<String, RankedChange> rankById(List<String> hosts) {
        Map<String, RankedChange> out = new HashMap<>();
        svc.rankForAccount(ACCOUNT, hosts, T, NOW, 99L, 50).changes().forEach(r -> out.put(r.change().changeId(), r));
        return out;
    }

    private static Instant minutesBefore(long m) {
        return T.minus(Duration.ofMinutes(m));
    }

    @Test
    void eachPlacementLevelIsFound() {
        TopologyService topology = mock(TopologyService.class);
        when(topology.keys(eq(ACCOUNT), anyCollection())).thenReturn(Map.of("i-1", new Ec2FactsService.PeerKey("i-1", "m5.large", "web-asg", "web")));
        svc.setTopology(topology);
        places.put("checkout", List.of("i-1", "i-9"));
        places.put("billing", List.of("i-9"));
        change("host", minutesBefore(10), "CONFIG", "", "us-east-1", "sg-1", "i-1");
        change("service", minutesBefore(11), "DEPLOY", "checkout", "us-east-1");
        change("elsewhere", minutesBefore(12), "DEPLOY", "billing", "us-east-1");
        change("asg", minutesBefore(40), "SCALING", "", "us-east-1", "web-asg");
        change("asgArn", minutesBefore(41), "SCALING", "", "us-east-1", ASG_ARN);
        change("iam", minutesBefore(60), "IAM", "", "", "arn:aws:iam::123456789012:role/app");
        change("iamHost", minutesBefore(61), "IAM", "", "", "i-1");
        change("region", minutesBefore(80), "NETWORK", "", "us-east-1", "sg-2");
        change("unmapped", minutesBefore(100), "CONFIG", "", "");
        change("otherRegion", minutesBefore(101), "CONFIG", "", "eu-west-1");
        Map<String, RankedChange> r = rankById(List.of("i-1"));
        assertThat(r.get("host").scope()).isEqualTo("HOST");
        assertThat(r.get("host").colocation()).isEqualTo(1.0);
        assertThat(r.get("service").scope()).isEqualTo("SERVICE");
        assertThat(r.get("service").colocation()).isEqualTo(0.85);
        assertThat(r.get("elsewhere").scope()).isEqualTo("REGION");
        assertThat(r.get("asg").scope()).isEqualTo("TIER");
        assertThat(r.get("asg").colocation()).isEqualTo(0.7);
        assertThat(r.get("asgArn").scope()).isEqualTo("TIER");
        assertThat(r.get("iam").scope()).isEqualTo("ACCOUNT");
        assertThat(r.get("iam").colocation()).isEqualTo(0.2);
        assertThat(r.get("iamHost").scope()).isEqualTo("HOST");
        assertThat(r.get("region").scope()).isEqualTo("REGION");
        assertThat(r.get("region").colocation()).isEqualTo(0.3);
        assertThat(r.get("unmapped").scope()).isEqualTo("ACCOUNT_REGION");
        assertThat(r.get("unmapped").colocation()).isEqualTo(0.3);
        assertThat(r.get("otherRegion").scope()).isEqualTo("OTHER");
        assertThat(r.get("otherRegion").colocation()).isEqualTo(0.0);
        assertThat(r.get("service").reason()).isEqualTo("Deployed 11 min before the first alert, on the same service; "
                + "cannot be told apart from another change within 10 min");
        verify(topology).keys(eq(ACCOUNT), anyCollection());
    }

    @Test
    void withoutTopologyOrWhenItFailsTheTierLevelIsSkipped() {
        change("asg", minutesBefore(40), "SCALING", "", "", "web-asg");
        change("asgArn", minutesBefore(70), "SCALING", "", "us-east-1", ASG_ARN);
        Map<String, RankedChange> none = rankById(List.of("i-1"));
        assertThat(none.get("asg").scope()).isEqualTo("ACCOUNT_REGION");
        assertThat(none.get("asgArn").scope()).isEqualTo("REGION");
        TopologyService broken = mock(TopologyService.class);
        when(broken.keys(any(), anyCollection())).thenThrow(new IllegalStateException("ec2 down"));
        svc.setTopology(broken);
        Map<String, RankedChange> failed = rankById(List.of("i-1"));
        assertThat(failed.get("asg").scope()).isEqualTo("ACCOUNT_REGION");
        assertThat(failed.get("asgArn").scope()).isEqualTo("REGION");
    }

    @Test
    void failedServiceAndRegionLookupsFallToTheNextLevel() {
        doThrow(new IllegalStateException("clickhouse down")).when(executor).query(any());
        doThrow(new IllegalStateException("db down")).when(agents).findByCloudAccountId(ACCOUNT);
        change("service", minutesBefore(11), "DEPLOY", "checkout", "us-east-1");
        change("unmapped", minutesBefore(30), "DEPLOY", "checkout", "");
        Map<String, RankedChange> r = rankById(List.of("i-1"));
        assertThat(r.get("service").scope()).isEqualTo("OTHER");
        assertThat(r.get("unmapped").scope()).isEqualTo("ACCOUNT_REGION");
    }

    @Test
    void withoutHostRegionsARegionTaggedChangeIsPlacedLikeOneWithoutARegion() {
        change("tagged", minutesBefore(12), "DEPLOY", "checkout", "us-east-1");
        change("untagged", minutesBefore(12), "DEPLOY", "checkout", "");
        // An account-wide incident: no hosts, so no host regions to compare with.
        Map<String, RankedChange> noHosts = rankById(List.of());
        assertThat(noHosts.get("tagged").scope()).isEqualTo("ACCOUNT_REGION");
        assertThat(noHosts.get("tagged").colocation()).isEqualTo(0.3);
        assertThat(noHosts.get("tagged").score()).isEqualTo(noHosts.get("untagged").score());
        // A host whose agent reported no region: the same.
        XpAgent noRegion = new XpAgent();
        noRegion.setCloudAccountId(ACCOUNT);
        noRegion.setInstanceId("i-2");
        when(agents.findByCloudAccountId(ACCOUNT)).thenReturn(List.of(noRegion));
        assertThat(rankById(List.of("i-2")).get("tagged").scope()).isEqualTo("ACCOUNT_REGION");
    }

    @Test
    void aRegionTaggedDeployOnAnAccountWideIncidentReachesTheChatThreshold() {
        // 12 min before, DEPLOY: 0.35 x 0.9 + 0.25 x 1.0 + 0.30 x 0.3 = 0.655 (0.565 if it were placed OTHER).
        change("tagged", minutesBefore(12), "DEPLOY", "checkout", "us-east-1");
        RankedChange r = rankById(List.of()).get("tagged");
        assertThat(r.score()).isCloseTo(0.655, within(0.001)).isGreaterThanOrEqualTo(0.6);
        assertThat(new RecentChangeLineService(svc, 0.6).lineFor(ACCOUNT, null, T))
                .contains("Recent change: tagged (12 min before)");
    }

    @Test
    void atMostTenServicesAreLookedUp() {
        for (int i = 0; i < 14; i++) {
            change("c" + i, minutesBefore(5L * i), "DEPLOY", "svc" + i, "");
        }
        svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, null, 5);
        assertThat(seen.stream().filter(q -> q.sql().contains("FROM xp_spans")).count()).isEqualTo(ChangeRankingService.MAX_SERVICES);
    }

    @Test
    void historyCountsOnlyEarlierIncidentsOfTheSameAccountAfterALikeChange() {
        Instant prior = T.minus(Duration.ofDays(2));
        when(incidents.findByCloudAccountIdIn(anyCollection(), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(
                incident(99, ACCOUNT, T.minus(Duration.ofDays(1))),   // the incident being explained
                incident(50, ACCOUNT, prior),                          // after a like deploy: counts
                incident(51, 8L, prior),                               // another account: never counts
                incident(52, ACCOUNT, T.minus(Duration.ofDays(3))),    // only a CONFIG change before it
                incident(53, ACCOUNT, T.minus(Duration.ofDays(40))),   // older than 30 days
                incident(54, ACCOUNT, T.minus(Duration.ofDays(5))))));  // after a deploy of another service, shared resource
        history("h1", prior.minus(Duration.ofMinutes(30)), "DEPLOY", "checkout");
        history("h0", T.minus(Duration.ofDays(1)).minus(Duration.ofMinutes(10)), "DEPLOY", "checkout");
        history("h2", T.minus(Duration.ofDays(3)).minus(Duration.ofMinutes(20)), "CONFIG", "checkout");
        history("h3", T.minus(Duration.ofDays(5)).minus(Duration.ofMinutes(20)), "DEPLOY", "billing", "i-1");
        history("now", minutesBefore(12), "DEPLOY", "checkout");
        change("now", minutesBefore(12), "DEPLOY", "checkout", "", "i-1");
        RankedChange r = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5).changes().getFirst();
        assertThat(r.history()).isCloseTo(2.0 / 3, within(1e-9));
        verify(incidents).findByCloudAccountIdIn(List.of(ACCOUNT), PageRequest.of(0, 200, Sort.by(Sort.Direction.DESC, "openedAt")));
        ScopedSql hist = seen.stream().filter(q -> !q.sql().contains(" source,") && q.sql().contains("xp_changes")).findFirst().orElseThrow();
        assertThat(hist.params()).contains("DEPLOY").doesNotContain("CONFIG");
    }

    @Test
    void historyIsZeroWhenItCannotBeRead() {
        when(incidents.findByCloudAccountIdIn(anyCollection(), any(Pageable.class))).thenThrow(new IllegalStateException("db down"));
        change("now", minutesBefore(12), "DEPLOY", "checkout", "", "i-1");
        RankedChange r = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5).changes().getFirst();
        assertThat(r.history()).isEqualTo(0.0);
        assertThat(r.scope()).isEqualTo("HOST");
    }

    @Test
    void everyReadIsScopedToTheOneAccountAndTheWindow() {
        TopologyService topology = mock(TopologyService.class);
        when(topology.keys(anyLong(), anyCollection())).thenReturn(Map.of());
        svc.setTopology(topology);
        places.put("checkout", List.of("i-1"));
        when(incidents.findByCloudAccountIdIn(anyCollection(), any(Pageable.class))).thenReturn(
                new PageImpl<>(List.of(incident(50, ACCOUNT, T.minus(Duration.ofDays(2))))));
        change("a", minutesBefore(11), "DEPLOY", "checkout", "us-east-1");
        change("b", minutesBefore(30), "CONFIG", "", "");
        ChangeRankingService.IncidentChanges out = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, T.plusSeconds(30), 99L, 5);
        assertThat(seen).hasSizeGreaterThanOrEqualTo(3);
        assertThat(seen).allSatisfy(q -> {
            assertThat(q.tenantIds()).containsExactly(ACCOUNT);
            assertThat(q.params().getFirst()).isEqualTo(ACCOUNT);
        });
        assertThat(out.from()).isEqualTo(T.minus(Duration.ofMinutes(120)));
        assertThat(out.to()).isEqualTo(T.plusSeconds(30));
        assertThat(out.firstAlertAt()).isEqualTo(T);
        ScopedSql candidates = seen.getFirst();
        assertThat(candidates.params()).containsSequence(ACCOUNT, T.minus(Duration.ofMinutes(120)).toEpochMilli(), T.plusSeconds(30).toEpochMilli());
        assertThat(candidates.sql()).doesNotContain("instance_id");
        ChangeRankingService.IncidentChanges later = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5);
        assertThat(later.to()).isEqualTo(T.plus(Duration.ofMinutes(5)));
    }

    @Test
    void consideredCountsEveryChangeReadAndOnlyTheTopFiveAreReturned() {
        for (int i = 0; i < 8; i++) {
            change("c" + i, minutesBefore(10L * i + 1), "CONFIG", "", "");
        }
        ChangeRankingService.IncidentChanges out = svc.rankForAccount(ACCOUNT, List.of(), T, NOW, null, 5);
        assertThat(out.considered()).isEqualTo(8);
        assertThat(out.changes()).hasSize(5);
        assertThat(out.changes()).extracting(r -> r.change().changeId()).containsExactly("c0", "c1", "c2", "c3", "c4");
        assertThat(out.changes()).allSatisfy(r -> assertThat(r.change().accountId()).isEqualTo(ACCOUNT));
    }
    // ------------------------------------------------- on-demand changes (CloudTrail through ChangeSourceReader)
    private static com.xammer.cloud.xampulse.dto.ChangeEvent trail(String id, long account, Instant ts, String category,
                                                                   String region, String... resources) {
        return new com.xammer.cloud.xampulse.dto.ChangeEvent(id, account, ts, "CLOUDTRAIL", category, "SUCCEEDED", "trail " + id,
                null, null, null, null, null, "arn:aws:iam::123456789012:user/alice", region, List.of(resources), null, "");
    }
    private ChangeSourceReader reader(ChangeSourceReader.Outcome outcome) {
        ChangeSourceReader r = mock(ChangeSourceReader.class);
        when(r.read(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(outcome);
        svc.setLiveChanges(r);
        return r;
    }
    @Test
    void cloudTrailChangesAreMergedWithStoredOnesAndRankedWithTheSameWeights() {
        change("deploy-1", minutesBefore(30), "DEPLOY", "checkout", "us-east-1");
        reader(new ChangeSourceReader.Outcome(List.of(
                trail("ev-sg", ACCOUNT, minutesBefore(10), "NETWORK", "us-east-1", "sg-1", "i-1"),
                trail("deploy-1", ACCOUNT, minutesBefore(30), "DEPLOY", "us-east-1")), List.of()));
        ChangeRankingService.IncidentChanges out = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5);
        assertThat(out.considered()).isEqualTo(2);
        assertThat(out.notes()).isEmpty();
        RankedChange sg = out.changes().stream().filter(r -> r.change().changeId().equals("ev-sg")).findFirst().orElseThrow();
        assertThat(sg.scope()).isEqualTo("HOST");
        assertThat(sg.change().source()).isEqualTo("CLOUDTRAIL");
        assertThat(out.changes().getFirst().change().changeId()).isEqualTo("ev-sg");
        // The same change stored in xp_changes scores the same: CloudTrail changes take part with the same weights.
        svc.setLiveChanges(null);
        changeRows.clear();
        change("ev-sg", minutesBefore(10), "NETWORK", "", "us-east-1", "sg-1", "i-1");
        RankedChange stored = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5).changes().getFirst();
        assertThat(sg.score()).isCloseTo(stored.score(), within(1e-9));
        assertThat(stored.scope()).isEqualTo("HOST");
    }
    @Test
    void theStoredCopyOfALookedUpChangeWins() {
        change("deploy-1", minutesBefore(30), "DEPLOY", "checkout", "us-east-1");
        reader(new ChangeSourceReader.Outcome(List.of(trail("deploy-1", ACCOUNT, minutesBefore(30), "DEPLOY", "us-east-1")), List.of()));
        ChangeRankingService.IncidentChanges out = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5);
        assertThat(out.considered()).isEqualTo(1);
        // The stored copy wins over the looked-up one with the same id.
        assertThat(out.changes()).filteredOn(r -> r.change().changeId().equals("deploy-1")).singleElement()
                .satisfies(r -> assertThat(r.change().source()).isEqualTo("DEPLOY_API"));
    }
    @Test
    void theLookupAsksForTheIncidentsAccountHostRegionsAndWindow() {
        ChangeSourceReader r = reader(ChangeSourceReader.Outcome.NONE);
        svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5);
        verify(r).read(eq(ACCOUNT), eq(List.of("us-east-1")), eq(T.minus(Duration.ofMinutes(120))),
                eq(T.plus(Duration.ofMinutes(5))), eq(false));
        // The chat alert only peeks at the cache for the same window; it never starts or waits for a lookup.
        svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, null, 5, true);
        verify(r).peek(eq(ACCOUNT), eq(List.of("us-east-1")), eq(T.minus(Duration.ofMinutes(120))), eq(T.plus(Duration.ofMinutes(5))));
        verify(r, org.mockito.Mockito.never()).read(any(), any(), any(), any(), eq(true));
        verify(r, org.mockito.Mockito.never()).read(org.mockito.ArgumentMatchers.longThat(a -> a != ACCOUNT), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean());
    }
    @Test
    void withoutHostsTheAccountsAgentRegionsAreLookedUpMostHostsFirst() {
        List<XpAgent> list = new ArrayList<>();
        String[][] rows = {{"i-1", "us-east-1"}, {"i-2", "eu-west-1"}, {"i-3", "eu-west-1"}, {"i-4", "ap-south-1"},
                {"i-5", "ap-south-1"}, {"i-6", "ap-south-1"}, {"i-7", "sa-east-1"}};
        for (String[] row : rows) {
            XpAgent a = new XpAgent();
            a.setCloudAccountId(ACCOUNT);
            a.setInstanceId(row[0]);
            a.setRegion(row[1]);
            list.add(a);
        }
        XpAgent foreign = new XpAgent();
        foreign.setCloudAccountId(8L);
        foreign.setInstanceId("i-9");
        foreign.setRegion("me-south-1");
        list.add(foreign);
        when(agents.findByCloudAccountId(ACCOUNT)).thenReturn(list);
        ChangeSourceReader r = reader(ChangeSourceReader.Outcome.NONE);
        svc.rankForAccount(ACCOUNT, List.of(), T, NOW, null, 5);
        verify(r).read(eq(ACCOUNT), eq(List.of("ap-south-1", "eu-west-1", "sa-east-1")), any(), any(), eq(false));
    }
    @Test
    void anotherAccountsLookedUpChangeNeverAppears() {
        reader(new ChangeSourceReader.Outcome(List.of(trail("foreign", 8L, minutesBefore(5), "NETWORK", "us-east-1", "i-1")), List.of()));
        ChangeRankingService.IncidentChanges out = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5);
        assertThat(out.considered()).isZero();
        assertThat(out.changes()).isEmpty();
    }
    @Test
    void whatCouldNotBeReadComesBackAsNotesAndStoredChangesStillRank() {
        change("deploy-1", minutesBefore(30), "DEPLOY", "checkout", "us-east-1");
        reader(new ChangeSourceReader.Outcome(List.of(),
                List.of("AWS changes could not be read: CloudTrail is rate-limiting lookups for this account right now")));
        ChangeRankingService.IncidentChanges out = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5);
        assertThat(out.changes()).extracting(x -> x.change().changeId()).containsExactly("deploy-1");
        assertThat(out.notes()).containsExactly("AWS changes could not be read: CloudTrail is rate-limiting lookups for this account right now");
    }
    @Test
    void aFailingLookupFallsBackToStoredChanges() {
        change("deploy-1", minutesBefore(30), "DEPLOY", "checkout", "us-east-1");
        ChangeSourceReader r = mock(ChangeSourceReader.class);
        when(r.read(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenThrow(new IllegalStateException("boom"));
        svc.setLiveChanges(r);
        ChangeRankingService.IncidentChanges out = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5);
        assertThat(out.changes()).extracting(x -> x.change().changeId()).containsExactly("deploy-1");
        assertThat(out.notes()).isEmpty();
    }
    @Test
    void lookedUpChangesOutsideTheWindowAreDropped() {
        reader(new ChangeSourceReader.Outcome(List.of(trail("old", ACCOUNT, T.minus(Duration.ofMinutes(121)), "NETWORK", "us-east-1"),
                trail("late", ACCOUNT, T.plus(Duration.ofMinutes(6)), "NETWORK", "us-east-1")), List.of()));
        assertThat(svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5).considered()).isZero();
    }
    @Test
    void theLookupEndIsRoundedUpToTheMinuteAndFixedFiveMinutesAfterTheFirstAlert() {
        assertThat(ChangeRankingService.lookupEnd(T, T.plusSeconds(30))).isEqualTo(T.plusSeconds(60));
        assertThat(ChangeRankingService.lookupEnd(T, T.plusSeconds(60))).isEqualTo(T.plusSeconds(60));
        assertThat(ChangeRankingService.lookupEnd(T, T.plusSeconds(290))).isEqualTo(T.plusSeconds(300));
        assertThat(ChangeRankingService.lookupEnd(T, T.plusSeconds(300))).isEqualTo(T.plusSeconds(300));
        // A first alert off the minute: the fixed end is rounded up to the minute too.
        Instant off = T.plusSeconds(20);
        assertThat(ChangeRankingService.lookupEnd(off, off.plusSeconds(300))).isEqualTo(T.plusSeconds(360));
        assertThat(ChangeRankingService.lookupEnd(off, NOW)).isEqualTo(T.plusSeconds(360));
    }
    @Test
    void theLookupStartIsRoundedDownToTheMinute() {
        assertThat(ChangeRankingService.lookupStart(T)).isEqualTo(T);
        assertThat(ChangeRankingService.lookupStart(T.plusSeconds(59).plusMillis(900))).isEqualTo(T);
        assertThat(ChangeRankingService.lookupStart(T.minusSeconds(1))).isEqualTo(T.minusSeconds(60));
    }
    /** A source that counts its CloudTrail calls and answers with one change 10 minutes before T on i-1. */
    private static final class CountingSource implements ChangeSource {
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        @Override
        public String label() {
            return "AWS";
        }
        @Override
        public Read changes(Long accountId, List<String> regions, Instant from, Instant to) {
            calls.incrementAndGet();
            return new Read(List.of(trail("ev-sg", accountId, minutesBefore(10), "NETWORK", "us-east-1", "sg-1", "i-1")), null);
        }
    }
    private ChangeSourceReader realReader(CountingSource source) {
        ChangeSourceReader r = new ChangeSourceReader(null, 3000, 3000);
        r.setSources(List.of(source));
        svc.setLiveChanges(r);
        return r;
    }
    @Test
    void theAlertPathMakesNoCloudTrailCallWhenTheCacheIsCold() {
        change("deploy-1", minutesBefore(30), "DEPLOY", "checkout", "us-east-1");
        CountingSource source = new CountingSource();
        ChangeSourceReader r = realReader(source);
        try {
            ChangeRankingService.IncidentChanges out = svc.rankForAccount(ACCOUNT, List.of("i-1"), T.plusSeconds(5),
                    T.plusSeconds(10), null, 5, true);
            // Falls back to the stored changes, with no note and no CloudTrail call, now or in the background.
            assertThat(out.changes()).extracting(x -> x.change().changeId()).containsExactly("deploy-1");
            assertThat(out.notes()).isEmpty();
            assertThat(source.calls.get()).isZero();
        } finally {
            r.shutdown();
        }
    }
    @Test
    void theIncidentCardAndTheChatLineShareOneLookup() {
        CountingSource source = new CountingSource();
        ChangeSourceReader r = realReader(source);
        try {
            // The card (and XamAI) use the incident's opened time; the chat alert's first alert is the evaluator tick,
            // seconds apart in the same minute.
            Instant opened = T.plusSeconds(20);
            Instant tick = T.plusSeconds(5);
            ChangeRankingService.IncidentChanges card = svc.rankForAccount(ACCOUNT, List.of("i-1"), opened, NOW, 99L, 5);
            svc.rankForAccount(ACCOUNT, List.of("i-1"), opened, NOW, 99L, 5);
            ChangeRankingService.IncidentChanges chat = svc.rankForAccount(ACCOUNT, List.of("i-1"), tick, tick.plusSeconds(3), null, 5, true);
            assertThat(card.changes()).extracting(x -> x.change().changeId()).contains("ev-sg");
            assertThat(chat.changes()).extracting(x -> x.change().changeId()).contains("ev-sg");
            assertThat(source.calls.get()).isEqualTo(1);
        } finally {
            r.shutdown();
        }
    }
    @Test
    void withoutAReaderNothingChanges() {
        change("deploy-1", minutesBefore(30), "DEPLOY", "checkout", "us-east-1");
        ChangeRankingService.IncidentChanges out = svc.rankForAccount(ACCOUNT, List.of("i-1"), T, NOW, 99L, 5);
        assertThat(out.notes()).isEmpty();
        assertThat(out.considered()).isEqualTo(1);
    }
}

package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.dto.*;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.alert.channel.ChannelConfig;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.alert.channel.NotificationChannel;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AlertSupportTest {

    // ---------------- rule compiler ----------------

    private final RuleCompiler compiler = new RuleCompiler();
    private final Instant now = Instant.parse("2026-02-01T10:00:00Z");

    private XpAlertRule rule(XpCondition c) {
        return new XpAlertRule(null, null, "High CPU", true, "HIGH", new XpAlertScope(List.of(7L), List.of("i-0abc1234"), null), c,
                new XpGrouping(List.of("instance_id"), "15m"), new XpRouting(List.of(1L), false, "https://runbooks.example.com/cpu"));
    }

    private XpCondition metric() {
        return new XpCondition("METRIC_THRESHOLD", "system.cpu.utilization", List.of(new XpMetricFilter("state", "=", "idle")), null, "avg",
                "5m", "<", 0.1, "5m", "KEEP", null);
    }

    @Test
    void apmRulesWatchEveryServiceOrOneAndCompileToTheSpanStatistics() {
        List<XpCondition> all = List.of(
                new XpCondition("APM_ERROR_RATE", null, null, null, null, "5m", ">", 5.0, "5m", "OK", null),
                new XpCondition("APM_ERROR_RATE", null, List.of(new XpMetricFilter("service", "=", "xamops-service")), null, null, "5m", ">", 5.0, "5m", "OK", null),
                new XpCondition("APM_LATENCY", null, null, null, null, "5m", ">", 800.0, "5m", "OK", null),
                new XpCondition("APM_OUTSIDE_ERRORS", null, List.of(new XpMetricFilter("peer", "=", "chat.googleapis.com")), null, null, "15m", ">", 20.0, "0m", "OK", null));
        for (XpCondition c : all) {
            XpAlertRule r = rule(c);
            compiler.validate(r);
            RuleCompiler.Compiled out = compiler.compile(7L, r, now);
            assertTrue(out.sql().sql().contains("WHERE tenant_id IN (?)"), c.type());
            assertTrue(out.sql().sql().contains("FROM xp_span_stats_1m"), c.type());
            assertEquals(7L, out.sql().params().get(0));
            assertFalse(out.sql().sql().contains("xamops-service"), "the service name is a parameter");
        }
        assertTrue(compiler.compile(7L, rule(all.get(1)), now).sql().params().contains("xamops-service"));
        // Requests as the APM page counts them; calls out without databases.
        assertTrue(compiler.compile(7L, rule(all.get(0)), now).sql().sql().contains("entry = 1 AND held = 0"));
        assertTrue(compiler.compile(7L, rule(all.get(3)), now).sql().sql().contains("db_system = ''"));
    }

    @Test
    void apmRulesRefuseValuesAndTargetsThatMakeNoSense() {
        for (XpCondition bad : List.of(
                new XpCondition("APM_ERROR_RATE", null, null, null, null, "5m", ">", 150.0, "0m", "OK", null),
                new XpCondition("APM_LATENCY", null, null, null, null, "5m", ">", 0.0, "0m", "OK", null),
                new XpCondition("APM_ERROR_RATE", null, List.of(new XpMetricFilter("peer", "=", "x")), null, null, "5m", ">", 5.0, "0m", "OK", null),
                new XpCondition("APM_ERROR_RATE", null, List.of(new XpMetricFilter("service", "!=", "x")), null, null, "5m", ">", 5.0, "0m", "OK", null),
                new XpCondition("APM_OUTSIDE_ERRORS", null, List.of(new XpMetricFilter("service", "=", "x")), null, null, "5m", ">", 5.0, "0m", "OK", null),
                new XpCondition("APM_LATENCY", null, null, null, null, "5m", ">", null, "0m", "OK", null))) {
            assertThrows(XamPulseException.class, () -> compiler.validate(rule(bad)), bad.toString());
        }
    }

    @Test
    void everyConditionTypeValidatesAndCompilesToATenantScopedStatement() {
        List<XpCondition> all = List.of(
                metric(),
                new XpCondition("LOG_COUNT", null, null, "severity:error service:api", null, "10m", ">", 50.0, "0m", "OK", null),
                new XpCondition("HEARTBEAT_MISSING", null, null, null, null, "5m", null, null, "0m", "ALERT", null),
                new XpCondition("METRIC_ANOMALY", "system.cpu.load_average.1m", null, null, null, "15m", null, null, "5m", "KEEP", null),
                new XpCondition("FORECAST", "system.filesystem.utilization", null, null, null, "1h", null, null, "0m", "KEEP", 14),
                // Memory trends on its "used" state only: the forecast keeps the condition's filters.
                new XpCondition("FORECAST", "system.memory.utilization", List.of(new com.xammer.cloud.xampulse.dto.XpMetricFilter("state", "=", "used")),
                        null, null, "1h", null, null, "0m", "KEEP", 7));
        for (XpCondition c : all) {
            XpAlertRule r = rule(c);
            compiler.validate(r);
            RuleCompiler.Compiled out = compiler.compile(7L, r, now);
            assertTrue(out.sql().sql().contains("WHERE tenant_id IN (?)"), c.type());
            assertEquals(List.of(7L), out.sql().tenantIds());
            assertEquals(7L, out.sql().params().get(0));
            assertFalse(out.sql().sql().contains("i-0abc1234"), "instance ids are parameters");
        }
    }

    @Test
    void maliciousMetricFilterAndWindowValuesAreRejected() {
        XpCondition badMetric = new XpCondition("METRIC_THRESHOLD", "cpu'; DROP TABLE x;--", null, null, "avg", "5m", ">", 1.0, "0m", "KEEP", null);
        assertEquals("XP_INVALID_REQUEST", assertThrows(XamPulseException.class, () -> compiler.validate(rule(badMetric))).getCode());
        XpCondition badFilter = new XpCondition("LOG_COUNT", null, null, "tenant_id:1", null, "5m", ">", 1.0, "0m", "KEEP", null);
        assertEquals("XP_BAD_FILTER", assertThrows(XamPulseException.class, () -> compiler.validate(rule(badFilter))).getCode());
        XpCondition badAgg = new XpCondition("METRIC_THRESHOLD", "a.b", null, null, "avg) FROM secrets --", "5m", ">", 1.0, "0m", "KEEP", null);
        assertThrows(XamPulseException.class, () -> compiler.validate(rule(badAgg)));
        XpCondition badWindow = new XpCondition("METRIC_THRESHOLD", "a.b", null, null, "avg", "25h", ">", 1.0, "0m", "KEEP", null);
        assertThrows(XamPulseException.class, () -> compiler.validate(rule(badWindow)));
        XpCondition badFor = new XpCondition("METRIC_THRESHOLD", "a.b", null, null, "avg", "5m", ">", 1.0, "61m", "KEEP", null);
        assertThrows(XamPulseException.class, () -> compiler.validate(rule(badFor)));
        XpCondition badLabel = new XpCondition("METRIC_THRESHOLD", "a.b", List.of(new XpMetricFilter("k'x", "=", "v")), null, "avg", "5m", ">", 1.0, "0m", "KEEP", null);
        assertThrows(XamPulseException.class, () -> compiler.validate(rule(badLabel)));
    }

    @Test
    void ruleScopeAndRoutingRules() {
        XpCondition c = metric();
        assertThrows(XamPulseException.class, () -> compiler.validate(new XpAlertRule(null, null, "x", true, "HIGH",
                new XpAlertScope(List.of(1L, 2L), null, null), c, null, null)));
        assertThrows(XamPulseException.class, () -> compiler.validate(new XpAlertRule(null, null, "x", true, "HIGH",
                new XpAlertScope(List.of(1L), null, "env=prod"), c, null, null)));
        assertThrows(XamPulseException.class, () -> compiler.validate(new XpAlertRule(null, null, "x", true, "HIGH",
                new XpAlertScope(List.of(1L), null, null), c, null, new XpRouting(List.of(), true, null))));
        assertThrows(XamPulseException.class, () -> compiler.validate(new XpAlertRule(null, null, "x", true, "HIGH",
                new XpAlertScope(List.of(1L), null, null), c, null, new XpRouting(List.of(), false, "javascript:alert(1)"))));
        assertThrows(XamPulseException.class, () -> compiler.validate(new XpAlertRule(null, null, "x", true, "EXTREME",
                new XpAlertScope(List.of(1L), null, null), c, null, null)));
    }

    // ---------------- outbound URL guard ----------------

    private OutboundUrlGuard guardResolving(String... ips) {
        return new OutboundUrlGuard(host -> {
            List<InetAddress> out = new ArrayList<>();
            try {
                for (String ip : ips) {
                    out.add(InetAddress.getByName(ip));
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return out;
        });
    }

    @Test
    void guardRejectsPrivateLoopbackLinkLocalAndMetadataTargets() {
        String[] blocked = {"127.0.0.1", "10.1.2.3", "172.16.5.5", "192.168.1.1", "169.254.169.254", "0.0.0.0", "100.64.0.1",
                "198.18.0.1", "::1", "fe80::1", "fd00:ec2::254", "fc00::1", "224.0.0.1", "255.255.255.255", "::ffff:10.0.0.1"};
        for (String ip : blocked) {
            XamPulseException e = assertThrows(XamPulseException.class, () -> guardResolving(ip).validate("https://hooks.example.com/x"), ip);
            assertEquals("XP_INVALID_REQUEST", e.getCode());
        }
    }

    @Test
    void guardAllowsPublicTargetsAndBlocksRebindingToAnyPrivateAnswer() {
        assertEquals("hooks.example.com", guardResolving("93.184.216.34").validate("https://hooks.example.com/x").getHost());
        // DNS answers with one public and one private address: rejected.
        assertThrows(XamPulseException.class, () -> guardResolving("93.184.216.34", "10.0.0.5").validate("https://rebind.example.com/x"));
    }

    @Test
    void guardRejectsNonHttpsCredentialsAndUnresolvableHosts() {
        OutboundUrlGuard g = guardResolving("93.184.216.34");
        assertThrows(XamPulseException.class, () -> g.validate("http://hooks.example.com/x"));
        assertThrows(XamPulseException.class, () -> g.validate("ftp://hooks.example.com/x"));
        assertThrows(XamPulseException.class, () -> g.validate("https://user:pw@hooks.example.com/x"));
        assertThrows(XamPulseException.class, () -> g.validate("https:///nohost"));
        assertThrows(XamPulseException.class, () -> g.validate("not a url"));
        assertThrows(XamPulseException.class, () -> g.validate(null));
        assertThrows(XamPulseException.class, () -> new OutboundUrlGuard(h -> List.of()).validate("https://nx.example.com/"));
        assertThrows(XamPulseException.class, () -> g.validate("https://localhost-alias.example.com/" + "a".repeat(2100)));
    }

    // ---------------- notification router ----------------

    private final class Recorder implements NotificationChannel {
        final List<Notification> sent = new ArrayList<>();

        @Override public String kind() { return "WEBHOOK"; }

        @Override public void send(ChannelConfig config, Notification n) { sent.add(n); }
    }

    private Notification fired(String instance) {
        return new Notification("FIRED", "High CPU", "text", "HIGH", 7L, instance, 1L, "/xampulse/alerts?incident=1", now);
    }

    private NotificationRouter router(Recorder rec) {
        ChannelService channels = mock(ChannelService.class);
        when(channels.kindOf(eq(1L), eq(7L))).thenReturn("WEBHOOK");
        when(channels.load(eq(1L), eq(7L))).thenReturn(new ChannelConfig(null, "https://hooks.example.com/x"));
        when(channels.sender("WEBHOOK")).thenReturn(rec);
        return new NotificationRouter(channels);
    }

    @Test
    void silenceSuppressesDeliveryButNotTheDecisionRecord() {
        Recorder rec = new Recorder();
        var res = router(rec).route(7L, 5L, "i-1", Duration.ofMinutes(15), List.of(1L), fired("i-1"), true, now);
        assertEquals(NotificationRouter.Status.SUPPRESSED_SILENCED, res.status());
        assertTrue(rec.sent.isEmpty());
    }

    @Test
    void repeatsInsideTheDedupeWindowAreDroppedButResolveAlwaysGoesOut() {
        Recorder rec = new Recorder();
        NotificationRouter r = router(rec);
        assertEquals(NotificationRouter.Status.SENT, r.route(7L, 5L, "i-1", Duration.ofMinutes(15), List.of(1L), fired("i-1"), false, now).status());
        assertEquals(NotificationRouter.Status.SUPPRESSED_DEDUPE,
                r.route(7L, 5L, "i-1", Duration.ofMinutes(15), List.of(1L), fired("i-1"), false, now.plusSeconds(300)).status());
        assertEquals(NotificationRouter.Status.SENT,
                r.route(7L, 5L, "i-2", Duration.ofMinutes(15), List.of(1L), fired("i-2"), false, now.plusSeconds(300)).status(), "different group");
        assertEquals(NotificationRouter.Status.SENT,
                r.route(7L, 5L, "i-1", Duration.ofMinutes(15), List.of(1L), fired("i-1"), false, now.plusSeconds(1000)).status(), "window elapsed");
        Notification resolved = new Notification("RESOLVED", "High CPU", "ok", "HIGH", 7L, "i-1", 1L, null, now);
        assertEquals(NotificationRouter.Status.SENT, r.route(7L, 5L, "i-1", Duration.ofMinutes(15), List.of(1L), resolved, false, now.plusSeconds(1001)).status());
        assertEquals(4, rec.sent.size());
    }

    @Test
    void demoDataNeverReachesExternalChannelsAndMissingChannelsAreReported() {
        Recorder rec = new Recorder();
        NotificationRouter r = router(rec);
        assertEquals(NotificationRouter.Status.SKIPPED_DEMO,
                r.route(7L, 5L, "i-demo-1", Duration.ofMinutes(15), List.of(1L), fired("i-demo-1"), false, now).status());
        assertEquals(NotificationRouter.Status.NO_CHANNELS, r.route(7L, 5L, "i-1", Duration.ofMinutes(15), List.of(), fired("i-1"), false, now).status());
        assertEquals(NotificationRouter.Status.FAILED, r.route(7L, 5L, "i-9", Duration.ofMinutes(15), List.of(99L), fired("i-9"), false, now).status());
        assertTrue(rec.sent.isEmpty());
    }

    @Test
    void predefinedDeliveryUsesTheClaimedChannelWithoutTheCustomRuleCache() {
        Recorder rec = new Recorder();
        NotificationRouter r = router(rec);
        assertEquals(NotificationRouter.Status.SENT, r.routePredefined(7L, 1L, fired("i-1")).status());
        assertEquals(NotificationRouter.Status.SENT, r.routePredefined(7L, 1L, fired("i-1")).status(),
                "the persistent incident claim, not this router, owns predefined deduplication");
        assertEquals(NotificationRouter.Status.SKIPPED_DEMO, r.routePredefined(7L, 1L, fired("i-demo-1")).status());
        assertEquals(2, rec.sent.size());
    }

    @Test
    void configuredEmailSelectionIsDeterministicAndDoesNotCreateARecipientSetting() {
        com.xammer.cloud.xampulse.repository.XpChannelRepository repo = mock(com.xammer.cloud.xampulse.repository.XpChannelRepository.class);
        com.xammer.cloud.xampulse.domain.XpChannel webhook = new com.xammer.cloud.xampulse.domain.XpChannel();
        webhook.setId(1L);
        webhook.setKind("WEBHOOK");
        com.xammer.cloud.xampulse.domain.XpChannel later = new com.xammer.cloud.xampulse.domain.XpChannel();
        later.setId(9L);
        later.setKind("EMAIL");
        com.xammer.cloud.xampulse.domain.XpChannel first = new com.xammer.cloud.xampulse.domain.XpChannel();
        first.setId(4L);
        first.setKind("EMAIL");
        when(repo.findByCloudAccountId(7L)).thenReturn(List.of(later, webhook, first));
        ChannelService service = new ChannelService(repo, mock(com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard.class),
                new com.fasterxml.jackson.databind.ObjectMapper(), mock(OutboundUrlGuard.class), List.of());

        assertEquals(java.util.Optional.of(4L), service.firstEmailChannelId(7L));
        org.mockito.Mockito.verify(repo).findByCloudAccountId(7L);
        org.mockito.Mockito.verifyNoMoreInteractions(repo);
    }

    // ---------------- incident correlation ----------------

    @Test
    void incidentsGroupBySharedInstanceThenBySameRuleWithinTenMinutes() {
        IncidentCorrelator c = new IncidentCorrelator();
        // Was 2 hours old ("same instance, however old"); same-instance joins are now boxed to 60 minutes of activity.
        var a = new IncidentCorrelator.OpenIncident(1, List.of("i-1"), List.of(10L), now.minus(Duration.ofMinutes(50)));
        var b = new IncidentCorrelator.OpenIncident(2, List.of("i-2"), List.of(20L), now.minus(Duration.ofMinutes(5)));
        assertEquals(1, c.pick(List.of(b, a), "i-1", 99L, now).orElseThrow().id(), "same instance beats recency");
        var stale = new IncidentCorrelator.OpenIncident(3, List.of("i-1"), List.of(10L), now.minus(Duration.ofHours(2)));
        assertTrue(c.pick(List.of(stale), "i-1", 99L, now).isEmpty(), "a same-instance incident quiet for 2 hours no longer absorbs a new firing");
        assertEquals(2, c.pick(List.of(a, b), "i-3", 20L, now).orElseThrow().id(), "same rule firing on another host joins");
        assertTrue(c.pick(List.of(a, b), "i-3", 30L, now).isEmpty(), "a different rule on an unrelated host opens its own incident");
        assertTrue(c.pick(List.of(a), "i-3", 10L, now).isEmpty(), "same rule but the incident went quiet long ago");
    }

    @Test
    void sameInstanceJoinsOnlyWithinTheJoinWindow() {
        IncidentCorrelator c = new IncidentCorrelator();
        var recent = new IncidentCorrelator.OpenIncident(1, List.of("i-1"), List.of(10L), now.minus(Duration.ofMinutes(59)));
        var quiet = new IncidentCorrelator.OpenIncident(2, List.of("i-1"), List.of(10L), now.minus(Duration.ofMinutes(61)));
        assertEquals(1, c.pick(List.of(recent), "i-1", 99L, now).orElseThrow().id(), "active 59 min ago: joins");
        assertTrue(c.pick(List.of(quiet), "i-1", 99L, now).isEmpty(), "quiet 61 min: a different kind of firing opens its own incident");
        var mid = new IncidentCorrelator.OpenIncident(3, List.of("i-1"), List.of(10L), now.minus(Duration.ofMinutes(45)));
        assertTrue(c.pick(List.of(mid), "i-1", 99L, now).isPresent());
        c.setSameInstanceWindow(Duration.ofMinutes(30));
        assertTrue(c.pick(List.of(mid), "i-1", 99L, now).isEmpty(), "the window is a property");
        c.setSameInstanceWindow(null);
        assertTrue(c.pick(List.of(mid), "i-1", 99L, now).isPresent(), "no value keeps the 60 min default");
    }
    @Test
    void differentRulesOnHostsOfOneTierGroupButUnrelatedHostsAndOldIncidentsDoNot() {
        IncidentCorrelator c = new IncidentCorrelator();
        var web = new IncidentCorrelator.OpenIncident(2, List.of("i-web1"), List.of(20L), now.minus(Duration.ofMinutes(5)));
        var old = new IncidentCorrelator.OpenIncident(3, List.of("i-web3"), List.of(40L), now.minus(Duration.ofHours(1)));
        IncidentCorrelator.Tier tier = new IncidentCorrelator.Tier("asg:web", "Auto Scaling group web");
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Function<java.util.Collection<String>, Map<String, IncidentCorrelator.Tier>> tiers = ids -> {
            asked.incrementAndGet();
            return Map.of("i-web1", tier, "i-web2", tier, "i-web3", tier, "i-db1", new IncidentCorrelator.Tier("asg:db", "Auto Scaling group db"));
        };
        var j = c.join(List.of(web), "i-web2", 30L, now, tiers).orElseThrow();
        assertEquals(2, j.incident().id(), "errors on web-2 join CPU on web-1: one tier, one incident");
        assertEquals("same tier as i-web1 (Auto Scaling group web)", j.reason());
        assertTrue(c.join(List.of(web), "i-db1", 30L, now, tiers).isEmpty(), "another tier opens its own incident");
        assertTrue(c.join(List.of(old), "i-web2", 30L, now, tiers).isEmpty(), "same tier but quiet for an hour");
        asked.set(0);
        assertNull(c.join(List.of(web), "i-web1", 30L, now, tiers).orElseThrow().reason(), "same instance: no tier lookup needed");
        assertEquals(0, asked.get(), "EC2 is not asked when instance or rule already decide");
        assertTrue(c.join(List.of(web), "i-web2", 30L, now, ids -> Map.of()).isEmpty(), "no tier known: as before");
    }

    // ---------------- silence matching & channel masking ----------------

    @Test
    void emptySilenceMatcherMatchesNothing() {
        assertFalse(SilenceService.matches(new XpSilenceMatcher(null, null, null), 1L, "i-1", "HIGH"));
        assertFalse(SilenceService.matches(new XpSilenceMatcher(List.of(), List.of(), List.of()), 1L, "i-1", "HIGH"));
        assertTrue(SilenceService.matches(new XpSilenceMatcher(List.of("i-1"), null, null), 1L, "i-1", "HIGH"));
        assertFalse(SilenceService.matches(new XpSilenceMatcher(List.of("i-1"), null, null), 1L, "i-2", "HIGH"));
        assertTrue(SilenceService.matches(new XpSilenceMatcher(List.of("i-1"), List.of(5L), List.of("HIGH")), 5L, "i-1", "HIGH"));
        assertFalse(SilenceService.matches(new XpSilenceMatcher(List.of("i-1"), List.of(5L), List.of("LOW")), 5L, "i-1", "HIGH"));
    }

    @Test
    void channelSummariesMaskTheDestination() {
        assertEquals("hooks.slack.com/…/••••", ChannelService.mask("SLACK", new ChannelConfig(null, "https://hooks.slack.com/services/T0/B0/SECRETSECRET")));
        assertEquals("a***@example.com (+1)", ChannelService.mask("EMAIL", new ChannelConfig(List.of("alice@example.com", "bob@example.com"), null)));
        assertFalse(new ChannelConfig(null, "https://x/secret").toString().contains("secret"));
    }

    @Test
    void durationSpecAcceptsOnlyMinutesAndHours() {
        assertEquals(Duration.ofMinutes(5), DurationSpec.parse("5m", "w"));
        assertEquals(Duration.ofHours(24), DurationSpec.parse("24h", "w"));
        for (String bad : new String[] {"5", "5s", "m", "-5m", "5 m", "99999m", "", "1d"}) {
            assertThrows(XamPulseException.class, () -> DurationSpec.parse(bad, "w"), bad);
        }
    }
}

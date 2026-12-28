package com.xammer.cloud.xamai.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.Ticket;
import com.xammer.cloud.xampulse.domain.XpIncident;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeMatcherTest {

    private static final Long ACCOUNT = 42L;
    private final ObjectMapper mapper = new ObjectMapper();

    static KnowledgeEntry incidentEntry(long id, long sourceId, Long account, String alerts, String hosts, String resources,
                                        String titleNorm, Instant resolvedAt) {
        KnowledgeEntry e = new KnowledgeEntry();
        e.setId(id);
        e.setClientId(7L);
        e.setCloudAccountId(account);
        e.setSourceType("INCIDENT");
        e.setSourceId(sourceId);
        e.setStatus("APPROVED");
        e.setAlertKeys(alerts);
        e.setHosts(hosts);
        e.setResourceKeys(resources);
        e.setTitleNorm(titleNorm);
        e.setResolvedAt(resolvedAt);
        e.setTitle("t" + id);
        e.setCause("cause " + id);
        e.setFix("fix " + id);
        e.setMinutesToResolve(12);
        return e;
    }

    static KnowledgeEntry ticketEntry(long id, long sourceId, String category, String service, String subject, Instant resolvedAt) {
        KnowledgeEntry e = new KnowledgeEntry();
        e.setId(id);
        e.setClientId(7L);
        e.setSourceType("TICKET");
        e.setSourceId(sourceId);
        e.setStatus("APPROVED");
        e.setCategory(category);
        e.setService(service);
        e.setTitleNorm(KnowledgeMatcher.normaliseTitle(subject));
        e.setResolvedAt(resolvedAt);
        return e;
    }

    private KnowledgeMatcher.IncidentSignature source() {
        XpIncident i = new XpIncident();
        i.setId(100L);
        i.setCloudAccountId(ACCOUNT);
        i.setTitle("CPU above 91% on i-0abc1234");
        i.setSummaryJson("{\"ruleIds\":[],\"instanceIds\":[\"i-0abc\"],\"conditionKeys\":[\"cpu_high\"],"
                + "\"resourceKeys\":[\"disk:/var\"],\"text\":\"x\"}");
        return KnowledgeMatcher.incidentSignature(i, mapper);
    }

    @Test
    void signatureReadsSummaryJsonAndNormalisesTheTitle() {
        KnowledgeMatcher.IncidentSignature s = source();
        assertThat(s.alertKeys()).containsExactly("pre:cpu_high");
        assertThat(s.hosts()).containsExactly("i-0abc");
        assertThat(s.resourceKeys()).containsExactly("disk:/var");
        assertThat(s.titleNorm()).isEqualTo("cpu above #% on #");
        XpIncident rule = new XpIncident();
        rule.setTitle("Errors");
        rule.setSummaryJson("{\"ruleIds\":[12],\"instanceIds\":[]}");
        assertThat(KnowledgeMatcher.incidentSignature(rule, mapper).alertKeys()).containsExactly("rule:12");
    }

    @Test
    void incidentTierOneIsSameAlertOnTheSameHostWithTheHostName() {
        var e = incidentEntry(1, 1, ACCOUNT, "pre:cpu_high", "i-0abc", null, "x", Instant.parse("2026-12-01T00:00:00Z"));
        List<KnowledgeMatcher.Match> m = KnowledgeMatcher.matchIncident(100L, ACCOUNT, source(), List.of(e),
                (a, h) -> "i-0abc".equals(h) ? "web-1" : null);
        assertThat(m).hasSize(1);
        assertThat(m.get(0).why()).isEqualTo("Same alert (pre:cpu_high) on the same host (web-1)");
        assertThat(m.get(0).matchedOn()).containsExactly("alert:pre:cpu_high", "host:i-0abc");
        assertThat(m.get(0).where()).isEqualTo("web-1");
        assertThat(m.get(0).cause()).isEqualTo("cause 1");
    }

    @Test
    void incidentTierOneWithoutANameUsesTheId() {
        var e = incidentEntry(1, 1, ACCOUNT, "pre:cpu_high", "i-0abc", null, "x", null);
        assertThat(KnowledgeMatcher.matchIncident(100L, ACCOUNT, source(), List.of(e), null).get(0).why())
                .isEqualTo("Same alert (pre:cpu_high) on the same host (i-0abc)");
    }

    @Test
    void incidentTierOneOnASharedResource() {
        var e = incidentEntry(1, 1, ACCOUNT, "pre:cpu_high", "i-other", "disk:/var", "x", null);
        var m = KnowledgeMatcher.matchIncident(100L, ACCOUNT, source(), List.of(e), null).get(0);
        assertThat(m.why()).isEqualTo("Same alert (pre:cpu_high) on the same resource (disk:/var)");
        assertThat(m.matchedOn()).containsExactly("alert:pre:cpu_high", "resource:disk:/var");
    }

    @Test
    void incidentTierTwoIsSameAlertOnAnotherHost() {
        var e = incidentEntry(1, 1, 43L, "pre:cpu_high", "i-other", null, "x", null);
        var m = KnowledgeMatcher.matchIncident(100L, ACCOUNT, source(), List.of(e), null).get(0);
        assertThat(m.why()).isEqualTo("Same alert (pre:cpu_high) on another host");
        assertThat(m.matchedOn()).containsExactly("alert:pre:cpu_high");
    }

    @Test
    void incidentTierThreeIsSameTitleOnTheSameAccountOnly() {
        var same = incidentEntry(1, 1, ACCOUNT, "rule:9", "i-other", null, "cpu above #% on #", null);
        var otherAccount = incidentEntry(2, 2, 43L, "rule:9", "i-other", null, "cpu above #% on #", null);
        var m = KnowledgeMatcher.matchIncident(100L, ACCOUNT, source(), List.of(same, otherAccount), null);
        assertThat(m).hasSize(1);
        assertThat(m.get(0).entryId()).isEqualTo(1L);
        assertThat(m.get(0).why()).isEqualTo("Same incident title on this account");
    }

    @Test
    void ownEntryAndTicketEntriesAreNeverIncidentMatches() {
        var own = incidentEntry(1, 100, ACCOUNT, "pre:cpu_high", "i-0abc", null, "x", null);
        var ticket = ticketEntry(2, 5, "Technical", "EC2", "cpu high", null);
        ticket.setAlertKeys("pre:cpu_high");
        assertThat(KnowledgeMatcher.matchIncident(100L, ACCOUNT, source(), List.of(own, ticket), null)).isEmpty();
    }

    @Test
    void atMostThreeOrderedByTierThenNewest() {
        Instant d1 = Instant.parse("2026-12-01T00:00:00Z");
        Instant d2 = Instant.parse("2026-12-02T00:00:00Z");
        Instant d3 = Instant.parse("2026-12-03T00:00:00Z");
        var tier2New = incidentEntry(1, 1, ACCOUNT, "pre:cpu_high", "i-x", null, "x", d3);
        var tier1Old = incidentEntry(2, 2, ACCOUNT, "pre:cpu_high", "i-0abc", null, "x", d1);
        var tier1New = incidentEntry(3, 3, ACCOUNT, "pre:cpu_high", "i-0abc", null, "x", d2);
        var tier3 = incidentEntry(4, 4, ACCOUNT, "rule:1", "i-y", null, "cpu above #% on #", d3);
        var tier2Old = incidentEntry(5, 5, ACCOUNT, "pre:cpu_high", "i-z", null, "x", d1);
        var m = KnowledgeMatcher.matchIncident(100L, ACCOUNT, source(),
                List.of(tier2New, tier1Old, tier1New, tier3, tier2Old), null);
        assertThat(m).extracting(KnowledgeMatcher.Match::entryId).containsExactly(3L, 2L, 1L);
    }

    private static KnowledgeMatcher.TicketSignature ticket(String category, String service, String subject) {
        Ticket t = new Ticket();
        t.setCategory(category);
        t.setService(service);
        t.setSubject(subject);
        return KnowledgeMatcher.ticketSignature(t);
    }

    @Test
    void ticketTierOneIsSameCategoryAndServiceWithHalfTheWords() {
        // {website, down, after, deploy} minus stop word "after" -> {website, down, deploy}; other {website, down, today}
        var e = ticketEntry(1, 1, "Technical", "ec2", "Website down today", null);
        var m = KnowledgeMatcher.matchTicket(9L, ticket("technical", "EC2", "Website down after deploy"), List.of(e));
        assertThat(m).hasSize(1);
        assertThat(m.get(0).why()).isEqualTo("Same category (Technical) and service (ec2); 50% of subject words in common");
        assertThat(m.get(0).where()).isEqualTo("ec2");
        assertThat(m.get(0).matchedOn()).containsExactly("category:Technical", "service:ec2", "subject:50%");
    }

    @Test
    void ticketTierTwoIsSameCategoryWithSixtyPercent() {
        var e = ticketEntry(1, 1, "Technical", "RDS", "database connection timeout errors", null);
        var m = KnowledgeMatcher.matchTicket(9L, ticket("Technical", "EC2", "Database connection timeout"), List.of(e));
        assertThat(m).hasSize(1);
        assertThat(m.get(0).why()).isEqualTo("Same category (Technical); 75% of subject words in common");
    }

    @Test
    void ticketsBelowTheThresholdOrInAnotherCategoryDoNotMatch() {
        var sameServiceLow = ticketEntry(1, 1, "Technical", "EC2", "Website down today", null);
        var otherCategory = ticketEntry(2, 2, "Billing", "EC2", "Website down after deploy", null);
        var sameCategoryLow = ticketEntry(3, 3, "Technical", "RDS", "website down today", null);
        assertThat(KnowledgeMatcher.matchTicket(9L, ticket("Technical", "EC2", "Website slow after the deploy"),
                List.of(sameServiceLow, otherCategory, sameCategoryLow))).isEmpty();
    }

    @Test
    void ticketMatchesExcludeOwnEntryAndIncidentEntries() {
        var own = ticketEntry(1, 9, "Technical", "EC2", "Website down", null);
        var incident = incidentEntry(2, 3, ACCOUNT, null, null, null, "website down", null);
        incident.setCategory("Technical");
        incident.setService("EC2");
        assertThat(KnowledgeMatcher.matchTicket(9L, ticket("Technical", "EC2", "Website down"), List.of(own, incident))).isEmpty();
    }

    @Test
    void ticketWhereFallsBackToTheTicketNumber() {
        var e = ticketEntry(1, 77, "Technical", null, "Website down", null);
        assertThat(KnowledgeMatcher.ticketWhere(e)).isEqualTo("ticket #77");
        assertThat(KnowledgeMatcher.tokens("The website is DOWN for us")).isEqualTo(Set.of("website", "down"));
    }
}

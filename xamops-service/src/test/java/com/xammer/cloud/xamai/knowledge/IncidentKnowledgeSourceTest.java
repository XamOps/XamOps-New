package com.xammer.cloud.xamai.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xamai.sre.XamaiInvestigation;
import com.xammer.cloud.xamai.sre.XamaiInvestigationRepository;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpIncidentEvent;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IncidentKnowledgeSourceTest {

    private static final Long ACCOUNT = 42L;
    private static final Long OTHER_ACCOUNT = 43L;
    private static final Instant OPENED = Instant.parse("2026-12-24T10:00:00Z");

    private XpIncidentRepository incidents;
    private XpIncidentEventRepository events;
    private XamaiInvestigationRepository investigations;
    private CloudAccountRepository accounts;
    private KnowledgeEntryRepository entries;
    private IncidentKnowledgeSource source;

    @BeforeEach
    void setUp() {
        incidents = mock(XpIncidentRepository.class);
        events = mock(XpIncidentEventRepository.class);
        investigations = mock(XamaiInvestigationRepository.class);
        accounts = mock(CloudAccountRepository.class);
        entries = mock(KnowledgeEntryRepository.class);
        source = new IncidentKnowledgeSource(incidents, events, investigations, accounts, entries, new ObjectMapper(), 30);
        Client client = new Client();
        client.setId(7L);
        CloudAccount account = new CloudAccount();
        account.setId(ACCOUNT);
        account.setClient(client);
        when(accounts.findById(ACCOUNT)).thenReturn(Optional.of(account));
        when(investigations.findByIncidentId(anyLong())).thenReturn(Optional.empty());
    }

    private XpIncident resolved(long id, long minutes) {
        XpIncident i = new XpIncident();
        i.setId(id);
        i.setCloudAccountId(ACCOUNT);
        i.setTitle("CPU above 90%");
        i.setSeverity("HIGH");
        i.setState("RESOLVED");
        i.setOrigin("PREDEFINED");
        i.setOpenedAt(OPENED);
        i.setResolvedAt(OPENED.plus(Duration.ofMinutes(minutes)));
        i.setSummaryJson("{\"instanceIds\":[\"i-web-1\"],\"conditionKeys\":[\"cpu_high\"]}");
        when(incidents.findById(id)).thenReturn(Optional.of(i));
        return i;
    }

    private static XpIncidentEvent event(long incidentId, String kind, String text) {
        XpIncidentEvent e = new XpIncidentEvent();
        e.setIncidentId(incidentId);
        e.setKind(kind);
        e.setTs(OPENED);
        e.setPayloadJson(text);
        return e;
    }

    private void investigation(long incidentId, String status) {
        XamaiInvestigation inv = new XamaiInvestigation();
        inv.setIncidentId(incidentId);
        inv.setCloudAccountId(ACCOUNT);
        inv.setStatus(status);
        inv.setProbableCause("nginx worker leak");
        inv.setReport("Probable cause: nginx worker leak");
        when(investigations.findByIncidentId(incidentId)).thenReturn(Optional.of(inv));
    }

    @Test
    void autoResolvedQuicklyWithNoInvestigationOrCommentIsSkipped() {
        resolved(1, 20);
        when(events.findByIncidentIdOrderByTsAsc(1L)).thenReturn(List.of(event(1, "OPEN", "opened"),
                event(1, "RESOLVE", "Auto-resolved: all alerts recovered and stayed clear for 15 min")));
        KnowledgeSourceDocument doc = source.document(1L, null).orElseThrow();
        assertThat(doc.skipReason()).isEqualTo("Skipped: auto-resolved after 20 min with no investigation or comments.");
        assertThat(doc.clientId()).isEqualTo(7L);
        assertThat(doc.cloudAccountId()).isEqualTo(ACCOUNT);
        assertThat(doc.minutesToResolve()).isEqualTo(20);
    }

    @Test
    void aManualResolveIsDraftedEvenWhenQuick() {
        resolved(2, 5);
        when(events.findByIncidentIdOrderByTsAsc(2L)).thenReturn(List.of(event(2, "RESOLVE", "Resolved by alice")));
        assertThat(source.document(2L, null).orElseThrow().skipReason()).isNull();
    }

    @Test
    void anAutoResolveWithAFinishedInvestigationIsDrafted() {
        resolved(3, 20);
        investigation(3, "DONE");
        when(events.findByIncidentIdOrderByTsAsc(3L)).thenReturn(List.of(event(3, "RESOLVE", "Auto-resolved: gone")));
        KnowledgeSourceDocument doc = source.document(3L, null).orElseThrow();
        assertThat(doc.skipReason()).isNull();
        assertThat(doc.text()).contains("Probable cause: nginx worker leak");
    }

    @Test
    void anAutoResolveWithACommentIsDrafted() {
        resolved(4, 20);
        when(events.findByIncidentIdOrderByTsAsc(4L)).thenReturn(List.of(event(4, "COMMENT", "restarted nginx"),
                event(4, "RESOLVE", "Auto-resolved: gone")));
        assertThat(source.document(4L, null).orElseThrow().skipReason()).isNull();
    }

    @Test
    void anAutoResolveAfterTheThresholdIsDrafted() {
        resolved(5, 45);
        when(events.findByIncidentIdOrderByTsAsc(5L)).thenReturn(List.of(event(5, "RESOLVE", "Auto-resolved: gone")));
        assertThat(source.document(5L, null).orElseThrow().skipReason()).isNull();
    }

    @Test
    void theDocumentHoldsOnlyThisIncidentsEventsAndInvestigationRedactedAndCapped() {
        resolved(6, 50).setTitle("CPU above 90% token=abc123 on AKIAABCDEFGHIJKLMNOP");
        investigation(6, "DONE");
        List<XpIncidentEvent> timeline = new ArrayList<>();
        for (int n = 0; n < 60; n++) timeline.add(event(6, "FIRE", "firing " + n + " " + "x".repeat(400)));
        timeline.add(event(6, "COMMENT", "rotated password=hunter2 and AKIAABCDEFGHIJKLMNOP"));
        when(events.findByIncidentIdOrderByTsAsc(6L)).thenReturn(timeline);

        KnowledgeSourceDocument doc = source.document(6L, null).orElseThrow();

        verify(events).findByIncidentIdOrderByTsAsc(6L);
        verify(investigations).findByIncidentId(6L);
        assertThat(doc.text()).contains("Source: XamPulse incident 6").contains("token=[redacted]")
                .doesNotContain("abc123").doesNotContain("AKIAABCDEFGHIJKLMNOP")
                .doesNotContain("firing 0 ").doesNotContain("firing 20 ").contains("firing 21 ");
        assertThat(doc.text().length()).isLessThanOrEqualTo(KnowledgeRedactor.DOCUMENT_MAX);
        assertThat(doc.alertKeys()).isEqualTo("pre:cpu_high");
        assertThat(doc.hosts()).isEqualTo("i-web-1");
    }

    @Test
    void anIncidentOnAnotherAccountThanTheEntrysIsRefused() {
        resolved(7, 50);
        assertThat(source.document(7L, OTHER_ACCOUNT)).isEmpty();
        verify(events, never()).findByIncidentIdOrderByTsAsc(7L);
        assertThat(source.document(7L, ACCOUNT)).isPresent();
    }

    @Test
    void anAccountWithoutACustomerGivesNoDocument() {
        XpIncident i = resolved(8, 50);
        i.setCloudAccountId(99L);
        when(accounts.findById(99L)).thenReturn(Optional.empty());
        assertThat(source.document(8L, null)).isEmpty();
    }

    @Test
    void seenBeforeForAccountReturnsOnlySameAccountApprovedEntries() {
        XpIncident incident = resolved(9, 50);
        KnowledgeEntry same = KnowledgeMatcherTest.incidentEntry(1, 1, ACCOUNT, "pre:cpu_high", "i-web-1", null, "x", null);
        KnowledgeEntry otherAccount = KnowledgeMatcherTest.incidentEntry(2, 2, OTHER_ACCOUNT, "pre:cpu_high", "i-web-1", null, "x", null);
        KnowledgeEntry otherClient = KnowledgeMatcherTest.incidentEntry(3, 3, ACCOUNT, "pre:cpu_high", "i-web-1", null, "x", null);
        otherClient.setClientId(8L);
        when(entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(7L, "INCIDENT", "APPROVED"))
                .thenReturn(List.of(same, otherAccount, otherClient));

        assertThat(source.seenBeforeForAccount(incident)).extracting(KnowledgeMatcher.Match::entryId).containsExactly(1L);
        // The viewer's filter sees only the incident's client's rows.
        assertThat(source.matches(incident, batch -> batch)).extracting(KnowledgeMatcher.Match::entryId)
                .containsExactlyInAnyOrder(1L, 2L);
        assertThat(source.matches(incident, batch -> batch.stream().filter(e -> e.getId() == 2L).toList()))
                .extracting(KnowledgeMatcher.Match::entryId).containsExactly(2L);
    }

    // ─── SECURITY incidents ──────────────────────────────────────

    private XpIncident resolvedSecurity(long id) {
        XpIncident i = resolved(id, 50);
        i.setOrigin("SECURITY");
        i.setTitle("Security: UnauthorizedAccess:IAMUser/InstanceCredentialExfiltration");
        i.setSummaryJson("{\"instanceIds\":[\"i-web-1\"],\"findingIds\":[5],"
                + "\"principals\":[\"arn:aws:iam::123456789012:user/alice\"]}");
        return i;
    }

    @Test
    void aResolvedSecurityIncidentIsADraftCandidate() {
        XpIncident security = resolvedSecurity(20);
        when(incidents.findByCloudAccountIdAndStateAndResolvedAtGreaterThanEqual(org.mockito.ArgumentMatchers.eq(ACCOUNT),
                org.mockito.ArgumentMatchers.eq("RESOLVED"), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(security));
        when(events.findByIncidentIdOrderByTsAsc(20L)).thenReturn(List.of(event(20, "RESOLVE", "Resolved by alice")));

        assertThat(source.candidates(ACCOUNT, OPENED, 10)).containsExactly(20L);
        KnowledgeSourceDocument doc = source.document(20L, ACCOUNT).orElseThrow();
        assertThat(doc.skipReason()).isNull();
        assertThat(doc.text()).contains("Source: XamPulse incident 20");
    }

    @Test
    void aSecurityDocumentRedactsKeysAndTokens() {
        resolvedSecurity(21);
        XamaiInvestigation inv = new XamaiInvestigation();
        inv.setIncidentId(21L);
        inv.setCloudAccountId(ACCOUNT);
        inv.setStatus("DONE");
        inv.setProbableCause("Access key AKIAABCDEFGHIJKLMNOP was used from 203.0.113.9");
        inv.setReport("What happened: key AKIAABCDEFGHIJKLMNOP used\nEvidence:\n- CloudTrail: GetSessionToken by alice "
                + "returned sessionToken=FQoGZXIvYXdzEJr//////////wEaDOtherTokenValue and ASIAABCDEFGHIJKLMNOP\n"
                + "- secret=wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY");
        when(investigations.findByIncidentId(21L)).thenReturn(Optional.of(inv));
        when(events.findByIncidentIdOrderByTsAsc(21L)).thenReturn(List.of(
                event(21, "FIRING", "GuardDuty HIGH: credentials AKIAABCDEFGHIJKLMNOP by alice from 203.0.113.9"),
                event(21, "COMMENT", "rotated; old \"sessionToken\": \"IQoJb3JpZ2luX2VjEXAMPLE\" revoked, secret=abc123"),
                event(21, "RESOLVE", "Resolved by alice")));

        KnowledgeSourceDocument doc = source.document(21L, null).orElseThrow();

        assertThat(doc.text()).doesNotContain("AKIAABCDEFGHIJKLMNOP").doesNotContain("ASIAABCDEFGHIJKLMNOP")
                .doesNotContain("FQoGZXIvYXdzEJr").doesNotContain("IQoJb3JpZ2luX2VjEXAMPLE")
                .doesNotContain("wJalrXUtnFEMI").doesNotContain("abc123")
                .contains(KnowledgeRedactor.REDACTED);
    }
}

package com.xammer.cloud.xamai.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.core.XamAiService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeDrafterTest {

    private static final Long ACCOUNT = 42L;
    private static final Long OTHER_ACCOUNT = 43L;

    private XamAiService agent;
    private KnowledgeEntryRepository entries;
    private IncidentKnowledgeSource incidentSource;
    private TicketKnowledgeSource ticketSource;
    private KnowledgeDrafter drafter;
    /** A tiny in-memory table behind the repository mock. */
    private final Map<Long, KnowledgeEntry> rows = new HashMap<>();
    private final AtomicLong ids = new AtomicLong();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        agent = mock(XamAiService.class);
        entries = mock(KnowledgeEntryRepository.class);
        incidentSource = mock(IncidentKnowledgeSource.class);
        ticketSource = mock(TicketKnowledgeSource.class);
        ObjectProvider<IncidentKnowledgeSource> op = mock(ObjectProvider.class);
        when(op.getIfAvailable()).thenReturn(incidentSource);
        drafter = new KnowledgeDrafter(agent, entries, op, ticketSource, new ObjectMapper(), 20, 1, 20);
        drafter.useExecutor(Runnable::run);
        when(entries.findBySourceTypeAndSourceId(anyString(), any())).thenAnswer(a -> rows.values().stream()
                .filter(e -> e.getSourceType().equals(a.getArgument(0)) && e.getSourceId().equals(a.getArgument(1)))
                .findFirst());
        when(entries.save(any(KnowledgeEntry.class))).thenAnswer(a -> {
            KnowledgeEntry e = a.getArgument(0);
            if (e.getId() == null) e.setId(ids.incrementAndGet());
            rows.put(e.getId(), copy(e));
            return e;
        });
        when(entries.findById(any())).thenAnswer(a -> Optional.ofNullable(rows.get((Long) a.getArgument(0))).map(KnowledgeDrafterTest::copy));
    }

    private static KnowledgeEntry copy(KnowledgeEntry s) {
        KnowledgeEntry e = new KnowledgeEntry();
        e.setId(s.getId());
        e.setClientId(s.getClientId());
        e.setCloudAccountId(s.getCloudAccountId());
        e.setSourceType(s.getSourceType());
        e.setSourceId(s.getSourceId());
        e.setStatus(s.getStatus());
        e.setSourceTitle(s.getSourceTitle());
        e.setTitle(s.getTitle());
        e.setCause(s.getCause());
        e.setFix(s.getFix());
        e.setDraftedCause(s.getDraftedCause());
        e.setDraftedFix(s.getDraftedFix());
        e.setError(s.getError());
        e.setProtection(s.getProtection());
        e.setTraceJson(s.getTraceJson());
        e.setDraftedAt(s.getDraftedAt());
        e.setCreatedAt(s.getCreatedAt());
        e.setUpdatedAt(s.getUpdatedAt());
        return e;
    }

    private KnowledgeSourceDocument incidentDoc(long id, Long account, String skip) {
        KnowledgeSourceDocument d = new KnowledgeSourceDocument("INCIDENT", id, 7L, account, "CPU above 90%", "pre:cpu_high",
                "i-web-1", null, "cpu above #%", null, null, Instant.now(), Instant.now(), 30, "doc " + id, skip);
        when(incidentSource.document(id, account)).thenReturn(Optional.of(d));
        return d;
    }

    private static XamAiService.AgentAnswer answer(String text) {
        return new XamAiService.AgentAnswer(text, List.of(), false, false, "Shield", List.of());
    }

    @Test
    void oneModelCallPerSourceAndTheDraftIsSaved() {
        when(agent.completeOnce(anyList(), eq("doc 1"))).thenReturn(answer(
                "Title: Nginx out of workers\nCause: nginx ran out of worker connections.\nFix: raised worker_connections\nand reloaded."));

        KnowledgeEntry claimed = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        assertThat(drafter.claim(incidentDoc(1, ACCOUNT, null))).isEmpty(); // a second claim of the same source

        verify(agent, times(1)).completeOnce(anyList(), anyString());
        KnowledgeEntry saved = rows.get(claimed.getId());
        assertThat(saved.getStatus()).isEqualTo("DRAFT");
        assertThat(saved.getTitle()).isEqualTo("Nginx out of workers");
        assertThat(saved.getCause()).isEqualTo("nginx ran out of worker connections.");
        assertThat(saved.getFix()).isEqualTo("raised worker_connections\nand reloaded.");
        assertThat(saved.getDraftedCause()).isEqualTo(saved.getCause());
        assertThat(saved.getDraftedFix()).isEqualTo(saved.getFix());
        assertThat(saved.getProtection()).isEqualTo("Shield");
        assertThat(saved.getTraceJson()).contains("modelCalls");
    }

    @Test
    void aRacedInsertMakesNoModelCall() {
        when(entries.save(any(KnowledgeEntry.class))).thenThrow(new DataIntegrityViolationException("dup"));
        assertThat(drafter.claim(incidentDoc(1, ACCOUNT, null))).isEmpty();
        verify(agent, never()).completeOnce(anyList(), anyString());
    }

    @Test
    void theTwentyFirstDraftInAnHourForOneAccountIsSkippedWhileAnotherAccountStillDrafts() {
        when(entries.countByCloudAccountIdAndStatusNotAndCreatedAtAfter(eq(ACCOUNT), eq("SKIPPED"), any())).thenReturn(20L);
        when(entries.countByCloudAccountIdAndStatusNotAndCreatedAtAfter(eq(OTHER_ACCOUNT), eq("SKIPPED"), any())).thenReturn(3L);
        when(agent.completeOnce(anyList(), anyString())).thenReturn(answer("Cause: c\nFix: f"));

        KnowledgeEntry capped = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        KnowledgeEntry other = drafter.claim(incidentDoc(2, OTHER_ACCOUNT, null)).orElseThrow();

        assertThat(capped.getStatus()).isEqualTo("SKIPPED");
        assertThat(capped.getError()).isEqualTo(
                "Skipped: this account reached 20 knowledge drafts in the last hour. Write the cause and fix by hand.");
        assertThat(rows.get(other.getId()).getStatus()).isEqualTo("DRAFT");
        verify(agent, times(1)).completeOnce(anyList(), eq("doc 2"));
        verify(agent, never()).completeOnce(anyList(), eq("doc 1"));
    }

    @Test
    void aTicketWithoutAnAccountCountsAgainstItsClient() {
        when(entries.countByClientIdAndCloudAccountIdIsNullAndStatusNotAndCreatedAtAfter(eq(7L), eq("SKIPPED"), any())).thenReturn(20L);
        KnowledgeSourceDocument t = new KnowledgeSourceDocument("TICKET", 5L, 7L, null, "Site down", null, null, null,
                "site down", "Technical", "EC2", null, null, null, "ticket doc", null);
        assertThat(drafter.claim(t).orElseThrow().getStatus()).isEqualTo("SKIPPED");
        verify(agent, never()).completeOnce(anyList(), anyString());
    }

    @Test
    void aSourceSkipReasonMakesNoModelCall() {
        KnowledgeEntry e = drafter.claim(incidentDoc(1, ACCOUNT, "Skipped: auto-resolved after 5 min with no investigation or comments.")).orElseThrow();
        assertThat(e.getStatus()).isEqualTo("SKIPPED");
        assertThat(e.getError()).startsWith("Skipped: auto-resolved after 5 min");
        verify(agent, never()).completeOnce(anyList(), anyString());
    }

    @Test
    void secretsInTheModelOutputAreRedactedAndCapped() {
        when(agent.completeOnce(anyList(), anyString())).thenReturn(answer(
                "Title: " + "t".repeat(300) + "\nCause: key AKIAABCDEFGHIJKLMNOP leaked\nFix: set password=hunter2 then "
                        + "f".repeat(5000)));
        KnowledgeEntry e = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        KnowledgeEntry saved = rows.get(e.getId());
        assertThat(saved.getCause()).isEqualTo("key [redacted] leaked");
        assertThat(saved.getFix()).startsWith("set password=[redacted] then").doesNotContain("hunter2")
                .hasSize(KnowledgeRedactor.FIX_MAX);
        assertThat(saved.getTitle()).hasSize(KnowledgeRedactor.TITLE_MAX);
    }

    @Test
    void aBlockedAnswerFailsWithNoText() {
        when(agent.completeOnce(anyList(), anyString()))
                .thenReturn(new XamAiService.AgentAnswer(null, List.of(), false, true, "Shield", List.of()));
        KnowledgeEntry e = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        KnowledgeEntry saved = rows.get(e.getId());
        assertThat(saved.getStatus()).isEqualTo("FAILED");
        assertThat(saved.getError()).isEqualTo(KnowledgeDrafter.WITHHELD);
        assertThat(saved.getCause()).isNull();
        assertThat(saved.getFix()).isNull();
    }

    @Test
    void aDraftWithoutCauseOrFixFails() {
        when(agent.completeOnce(anyList(), anyString())).thenReturn(answer("I could not tell."));
        KnowledgeEntry e = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        assertThat(rows.get(e.getId()).getStatus()).isEqualTo("FAILED");
        assertThat(rows.get(e.getId()).getError()).isEqualTo("XamAI's draft had no cause or fix.");
    }

    @Test
    void aModelExceptionFails() {
        when(agent.completeOnce(anyList(), anyString())).thenThrow(new RuntimeException("timeout with secret text"));
        KnowledgeEntry e = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        assertThat(rows.get(e.getId()).getStatus()).isEqualTo("FAILED");
        assertThat(rows.get(e.getId()).getError()).isEqualTo("XamAI could not draft this entry.");
    }

    @Test
    void noModelProviderFailsAsNotConfigured() {
        when(agent.completeOnce(anyList(), anyString())).thenThrow(new IllegalStateException("none"));
        KnowledgeEntry e = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        assertThat(rows.get(e.getId()).getError()).isEqualTo("XamAI is not configured on this environment.");
    }

    @Test
    void anEntryEditedWhileDraftingIsNotOverwritten() {
        when(agent.completeOnce(anyList(), anyString())).thenAnswer(a -> {
            // A reviewer writes and approves the entry by hand while the model is answering.
            KnowledgeEntry row = rows.values().iterator().next();
            row.setStatus("APPROVED");
            row.setCause("human cause");
            row.setFix("human fix");
            return answer("Cause: model cause\nFix: model fix");
        });
        KnowledgeEntry e = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        KnowledgeEntry saved = rows.get(e.getId());
        assertThat(saved.getStatus()).isEqualTo("APPROVED");
        assertThat(saved.getCause()).isEqualTo("human cause");
        assertThat(saved.getFix()).isEqualTo("human fix");
    }

    @Test
    void aRejectedSubmitStaysPendingAndIsRunWhenSubmittedAgain() {
        drafter.useExecutor(r -> {
            throw new RejectedExecutionException("full");
        });
        KnowledgeEntry e = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        assertThat(rows.get(e.getId()).getStatus()).isEqualTo("PENDING");
        verify(agent, never()).completeOnce(anyList(), anyString());

        // The stale-PENDING sweep submits it again once the pool has room.
        drafter.useExecutor(Runnable::run);
        when(agent.completeOnce(anyList(), anyString())).thenReturn(answer("Cause: c\nFix: f"));
        drafter.submit(e.getId());
        assertThat(rows.get(e.getId()).getStatus()).isEqualTo("DRAFT");
        verify(agent, times(1)).completeOnce(anyList(), anyString());
    }

    @Test
    void theDraftIsBuiltFromTheEntrysOwnAccount() {
        KnowledgeEntry e = drafter.claim(incidentDoc(1, ACCOUNT, null)).orElseThrow();
        verify(incidentSource).document(1L, ACCOUNT);
        assertThat(KnowledgeDrafter.systemPrompt("INCIDENT")).contains("resolved XamPulse incident");
        assertThat(KnowledgeDrafter.systemPrompt("TICKET")).contains("resolved support ticket");
        assertThat(e.getClientId()).isEqualTo(7L);
    }
}

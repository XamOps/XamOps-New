package com.xammer.cloud.xamai.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xamai.spi.ChatMessage;
import com.xammer.cloud.xamai.spi.ModelProvider;
import com.xammer.cloud.xamai.spi.ModelReply;
import com.xammer.cloud.xamai.spi.SafetyProvider;
import com.xammer.cloud.xamai.spi.SafetyVerdict;
import com.xammer.cloud.xamai.spi.ToolCall;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The review fixes in the agent loop: deadline, stop, parallel tools, labels, time zone, notices, error text. */
class XamAiChatFixesTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private ModelProvider model;
    private AgentToolRegistry registry;
    private XamAiService service;
    private ExecutorService pool;
    private final ClientUserDetails user7 = user(7L);

    private static ClientUserDetails user(Long clientId) {
        ClientUserDetails u = mock(ClientUserDetails.class);
        when(u.getClientId()).thenReturn(clientId);
        return u;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> of(T value) {
        ObjectProvider<T> op = mock(ObjectProvider.class);
        when(op.getIfAvailable()).thenReturn(value);
        return op;
    }

    @BeforeEach
    void setUp() {
        model = mock(ModelProvider.class);
        registry = mock(AgentToolRegistry.class);
        when(registry.specs()).thenReturn(List.of());
        when(registry.accountNames(user7)).thenReturn(Map.of("111", "prod"));
        service = new XamAiService(of(model), of(null), registry, mapper, "test", false);
    }

    @AfterEach
    void tearDown() {
        if (pool != null) pool.shutdownNow();
    }

    private static ModelReply calls(ToolCall... c) {
        return new ModelReply("", List.of(c));
    }

    @Test
    void stopsBeforeTheNextModelCallOnceTheUserCancels() {
        AtomicBoolean stop = new AtomicBoolean(true);
        XamAiService.AgentAnswer a = service.chat(user7, "hi",
                new XamAiService.Ask(List.of(), List.of(), null, null, stop::get));

        assertTrue(a.cancelled());
        assertTrue(a.stoppedEarly());
        verify(model, never()).complete(anyList(), anyList());
    }

    @Test
    void endsWithATimeOutAnswerOnceTheDeadlinePasses() {
        service.setDeadlineMs(30);
        AgentTool slow = new AgentTool("get_spend_summary", "", Map.of(), (u, a) -> {
            Thread.sleep(60);
            return "{}";
        });
        when(registry.find("get_spend_summary")).thenReturn(Optional.of(slow));
        when(model.complete(anyList(), anyList())).thenAnswer(inv -> {
            Thread.sleep(5);
            return calls(new ToolCall("c1", "get_spend_summary", "{\"accountId\":\"111\"}"));
        });

        XamAiService.AgentAnswer a = service.chat(user7, "spend?");

        assertEquals(XamAiService.TIMED_OUT, a.answer());
        assertTrue(a.stoppedEarly());
        assertFalse(a.cancelled());
        verify(model, times(1)).complete(anyList(), anyList());
    }

    @Test
    void runsOneTurnsToolCallsAtTheSameTimeAndKeepsTheirOrder() throws Exception {
        pool = Executors.newFixedThreadPool(4);
        service.setToolExecutor(pool);
        CountDownLatch both = new CountDownLatch(2);
        AgentTool waitsForTheOther = new AgentTool("list_hosts", "", Map.of(), (u, a) -> {
            both.countDown();
            // Only returns if the other call is running at the same time.
            assertTrue(both.await(5, TimeUnit.SECONDS));
            return "{\"tool\":\"" + a.get("accountId") + "\"}";
        });
        when(registry.find("list_hosts")).thenReturn(Optional.of(waitsForTheOther));
        when(model.complete(anyList(), anyList()))
                .thenReturn(calls(new ToolCall("a", "list_hosts", "{\"accountId\":\"111\"}"),
                        new ToolCall("b", "list_hosts", "{\"accountId\":\"222\"}")))
                .thenReturn(new ModelReply("done", List.of()));

        XamAiService.AgentAnswer a = service.chat(user7, "hosts?");

        assertEquals("done", a.answer());
        assertEquals(2, a.steps().size());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> sent = ArgumentCaptor.forClass(List.class);
        verify(model, times(2)).complete(sent.capture(), anyList());
        List<ChatMessage> second = sent.getAllValues().get(1);
        assertEquals("a", second.get(second.size() - 2).toolCallId());
        assertEquals("b", second.get(second.size() - 1).toolCallId());
        assertTrue(second.get(second.size() - 2).content().contains("111"));
    }

    @Test
    void reportsEachStepWithAPlainLabelAndItsTab() {
        when(registry.find("get_cost_breakdown")).thenReturn(Optional.of(
                new AgentTool("get_cost_breakdown", "", Map.of(), (u, a) -> "{}")));
        when(model.complete(anyList(), anyList()))
                .thenReturn(calls(new ToolCall("c", "get_cost_breakdown", "{\"accountId\":\"111\",\"month\":\"2026-12\"}")))
                .thenReturn(new ModelReply("ok", List.of()));
        List<String> seen = new ArrayList<>();

        XamAiService.AgentAnswer a = service.chat(user7, "top costs",
                new XamAiService.Ask(List.of("111"), List.of(), null, (s, done) -> seen.add((done ? "done:" : "run:") + s.label()), null));

        assertEquals("Read the Cost tab by service for prod, 2026-12", a.steps().get(0).label());
        assertEquals("/cost", a.steps().get(0).link());
        assertEquals(List.of("run:Read the Cost tab by service for prod, 2026-12",
                "done:Read the Cost tab by service for prod, 2026-12"), seen);
    }

    @Test
    void givesToolsTheUsersTimeZoneAndTellsTheModelTodayInIt() {
        List<Object> zones = new ArrayList<>();
        when(registry.find("get_spend_summary")).thenReturn(Optional.of(new AgentTool("get_spend_summary", "", Map.of(),
                (u, a) -> {
                    zones.add(a.get(XamAiTime.ZONE_ARG));
                    return "{}";
                })));
        when(model.complete(anyList(), anyList()))
                .thenReturn(calls(new ToolCall("c", "get_spend_summary", "{\"accountId\":\"111\",\"__xamaiZone\":\"Pacific/Kiritimati\"}")))
                .thenReturn(new ModelReply("ok", List.of()));

        service.chat(user7, "this month?", new XamAiService.Ask(List.of(), List.of(), "Asia/Kolkata", null, null));

        assertEquals(List.of("Asia/Kolkata"), zones, "the model cannot choose the zone");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> sent = ArgumentCaptor.forClass(List.class);
        verify(model, times(2)).complete(sent.capture(), anyList());
        assertTrue(sent.getAllValues().get(0).stream().anyMatch(m -> m.content() != null && m.content().contains("(Asia/Kolkata)")));
    }

    @Test
    void anUnexpectedToolErrorNeverReachesTheModelAsRawText() {
        when(registry.find("get_alerts")).thenReturn(Optional.of(new AgentTool("get_alerts", "", Map.of(), (u, a) -> {
            throw new RuntimeException("Status Code: 403, Request ID: abc, arn:aws:iam::111:role/secret");
        })));
        when(model.complete(anyList(), anyList()))
                .thenReturn(calls(new ToolCall("c", "get_alerts", "{\"accountId\":\"111\"}")))
                .thenReturn(new ModelReply("ok", List.of()));

        XamAiService.AgentAnswer a = service.chat(user7, "alerts?");

        String preview = a.steps().get(0).resultPreview();
        assertEquals("error: tool 'get_alerts' could not load its data", preview);
        assertFalse(preview.contains("arn:"));
    }

    @Test
    void aToolMessageWrittenForTheUserIsKept() {
        when(registry.find("get_alerts")).thenReturn(Optional.of(new AgentTool("get_alerts", "", Map.of(), (u, a) -> {
            throw new ToolMessageException("the tab's data did not load within 45 seconds");
        })));
        when(model.complete(anyList(), anyList()))
                .thenReturn(calls(new ToolCall("c", "get_alerts", "{}")))
                .thenReturn(new ModelReply("ok", List.of()));

        assertEquals("error: the tab's data did not load within 45 seconds",
                service.chat(user7, "alerts?").steps().get(0).resultPreview());
    }

    @Test
    void saysSoWhenEarlierTurnsWereDroppedByTheSafetyScreen() {
        SafetyProvider safety = mock(SafetyProvider.class);
        when(safety.displayName()).thenReturn("Shield");
        when(safety.screenUserPrompt(anyString())).thenReturn(SafetyVerdict.CLEAN);
        when(safety.screenToolOutput(anyString())).thenReturn(SafetyVerdict.ATTACK);
        XamAiService screened = new XamAiService(of(model), of(safety), registry, mapper, "test", false);
        when(model.complete(anyList(), anyList())).thenReturn(new ModelReply("ok", List.of()));

        XamAiService.AgentAnswer a = screened.chat(user7, "and now?", new XamAiService.Ask(List.of(),
                List.of(new XamAiService.Turn("user", "first"), new XamAiService.Turn("assistant", "answer")), null, null, null));

        assertEquals(List.of(XamAiService.NOTICE_HISTORY_DROPPED), a.notices());
    }

    @Test
    void earlierQuestionsKeepThePageTheyWereAskedOn() {
        List<ChatMessage> kept = XamAiService.sanitiseHistory(List.of(
                new XamAiService.Turn("user", "why is this group paused?", "Autospotting > asg-1"),
                new XamAiService.Turn("assistant", "It was paused by an operator.")));

        assertEquals("[Viewing in XamOps: Autospotting > asg-1]\nwhy is this group paused?", kept.get(0).content());
        assertEquals("It was paused by an operator.", kept.get(1).content());
    }

    @Test
    void describesEverySelectedAccountWhenThereAreSeveral() {
        when(registry.describeOwnedAccount(user7, "111")).thenReturn(Optional.of("AWS account 111 (prod)"));
        when(registry.describeOwnedAccount(user7, "222")).thenReturn(Optional.of("AWS account 222 (dev)"));
        when(registry.describeOwnedAccount(user7, "999")).thenReturn(Optional.empty());
        when(model.complete(anyList(), anyList())).thenReturn(new ModelReply("ok", List.of()));

        service.chat(user7, "spend?", new XamAiService.Ask(List.of("111", "222", "999"), List.of(), null, null, null));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> sent = ArgumentCaptor.forClass(List.class);
        verify(model).complete(sent.capture(), anyList());
        String system = sent.getValue().stream().map(ChatMessage::content).filter(c -> c != null && c.contains("these accounts"))
                .findFirst().orElse(null);
        assertNotNull(system);
        assertTrue(system.contains("prod") && system.contains("dev"));
        assertFalse(system.contains("999"), "an account the user may not open is never described");
    }

    @Test
    void labelsNeverUseToolResults() {
        ToolLabels.Label l = ToolLabels.describe("search_logs", Map.of("accountId", "111", "query", "severity:>=ERROR",
                "minutes", 120), Map.of("111", "prod"));
        assertEquals("Searched logs for prod: severity:>=ERROR, last 2 h", l.text());
        assertEquals("/xampulse/logs", l.link());
        assertEquals("Used something new", ToolLabels.describe("something_new", Map.of(), Map.of()).text());
    }

    @Test
    void xamAiTimeFallsBackToUtcForAnUnknownZone() {
        assertEquals("UTC", XamAiTime.zone("Mars/Olympus").getId());
        assertEquals("Asia/Kolkata", XamAiTime.zone(" Asia/Kolkata ").getId());
        assertEquals("UTC", XamAiTime.zone((String) null).getId());
    }
}

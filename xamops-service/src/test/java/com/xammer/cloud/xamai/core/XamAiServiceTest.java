package com.xammer.cloud.xamai.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.ChatMessage;
import com.xammer.cloud.xamai.spi.ModelProvider;
import com.xammer.cloud.xamai.spi.ModelReply;
import com.xammer.cloud.xamai.spi.ToolCall;
import org.springframework.beans.factory.ObjectProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class XamAiServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private ModelProvider model;
    private AgentToolRegistry registry;
    private XamAiService service;

    @BeforeEach
    void setUp() {
        model = mock(ModelProvider.class);
        registry = mock(AgentToolRegistry.class);
        when(registry.specs()).thenReturn(List.of());
        service = new XamAiService(providerOf(model), registry, mapper, "test");
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ModelProvider> providerOf(ModelProvider provider) {
        ObjectProvider<ModelProvider> op = mock(ObjectProvider.class);
        when(op.getIfAvailable()).thenReturn(provider);
        return op;
    }

    private static final ModelReply FINAL_ANSWER = new ModelReply("Spend was $120.", List.of());
    private static final ModelReply SPEND_CALL = new ModelReply("",
            List.of(new ToolCall("call_1", "get_last_month_spend", "{\"accountId\":\"111\"}")));

    @Test
    void answersDirectlyWhenModelCallsNoTools() throws Exception {
        when(model.complete(anyList(), anyList())).thenReturn(FINAL_ANSWER);

        XamAiService.AgentAnswer answer = service.chat(7L, "hello");

        assertEquals("Spend was $120.", answer.answer());
        assertTrue(answer.steps().isEmpty());
        assertFalse(answer.stoppedEarly());
    }

    @Test
    void runsToolAndFeedsResultBackToModel() throws Exception {
        AgentTool spend = new AgentTool("get_last_month_spend", "spend", Map.of(),
                (clientId, args) -> {
                    assertEquals(7L, clientId);
                    assertEquals("111", args.get("accountId"));
                    return "{\"lastMonthSpendUsd\":120.0}";
                });
        when(registry.find("get_last_month_spend")).thenReturn(Optional.of(spend));
        when(model.complete(anyList(), anyList()))
                .thenReturn(SPEND_CALL)
                .thenReturn(FINAL_ANSWER);

        XamAiService.AgentAnswer answer = service.chat(7L, "what did account 111 spend?");

        assertEquals("Spend was $120.", answer.answer());
        assertEquals(1, answer.steps().size());
        assertEquals("get_last_month_spend", answer.steps().get(0).tool());

        ArgumentCaptor<List<ChatMessage>> messages = ArgumentCaptor.forClass(List.class);
        verify(model, times(2)).complete(messages.capture(), anyList());
        List<ChatMessage> secondCall = messages.getAllValues().get(1);
        ChatMessage toolMessage = secondCall.get(secondCall.size() - 1);
        assertEquals(ChatMessage.Role.TOOL, toolMessage.role());
        assertEquals("call_1", toolMessage.toolCallId());
        assertEquals("{\"lastMonthSpendUsd\":120.0}", toolMessage.content());
    }

    @Test
    void stopsAtStepCapWhenModelNeverAnswers() throws Exception {
        AgentTool spend = new AgentTool("get_last_month_spend", "spend", Map.of(), (c, a) -> "{}");
        when(registry.find("get_last_month_spend")).thenReturn(Optional.of(spend));
        when(model.complete(anyList(), anyList())).thenReturn(SPEND_CALL);

        XamAiService.AgentAnswer answer = service.chat(7L, "loop forever");

        assertTrue(answer.stoppedEarly());
        assertEquals(XamAiService.MAX_STEPS, answer.steps().size());
        verify(model, times(XamAiService.MAX_STEPS)).complete(anyList(), anyList());
    }

    @Test
    void unknownToolReturnsErrorTextAndLoopContinues() throws Exception {
        when(registry.find("delete_everything")).thenReturn(Optional.empty());
        ModelReply badCall = new ModelReply("", List.of(new ToolCall("c9", "delete_everything", "{}")));
        when(model.complete(anyList(), anyList()))
                .thenReturn(badCall)
                .thenReturn(FINAL_ANSWER);

        XamAiService.AgentAnswer answer = service.chat(7L, "nuke it");

        assertEquals("Spend was $120.", answer.answer());
        assertTrue(answer.steps().get(0).resultPreview().contains("unknown tool"));
    }

    @Test
    void rejectsBlankAndOversizedMessages() {
        assertThrows(IllegalArgumentException.class, () -> service.chat(7L, "   "));
        assertThrows(IllegalArgumentException.class,
                () -> service.chat(7L, "x".repeat(XamAiService.MAX_MESSAGE_CHARS + 1)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void chatFailsClearlyWhenNoProviderMatchesTheSetting() {
        ObjectProvider<ModelProvider> none = mock(ObjectProvider.class);
        when(none.getIfAvailable()).thenReturn(null);
        XamAiService unconfigured = new XamAiService(none, registry, mapper, "bedrock");

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> unconfigured.chat(7L, "hi"));
        assertTrue(ex.getMessage().contains("bedrock"));
    }

    /** Proves the core runs on any provider: a hand-written one that knows nothing about a cloud. */
    @Test
    void coreRunsOnAnyModelProvider() {
        ModelProvider scripted = new ModelProvider() {
            @Override public String id() { return "scripted"; }
            @Override public ModelReply complete(List<ChatMessage> messages, List<com.xammer.cloud.xamai.spi.ToolSpec> tools) {
                boolean sawToolResult = messages.stream().anyMatch(m -> m.role() == ChatMessage.Role.TOOL);
                return sawToolResult
                        ? new ModelReply("done", List.of())
                        : new ModelReply("", List.of(new ToolCall("t1", "get_last_month_spend", "{\"accountId\":\"111\"}")));
            }
        };
        AgentTool spend = new AgentTool("get_last_month_spend", "spend", Map.of(), (c, a) -> "{}");
        when(registry.find("get_last_month_spend")).thenReturn(Optional.of(spend));
        XamAiService onScripted = new XamAiService(providerOf(scripted), registry, mapper, "scripted");

        XamAiService.AgentAnswer answer = onScripted.chat(7L, "go");

        assertEquals("done", answer.answer());
        assertEquals(1, answer.steps().size());
    }

    @Test
    void tellsTheModelWhichAccountIsSelectedOnlyWhenTheClientOwnsIt() {
        when(registry.describeOwnedAccount(7L, "sub-1")).thenReturn(Optional.of("Azure account sub-1 (prod)"));
        when(registry.describeOwnedAccount(7L, "not-mine")).thenReturn(Optional.empty());
        org.mockito.ArgumentCaptor<List<ChatMessage>> sent = org.mockito.ArgumentCaptor.forClass(List.class);
        when(model.complete(anyList(), anyList())).thenReturn(FINAL_ANSWER);

        service.chat(7L, "why did spend rise?", "sub-1");
        service.chat(7L, "why did spend rise?", "not-mine");

        verify(model, times(2)).complete(sent.capture(), anyList());
        assertTrue(sent.getAllValues().get(0).stream().anyMatch(m -> m.content().contains("Azure account sub-1 (prod)")));
        assertFalse(sent.getAllValues().get(1).stream().anyMatch(m -> m.content().contains("not-mine")));
    }
}

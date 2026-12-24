package com.xammer.cloud.xamai.providers.azure;

import com.azure.core.credential.AccessToken;
import com.azure.core.credential.TokenCredential;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.ChatMessage;
import com.xammer.cloud.xamai.spi.ModelProvider;
import com.xammer.cloud.xamai.spi.ModelProviderException;
import com.xammer.cloud.xamai.spi.ModelReply;
import com.xammer.cloud.xamai.spi.ModelUsage;
import com.xammer.cloud.xamai.spi.ToolCall;
import com.xammer.cloud.xamai.spi.ToolSpec;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import reactor.core.publisher.Mono;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class FoundryAgentModelProviderTest {

    private static final String PROJECT = "https://xamai-test.services.ai.azure.com/api/projects/p";
    private static final List<ToolSpec> TOOLS = List.of(new ToolSpec("get_cost", "Cost for an account",
            Map.of("type", "object", "properties", Map.of("accountId", Map.of("type", "string")))));
    private static final String FINAL = """
            {"id":"resp_1","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Spend was 12 USD."}]}],
             "usage":{"input_tokens":120,"output_tokens":8}}""";

    private final ObjectMapper mapper = new ObjectMapper();
    private final Supplier<TokenCredential> credential = () -> ctx ->
            Mono.just(new AccessToken("foundry-token", OffsetDateTime.now().plusHours(1)));

    private FoundryAgentModelProvider provider(ModelProvider fallback) {
        return new FoundryAgentModelProvider(mapper, PROJECT + "/", "xamai-chat", credential, fallback);
    }

    private String agentName(FoundryAgentModelProvider p) {
        return p.agentName(Map.of("kind", "prompt", "model", "xamai-chat",
                "instructions", FoundryAgentModelProvider.AGENT_INSTRUCTIONS,
                "tools", FoundryAgentModelProvider.toFunctionTools(TOOLS)));
    }

    @Test
    void createsTheAgentOnceThenRunsEachTurnStatelessly() {
        FoundryAgentModelProvider p = provider(null);
        MockRestServiceServer server = MockRestServiceServer.bindTo(p.restTemplate()).build();
        String name = p.ensureAgentNameForTest(TOOLS);
        server.expect(requestTo(PROJECT + "/agents/" + name + "?api-version=v1")).andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer foundry-token"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(PROJECT + "/agents?api-version=v1")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.definition.kind").value("prompt"))
                .andExpect(jsonPath("$.definition.model").value("xamai-chat"))
                .andExpect(jsonPath("$.definition.tools[0].type").value("function"))
                .andExpect(jsonPath("$.definition.tools[0].name").value("get_cost"))
                .andRespond(withSuccess("{\"name\":\"" + name + "\"}", MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.twice(), requestTo(PROJECT + "/openai/v1/responses")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.agent_reference.type").value("agent_reference"))
                .andExpect(jsonPath("$.agent_reference.name").value(name))
                .andExpect(jsonPath("$.input[0].type").value("message"))
                .andExpect(jsonPath("$.input[0].role").value("developer"))
                .andExpect(jsonPath("$.input[1].role").value("user"))
                .andRespond(withSuccess(FINAL, MediaType.APPLICATION_JSON));

        List<ChatMessage> messages = List.of(ChatMessage.system("rules"), ChatMessage.user("what did we spend?"));
        ModelReply first = p.complete(messages, TOOLS);
        p.complete(messages, TOOLS); // agent is known now: no second lookup or create

        assertEquals("Spend was 12 USD.", first.content());
        assertEquals(120, first.usage().inputTokens());
        assertEquals(8, first.usage().outputTokens());
        assertEquals("resp_1", first.usage().responseId());
        assertEquals("Foundry Agent Service (" + name + ")", first.usage().runtime());
        server.verify();
    }

    @Test
    void reusesAnAgentThatAlreadyExists() {
        FoundryAgentModelProvider p = provider(null);
        MockRestServiceServer server = MockRestServiceServer.bindTo(p.restTemplate()).build();
        String name = p.ensureAgentNameForTest(TOOLS);
        server.expect(requestTo(PROJECT + "/agents/" + name + "?api-version=v1"))
                .andRespond(withSuccess("{\"name\":\"" + name + "\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(PROJECT + "/openai/v1/responses"))
                .andRespond(withSuccess(FINAL, MediaType.APPLICATION_JSON));

        p.complete(List.of(ChatMessage.user("hi")), TOOLS);
        server.verify();
    }

    @Test
    void aChangedToolSetGetsANewAgent() {
        FoundryAgentModelProvider p = provider(null);
        assertNotEquals(p.ensureAgentNameForTest(TOOLS), p.ensureAgentNameForTest(List.of()));
        assertTrue(p.ensureAgentNameForTest(TOOLS).matches("xamai-[0-9a-f]{10}"));
        assertEquals(agentName(p), p.ensureAgentNameForTest(TOOLS)); // key order does not change the name
    }

    @Test
    void mapsToolCallsAndResultsToResponsesItems() {
        List<Map<String, Object>> items = FoundryAgentModelProvider.toInputItems(List.of(
                ChatMessage.system("rules"),
                ChatMessage.user("cost?"),
                ChatMessage.assistant("", List.of(new ToolCall("call_1", "get_cost", "{\"accountId\":\"a\"}"))),
                ChatMessage.tool("call_1", "{\"total\":12}")));

        assertEquals(Map.of("type", "message", "role", "developer", "content", "rules"), items.get(0));
        assertEquals(Map.of("type", "function_call", "call_id", "call_1", "name", "get_cost",
                "arguments", "{\"accountId\":\"a\"}"), items.get(2));
        assertEquals(Map.of("type", "function_call_output", "call_id", "call_1", "output", "{\"total\":12}"), items.get(3));
        assertEquals(4, items.size()); // a blank assistant text is not sent
    }

    @Test
    void readsFunctionCallsFromTheResponse() throws Exception {
        ModelReply reply = FoundryAgentModelProvider.fromResponse(mapper.readTree("""
                {"id":"resp_2","output":[{"type":"function_call","call_id":"call_9","name":"get_cost","arguments":"{\\"accountId\\":\\"a\\"}"}],
                 "usage":{"input_tokens":50,"output_tokens":12}}"""), "xamai-x");

        assertTrue(reply.hasToolCalls());
        assertEquals(new ToolCall("call_9", "get_cost", "{\"accountId\":\"a\"}"), reply.toolCalls().get(0));
        assertEquals(new ModelUsage(50, 12, "resp_2", "Foundry Agent Service (xamai-x)"), reply.usage());
    }

    @Test
    void fallsBackToAzureOpenAiWhenFoundryFails() {
        ModelProvider direct = new ModelProvider() {
            public String id() { return "azure"; }
            public ModelReply complete(List<ChatMessage> m, List<ToolSpec> t) {
                return new ModelReply("direct answer", List.of(), new ModelUsage(10, 2, "chatcmpl-1", "Azure OpenAI (xamai-chat)"));
            }
        };
        FoundryAgentModelProvider p = provider(direct);
        MockRestServiceServer server = MockRestServiceServer.bindTo(p.restTemplate()).build();
        server.expect(requestTo(PROJECT + "/agents/" + p.ensureAgentNameForTest(TOOLS) + "?api-version=v1"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        ModelReply reply = p.complete(List.of(ChatMessage.user("hi")), TOOLS);

        assertEquals("direct answer", reply.content());
        assertEquals("Azure OpenAI (xamai-chat), Foundry unavailable", reply.usage().runtime());
        assertEquals(10, reply.usage().inputTokens());
    }

    @Test
    void withoutAFallbackAFoundryFailureIsAModelError() {
        FoundryAgentModelProvider p = provider(null);
        MockRestServiceServer server = MockRestServiceServer.bindTo(p.restTemplate()).build();
        server.expect(requestTo(PROJECT + "/agents/" + p.ensureAgentNameForTest(TOOLS) + "?api-version=v1"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThrows(ModelProviderException.class, () -> p.complete(List.of(ChatMessage.user("hi")), TOOLS));
    }

    @Test
    void refusesToRunUnconfigured() {
        FoundryAgentModelProvider p = new FoundryAgentModelProvider(mapper, "", "xamai-chat", credential, null);
        assertThrows(IllegalStateException.class, () -> p.complete(List.of(ChatMessage.user("hi")), TOOLS));
    }
}

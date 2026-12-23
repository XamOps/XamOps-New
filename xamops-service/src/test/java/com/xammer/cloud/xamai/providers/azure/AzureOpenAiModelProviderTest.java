package com.xammer.cloud.xamai.providers.azure;

import com.azure.core.credential.AccessToken;
import com.azure.core.credential.TokenCredential;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.ChatMessage;
import com.xammer.cloud.xamai.spi.ModelProviderException;
import com.xammer.cloud.xamai.spi.ModelReply;
import com.xammer.cloud.xamai.spi.ToolCall;
import com.xammer.cloud.xamai.spi.ToolSpec;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import reactor.core.publisher.Mono;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AzureOpenAiModelProviderTest {

    private static final String ENDPOINT = "https://xamai-test.openai.azure.com/";
    private static final String URL =
            "https://xamai-test.openai.azure.com/openai/deployments/gpt/chat/completions?api-version=2024-10-21";
    private static final String OK = "{\"choices\":[{\"message\":{\"content\":\"hi\"}}]}";

    private final ObjectMapper mapper = new ObjectMapper();

    private static TokenCredential countingCredential(AtomicInteger calls, OffsetDateTime expiresAt) {
        return ctx -> {
            calls.incrementAndGet();
            return Mono.just(new AccessToken("entra-token-" + calls.get(), expiresAt));
        };
    }

    @Test
    void usesEntraTokenWhenNoApiKeyIsSet() {
        AtomicInteger calls = new AtomicInteger();
        AzureOpenAiModelProvider client = new AzureOpenAiModelProvider(mapper, ENDPOINT, "gpt", "2024-10-21", "",
                () -> countingCredential(calls, OffsetDateTime.now().plusHours(1)));
        MockRestServiceServer server = MockRestServiceServer.bindTo(client.restTemplate()).build();
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer entra-token-1"))
                .andExpect(headerDoesNotExist("api-key"))
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        ModelReply reply = client.complete(List.of(), List.of());

        assertEquals("hi", reply.content());
        assertEquals("entra-id", client.authMode());
        server.verify();
    }

    @Test
    void apiKeyTakesPrecedenceAndNoTokenIsFetched() {
        AtomicInteger calls = new AtomicInteger();
        AzureOpenAiModelProvider client = new AzureOpenAiModelProvider(mapper, ENDPOINT, "gpt", "2024-10-21", "dev-key",
                () -> countingCredential(calls, OffsetDateTime.now().plusHours(1)));
        MockRestServiceServer server = MockRestServiceServer.bindTo(client.restTemplate()).build();
        server.expect(requestTo(URL))
                .andExpect(header("api-key", "dev-key"))
                .andExpect(headerDoesNotExist("Authorization"))
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        client.complete(List.of(), List.of());

        assertEquals("api-key", client.authMode());
        assertEquals(0, calls.get());
        server.verify();
    }

    @Test
    void cachesTokenUntilNearExpiry() {
        AtomicInteger calls = new AtomicInteger();
        AzureOpenAiModelProvider longLived = new AzureOpenAiModelProvider(mapper, ENDPOINT, "gpt", "v", "",
                () -> countingCredential(calls, OffsetDateTime.now().plusHours(1)));
        longLived.bearerToken();
        longLived.bearerToken();
        assertEquals(1, calls.get());

        AtomicInteger shortCalls = new AtomicInteger();
        AzureOpenAiModelProvider nearExpiry = new AzureOpenAiModelProvider(mapper, ENDPOINT, "gpt", "v", "",
                () -> countingCredential(shortCalls, OffsetDateTime.now().plusMinutes(1)));
        nearExpiry.bearerToken();
        nearExpiry.bearerToken();
        assertEquals(2, shortCalls.get());
    }

    @Test
    void tokenFailureSurfacesAsModelError() {
        AzureOpenAiModelProvider client = new AzureOpenAiModelProvider(mapper, ENDPOINT, "gpt", "v", "",
                () -> ctx -> Mono.error(new IllegalStateException("no identity")));
        assertThrows(ModelProviderException.class, () -> client.complete(List.of(), List.of()));
    }

    @Test
    void refusesToCallWhenNotConfigured() {
        AzureOpenAiModelProvider client = new AzureOpenAiModelProvider(mapper, "", "", "v", "", () -> null);
        assertThrows(IllegalStateException.class, () -> client.complete(List.of(), List.of()));
    }

    @Test
    void sendsNeutralMessagesAndToolsInAzureOpenAiFormat() {
        AzureOpenAiModelProvider client = new AzureOpenAiModelProvider(mapper, ENDPOINT, "gpt", "2024-10-21", "k",
                () -> null);
        MockRestServiceServer server = MockRestServiceServer.bindTo(client.restTemplate()).build();
        server.expect(requestTo(URL))
                .andExpect(jsonPath("$.messages[0].role").value("system"))
                .andExpect(jsonPath("$.messages[2].role").value("assistant"))
                .andExpect(jsonPath("$.messages[2].tool_calls[0].id").value("c1"))
                .andExpect(jsonPath("$.messages[2].tool_calls[0].type").value("function"))
                .andExpect(jsonPath("$.messages[2].tool_calls[0].function.name").value("get_last_month_spend"))
                .andExpect(jsonPath("$.messages[3].role").value("tool"))
                .andExpect(jsonPath("$.messages[3].tool_call_id").value("c1"))
                .andExpect(jsonPath("$.tools[0].type").value("function"))
                .andExpect(jsonPath("$.tools[0].function.name").value("get_last_month_spend"))
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        client.complete(List.of(
                        ChatMessage.system("s"),
                        ChatMessage.user("u"),
                        ChatMessage.assistant("", List.of(new ToolCall("c1", "get_last_month_spend", "{}"))),
                        ChatMessage.tool("c1", "{\"x\":1}")),
                List.of(new ToolSpec("get_last_month_spend", "spend", java.util.Map.of("type", "object"))));

        server.verify();
    }

    @Test
    void readsToolCallsAndNullContentFromAzureOpenAiResponse() throws Exception {
        ModelReply reply = AzureOpenAiModelProvider.fromWireMessage(mapper.readTree(
                "{\"content\":null,\"tool_calls\":[{\"id\":\"c1\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"get_cost_anomalies\",\"arguments\":\"{\\\"accountId\\\":\\\"111\\\"}\"}}]}"));

        assertEquals("", reply.content());
        assertEquals(1, reply.toolCalls().size());
        assertEquals("get_cost_anomalies", reply.toolCalls().get(0).name());
        assertEquals("{\"accountId\":\"111\"}", reply.toolCalls().get(0).argumentsJson());
    }

    @Test
    void identifiesItselfAsTheAzureProvider() {
        assertEquals("azure", new AzureOpenAiModelProvider(mapper, ENDPOINT, "gpt", "v", "k", () -> null).id());
    }

    @Test
    void usesAServicePrincipalOnlyWhenAllThreeValuesAreSet() {
        assertEquals("service-principal", AzureOpenAiModelProvider.credentialKind("t", "c", "s"));
        assertEquals("default", AzureOpenAiModelProvider.credentialKind("t", "c", ""));
        assertEquals("default", AzureOpenAiModelProvider.credentialKind("", "", ""));
        assertEquals("default", AzureOpenAiModelProvider.credentialKind(null, "c", "s"));
        // Building the supplier must not contact Azure or fail.
        assertTrue(AzureOpenAiModelProvider.credentialFor("t", "c", "s") != null);
    }
}

package com.xammer.cloud.xamai.providers.azure;

import com.azure.core.credential.TokenCredential;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.ChatMessage;
import com.xammer.cloud.xamai.spi.ModelProvider;
import com.xammer.cloud.xamai.spi.ModelProviderException;
import com.xammer.cloud.xamai.spi.ModelReply;
import com.xammer.cloud.xamai.spi.ToolCall;
import com.xammer.cloud.xamai.spi.ToolSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * {@link ModelProvider} backed by an Azure OpenAI deployment. Active when {@code xamai.provider=azure}
 * (the default).
 *
 * <p>Auth: keyless by default. With no {@code xamai.azure.api-key}, it gets an Entra ID token from
 * {@code DefaultAzureCredential}: managed identity when hosted in Azure, and the signed-in Azure CLI on a
 * developer machine. When {@code xamai.azure.tenant-id}, {@code client-id} and {@code client-secret} are all
 * set (XamOps on AWS, where the values come from AWS Secrets Manager as Spring properties), it signs in
 * as that service principal instead. {@code DefaultAzureCredential} alone would miss those, because it reads
 * only process environment variables. The caller needs the
 * "Cognitive Services OpenAI User" role on the Azure OpenAI resource. An API key, when set, takes
 * precedence and is meant for local development only.
 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression(
        "'${xamai.provider:azure}' == 'azure' && '${xamai.azure.runtime:chat}' != 'foundry-agent'")
public class AzureOpenAiModelProvider implements ModelProvider {

    private static final Logger log = LoggerFactory.getLogger(AzureOpenAiModelProvider.class);

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String endpoint;
    private final String deployment;
    private final String apiVersion;
    private final String apiKey;
    private final AzureEntraAuth auth;

    /** The constructor Spring uses. The class has a second, test-only constructor, so this one must be marked. */
    @Autowired
    public AzureOpenAiModelProvider(ObjectMapper objectMapper,
                                    @Value("${xamai.azure.endpoint:}") String endpoint,
                                    @Value("${xamai.azure.deployment:}") String deployment,
                                    @Value("${xamai.azure.api-version:2024-10-21}") String apiVersion,
                                    @Value("${xamai.azure.api-key:}") String apiKey,
                                    @Value("${xamai.azure.tenant-id:}") String tenantId,
                                    @Value("${xamai.azure.client-id:}") String clientId,
                                    @Value("${xamai.azure.client-secret:}") String clientSecret) {
        this(objectMapper, endpoint, deployment, apiVersion, apiKey, credentialFor(tenantId, clientId, clientSecret));
    }

    static Supplier<TokenCredential> credentialFor(String tenantId, String clientId, String clientSecret) {
        return AzureEntraAuth.credentialFor(tenantId, clientId, clientSecret);
    }

    static String credentialKind(String tenantId, String clientId, String clientSecret) {
        return AzureEntraAuth.credentialKind(tenantId, clientId, clientSecret);
    }

    /** Test seam: lets tests supply the Entra credential. */
    AzureOpenAiModelProvider(ObjectMapper objectMapper, String endpoint, String deployment, String apiVersion,
                             String apiKey, Supplier<TokenCredential> credentialFactory) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3_000);
        factory.setReadTimeout(120_000);
        this.restTemplate = new RestTemplate(factory);
        this.objectMapper = objectMapper;
        this.endpoint = endpoint == null ? "" : endpoint.replaceAll("/+$", "");
        this.deployment = deployment == null ? "" : deployment.trim();
        this.apiVersion = apiVersion;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.auth = new AzureEntraAuth(credentialFactory, ModelProviderException::new);
        log.info("XamAI model provider 'azure': configured={}, auth={}",
                !this.endpoint.isEmpty() && !this.deployment.isEmpty(), authMode());
    }

    @Override
    public String id() {
        return "azure";
    }

    /** "api-key" or "entra-id". Never exposes the key itself. */
    public String authMode() {
        return apiKey.isEmpty() ? "entra-id" : "api-key";
    }

    @Override
    public ModelReply complete(List<ChatMessage> messages, List<ToolSpec> tools) {
        if (endpoint.isEmpty() || deployment.isEmpty()) {
            throw new IllegalStateException("XamAI is not configured: set AZURE_OPENAI_ENDPOINT and AZURE_OPENAI_DEPLOYMENT");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messages", toWireMessages(messages));
        if (!tools.isEmpty()) {
            body.put("tools", toWireTools(tools));
        }
        body.put("temperature", 0.1);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (!apiKey.isEmpty()) {
            headers.set("api-key", apiKey);
        } else {
            headers.setBearerAuth(bearerToken());
        }

        String url = endpoint + "/openai/deployments/" + deployment
                + "/chat/completions?api-version=" + apiVersion;
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode message = root.path("choices").path(0).path("message");
            if (message.isMissingNode()) {
                throw new ModelProviderException("Model response had no message");
            }
            ModelReply reply = fromWireMessage(message);
            JsonNode u = root.path("usage");
            return new ModelReply(reply.content(), reply.toolCalls(), new com.xammer.cloud.xamai.spi.ModelUsage(
                    u.path("prompt_tokens").asInt(0), u.path("completion_tokens").asInt(0),
                    root.path("id").asText(null), "Azure OpenAI (" + deployment + ")"));
        } catch (RestClientException | JsonProcessingException e) {
            throw new ModelProviderException("Model call failed: " + e.getMessage(), e);
        }
    }

    // ─── Neutral <-> Azure OpenAI wire format ─────────────────────

    static List<Map<String, Object>> toWireMessages(List<ChatMessage> messages) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ChatMessage m : messages) {
            Map<String, Object> wire = new LinkedHashMap<>();
            wire.put("role", m.role().name().toLowerCase());
            wire.put("content", m.content());
            if (!m.toolCalls().isEmpty()) {
                List<Map<String, Object>> calls = new ArrayList<>();
                for (ToolCall c : m.toolCalls()) {
                    Map<String, Object> function = new LinkedHashMap<>();
                    function.put("name", c.name());
                    function.put("arguments", c.argumentsJson());
                    Map<String, Object> call = new LinkedHashMap<>();
                    call.put("id", c.id());
                    call.put("type", "function");
                    call.put("function", function);
                    calls.add(call);
                }
                wire.put("tool_calls", calls);
            }
            if (m.toolCallId() != null) {
                wire.put("tool_call_id", m.toolCallId());
            }
            out.add(wire);
        }
        return out;
    }

    static List<Map<String, Object>> toWireTools(List<ToolSpec> tools) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ToolSpec t : tools) {
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", t.name());
            function.put("description", t.description());
            function.put("parameters", t.parametersSchema());
            out.add(Map.of("type", "function", "function", function));
        }
        return out;
    }

    static ModelReply fromWireMessage(JsonNode message) {
        JsonNode contentNode = message.path("content");
        String content = contentNode.isTextual() ? contentNode.asText() : "";
        List<ToolCall> calls = new ArrayList<>();
        JsonNode toolCalls = message.path("tool_calls");
        if (toolCalls.isArray()) {
            for (JsonNode c : toolCalls) {
                JsonNode args = c.path("function").path("arguments");
                calls.add(new ToolCall(
                        c.path("id").asText(),
                        c.path("function").path("name").asText(),
                        args.isTextual() ? args.asText() : "{}"));
            }
        }
        return new ModelReply(content, calls);
    }

    /** Returns a cached Entra ID token, fetching a new one shortly before the old one expires. */
    String bearerToken() {
        return auth.bearerToken();
    }

    /** Test seam: lets tests bind a mock HTTP server. */
    RestTemplate restTemplate() {
        return restTemplate;
    }
}

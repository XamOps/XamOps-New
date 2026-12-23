package com.xammer.cloud.xamai.providers.azure;

import com.azure.core.credential.AccessToken;
import com.azure.core.credential.TokenCredential;
import com.azure.core.credential.TokenRequestContext;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.azure.identity.DefaultAzureCredentialBuilder;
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
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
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
@ConditionalOnProperty(name = "xamai.provider", havingValue = "azure", matchIfMissing = true)
public class AzureOpenAiModelProvider implements ModelProvider {

    private static final Logger log = LoggerFactory.getLogger(AzureOpenAiModelProvider.class);
    private static final String COGNITIVE_SCOPE = "https://cognitiveservices.azure.com/.default";
    /** Refresh a cached token this long before it expires. */
    private static final Duration TOKEN_REFRESH_MARGIN = Duration.ofMinutes(5);
    private static final Duration TOKEN_TIMEOUT = Duration.ofSeconds(30);

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String endpoint;
    private final String deployment;
    private final String apiVersion;
    private final String apiKey;
    private final Supplier<TokenCredential> credentialFactory;
    private volatile TokenCredential credential;
    private volatile AccessToken cachedToken;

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

    /** A service principal when all three values are set, otherwise {@code DefaultAzureCredential}. */
    static Supplier<TokenCredential> credentialFor(String tenantId, String clientId, String clientSecret) {
        if (hasText(tenantId) && hasText(clientId) && hasText(clientSecret)) {
            return () -> new ClientSecretCredentialBuilder()
                    .tenantId(tenantId.trim()).clientId(clientId.trim()).clientSecret(clientSecret.trim()).build();
        }
        return () -> new DefaultAzureCredentialBuilder().build();
    }

    /** "service-principal" or "default" (managed identity, az login, or process environment variables). */
    static String credentialKind(String tenantId, String clientId, String clientSecret) {
        return hasText(tenantId) && hasText(clientId) && hasText(clientSecret) ? "service-principal" : "default";
    }

    private static boolean hasText(String v) {
        return v != null && !v.isBlank();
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
        this.credentialFactory = credentialFactory;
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
            JsonNode message = objectMapper.readTree(response.getBody())
                    .path("choices").path(0).path("message");
            if (message.isMissingNode()) {
                throw new ModelProviderException("Model response had no message");
            }
            return fromWireMessage(message);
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

    // ─── Entra ID token ───────────────────────────────────────────

    /** Returns a cached Entra ID token, fetching a new one shortly before the old one expires. */
    String bearerToken() {
        AccessToken token = cachedToken;
        if (isFresh(token)) {
            return token.getToken();
        }
        synchronized (this) {
            if (isFresh(cachedToken)) {
                return cachedToken.getToken();
            }
            if (credential == null) {
                credential = credentialFactory.get();
            }
            AccessToken fresh;
            try {
                fresh = credential.getToken(new TokenRequestContext().addScopes(COGNITIVE_SCOPE))
                        .block(TOKEN_TIMEOUT);
            } catch (RuntimeException e) {
                throw new ModelProviderException("Could not get an Entra ID token for Azure OpenAI: "
                        + e.getMessage(), e);
            }
            if (fresh == null) {
                throw new ModelProviderException("Could not get an Entra ID token for Azure OpenAI");
            }
            cachedToken = fresh;
            return fresh.getToken();
        }
    }

    private static boolean isFresh(AccessToken token) {
        return token != null && token.getExpiresAt() != null
                && token.getExpiresAt().isAfter(OffsetDateTime.now().plus(TOKEN_REFRESH_MARGIN));
    }

    /** Test seam: lets tests bind a mock HTTP server. */
    RestTemplate restTemplate() {
        return restTemplate;
    }
}

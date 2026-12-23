package com.xammer.cloud.xamai.providers.azure;

import com.azure.core.credential.TokenCredential;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.SafetyCheckException;
import com.xammer.cloud.xamai.spi.SafetyProvider;
import com.xammer.cloud.xamai.spi.SafetyVerdict;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * {@link SafetyProvider} backed by Azure AI Content Safety Prompt Shields ({@code text:shieldPrompt}).
 * Active when {@code xamai.provider=azure} and {@code xamai.safety.enabled} is not false.
 *
 * <p>The user's message goes in {@code userPrompt}; a tool result goes in {@code documents}, which is the
 * field Prompt Shields uses for indirect (document) attacks. Prompt Shields also runs on a Foundry
 * (AIServices) resource, so by default this uses the model endpoint. Same auth as the model provider.
 */
@Component
@ConditionalOnExpression("'${xamai.provider:azure}' == 'azure' && '${xamai.safety.enabled:true}' != 'false'")
public class AzurePromptShieldsSafetyProvider implements SafetyProvider {

    private static final Logger log = LoggerFactory.getLogger(AzurePromptShieldsSafetyProvider.class);
    static final String API_VERSION = "2024-09-01";
    /** Prompt Shields input limit per field. Longer tool output is screened in chunks of this size. */
    static final int MAX_CHARS = 10_000;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String endpoint;
    private final String apiKey;
    private final AzureEntraAuth auth;

    /** The constructor Spring uses. The class has a second, test-only constructor, so this one must be marked. */
    @Autowired
    public AzurePromptShieldsSafetyProvider(ObjectMapper objectMapper,
                                            @Value("${xamai.azure.content-safety-endpoint:${xamai.azure.endpoint:}}") String endpoint,
                                            @Value("${xamai.azure.api-key:}") String apiKey,
                                            @Value("${xamai.azure.tenant-id:}") String tenantId,
                                            @Value("${xamai.azure.client-id:}") String clientId,
                                            @Value("${xamai.azure.client-secret:}") String clientSecret) {
        this(objectMapper, endpoint, apiKey, AzureEntraAuth.credentialFor(tenantId, clientId, clientSecret));
    }

    /** Test seam: lets tests supply the Entra credential. */
    AzurePromptShieldsSafetyProvider(ObjectMapper objectMapper, String endpoint, String apiKey,
                                     Supplier<TokenCredential> credentialFactory) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3_000);
        factory.setReadTimeout(15_000);
        this.restTemplate = new RestTemplate(factory);
        this.objectMapper = objectMapper;
        this.endpoint = endpoint == null ? "" : endpoint.replaceAll("/+$", "");
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.auth = new AzureEntraAuth(credentialFactory, SafetyCheckException::new);
        log.info("XamAI safety provider 'azure' (Prompt Shields): configured={}", !this.endpoint.isEmpty());
    }

    @Override
    public String id() {
        return "azure";
    }

    @Override
    public String displayName() {
        return "Azure AI Prompt Shields";
    }

    @Override
    public SafetyVerdict screenUserPrompt(String userPrompt) {
        JsonNode result = shield(Map.of("userPrompt", clip(userPrompt), "documents", List.of()));
        return result.path("userPromptAnalysis").path("attackDetected").asBoolean(false)
                ? SafetyVerdict.ATTACK : SafetyVerdict.CLEAN;
    }

    @Override
    public SafetyVerdict screenToolOutput(String toolOutput) {
        String text = toolOutput == null ? "" : toolOutput;
        // Every character is screened: an instruction placed after the first chunk must not slip through.
        for (int start = 0; start == 0 || start < text.length(); start += MAX_CHARS) {
            String chunk = text.substring(start, Math.min(text.length(), start + MAX_CHARS));
            JsonNode result = shield(Map.of("userPrompt", "", "documents", List.of(chunk)));
            for (JsonNode doc : result.path("documentsAnalysis")) {
                if (doc.path("attackDetected").asBoolean(false)) {
                    return SafetyVerdict.ATTACK;
                }
            }
        }
        return SafetyVerdict.CLEAN;
    }

    private JsonNode shield(Map<String, Object> request) {
        if (endpoint.isEmpty()) {
            throw new SafetyCheckException("Prompt Shields is not configured: set AZURE_OPENAI_ENDPOINT or AZURE_CONTENT_SAFETY_ENDPOINT");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (!apiKey.isEmpty()) {
            headers.set("Ocp-Apim-Subscription-Key", apiKey);
        } else {
            headers.setBearerAuth(auth.bearerToken());
        }
        String url = endpoint + "/contentsafety/text:shieldPrompt?api-version=" + API_VERSION;
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(new LinkedHashMap<>(request), headers), String.class);
            return objectMapper.readTree(response.getBody());
        } catch (RestClientException | com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new SafetyCheckException("Prompt Shields call failed: " + e.getMessage(), e);
        }
    }

    private static String clip(String text) {
        if (text == null) return "";
        return text.length() <= MAX_CHARS ? text : text.substring(0, MAX_CHARS);
    }

    /** Test seam: lets tests bind a mock HTTP server. */
    RestTemplate restTemplate() {
        return restTemplate;
    }
}

package com.xammer.cloud.xamai.providers.azure;

import com.azure.core.credential.TokenCredential;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.GroundingException;
import com.xammer.cloud.xamai.spi.GroundingPassage;
import com.xammer.cloud.xamai.spi.GroundingProvider;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * {@link GroundingProvider} backed by an Azure AI Search index of playbook sections (built by
 * {@code scripts/xamai_index_playbooks.py}). Full-text search; the index boosts title and section matches.
 * Active when {@code xamai.provider=azure} and {@code xamai.grounding.enabled} is not false.
 *
 * <p>Auth: Entra ID with the {@code https://search.azure.com} audience (role "Search Index Data Reader"),
 * using the same credential settings as the other Azure providers. {@code xamai.azure.search-api-key}, when
 * set, takes precedence and is meant for local development only.
 */
@Component
@ConditionalOnExpression("'${xamai.provider:azure}' == 'azure' && '${xamai.grounding.enabled:true}' != 'false'")
public class AzureAiSearchGroundingProvider implements GroundingProvider {

    private static final Logger log = LoggerFactory.getLogger(AzureAiSearchGroundingProvider.class);
    static final String API_VERSION = "2024-07-01";
    static final int MAX_TOP = 5;
    static final int MAX_QUERY_CHARS = 500;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String endpoint;
    private final String index;
    private final String apiKey;
    private final AzureEntraAuth auth;

    /** The constructor Spring uses. The class has a second, test-only constructor, so this one must be marked. */
    @Autowired
    public AzureAiSearchGroundingProvider(ObjectMapper objectMapper,
                                          @Value("${xamai.azure.search-endpoint:}") String endpoint,
                                          @Value("${xamai.azure.search-index:xamai-playbooks}") String index,
                                          @Value("${xamai.azure.search-api-key:}") String apiKey,
                                          @Value("${xamai.azure.tenant-id:}") String tenantId,
                                          @Value("${xamai.azure.client-id:}") String clientId,
                                          @Value("${xamai.azure.client-secret:}") String clientSecret) {
        this(objectMapper, endpoint, index, apiKey, AzureEntraAuth.credentialFor(tenantId, clientId, clientSecret));
    }

    /** Test seam: lets tests supply the Entra credential. */
    AzureAiSearchGroundingProvider(ObjectMapper objectMapper, String endpoint, String index, String apiKey,
                                   Supplier<TokenCredential> credentialFactory) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3_000);
        factory.setReadTimeout(15_000);
        this.restTemplate = new RestTemplate(factory);
        this.objectMapper = objectMapper;
        this.endpoint = endpoint == null ? "" : endpoint.replaceAll("/+$", "");
        this.index = index == null || index.isBlank() ? "xamai-playbooks" : index.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.auth = new AzureEntraAuth(credentialFactory, GroundingException::new, AzureEntraAuth.SEARCH_SCOPE);
        log.info("XamAI grounding provider 'azure' (AI Search): configured={}, index={}", !this.endpoint.isEmpty(), this.index);
    }

    @Override
    public String id() {
        return "azure";
    }

    @Override
    public String displayName() {
        return "Azure AI Search";
    }

    @Override
    public List<GroundingPassage> search(String query, int top) {
        if (endpoint.isEmpty()) {
            throw new GroundingException("AI Search is not configured: set AZURE_SEARCH_ENDPOINT");
        }
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            return List.of();
        }
        if (q.length() > MAX_QUERY_CHARS) {
            q = q.substring(0, MAX_QUERY_CHARS);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("search", q);
        body.put("top", Math.max(1, Math.min(top, MAX_TOP)));
        body.put("searchMode", "any");
        body.put("select", "title,section,content,source");

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (!apiKey.isEmpty()) {
            headers.set("api-key", apiKey);
        } else {
            headers.setBearerAuth(auth.bearerToken());
        }
        String url = endpoint + "/indexes/" + index + "/docs/search?api-version=" + API_VERSION;
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
            JsonNode root = objectMapper.readTree(response.getBody());
            List<GroundingPassage> out = new ArrayList<>();
            for (JsonNode v : root.path("value")) {
                out.add(new GroundingPassage(v.path("title").asText(""), v.path("section").asText(""),
                        v.path("content").asText(""), v.path("source").asText("")));
            }
            return out;
        } catch (RestClientException | com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new GroundingException("AI Search call failed: " + e.getMessage(), e);
        }
    }

    /** Test seam: lets tests bind a mock HTTP server. */
    RestTemplate restTemplate() {
        return restTemplate;
    }
}

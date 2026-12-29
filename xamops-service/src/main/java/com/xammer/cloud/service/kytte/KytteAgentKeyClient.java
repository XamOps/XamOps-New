package com.xammer.cloud.service.kytte;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.controller.KytteController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Kytte's agent-key endpoints, the only writes in Kytte's public API (v0.4.44): list, create and revoke.
 * Called only by {@link KytteCustomerService}, which only the BillOps admin controller reaches. The Kytte
 * organisation key is sent from here and never leaves the server; the agent key Kytte returns on create is
 * handed back once to the admin who asked for it and is not stored.
 */
@Component
public class KytteAgentKeyClient {

    private static final Logger log = LoggerFactory.getLogger(KytteAgentKeyClient.class);
    /** Kytte key ids are UUIDs. */
    private static final Pattern KEY_ID = Pattern.compile("^[A-Za-z0-9-]{1,80}$");
    private static final int PAGE = 200;
    /** At most this many keys are read for one list (5 pages); Xammer has a handful. */
    private static final int MAX_PAGES = 5;

    public record KeyInfo(String id, String name, String prefix, String createdAt, String lastUsedAt) {
    }

    public record CreatedKey(String id, String name, String prefix, String createdAt, String key) {
    }

    private final URI base;
    private final String apiKey;
    private final RestTemplate http;
    private final ObjectMapper json = new ObjectMapper();

    @Autowired
    public KytteAgentKeyClient(@Value("${kytte.api.base-url:https://api-xammer.kytte.ai}") String baseUrl,
                               @Value("${kytte.api.key:}") String apiKey) {
        this(baseUrl, apiKey, defaultHttp());
    }

    KytteAgentKeyClient(String baseUrl, String apiKey, RestTemplate http) {
        this.base = KytteController.parseBase(baseUrl.replaceAll("/+$", ""));
        this.apiKey = apiKey == null ? "" : apiKey;
        this.http = http;
    }

    private static RestTemplate defaultHttp() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(20));
        return new RestTemplate(factory);
    }

    public boolean configured() {
        return !apiKey.isBlank() && base != null;
    }

    /** Every active agent key in Xammer's Kytte organisation. Revoked keys drop off Kytte's list. */
    public List<KeyInfo> list() {
        List<KeyInfo> out = new ArrayList<>();
        for (int page = 0; page < MAX_PAGES; page++) {
            JsonNode body = call(HttpMethod.GET, "/v2/agent-keys?limit=" + PAGE + "&offset=" + (page * PAGE), null);
            JsonNode items = body == null ? null : body.path("items");
            if (items == null || !items.isArray()) {
                break;
            }
            for (JsonNode k : items) {
                out.add(new KeyInfo(text(k, "id"), text(k, "name"), text(k, "prefix"),
                        text(k, "created_at"), text(k, "last_used_at")));
            }
            int total = body.path("total").asInt(out.size());
            if (items.size() < PAGE || out.size() >= total) {
                break;
            }
        }
        return out;
    }

    /** Issues a key in Kytte. The returned {@code key} is Kytte's only copy of the secret. */
    public CreatedKey create(String name) {
        if (name == null || name.isBlank() || name.length() > 80) {
            throw new IllegalArgumentException("name");
        }
        JsonNode k = call(HttpMethod.POST, "/v2/agent-keys", Map.of("name", name));
        if (k == null || text(k, "id") == null || text(k, "key") == null) {
            throw new KytteCallException("kytte_bad_answer");
        }
        return new CreatedKey(text(k, "id"), text(k, "name"), text(k, "prefix"), text(k, "created_at"), text(k, "key"));
    }

    /** Revokes a key in Kytte. A key Kytte no longer knows counts as revoked. */
    public void revoke(String kytteKeyId) {
        if (kytteKeyId == null || !KEY_ID.matcher(kytteKeyId).matches()) {
            throw new IllegalArgumentException("key id");
        }
        try {
            call(HttpMethod.DELETE, "/v2/agent-keys/" + kytteKeyId, null);
        } catch (KytteCallException e) {
            if (!"kytte_upstream_404".equals(e.code())) {
                throw e;
            }
            log.info("Kytte key {} was already gone when revoked", kytteKeyId);
        }
    }

    private JsonNode call(HttpMethod method, String target, Object body) {
        if (!configured()) {
            throw new KytteCallException("kytte_not_configured");
        }
        URI url = KytteController.kytteUrl(base, target);
        if (url == null) {
            throw new KytteCallException("bad_request");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-API-Key", apiKey);
        headers.setBearerAuth(apiKey);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        try {
            ResponseEntity<String> res = http.exchange(url, method, new HttpEntity<>(body, headers), String.class);
            if (res.getStatusCode() == HttpStatus.NO_CONTENT || res.getBody() == null || res.getBody().isBlank()) {
                return null;
            }
            return json.readTree(res.getBody());
        } catch (RestClientResponseException e) {
            log.warn("Kytte {} {} returned HTTP {}", method, target.replaceAll("\\?.*", ""), e.getStatusCode().value());
            throw new KytteCallException("kytte_upstream_" + e.getStatusCode().value());
        } catch (KytteCallException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Kytte {} {} failed: {}", method, target.replaceAll("\\?.*", ""), e.getClass().getSimpleName());
            throw new KytteCallException("kytte_unreachable");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }
}

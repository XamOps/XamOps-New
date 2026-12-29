package com.xammer.cloud.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Read-only proxy to the Kytte agent-observability API (traces, spans, issues, detectors).
 *
 * <p>The Kytte key is Xammer's own organisation key, so the data is Xammer's agent traffic, not a
 * customer's. {@link com.xammer.cloud.security.KytteAccess} decides who may read it: platform admins,
 * and Xammer's own users while a Xammer AWS account is selected in the account dropdown. Everyone
 * else gets a 403 and the frontend hides the tab. The key stays on the server and is never sent to
 * the browser.
 */
@RestController
@RequestMapping("/api/xamops/kytte")
@PreAuthorize("@kytteAccess.permits(authentication)")
public class KytteController {

    private static final Logger log = LoggerFactory.getLogger(KytteController.class);
    /** Kytte ids are UUIDs; anything else never reaches the upstream path. */
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{1,80}$");
    /** The only values Kytte accepts for the clusters endpoint; anything else is a 400 here. */
    private static final Set<String> CLUSTER_VIEWS = Set.of("approach", "results", "answer");
    private static final Set<String> CLUSTER_WINDOWS = Set.of("1h", "24h", "7d", "30d", "60d");

    private final String baseUrl;
    private final String apiKey;
    private final RestTemplate http;

    public KytteController(@Value("${kytte.api.base-url:https://api-xammer.kytte.ai}") String baseUrl,
                           @Value("${kytte.api.key:}") String apiKey) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.apiKey = apiKey;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(20));
        this.http = new RestTemplate(factory);
    }

    @GetMapping("/status")
    public ResponseEntity<String> status() {
        return ResponseEntity.ok("{\"configured\":" + !apiKey.isBlank() + "}");
    }

    @GetMapping("/traces")
    public ResponseEntity<String> traces(@RequestParam(defaultValue = "1") int page,
                                         @RequestParam(name = "page_size", defaultValue = "50") int pageSize) {
        int p = Math.max(1, page);
        int size = Math.min(Math.max(1, pageSize), 1000);
        return forward("/v1/traces?page=" + p + "&page_size=" + size);
    }

    @GetMapping("/traces/{id}/spans")
    public ResponseEntity<String> spans(@PathVariable String id) {
        if (!ID.matcher(id).matches()) {
            return ResponseEntity.badRequest().build();
        }
        return forward("/v1/traces/" + id + "/spans");
    }

    @GetMapping("/issues")
    public ResponseEntity<String> issues() {
        return forward("/v2/issues");
    }

    @GetMapping("/issues/{id}")
    public ResponseEntity<String> issue(@PathVariable String id) {
        if (!ID.matcher(id).matches()) {
            return ResponseEntity.badRequest().build();
        }
        return forward("/v2/issues/" + id);
    }

    /** The judge detectors (built-in and custom), with their usage counts. */
    @GetMapping("/judges")
    public ResponseEntity<String> judges() {
        return forward("/v2/judges");
    }

    /** The rule detectors, with their thresholds, findings and what each one decides. */
    @GetMapping("/rules")
    public ResponseEntity<String> rules() {
        return forward("/v2/rules");
    }

    @GetMapping("/clusters")
    public ResponseEntity<String> clusters(@RequestParam(defaultValue = "approach") String view,
                                           @RequestParam(defaultValue = "30d") String window) {
        if (!CLUSTER_VIEWS.contains(view) || !CLUSTER_WINDOWS.contains(window)) {
            return ResponseEntity.badRequest().build();
        }
        return forward("/v2/request-types/clusters?view=" + view + "&window=" + window);
    }

    /**
     * Any other Kytte read the console needs, from the fixed list in {@link KytteUpstream}: the path
     * after /upstream is Kytte's own (for example /upstream/v2/workflows/agents?hours=720). Paths not
     * on the list are a 404 here, and only listed query parameters are passed on.
     */
    @GetMapping("/upstream/**")
    public ResponseEntity<String> upstream(HttpServletRequest request) {
        String uri = request.getRequestURI();
        int at = uri.indexOf("/upstream/");
        String path = at < 0 ? null : uri.substring(at + "/upstream".length());
        if (!KytteUpstream.allowed(path)) {
            return ResponseEntity.notFound().build();
        }
        String query = KytteUpstream.query(request.getParameterMap());
        if (query == null) {
            return ResponseEntity.badRequest().build();
        }
        return forward(path + query);
    }

    private ResponseEntity<String> forward(String path) {
        if (apiKey.isBlank()) {
            return ResponseEntity.status(503).contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\":\"kytte_not_configured\"}");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(apiKey);
        // Kytte's API reference names X-API-Key; the console's earlier calls used the bearer header.
        headers.set("X-API-Key", apiKey);
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        try {
            ResponseEntity<String> upstream = http.exchange(baseUrl + path, HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(upstream.getBody());
        } catch (RestClientResponseException e) {
            log.warn("Kytte {} returned HTTP {}", path, e.getStatusCode().value());
            return ResponseEntity.status(502).contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\":\"kytte_upstream_" + e.getStatusCode().value() + "\"}");
        } catch (Exception e) {
            log.warn("Kytte {} failed: {}", path, e.getClass().getSimpleName());
            return ResponseEntity.status(502).contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\":\"kytte_unreachable\"}");
        }
    }
}

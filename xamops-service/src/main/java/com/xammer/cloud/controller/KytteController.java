package com.xammer.cloud.controller;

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
 * Read-only proxy to the Kytte agent-observability API (traces, spans, issues).
 *
 * <p>The Kytte key is Xammer's own organisation key, so the data is Xammer's agent traffic, not a
 * customer's. The proxy is therefore limited to the admin roles (and the same demo/Login-As
 * conditions as the AutoSpotting admin reads); a customer-facing AIOps user gets a 403 and the
 * frontend shows a "restricted" state. The key stays on the server and is never sent to the browser.
 */
@RestController
@RequestMapping("/api/xamops/kytte")
@PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN', 'ROLE_XAMOPS_ADMIN', 'ROLE_BILLOPS_ADMIN')"
        + " and @autoSpottingAdminAccess.permits(authentication)")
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

    @GetMapping("/clusters")
    public ResponseEntity<String> clusters(@RequestParam(defaultValue = "approach") String view,
                                           @RequestParam(defaultValue = "30d") String window) {
        if (!CLUSTER_VIEWS.contains(view) || !CLUSTER_WINDOWS.contains(window)) {
            return ResponseEntity.badRequest().build();
        }
        return forward("/v2/request-types/clusters?view=" + view + "&window=" + window);
    }

    private ResponseEntity<String> forward(String path) {
        if (apiKey.isBlank()) {
            return ResponseEntity.status(503).contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\":\"kytte_not_configured\"}");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(apiKey);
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

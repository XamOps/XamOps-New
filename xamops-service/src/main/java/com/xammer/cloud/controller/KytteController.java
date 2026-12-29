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
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;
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

    /**
     * The shape of every Kytte call this proxy makes: an API path under /v1 or /v2, then an optional
     * query of plain parameters. Checked on the exact string that becomes the URL, just before the call,
     * on top of the route-level checks (the KytteUpstream allowlist, the id patterns).
     */
    private static final Pattern SAFE_TARGET =
            Pattern.compile("^/v[12]/[A-Za-z0-9_/-]{1,200}(\\?[A-Za-z0-9_.:|,=&-]{0,2000})?$");

    /** The configured Kytte API base (scheme, host, port, optional path), or null when it is not a valid http(s) URL. */
    private final URI base;
    private final String apiKey;
    private final RestTemplate http;

    public KytteController(@Value("${kytte.api.base-url:https://api-xammer.kytte.ai}") String baseUrl,
                           @Value("${kytte.api.key:}") String apiKey) {
        this.base = parseBase(baseUrl.replaceAll("/+$", ""));
        if (this.base == null) {
            log.error("kytte.api.base-url is not an absolute http(s) URL; the Kytte proxy will answer 503");
        }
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

    /** An absolute http(s) URL with a host and no user info, query or fragment; null otherwise. */
    public static URI parseBase(String url) {
        try {
            URI u = URI.create(url);
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            if (!(scheme.equals("https") || scheme.equals("http")) || u.getHost() == null
                    || u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null) {
                return null;
            }
            return u;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The URL for one Kytte call, or null when {@code target} is not a plain Kytte API path or the URL
     * it builds would leave the configured Kytte host. {@code target} is a path such as
     * /v2/issues/abc, optionally followed by a query.
     */
    public static URI kytteUrl(URI base, String target) {
        if (base == null || target == null || target.contains("//") || target.contains("..")
                || !SAFE_TARGET.matcher(target).matches()) {
            return null;
        }
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        String query = q < 0 ? null : target.substring(q + 1);
        String basePath = base.getRawPath() == null ? "" : base.getRawPath().replaceAll("/+$", "");
        UriComponents url = UriComponentsBuilder.newInstance()
                .scheme(base.getScheme()).host(base.getHost()).port(base.getPort())
                .path(basePath + path).query(query == null || query.isEmpty() ? null : query)
                .encode().build();
        // The scheme, host and port are the configured ones by construction; checked anyway so a change to
        // how the URL is built can never send the API key somewhere else.
        if (!base.getScheme().equalsIgnoreCase(url.getScheme()) || !base.getHost().equalsIgnoreCase(url.getHost())
                || base.getPort() != url.getPort()) {
            return null;
        }
        return url.toUri();
    }

    private ResponseEntity<String> forward(String path) {
        if (apiKey.isBlank() || base == null) {
            return ResponseEntity.status(503).contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\":\"kytte_not_configured\"}");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(apiKey);
        // Kytte's API reference names X-API-Key; the console's earlier calls used the bearer header.
        headers.set("X-API-Key", apiKey);
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        URI url = kytteUrl(base, path);
        if (url == null) {
            log.warn("Kytte proxy refused a target that is not a plain Kytte API path");
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"bad_request\"}");
        }
        try {
            ResponseEntity<String> upstream = http.exchange(url, HttpMethod.GET,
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

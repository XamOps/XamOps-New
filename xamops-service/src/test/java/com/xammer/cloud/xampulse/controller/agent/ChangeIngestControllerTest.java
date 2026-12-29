package com.xammer.cloud.xampulse.controller.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.config.GzipRequestFilter;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.change.ChangeIngestRateLimiter;
import com.xammer.cloud.xampulse.service.change.ChangeIngestService;
import com.xammer.cloud.xampulse.service.change.ChangeIngestTokenService;
import com.xammer.cloud.xampulse.service.change.ChangeWriter;
import com.xammer.cloud.xampulse.service.platform.ClickHouseWrites;
import com.xammer.cloud.xampulse.service.stream.TicketStore;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChangeIngestControllerTest {

    private static final long A = 7L;
    private static final long TOKEN_ID = 3L;
    private static final String TOKEN_A = "xpc_" + "a".repeat(43);
    private static final String REVOKED = "xpc_" + "r".repeat(43);

    private static final class MemoryStore implements TicketStore {
        final Map<String, String> data = new HashMap<>();
        public void put(String k, String v, Duration ttl) { data.put(k, v); }
        public Optional<String> getAndDelete(String k) { return Optional.ofNullable(data.remove(k)); }
        public Optional<String> get(String k) { return Optional.ofNullable(data.get(k)); }
        public boolean putIfAbsent(String k, String v, Duration ttl) { return data.putIfAbsent(k, v) == null; }
    }

    private final List<List<Object>> rows = new ArrayList<>();
    private final ClickHouseWrites writes = (table, columns, r) -> rows.addAll(r);
    private final ChangeIngestTokenService tokens = mock(ChangeIngestTokenService.class);
    private ChangeIngestRateLimiter limiter;
    private XamPulseChangeIngestController controller;

    @BeforeEach
    void setUp() {
        when(tokens.authenticate(anyString())).thenReturn(Optional.empty());
        when(tokens.authenticate(TOKEN_A)).thenReturn(Optional.of(new ChangeIngestTokenService.Authenticated(A, TOKEN_ID)));
        when(tokens.authenticate(REVOKED)).thenReturn(Optional.empty());
        limiter = new ChangeIngestRateLimiter(60);
        controller = new XamPulseChangeIngestController(tokens, limiter, new ChangeIngestService(new ChangeWriter(writes), new MemoryStore()),
                new ObjectMapper());
    }

    private static MockHttpServletRequest post(String authorization, String body) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/v1/agent/xampulse/changes");
        r.setRemoteAddr("203.0.113.5");
        if (authorization != null) {
            r.addHeader("Authorization", authorization);
        }
        r.setContentType("application/json");
        r.setContent(body.getBytes(StandardCharsets.UTF_8));
        return r;
    }

    private static void assertUnauthorized(ResponseEntity<?> res) {
        assertThat(res.getStatusCode().value()).isEqualTo(401);
        assertThat(res.getBody()).isNull();
    }

    @Test
    void aValidPostIs202WithTheChangeId() {
        ResponseEntity<?> res = controller.post(post("Bearer " + TOKEN_A, "{\"id\":\"run-1\",\"title\":\"Deploy api\"}"));
        assertThat(res.getStatusCode().value()).isEqualTo(202);
        assertThat(res.getBody()).isEqualTo(Map.of("changeId", "run-1", "duplicate", false));
        assertThat(rows).hasSize(1);
        ResponseEntity<?> again = controller.post(post("Bearer " + TOKEN_A, "{\"id\":\"run-1\",\"title\":\"Deploy api\"}"));
        assertThat(again.getStatusCode().value()).isEqualTo(200);
        assertThat(again.getBody()).isEqualTo(Map.of("changeId", "run-1", "duplicate", true));
        assertThat(rows).hasSize(1);
    }

    @Test
    void withoutABearerTokenItIs401WithNoBody() {
        assertUnauthorized(controller.post(post(null, "{\"title\":\"t\"}")));
        assertUnauthorized(controller.post(post("Basic " + TOKEN_A, "{\"title\":\"t\"}")));
        MockHttpServletRequest headerOnly = post(null, "{\"title\":\"t\"}");
        headerOnly.addHeader("X-Xp-Token", TOKEN_A);
        assertUnauthorized(controller.post(headerOnly));
        MockHttpServletRequest query = post(null, "{\"title\":\"t\"}");
        query.setParameter("token", TOKEN_A);
        assertUnauthorized(controller.post(query));
        assertThat(rows).isEmpty();
    }

    @Test
    void unknownAndRevokedTokensAre401WithNoBody() {
        assertUnauthorized(controller.post(post("Bearer xpc_" + "u".repeat(43), "{\"title\":\"t\"}")));
        assertUnauthorized(controller.post(post("Bearer " + REVOKED, "{\"title\":\"t\"}")));
        assertThat(rows).isEmpty();
    }

    @Test
    void repeatedFailedAuthenticationFromOneAddressIs429() {
        for (int i = 0; i < 30; i++) {
            assertUnauthorized(controller.post(post("Bearer nope", "{\"title\":\"t\"}")));
        }
        ResponseEntity<?> res = controller.post(post("Bearer " + TOKEN_A, "{\"title\":\"t\"}"));
        assertThat(res.getStatusCode().value()).isEqualTo(429);
        assertThat(res.getHeaders().getFirst("Retry-After")).isNotBlank();
        assertThat(rows).isEmpty();
    }

    @Test
    void aBodyOver64KbIs413() {
        String big = "{\"title\":\"t\",\"pad\":\"" + "x".repeat(70 * 1024) + "\"}";
        assertThat(controller.post(post("Bearer " + TOKEN_A, big)).getStatusCode().value()).isEqualTo(413);
        // No Content-Length (chunked, or inflated from gzip): the bounded read still stops it.
        MockHttpServletRequest chunked = new MockHttpServletRequest("POST", "/api/v1/agent/xampulse/changes") {
            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        chunked.addHeader("Authorization", "Bearer " + TOKEN_A);
        chunked.setContentType("application/json");
        chunked.setContent(big.getBytes(StandardCharsets.UTF_8));
        assertThat(controller.post(chunked).getStatusCode().value()).isEqualTo(413);
        assertThat(rows).isEmpty();
    }

    private static byte[] gzip(String s) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(out)) {
            z.write(s.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    /** Posts through the real GzipRequestFilter, as the servlet container does for /api/v1/agent/**. */
    private ResponseEntity<?> postGzip(String body) throws Exception {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/v1/agent/xampulse/changes");
        r.setRemoteAddr("203.0.113.5");
        r.addHeader("Authorization", "Bearer " + TOKEN_A);
        r.addHeader("Content-Encoding", "gzip");
        r.setContentType("application/json");
        r.setContent(gzip(body));
        AtomicReference<ResponseEntity<?>> res = new AtomicReference<>();
        new GzipRequestFilter().doFilter(r, new MockHttpServletResponse(),
                (req, resp) -> res.set(controller.post((HttpServletRequest) req)));
        return res.get();
    }

    @Test
    void aGzipBodyThatInflatesPast64KbIs413() throws Exception {
        String big = "{\"title\":\"t\",\"pad\":\"" + "x".repeat(70 * 1024) + "\"}";
        assertThat(gzip(big).length).as("compressed, it is well under the cap").isLessThan(XamPulseChangeIngestController.MAX_BODY);
        assertThat(postGzip(big).getStatusCode().value()).isEqualTo(413);
        assertThat(rows).isEmpty();
        assertThat(postGzip("{\"id\":\"run-gz\",\"title\":\"Deploy api\"}").getStatusCode().value()).isEqualTo(202);
        assertThat(rows).hasSize(1);
    }

    @Test
    void aDeclaredContentLengthOver64KbIs413() {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/v1/agent/xampulse/changes") {
            @Override
            public long getContentLengthLong() {
                return 70_000;
            }
        };
        r.addHeader("Authorization", "Bearer " + TOKEN_A);
        r.setContentType("application/json");
        r.setContent("{\"title\":\"t\"}".getBytes(StandardCharsets.UTF_8));
        assertThat(controller.post(r).getStatusCode().value()).isEqualTo(413);
        assertThat(rows).isEmpty();
    }

    @Test
    void aBodyThatIsNotJsonIs415() {
        MockHttpServletRequest r = post("Bearer " + TOKEN_A, "{\"title\":\"t\"}");
        r.setContentType("text/plain");
        assertThat(controller.post(r).getStatusCode().value()).isEqualTo(415);
        MockHttpServletRequest none = post("Bearer " + TOKEN_A, "{\"title\":\"t\"}");
        none.setContentType(null);
        none.removeHeader("Content-Type");
        assertThat(controller.post(none).getStatusCode().value()).isEqualTo(415);
        assertThat(controller.post(withType("application/json; charset=utf-8")).getStatusCode().value()).isEqualTo(202);
    }

    private static MockHttpServletRequest withType(String type) {
        MockHttpServletRequest r = post("Bearer " + TOKEN_A, "{\"title\":\"t\"}");
        r.setContentType(type);
        return r;
    }

    @Test
    void malformedJsonIs400() {
        XamPulseException e = assertThrows(XamPulseException.class, () -> controller.post(post("Bearer " + TOKEN_A, "{\"title\":")));
        assertThat(e.getHttpStatus()).isEqualTo(400);
    }

    @Test
    void overTheTokensBudgetIs429WithRetryAfter() {
        controller = new XamPulseChangeIngestController(tokens, new ChangeIngestRateLimiter(2),
                new ChangeIngestService(new ChangeWriter(writes), new MemoryStore()), new ObjectMapper());
        assertThat(controller.post(post("Bearer " + TOKEN_A, "{\"title\":\"a\"}")).getStatusCode().value()).isEqualTo(202);
        assertThat(controller.post(post("Bearer " + TOKEN_A, "{\"title\":\"b\"}")).getStatusCode().value()).isEqualTo(202);
        ResponseEntity<?> res = controller.post(post("Bearer " + TOKEN_A, "{\"title\":\"c\"}"));
        assertThat(res.getStatusCode().value()).isEqualTo(429);
        assertThat(Long.parseLong(res.getHeaders().getFirst("Retry-After"))).isPositive();
        assertThat(res.getBody()).isNull();
        assertThat(rows).hasSize(2);
    }

    @Test
    void aTokenOfAccountAWritesTenantAWhateverTheBodySays() {
        controller.post(post("Bearer " + TOKEN_A, "{\"title\":\"t\",\"accountId\":8,\"tenant\":8,\"tenant_id\":8}"));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get(0)).isEqualTo(A);
    }
}

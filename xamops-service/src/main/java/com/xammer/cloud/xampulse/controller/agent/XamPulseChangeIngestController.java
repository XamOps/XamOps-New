package com.xammer.cloud.xampulse.controller.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.change.ChangeIngestRateLimiter;
import com.xammer.cloud.xampulse.service.change.ChangeIngestService;
import com.xammer.cloud.xampulse.service.change.ChangeIngestTokenService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Deploys and changes posted by CI/CD pipelines. Public in SecurityConfig (covered by /api/v1/agent/**, which the
 * impersonation chain leaves alone) and protected here: the only credential is {@code Authorization: Bearer xpc_...},
 * a change token whose account is the tenant written, whatever the body says. Failed authentication answers 401 with
 * no body; repeated failures from one address and calls over a token's per-minute budget answer 429 with Retry-After.
 * The body is at most 64 KB, also after GzipRequestFilter inflates it.
 *
 * <p>The per-address failed-authentication limit (30 a minute) is checked before the token, so it bounds the token
 * lookups a guesser can cause. While an address is over it, every post from that address answers 429 for up to a
 * minute, valid tokens included: pipelines that share one egress address (self-hosted runners behind a NAT) share
 * this limit, and one pipeline with a stale or revoked token can hold the others back until it is fixed.
 */
@RestController("xpChangeIngestController")
@RequestMapping("/api/v1/agent/xampulse")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class XamPulseChangeIngestController {

    static final int MAX_BODY = 65_536;
    private static final String BEARER = "Bearer ";

    private final ChangeIngestTokenService tokens;
    private final ChangeIngestRateLimiter limiter;
    private final ChangeIngestService ingest;
    private final ObjectMapper mapper;

    public XamPulseChangeIngestController(ChangeIngestTokenService tokens, ChangeIngestRateLimiter limiter, ChangeIngestService ingest,
                                          @Qualifier("objectMapper") ObjectMapper mapper) {
        this.tokens = tokens;
        this.limiter = limiter;
        this.ingest = ingest;
        this.mapper = mapper;
    }

    @PostMapping("/changes")
    public ResponseEntity<?> post(HttpServletRequest request) {
        String address = request.getRemoteAddr();
        // Before authentication on purpose: see the class comment for what this means for shared addresses.
        ChangeIngestRateLimiter.Result blocked = limiter.checkFailedAuth(address);
        if (!blocked.allowed()) {
            return tooMany(blocked);
        }
        String header = request.getHeader("Authorization");
        ChangeIngestTokenService.Authenticated auth = header != null && header.startsWith(BEARER)
                ? tokens.authenticate(header.substring(BEARER.length()).trim()).orElse(null) : null;
        if (auth == null) {
            limiter.tryFailedAuth(address);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        ChangeIngestRateLimiter.Result budget = limiter.tryToken(auth.tokenId());
        if (!budget.allowed()) {
            return tooMany(budget);
        }
        if (request.getContentLengthLong() > MAX_BODY) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        if (!isJson(request.getContentType())) {
            return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).build();
        }
        byte[] body;
        try (InputStream in = request.getInputStream()) {
            body = in.readNBytes(MAX_BODY + 1);
        } catch (IOException e) {
            throw XamPulseException.invalid("The body could not be read.");
        }
        if (body.length > MAX_BODY) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        JsonNode json;
        try {
            json = mapper.readTree(body);
        } catch (JsonProcessingException e) {
            throw XamPulseException.invalid("The body is not valid JSON.");
        } catch (IOException e) {
            throw XamPulseException.invalid("The body could not be read.");
        }
        ChangeIngestService.IngestResult r = ingest.ingest(auth.accountId(), json);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("changeId", r.changeId());
        out.put("duplicate", r.duplicate());
        return ResponseEntity.status(r.duplicate() ? HttpStatus.OK : HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore()).body(out);
    }

    private static boolean isJson(String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            MediaType t = MediaType.parseMediaType(contentType);
            return "application".equalsIgnoreCase(t.getType()) && "json".equalsIgnoreCase(t.getSubtype());
        } catch (InvalidMediaTypeException e) {
            return false;
        }
    }

    private static ResponseEntity<?> tooMany(ChangeIngestRateLimiter.Result r) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", String.valueOf(r.retryAfterSeconds())).build();
    }
}

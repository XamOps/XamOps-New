package com.xammer.cloud.xampulse.service.alert.channel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.alert.OutboundUrlGuard;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Guarded JSON POST: https only, no redirects, 5 s timeouts, response capped at 64 KB. The connection's DNS
 * resolution is the SSRF guard itself, so the address that is validated is the address that is connected to
 * (DNS-rebinding safe), while SNI and certificate checks still use the hostname.
 */
@Component("xpOutboundHttp")
public class OutboundHttp {

    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_KEPT_BODY_BYTES = 512;
    private static final Timeout TIMEOUT = Timeout.ofSeconds(5);
    static final String SIGNATURE_HEADER = "X-XamOps-Signature";

    private final OutboundUrlGuard guard;
    private final ObjectMapper mapper;
    private final CloseableHttpClient client;

    @Autowired
    public OutboundHttp(OutboundUrlGuard guard, ObjectMapper objectMapper) {
        this(guard, objectMapper, guardedResolver(guard));
    }

    /** For tests: supply the DNS resolver the connection manager uses. */
    OutboundHttp(OutboundUrlGuard guard, ObjectMapper objectMapper, DnsResolver dnsResolver) {
        this.guard = guard;
        this.mapper = objectMapper;
        PoolingHttpClientConnectionManager cm = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(dnsResolver)
                .build();
        this.client = HttpClients.custom()
                .setConnectionManager(cm)
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectTimeout(TIMEOUT)
                        .setConnectionRequestTimeout(TIMEOUT)
                        .setResponseTimeout(TIMEOUT)
                        .build())
                .build();
    }

    /** The guard as an Apache DNS resolver: one resolution, only validated addresses come back. */
    static DnsResolver guardedResolver(OutboundUrlGuard guard) {
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                try {
                    List<InetAddress> ok = guard.resolveAllowed(host);
                    return ok.toArray(new InetAddress[0]);
                } catch (XamPulseException e) {
                    throw new UnknownHostException("Destination host is not allowed");
                }
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
    }

    /** A destination's answer: status, parsed Retry-After (null when absent) and the first 512 bytes of the body. */
    public record Response(int status, Duration retryAfter, String body) {
        @Override
        public String toString() {
            return "Response[status=" + status + "]";
        }
    }

    /** POSTs the payload and fails on any non-2xx answer. */
    public void postJson(String url, Object payload) throws IOException, InterruptedException {
        Response r = send(url, payload, null);
        if (r.status() / 100 != 2) {
            throw new IOException("Destination answered HTTP " + r.status());
        }
    }

    /**
     * POSTs the payload serialised once and returns the answer without throwing on non-2xx. With a non-blank
     * {@code signingSecret} the request carries {@code X-XamOps-Signature: sha256=<hex HMAC-SHA256 of the body>}.
     * The body kept in the response is only for vendor error tokens and is never logged.
     */
    public Response send(String url, Object payload, String signingSecret) throws IOException {
        URI uri = guard.validateSyntax(url); // DNS is checked by the connection's resolver, once
        byte[] body = mapper.writeValueAsBytes(payload);
        HttpPost post = new HttpPost(uri);
        post.setEntity(new ByteArrayEntity(body, ContentType.APPLICATION_JSON));
        if (signingSecret != null && !signingSecret.isBlank()) {
            post.setHeader(SIGNATURE_HEADER, signatureHeader(signingSecret, body));
        }
        return client.execute(post, res -> {
            byte[] head = new byte[0];
            if (res.getEntity() != null) {
                try (InputStream in = res.getEntity().getContent()) {
                    byte[] read = in.readNBytes(MAX_RESPONSE_BYTES); // drain a bounded amount
                    head = Arrays.copyOf(read, Math.min(read.length, MAX_KEPT_BODY_BYTES));
                }
            }
            Header retry = res.getFirstHeader("Retry-After");
            return new Response(res.getCode(), parseRetryAfter(retry == null ? null : retry.getValue(), Instant.now()),
                    new String(head, StandardCharsets.UTF_8));
        });
    }

    /** Retry-After as delta-seconds or an HTTP-date; null when absent, invalid or negative. */
    static Duration parseRetryAfter(String header, Instant now) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String v = header.trim();
        try {
            long seconds = Long.parseLong(v);
            return seconds < 0 ? null : Duration.ofSeconds(seconds);
        } catch (NumberFormatException ignored) {
            // not delta-seconds; try an HTTP-date
        }
        try {
            Duration d = Duration.between(now, ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
            return d.isNegative() ? null : d;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** "sha256=" + lowercase hex HMAC-SHA256(secret, body). */
    static String signatureHeader(String secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is not available", e);
        }
    }
}

package com.xammer.cloud.xampulse.service.change;

import com.fasterxml.jackson.databind.JsonNode;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.stream.TicketStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validates and stores one change posted by a pipeline (POST /api/v1/agent/xampulse/changes). The account is the
 * argument, taken from the change token by the controller; an {@code accountId} or {@code tenant} field in the body is
 * ignored like every unknown field. Text is scrubbed of credential-looking values and {@code detail} is sanitized
 * (ChangeSanitizer). {@code url} must be https and is only stored, never fetched. A repeat of the same account, change
 * id and status within 24 hours is answered as a duplicate and not written again.
 */
@Service("xpChangeIngestService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ChangeIngestService {

    private static final Logger log = LoggerFactory.getLogger(ChangeIngestService.class);

    static final String SOURCE = "DEPLOY_API";
    static final Duration DEDUPE_TTL = Duration.ofHours(24);
    static final Duration MAX_AGE = Duration.ofDays(7);
    static final Duration MAX_FUTURE = Duration.ofMinutes(10);
    static final int MAX_TITLE = 300;
    static final int MAX_TEXT = 200;
    static final int MAX_REPO = 300;
    static final int MAX_URL = 2048;
    static final int MAX_RESOURCES = 50;
    static final int MAX_RESOURCE = 256;

    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9._:/@-]{1,128}$");
    private static final Pattern COMMIT = Pattern.compile("^[0-9a-fA-F]{7,64}$");
    private static final Pattern REGION = Pattern.compile("^[a-z0-9-]{1,32}$");

    /** The stored (or already stored) change id, and whether this post repeated one. */
    public record IngestResult(String changeId, boolean duplicate) {}

    private final ChangeWriter writer;
    private final TicketStore tickets;
    private final Clock clock;

    @Autowired
    public ChangeIngestService(ChangeWriter writer, TicketStore tickets) {
        this(writer, tickets, Clock.systemUTC());
    }

    ChangeIngestService(ChangeWriter writer, TicketStore tickets, Clock clock) {
        this.writer = writer;
        this.tickets = tickets;
        this.clock = clock;
    }

    public IngestResult ingest(long accountId, JsonNode body) {
        if (body == null || !body.isObject()) {
            throw XamPulseException.invalid("The body must be a JSON object.");
        }
        Instant now = clock.instant();
        String title = ChangeSanitizer.scrub(required(body, "title", MAX_TITLE));
        String id = text(body, "id", 128);
        if (id != null && !ID.matcher(id).matches()) {
            throw XamPulseException.invalid("id may use letters, digits and . _ : / @ - (1 to 128 characters).");
        }
        String category = oneOf(body, "category", ChangeEvent.CATEGORIES, "DEPLOY");
        String status = oneOf(body, "status", ChangeEvent.STATUSES, "SUCCEEDED");
        Instant ts = timestamp(body, now);
        String service = text(body, "service", MAX_TEXT);
        String environment = text(body, "environment", MAX_TEXT);
        String version = ChangeSanitizer.scrub(text(body, "version", MAX_TEXT));
        String commitSha = matching(body, "commitSha", COMMIT, "commitSha must be 7 to 64 hexadecimal characters.");
        String repo = text(body, "repo", MAX_REPO);
        String actor = text(body, "actor", MAX_TEXT);
        String region = matching(body, "region", REGION, "region must be 1 to 32 lowercase letters, digits or dashes.");
        List<String> resources = resources(body);
        String url = url(body);
        String detail = ChangeSanitizer.sanitizeDetail(body.get("detail"));

        String changeId = id != null ? id
                : ChangeIngestTokenService.sha256Hex(String.join("|", String.valueOf(accountId), SOURCE, nz(service), nz(version), nz(commitSha),
                ts.toString(), title));
        ChangeEvent event = new ChangeEvent(changeId, accountId, ts, SOURCE, category, status, title, service, environment, version,
                commitSha, repo, actor, region, resources, url, detail);

        String dedupeKey = "xp:chg:" + ChangeIngestTokenService.sha256Hex(accountId + "|" + changeId + "|" + status);
        boolean claimed = false;
        try {
            if (!tickets.putIfAbsent(dedupeKey, "1", DEDUPE_TTL)) {
                return new IngestResult(changeId, true);
            }
            claimed = true;
        } catch (RuntimeException e) {
            // Without the duplicate check the change is still stored: ReplacingMergeTree keeps one row per id anyway.
            log.warn("Change duplicate check unavailable for account {}: {}", accountId, e.getClass().getSimpleName());
        }
        try {
            writer.write(event, now);
        } catch (SQLException | RuntimeException e) {
            if (claimed) {
                release(dedupeKey);
            }
            log.warn("Could not store a change for account {}: {}", accountId, e.getClass().getSimpleName());
            throw XamPulseException.storeUnavailable();
        }
        return new IngestResult(changeId, false);
    }

    /** A failed write must not make the pipeline's retry look like a duplicate. */
    private void release(String key) {
        try {
            tickets.getAndDelete(key);
        } catch (RuntimeException ignored) {
            // The key expires on its own.
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String required(JsonNode body, String field, int max) {
        String v = text(body, field, max);
        if (v == null) {
            throw XamPulseException.invalid(field + " is required.");
        }
        return v;
    }

    /** A trimmed string field, null when absent, null or blank; anything else than a string is refused. */
    private static String text(JsonNode body, String field, int max) {
        JsonNode n = body.get(field);
        if (n == null || n.isNull()) {
            return null;
        }
        if (!n.isTextual()) {
            throw XamPulseException.invalid(field + " must be a string.");
        }
        String v = n.asText().trim();
        if (v.isEmpty()) {
            return null;
        }
        if (v.length() > max) {
            throw XamPulseException.invalid(field + " must be at most " + max + " characters.");
        }
        return v;
    }

    private static String oneOf(JsonNode body, String field, Set<String> allowed, String fallback) {
        String v = text(body, field, 32);
        if (v == null) {
            return fallback;
        }
        String up = v.toUpperCase(Locale.ROOT);
        if (!allowed.contains(up)) {
            throw XamPulseException.invalid(field + " must be one of " + String.join(", ", new java.util.TreeSet<>(allowed)) + ".");
        }
        return up;
    }

    private static String matching(JsonNode body, String field, Pattern p, String message) {
        String v = text(body, field, 64);
        if (v != null && !p.matcher(v).matches()) {
            throw XamPulseException.invalid(message);
        }
        return v;
    }

    private static Instant timestamp(JsonNode body, Instant now) {
        String v = text(body, "ts", 64);
        if (v == null) {
            return now.truncatedTo(ChronoUnit.MILLIS);
        }
        Instant ts;
        try {
            ts = OffsetDateTime.parse(v).toInstant();
        } catch (DateTimeParseException e) {
            throw XamPulseException.invalid("ts must be an ISO-8601 time with an offset, for example 2026-01-31T12:00:00Z.");
        }
        if (ts.isBefore(now.minus(MAX_AGE)) || ts.isAfter(now.plus(MAX_FUTURE))) {
            throw XamPulseException.invalid("ts must be within the last 7 days and at most 10 minutes ahead.");
        }
        return ts.truncatedTo(ChronoUnit.MILLIS);
    }

    private static List<String> resources(JsonNode body) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String field : List.of("resources", "hosts")) {
            JsonNode n = body.get(field);
            if (n == null || n.isNull()) {
                continue;
            }
            if (!n.isArray()) {
                throw XamPulseException.invalid(field + " must be an array of strings.");
            }
            if (n.size() > MAX_RESOURCES) {
                throw XamPulseException.invalid(field + " may list at most " + MAX_RESOURCES + " items.");
            }
            for (JsonNode item : n) {
                if (!item.isTextual()) {
                    throw XamPulseException.invalid(field + " must be an array of strings.");
                }
                String v = item.asText().trim();
                if (v.length() > MAX_RESOURCE) {
                    throw XamPulseException.invalid(field + " items must be at most " + MAX_RESOURCE + " characters.");
                }
                if (!v.isEmpty()) {
                    out.add(v);
                }
            }
        }
        return new ArrayList<>(out);
    }

    /** https only, with a host and no user info. The address is stored for people to open; the server never fetches it. */
    private static String url(JsonNode body) {
        String v = text(body, "url", MAX_URL);
        if (v == null) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(v);
        } catch (URISyntaxException e) {
            throw XamPulseException.invalid("url must be a valid https address.");
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getHost().isEmpty() || uri.getRawUserInfo() != null) {
            throw XamPulseException.invalid("url must be an https address with a host and no user name or password.");
        }
        return v;
    }
}

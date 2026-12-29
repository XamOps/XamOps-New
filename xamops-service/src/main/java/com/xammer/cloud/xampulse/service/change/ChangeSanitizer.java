package com.xammer.cloud.xampulse.service.change;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xammer.cloud.xampulse.service.agent.RedactionDefaults;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Deny-by-default cleaning of what a pipeline posts with a change. {@code detail} keeps objects, arrays and scalars to
 * depth 3 (strings up to 512 characters, arrays up to 20 items), drops every key whose name suggests a credential, and
 * runs every kept string through the redaction patterns the agent uses plus GitHub, Slack, private-key and change
 * token patterns. A result over 8 KB becomes {@code {"truncated":true}}.
 */
public final class ChangeSanitizer {

    static final int MAX_DEPTH = 3;
    static final int MAX_STRING = 512;
    static final int MAX_ARRAY = 20;
    static final int MAX_DETAIL_BYTES = 8192;
    static final String TRUNCATED = "{\"truncated\":true}";

    /** Key names that are dropped with their whole value. */
    private static final Pattern SECRET_KEY = Pattern.compile("(?i)(pass|secret|token|key|credential|auth|cookie|session|private|signature|env|value)");

    private record Rule(Pattern pattern, String replacement) {}

    private static final List<Rule> RULES = rules();

    private ChangeSanitizer() {}

    private static List<Rule> rules() {
        List<Rule> out = new ArrayList<>();
        // A PEM block first, so its base64 body is not left behind once the header is replaced.
        out.add(new Rule(Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----(?:[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----)?"), "[REDACTED_PRIVATE_KEY]"));
        for (var r : RedactionDefaults.RULES) {
            out.add(new Rule(Pattern.compile(r.pattern()), r.replacement()));
        }
        out.add(new Rule(Pattern.compile("gh[pousr]_[A-Za-z0-9]{20,}"), "[REDACTED_GITHUB_TOKEN]"));
        out.add(new Rule(Pattern.compile("xox[abpr]-[A-Za-z0-9-]{10,}"), "[REDACTED_SLACK_TOKEN]"));
        out.add(new Rule(Pattern.compile("xpc_[A-Za-z0-9_-]{8,}"), "[REDACTED_CHANGE_TOKEN]"));
        return List.copyOf(out);
    }

    /** Replaces credential-looking text (AWS keys, JWTs, bearer and GitHub/Slack/change tokens, password=..., PEM keys). */
    public static String scrub(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        String out = s;
        for (Rule r : RULES) {
            out = r.pattern().matcher(out).replaceAll(r.replacement());
        }
        return out;
    }

    /** The sanitized detail as JSON text, or "" when there is none or it is not a JSON object. */
    public static String sanitizeDetail(JsonNode detail) {
        if (detail == null || !detail.isObject()) {
            return "";
        }
        JsonNode clean = clean(detail, 1);
        String json = clean.toString();
        return json.getBytes(StandardCharsets.UTF_8).length > MAX_DETAIL_BYTES ? TRUNCATED : json;
    }

    private static JsonNode clean(JsonNode node, int depth) {
        JsonNodeFactory f = JsonNodeFactory.instance;
        if (node.isObject()) {
            ObjectNode out = f.objectNode();
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                if (SECRET_KEY.matcher(e.getKey()).find()) {
                    continue;
                }
                JsonNode v = child(e.getValue(), depth);
                if (v != null) {
                    out.set(clip(scrub(e.getKey())), v);
                }
            }
            return out;
        }
        ArrayNode out = f.arrayNode();
        for (JsonNode item : node) {
            if (out.size() >= MAX_ARRAY) {
                break;
            }
            JsonNode v = child(item, depth);
            if (v != null) {
                out.add(v);
            }
        }
        return out;
    }

    /** A value inside a container at {@code depth}: nested containers past {@link #MAX_DEPTH} are dropped (null). */
    private static JsonNode child(JsonNode v, int depth) {
        if (v.isContainerNode()) {
            return depth + 1 > MAX_DEPTH ? null : clean(v, depth + 1);
        }
        if (v.isTextual()) {
            return JsonNodeFactory.instance.textNode(clip(scrub(v.asText())));
        }
        if (v.isNumber() || v.isBoolean() || v.isNull()) {
            return v;
        }
        return null;
    }

    private static String clip(String s) {
        return s.length() > MAX_STRING ? s.substring(0, MAX_STRING) : s;
    }
}

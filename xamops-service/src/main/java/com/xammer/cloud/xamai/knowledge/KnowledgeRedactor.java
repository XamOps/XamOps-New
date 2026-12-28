package com.xammer.cloud.xamai.knowledge;

import java.util.regex.Pattern;

/**
 * Removes secrets from knowledge text, and clips it to its caps. Runs on the source document before it is sent to the
 * model, on the model's output, and on every human edit before it is saved.
 */
public final class KnowledgeRedactor {

    public static final String REDACTED = "[redacted]";
    public static final int TITLE_MAX = 200;
    public static final int CAUSE_MAX = 2_000;
    public static final int FIX_MAX = 4_000;
    public static final int NOTE_MAX = 500;
    public static final int DOCUMENT_MAX = 12_000;

    private static final Pattern PEM = Pattern.compile(
            "-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----");
    private static final Pattern URL_CREDENTIALS = Pattern.compile("://[^/\\s:@]+:[^/\\s@]+@");
    private static final Pattern JWT = Pattern.compile("eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+");
    private static final Pattern AWS_KEY_ID = Pattern.compile("(AKIA|ASIA)[A-Z0-9]{16}");
    private static final Pattern CHAT_TOKENS = Pattern.compile("(xox[abpr]-|ghp_|gho_|github_pat_)[A-Za-z0-9_-]{10,}");
    private static final Pattern BEARER = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{8,}");
    /** The key name and separator are kept; only the value goes. Matches aws_secret_access_key too. */
    private static final Pattern KEY_VALUE = Pattern.compile(
            "(?i)((?:password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|client[_-]?secret)[\"']?\\s*[:=]\\s*)\\S+");

    private static final Pattern SCRIPT_OR_STYLE = Pattern.compile("(?is)<(script|style)[^>]*>.*?</\\1\\s*>");
    private static final Pattern BREAK = Pattern.compile("(?i)<\\s*(br|/p|/div|/li|/tr|/h[1-6])\\s*/?>");
    private static final Pattern TAG = Pattern.compile("<[^>]*>");

    private KnowledgeRedactor() {}

    /** Replaces credentials and keys with {@value #REDACTED}. Null stays null. */
    public static String redact(String text) {
        if (text == null || text.isEmpty()) return text;
        String out = PEM.matcher(text).replaceAll(REDACTED);
        out = URL_CREDENTIALS.matcher(out).replaceAll("://" + REDACTED + "@");
        out = JWT.matcher(out).replaceAll(REDACTED);
        out = AWS_KEY_ID.matcher(out).replaceAll(REDACTED);
        out = CHAT_TOKENS.matcher(out).replaceAll(REDACTED);
        out = BEARER.matcher(out).replaceAll("$1" + REDACTED);
        out = KEY_VALUE.matcher(out).replaceAll("$1" + REDACTED);
        return out;
    }

    /** Trims and clips a field to its cap; blank becomes null. */
    public static String cap(String text, int max) {
        if (text == null) return null;
        String t = text.trim();
        return t.isEmpty() ? null : clip(t, max);
    }

    /** At most {@code max} characters; a clipped text ends with "…". */
    public static String clip(String text, int max) {
        if (text == null || text.length() <= max) return text;
        return text.substring(0, Math.max(0, max - 1)) + "…";
    }

    /** Plain text of an HTML fragment (ticket descriptions and replies are written in a rich-text editor). */
    public static String stripHtml(String html) {
        if (html == null) return null;
        String out = SCRIPT_OR_STYLE.matcher(html).replaceAll(" ");
        out = BREAK.matcher(out).replaceAll("\n");
        out = TAG.matcher(out).replaceAll(" ");
        out = out.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&");
        out = out.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll(" *\\n[\\s]*", "\n");
        return out.trim();
    }
}

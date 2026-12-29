package com.xammer.cloud.xampulse.service.alert.channel;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** What the Slack, Teams and Google Chat cards share: labels, colours, the headline, links and escaping. */
final class ChatCard {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private ChatCard() {
    }

    /** FIRED, RECOVERED (the rule recovered), ACKED, RESOLVED (a person resolved the incident) or TEST. */
    static String status(String kind) {
        if (kind == null) {
            return "FIRED";
        }
        return switch (kind) {
            case "RESOLVED" -> "RECOVERED";
            case "INCIDENT_RESOLVED" -> "RESOLVED";
            default -> kind;
        };
    }

    private static boolean recovered(Notification n) {
        return "RESOLVED".equals(n.kind()) || "INCIDENT_RESOLVED".equals(n.kind());
    }

    private static boolean severe(Notification n) {
        return "CRITICAL".equals(n.severity()) || "HIGH".equals(n.severity());
    }

    /** The state wins over the severity: green once recovered or resolved, grey once acknowledged. */
    static String colorHex(Notification n) {
        if (recovered(n)) {
            return "#12B76A";
        }
        if ("ACKED".equals(n.kind())) {
            return "#667085";
        }
        if (severe(n)) {
            return "#D92D20";
        }
        return "MEDIUM".equals(n.severity()) ? "#F79009" : "#667085";
    }

    /** The same mapping in Adaptive Card colour names. */
    static String teamsColor(Notification n) {
        if (recovered(n)) {
            return "good";
        }
        if ("ACKED".equals(n.kind())) {
            return "default";
        }
        if (severe(n)) {
            return "attention";
        }
        return "MEDIUM".equals(n.severity()) ? "warning" : "default";
    }

    /** Host first, so a glance at the notification says where: "web-prod-1 (i-…) — High CPU". */
    static String headline(Notification n) {
        String host = n.hostLabel();
        String title = n.title() == null ? "" : n.title();
        return host == null ? title : host + " \u2014 " + title;
    }

    static String when(Notification n) {
        return n.at() == null ? "" : WHEN.format(n.at());
    }

    static String timeLabel(String kind) {
        return kind == null || "FIRED".equals(kind) || "TEST".equals(kind) ? "Opened" : "Updated";
    }

    static String account(Notification n) {
        return n.accountId() == null ? "" : String.valueOf(n.accountId());
    }

    /** "XamPulse · incident #42", or "XamPulse" without an incident. */
    static String context(Notification n) {
        return n.incidentId() == null ? "XamPulse" : "XamPulse \u00b7 incident #" + n.incidentId();
    }

    /**
     * Chat buttons need an absolute URL: the frontend base plus a relative deep link, an absolute https deep link as it is,
     * or null (no button).
     */
    static String absoluteLink(String frontendUrl, String deepLink) {
        if (deepLink == null || deepLink.isBlank()) {
            return null;
        }
        if (deepLink.startsWith("/")) {
            if (frontendUrl == null || frontendUrl.isBlank()) {
                return null;
            }
            String base = frontendUrl.trim();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            return base + deepLink;
        }
        return deepLink.regionMatches(true, 0, "https://", 0, 8) ? deepLink : null;
    }

    static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, Math.max(0, max - 1)) + "\u2026";
    }

    /** Slack mrkdwn and Google Chat text read &lt; &gt; &amp; as markup (mentions, links). */
    static String slackEscape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Google Chat card widgets read a small HTML subset. */
    static String htmlEscape(String s) {
        return s == null ? "" : slackEscape(s).replace("\"", "&quot;");
    }

    /**
     * Teams Adaptive Card markdown. TextBlock reads only a CommonMark subset: **bold**, _italic_, "- " bullets,
     * "1. " numbered lists and [title](url) links
     * (https://learn.microsoft.com/en-us/adaptive-cards/authoring-cards/text-features). Only what starts one of those gets
     * a backslash: [ ] * _ and the backslash itself anywhere, and a list marker at the start of a line. Everything else
     * (parentheses in "web-prod-1 (i-0abc)", #, >, ~, backticks) is plain text there and stays as it is.
     */
    static String markdownEscape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length() + 16);
        boolean lineStart = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ("\\*_[]".indexOf(c) >= 0) {
                b.append('\\');
            } else if (lineStart && c == '-' && i + 1 < s.length() && s.charAt(i + 1) == ' ') {
                b.append('\\');
            } else if (lineStart && Character.isDigit(c)) {
                int j = i;
                while (j < s.length() && Character.isDigit(s.charAt(j))) {
                    j++;
                }
                if (j + 1 < s.length() && s.charAt(j) == '.' && s.charAt(j + 1) == ' ') {
                    b.append(s, i, j).append("\\.");
                    i = j;
                    lineStart = false;
                    continue;
                }
            }
            b.append(c);
            lineStart = c == '\n' || c == '\r' || (lineStart && c == ' ');
        }
        return b.toString();
    }
    /**
     * The "Recent change: ..." line the router attached to a FIRED alert (see RecentChangeLookup); null when there is
     * none. Each channel escapes it for its own format.
     */
    static String recentChangeLine(Notification n) {
        return n.recentChange() == null || n.recentChange().isBlank() ? null : n.recentChange();
    }
}

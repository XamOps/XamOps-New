package com.xammer.cloud.xampulse.service.alert.channel;

import com.xammer.cloud.xampulse.exception.XamPulseException;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Which URLs each chat platform accepts. Checked only when a user supplies a new URL; stored channels keep sending
 * as before. The SSRF guard runs separately and always.
 */
public final class ChannelUrlRules {

    static final String SLACK_MESSAGE = "A Slack channel needs an incoming webhook URL from hooks.slack.com.";
    static final String TEAMS_RETIRED = "Office 365 connectors were retired in May 2026; create a Workflows webhook";
    static final String TEAMS_MESSAGE = "A Teams channel needs a Workflows webhook URL (channel > Workflows > Send webhook alerts to a channel).";
    static final String TEAMS_CHECK = "Check this URL: Power Automate moved workflow URLs to *.environment.api.powerplatform.com. "
            + "If messages do not arrive, copy the current URL from the workflow's trigger.";
    static final String TEAMS_NO_LONGER_DELIVERS = "This Teams channel uses a retired Office 365 connector URL and no longer delivers. "
            + "Create a Workflows webhook and add it as a new Teams channel.";
    static final String GOOGLE_MESSAGE = "A Google Chat channel needs the space's webhook URL: "
            + "https://chat.googleapis.com/v1/spaces/\u2026/messages?key=\u2026&token=\u2026";

    private static final List<String> TEAMS_CURRENT = List.of(".environment.api.powerplatform.com", ".api.gov.powerplatform.microsoft.us",
            ".api.high.powerplatform.microsoft.us", ".api.appsplatform.us", ".api.powerplatform.partner.microsoftonline.cn");
    private static final List<String> TEAMS_CHECK_HOSTS = List.of(".api.powerplatform.com", ".logic.azure.com", ".logic.azure.us", ".logic.azure.cn");
    private static final Pattern GOOGLE_PATH = Pattern.compile("^/v1/spaces/[^/]+/messages$");

    private ChannelUrlRules() {
    }

    /** Throws a 400 with a message the user can act on when the URL is not the platform's webhook. No-op for WEBHOOK and EMAIL. */
    public static void requireAllowed(String kind, URI uri) {
        String host = host(uri);
        switch (kind == null ? "" : kind) {
            case "SLACK" -> {
                if (!host.equals("hooks.slack.com") && !host.equals("hooks.slack-gov.com")) {
                    throw XamPulseException.invalid(SLACK_MESSAGE);
                }
            }
            case "TEAMS" -> {
                if (retiredTeams(host)) {
                    throw XamPulseException.invalid(TEAMS_RETIRED);
                }
                if (!endsWithAny(host, TEAMS_CURRENT) && !endsWithAny(host, TEAMS_CHECK_HOSTS)) {
                    throw XamPulseException.invalid(TEAMS_MESSAGE);
                }
            }
            case "GOOGLE_CHAT" -> {
                if (!host.equals("chat.googleapis.com") || uri.getRawPath() == null || !GOOGLE_PATH.matcher(uri.getRawPath()).matches()
                        || !hasParam(uri.getRawQuery(), "key") || !hasParam(uri.getRawQuery(), "token")) {
                    throw XamPulseException.invalid(GOOGLE_MESSAGE);
                }
            }
            default -> {
                // WEBHOOK and EMAIL: no vendor rule
            }
        }
    }

    /** A warning for a stored channel's list entry, or null. Never throws. */
    public static String notice(String kind, String url) {
        if (!"TEAMS".equals(kind) || url == null) {
            return null;
        }
        String host;
        try {
            host = host(URI.create(url.trim()));
        } catch (RuntimeException e) {
            return null;
        }
        if (retiredTeams(host)) {
            return TEAMS_NO_LONGER_DELIVERS;
        }
        if (!endsWithAny(host, TEAMS_CURRENT) && endsWithAny(host, TEAMS_CHECK_HOSTS)) {
            return TEAMS_CHECK;
        }
        return null;
    }

    private static boolean retiredTeams(String host) {
        return host.equals("outlook.office.com") || host.equals("webhook.office.com") || host.endsWith(".webhook.office.com");
    }

    private static boolean endsWithAny(String host, List<String> suffixes) {
        return suffixes.stream().anyMatch(host::endsWith);
    }

    private static String host(URI uri) {
        return uri == null || uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
    }

    private static boolean hasParam(String rawQuery, String name) {
        if (rawQuery == null) {
            return false;
        }
        for (String part : rawQuery.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(name) && !part.substring(eq + 1).isBlank()) {
                return true;
            }
        }
        return false;
    }
}

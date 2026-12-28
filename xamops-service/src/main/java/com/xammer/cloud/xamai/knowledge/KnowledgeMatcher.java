package com.xammer.cloud.xamai.knowledge;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.Ticket;
import com.xammer.cloud.xampulse.domain.XpIncident;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * "Same problem" matching: pure, rule-based and explainable. Candidates are approved entries of the same customer and
 * the same source type, chosen by the caller; this class only compares signatures and says why each matched.
 */
public final class KnowledgeMatcher {

    public static final int MAX_MATCHES = 3;
    static final double TICKET_TIER1_JACCARD = 0.5;
    static final double TICKET_TIER2_JACCARD = 0.6;

    private static final Pattern INSTANCE_ID = Pattern.compile("\\bi-[0-9a-f]+\\b");
    private static final Pattern HEX_RUN = Pattern.compile("\\b[0-9a-f]{8,}\\b");
    private static final Pattern DIGITS = Pattern.compile("\\d+");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern WORD = Pattern.compile("[a-z]{3,}");
    private static final Set<String> STOP_WORDS = Set.of("the", "and", "for", "with", "from", "this", "that", "are",
            "was", "were", "not", "has", "have", "our", "your", "you", "can", "please", "into", "after", "when", "but");

    private KnowledgeMatcher() {}

    /** Looks up a host's display name; returns null when it has none. */
    @FunctionalInterface
    public interface HostNamer {
        String nameOf(Long accountId, String hostId);

        HostNamer NONE = (a, h) -> null;
    }

    /** What an incident looks like for matching: its alerts, hosts, resources and normalised title. */
    public record IncidentSignature(Set<String> alertKeys, Set<String> hosts, Set<String> resourceKeys, String titleNorm) {}

    /** What a ticket looks like for matching. */
    public record TicketSignature(String category, String service, String titleNorm) {}

    /**
     * One earlier entry that matches, with the reason.
     *
     * @param occurredAt when the earlier source was resolved / closed
     * @param where      host names or ids (incidents); the service, or "ticket #id" (tickets)
     * @param matchedOn  the shared keys, e.g. {@code ["alert:pre:cpu_high","host:i-0abc"]}
     */
    public record Match(Long entryId, String sourceType, Long sourceId, String category, Instant occurredAt, String where,
                        String title, String cause, String fix, Integer minutesToResolve, String why,
                        List<String> matchedOn) {}

    /** The fields of summary_json the signature needs (IncidentService.Summary is package-private). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record SummaryView(List<Long> ruleIds, List<String> instanceIds, List<String> conditionKeys, List<String> resourceKeys) {}

    // ─── Signatures ───────────────────────────────────────────────

    public static IncidentSignature incidentSignature(XpIncident incident, ObjectMapper mapper) {
        SummaryView s = null;
        try {
            if (incident.getSummaryJson() != null && !incident.getSummaryJson().isBlank()) {
                s = mapper.readValue(incident.getSummaryJson(), SummaryView.class);
            }
        } catch (Exception e) {
            s = null;
        }
        Set<String> alerts = new LinkedHashSet<>();
        Set<String> hosts = new LinkedHashSet<>();
        Set<String> resources = new LinkedHashSet<>();
        if (s != null) {
            if (s.ruleIds() != null) s.ruleIds().stream().filter(Objects::nonNull).forEach(r -> alerts.add("rule:" + r));
            if (s.conditionKeys() != null) s.conditionKeys().stream().filter(KnowledgeMatcher::present).forEach(k -> alerts.add("pre:" + k.trim()));
            if (s.instanceIds() != null) s.instanceIds().stream().filter(KnowledgeMatcher::present).forEach(h -> hosts.add(h.trim()));
            if (s.resourceKeys() != null) s.resourceKeys().stream().filter(KnowledgeMatcher::present).forEach(k -> resources.add(k.trim()));
        }
        return new IncidentSignature(alerts, hosts, resources, normaliseTitle(incident.getTitle()));
    }

    public static IncidentSignature incidentSignature(KnowledgeEntry e) {
        return new IncidentSignature(split(e.getAlertKeys()), split(e.getHosts()), split(e.getResourceKeys()), e.getTitleNorm());
    }

    public static TicketSignature ticketSignature(Ticket ticket) {
        return new TicketSignature(blankToNull(ticket.getCategory()), blankToNull(ticket.getService()),
                normaliseTitle(ticket.getSubject()));
    }

    public static TicketSignature ticketSignature(KnowledgeEntry e) {
        return new TicketSignature(blankToNull(e.getCategory()), blankToNull(e.getService()), e.getTitleNorm());
    }

    /**
     * Lower case, with instance ids, hex runs of 8 or more and digit runs replaced by "#", and whitespace collapsed,
     * so "CPU above 91% on i-0abc" and "CPU above 95% on i-0def" compare equal.
     */
    public static String normaliseTitle(String title) {
        if (title == null) return null;
        String t = title.toLowerCase(Locale.ROOT);
        t = INSTANCE_ID.matcher(t).replaceAll("#");
        t = HEX_RUN.matcher(t).replaceAll("#");
        t = DIGITS.matcher(t).replaceAll("#");
        t = SPACES.matcher(t).replaceAll(" ").trim();
        if (t.isEmpty()) return null;
        return t.length() <= 300 ? t : t.substring(0, 300);
    }

    /** Lower-case words of three or more letters, minus common stop words. */
    public static Set<String> tokens(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) return out;
        var m = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            if (!STOP_WORDS.contains(m.group())) out.add(m.group());
        }
        return out;
    }

    public static String join(Set<String> values) {
        return values == null || values.isEmpty() ? null : String.join(",", values);
    }

    // ─── Matching ─────────────────────────────────────────────────

    private record Ranked(int tier, Match match) {}

    /**
     * Incident tiers: 1 = shares an alert and a host or resource; 2 = shares an alert; 3 = same normalised title on the
     * same account. Ticket entries among the candidates and the source's own entry are ignored.
     */
    public static List<Match> matchIncident(Long sourceIncidentId, Long sourceAccountId, IncidentSignature source,
                                            List<KnowledgeEntry> candidates, HostNamer namer) {
        HostNamer names = namer == null ? HostNamer.NONE : namer;
        List<Ranked> ranked = new ArrayList<>();
        for (KnowledgeEntry e : candidates) {
            if (!KnowledgeEntry.SourceType.INCIDENT.name().equals(e.getSourceType())) continue;
            if (Objects.equals(e.getSourceId(), sourceIncidentId)) continue;
            IncidentSignature other = incidentSignature(e);
            String alert = firstShared(source.alertKeys(), other.alertKeys());
            String host = firstShared(source.hosts(), other.hosts());
            String resource = firstShared(source.resourceKeys(), other.resourceKeys());
            if (alert != null && host != null) {
                ranked.add(new Ranked(1, incidentMatch(e, names, "Same alert (" + alert + ") on the same host ("
                        + hostLabel(e.getCloudAccountId(), host, names) + ")", List.of("alert:" + alert, "host:" + host))));
            } else if (alert != null && resource != null) {
                ranked.add(new Ranked(1, incidentMatch(e, names, "Same alert (" + alert + ") on the same resource ("
                        + resource + ")", List.of("alert:" + alert, "resource:" + resource))));
            } else if (alert != null) {
                ranked.add(new Ranked(2, incidentMatch(e, names, "Same alert (" + alert + ") on another host",
                        List.of("alert:" + alert))));
            } else if (source.titleNorm() != null && source.titleNorm().equals(other.titleNorm())
                    && sourceAccountId != null && sourceAccountId.equals(e.getCloudAccountId())) {
                ranked.add(new Ranked(3, incidentMatch(e, names, "Same incident title on this account",
                        List.of("title:" + source.titleNorm()))));
            }
        }
        return top(ranked);
    }

    /**
     * Ticket tiers: 1 = same category and service with at least half the subject words in common; 2 = same category
     * with at least 60% in common. Incident entries among the candidates and the source's own entry are ignored.
     */
    public static List<Match> matchTicket(Long sourceTicketId, TicketSignature source, List<KnowledgeEntry> candidates) {
        List<Ranked> ranked = new ArrayList<>();
        Set<String> words = tokens(source.titleNorm());
        for (KnowledgeEntry e : candidates) {
            if (!KnowledgeEntry.SourceType.TICKET.name().equals(e.getSourceType())) continue;
            if (Objects.equals(e.getSourceId(), sourceTicketId)) continue;
            TicketSignature other = ticketSignature(e);
            if (source.category() == null || !source.category().equalsIgnoreCase(other.category())) continue;
            double j = jaccard(words, tokens(other.titleNorm()));
            int pct = (int) Math.round(j * 100);
            boolean sameService = source.service() != null && source.service().equalsIgnoreCase(other.service());
            if (sameService && j >= TICKET_TIER1_JACCARD) {
                ranked.add(new Ranked(1, ticketMatch(e, "Same category (" + other.category() + ") and service ("
                        + other.service() + "); " + pct + "% of subject words in common",
                        List.of("category:" + other.category(), "service:" + other.service(), "subject:" + pct + "%"))));
            } else if (j >= TICKET_TIER2_JACCARD) {
                ranked.add(new Ranked(2, ticketMatch(e, "Same category (" + other.category() + "); " + pct
                        + "% of subject words in common", List.of("category:" + other.category(), "subject:" + pct + "%"))));
            }
        }
        return top(ranked);
    }

    static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        Set<String> inter = new LinkedHashSet<>(a);
        inter.retainAll(b);
        Set<String> union = new LinkedHashSet<>(a);
        union.addAll(b);
        return (double) inter.size() / union.size();
    }

    /** Display location of an incident entry: host names where known, else ids. */
    public static String incidentWhere(KnowledgeEntry e, HostNamer namer) {
        HostNamer names = namer == null ? HostNamer.NONE : namer;
        Set<String> hosts = split(e.getHosts());
        if (hosts.isEmpty()) return null;
        return hosts.stream().map(h -> {
            String n = safeName(names, e.getCloudAccountId(), h);
            return n == null ? h : n;
        }).collect(Collectors.joining(", "));
    }

    /** Display location of a ticket entry: its service, or "ticket #id". */
    public static String ticketWhere(KnowledgeEntry e) {
        return e.getService() != null && !e.getService().isBlank() ? e.getService() : "ticket #" + e.getSourceId();
    }

    private static Match incidentMatch(KnowledgeEntry e, HostNamer names, String why, List<String> on) {
        return new Match(e.getId(), e.getSourceType(), e.getSourceId(), e.getCategory(), e.getResolvedAt(),
                incidentWhere(e, names), e.getTitle(), e.getCause(), e.getFix(), e.getMinutesToResolve(), why, on);
    }

    private static Match ticketMatch(KnowledgeEntry e, String why, List<String> on) {
        return new Match(e.getId(), e.getSourceType(), e.getSourceId(), e.getCategory(), e.getResolvedAt(),
                ticketWhere(e), e.getTitle(), e.getCause(), e.getFix(), e.getMinutesToResolve(), why, on);
    }

    private static List<Match> top(List<Ranked> ranked) {
        return ranked.stream()
                .sorted(Comparator.comparingInt(Ranked::tier)
                        .thenComparing(r -> r.match().occurredAt(), Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(MAX_MATCHES)
                .map(Ranked::match)
                .toList();
    }

    private static String hostLabel(Long accountId, String host, HostNamer names) {
        String n = safeName(names, accountId, host);
        return n == null ? host : n;
    }

    private static String safeName(HostNamer names, Long accountId, String host) {
        try {
            String n = names.nameOf(accountId, host);
            return n == null || n.isBlank() ? null : n;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String firstShared(Set<String> mine, Set<String> theirs) {
        for (String s : mine) {
            if (theirs.contains(s)) return s;
        }
        return null;
    }

    static Set<String> split(String joined) {
        if (joined == null || joined.isBlank()) return new LinkedHashSet<>();
        return Arrays.stream(joined.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static boolean present(String s) {
        return s != null && !s.isBlank();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}

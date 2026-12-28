package com.xammer.cloud.xamai.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xamai.sre.XamaiInvestigation;
import com.xammer.cloud.xamai.sre.XamaiInvestigationRepository;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpIncidentEvent;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.HostNames;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * XamPulse incidents as knowledge sources: the document XamAI drafts from, the noise skip rule, and "seen before"
 * matching.
 *
 * <p>Isolation: a document is built only from the incident row, its own events and its own investigation. Its client
 * is the client of the incident's stored account. Matches come only from that client's approved entries.
 */
@Component("xamaiIncidentKnowledgeSource")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class IncidentKnowledgeSource {

    static final int MAX_EVENTS = 40;
    static final int MAX_EVENT_CHARS = 300;
    static final int MAX_REPORT_CHARS = 3_000;
    static final String RESOLVED = "RESOLVED";

    private final XpIncidentRepository incidents;
    private final XpIncidentEventRepository events;
    private final XamaiInvestigationRepository investigations;
    private final CloudAccountRepository accounts;
    private final KnowledgeEntryRepository entries;
    private final ObjectMapper mapper;
    private final int skipAutoResolvedUnderMinutes;

    /** Optional: the hosts' Name tags, for display; absent, ids are shown. */
    private HostNames hostNames;

    public IncidentKnowledgeSource(XpIncidentRepository incidents, XpIncidentEventRepository events,
                                   XamaiInvestigationRepository investigations, CloudAccountRepository accounts,
                                   KnowledgeEntryRepository entries, @Qualifier("objectMapper") ObjectMapper mapper,
                                   @Value("${xamai.knowledge.skip-auto-resolved-under-minutes:30}") int skipAutoResolvedUnderMinutes) {
        this.incidents = incidents;
        this.events = events;
        this.investigations = investigations;
        this.accounts = accounts;
        this.entries = entries;
        this.mapper = mapper;
        this.skipAutoResolvedUnderMinutes = skipAutoResolvedUnderMinutes;
    }

    @Autowired(required = false)
    public void setHostNames(HostNames hostNames) {
        this.hostNames = hostNames;
    }

    /** The incident row, for callers that have already authorised the viewer. */
    public Optional<XpIncident> incident(Long incidentId) {
        return incidents.findById(incidentId);
    }

    /** Ids of one account's incidents resolved since {@code since}, oldest resolve first, at most {@code limit}. */
    public List<Long> candidates(Long accountId, Instant since, int limit) {
        return incidents.findByCloudAccountIdAndStateAndResolvedAtGreaterThanEqual(accountId, RESOLVED, since,
                        PageRequest.of(0, limit, Sort.by(Sort.Direction.ASC, "resolvedAt")))
                .stream().map(XpIncident::getId).toList();
    }

    /**
     * The document for one resolved incident.
     *
     * @param expectedAccountId the account stored on the knowledge entry, or null before the entry exists. An incident
     *                          on any other account is refused (empty).
     * @return empty when the incident does not exist, is not resolved, belongs to another account, or its account has
     *         no customer (an entry needs a client)
     */
    public Optional<KnowledgeSourceDocument> document(Long incidentId, Long expectedAccountId) {
        XpIncident incident = incidents.findById(incidentId).orElse(null);
        if (incident == null || incident.getCloudAccountId() == null || !RESOLVED.equals(incident.getState())) {
            return Optional.empty();
        }
        if (expectedAccountId != null && !expectedAccountId.equals(incident.getCloudAccountId())) {
            return Optional.empty();
        }
        Long clientId = clientOf(incident.getCloudAccountId());
        if (clientId == null) {
            return Optional.empty();
        }
        List<XpIncidentEvent> timeline = events.findByIncidentIdOrderByTsAsc(incident.getId());
        XamaiInvestigation inv = investigations.findByIncidentId(incident.getId())
                .filter(i -> incident.getCloudAccountId().equals(i.getCloudAccountId()))
                .orElse(null);
        KnowledgeMatcher.IncidentSignature sig = KnowledgeMatcher.incidentSignature(incident, mapper);
        Integer minutes = KnowledgeSourceDocument.minutesBetween(incident.getOpenedAt(), incident.getResolvedAt());
        String text = KnowledgeRedactor.clip(KnowledgeRedactor.redact(render(incident, sig, minutes, timeline, inv)),
                KnowledgeRedactor.DOCUMENT_MAX);
        return Optional.of(new KnowledgeSourceDocument(KnowledgeEntry.SourceType.INCIDENT.name(), incident.getId(),
                clientId, incident.getCloudAccountId(), KnowledgeRedactor.clip(KnowledgeRedactor.redact(incident.getTitle()), 300),
                KnowledgeMatcher.join(sig.alertKeys()), KnowledgeMatcher.join(sig.hosts()),
                KnowledgeMatcher.join(sig.resourceKeys()), sig.titleNorm(), null, null, incident.getOpenedAt(),
                incident.getResolvedAt(), minutes, text, skipReason(minutes, timeline, inv)));
    }

    /**
     * Noise: auto-resolved within the threshold, with no finished investigation and no comment. Such blips cleared by
     * themselves and carry no human input. Manual resolves are always drafted.
     */
    String skipReason(Integer minutes, List<XpIncidentEvent> timeline, XamaiInvestigation inv) {
        XpIncidentEvent lastResolve = null;
        boolean commented = false;
        for (XpIncidentEvent e : timeline) {
            if ("RESOLVE".equals(e.getKind())) lastResolve = e;
            if ("COMMENT".equals(e.getKind())) commented = true;
        }
        boolean auto = lastResolve != null && eventText(lastResolve.getPayloadJson()).startsWith("Auto-resolved");
        boolean investigated = inv != null && XamaiInvestigation.Status.DONE.name().equals(inv.getStatus());
        if (auto && minutes != null && minutes <= skipAutoResolvedUnderMinutes && !investigated && !commented) {
            return "Skipped: auto-resolved after " + minutes + " min with no investigation or comments.";
        }
        return null;
    }

    /** Approved earlier fixes on the incident's own account only (the get_seen_before tool). */
    public List<KnowledgeMatcher.Match> seenBeforeForAccount(XpIncident incident) {
        Long accountId = incident.getCloudAccountId();
        return matches(incident,
                batch -> batch.stream().filter(e -> Objects.equals(accountId, e.getCloudAccountId())).toList());
    }

    /** The customer of the incident's stored account; empty when it has none. */
    public Optional<Long> clientIdOf(XpIncident incident) {
        return Optional.ofNullable(clientOf(incident.getCloudAccountId()));
    }

    /**
     * Approved earlier fixes from the incident's customer.
     *
     * @param visible narrows the candidates (already of the incident's customer) to those the viewer may read
     */
    public List<KnowledgeMatcher.Match> matches(XpIncident incident, UnaryOperator<List<KnowledgeEntry>> visible) {
        Long clientId = clientOf(incident.getCloudAccountId());
        if (clientId == null) return List.of();
        List<KnowledgeEntry> candidates = entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(
                        clientId, KnowledgeEntry.SourceType.INCIDENT.name(), KnowledgeEntry.Status.APPROVED.name())
                .stream()
                .filter(e -> clientId.equals(e.getClientId()))
                .toList();
        return KnowledgeMatcher.matchIncident(incident.getId(), incident.getCloudAccountId(),
                KnowledgeMatcher.incidentSignature(incident, mapper), visible.apply(candidates), namer());
    }

    /** Host display names, or none when XamPulse runs without them. */
    public KnowledgeMatcher.HostNamer namer() {
        HostNames names = hostNames;
        return names == null ? KnowledgeMatcher.HostNamer.NONE : names::nameOf;
    }

    // ─── Internals ────────────────────────────────────────────────

    private Long clientOf(Long accountId) {
        if (accountId == null) return null;
        return accounts.findById(accountId)
                .map(CloudAccount::getClient)
                .map(c -> c.getId())
                .orElse(null);
    }

    private String render(XpIncident i, KnowledgeMatcher.IncidentSignature sig, Integer minutes,
                          List<XpIncidentEvent> timeline, XamaiInvestigation inv) {
        KnowledgeMatcher.HostNamer names = namer();
        StringBuilder b = new StringBuilder();
        b.append("Source: XamPulse incident ").append(i.getId()).append('\n');
        b.append("Title: ").append(nz(i.getTitle())).append('\n');
        b.append("Severity: ").append(nz(i.getSeverity())).append('\n');
        b.append("Origin: ").append(nz(i.getOrigin())).append('\n');
        b.append("Opened: ").append(i.getOpenedAt()).append('\n');
        b.append("Resolved: ").append(i.getResolvedAt());
        if (minutes != null) b.append(" (after ").append(minutes).append(" min)");
        b.append('\n');
        if (!sig.hosts().isEmpty()) {
            b.append("Hosts: ");
            boolean first = true;
            for (String h : sig.hosts()) {
                String n = null;
                try {
                    n = names.nameOf(i.getCloudAccountId(), h);
                } catch (RuntimeException ignored) {
                    // a name is display only
                }
                b.append(first ? "" : ", ").append(n == null || n.isBlank() ? h : n + " (" + h + ")");
                first = false;
            }
            b.append('\n');
        }
        if (!sig.alertKeys().isEmpty()) b.append("Alerts: ").append(String.join(", ", sig.alertKeys())).append('\n');
        if (!sig.resourceKeys().isEmpty()) b.append("Resources: ").append(String.join(", ", sig.resourceKeys())).append('\n');
        b.append("Timeline (oldest first):\n");
        List<XpIncidentEvent> last = timeline.size() > MAX_EVENTS ? timeline.subList(timeline.size() - MAX_EVENTS, timeline.size()) : timeline;
        for (XpIncidentEvent e : last) {
            b.append("- ").append(e.getTs()).append(' ').append(nz(e.getKind())).append(": ")
                    .append(KnowledgeRedactor.clip(eventText(e.getPayloadJson()), MAX_EVENT_CHARS)).append('\n');
        }
        if (inv != null && (inv.getProbableCause() != null || inv.getReport() != null)) {
            b.append("XamAI investigation (").append(nz(inv.getStatus())).append("):\n");
            if (inv.getProbableCause() != null) b.append("Probable cause: ").append(inv.getProbableCause()).append('\n');
            if (inv.getReport() != null) {
                b.append("Report:\n").append(KnowledgeRedactor.clip(inv.getReport(), MAX_REPORT_CHARS)).append('\n');
            }
        }
        return b.toString();
    }

    private String eventText(String payloadJson) {
        if (payloadJson == null) return "";
        String trimmed = payloadJson.trim();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("\"")) return trimmed;
        try {
            var node = mapper.readTree(trimmed);
            if (node.isTextual()) return node.asText();
            if (node.has("text")) return node.path("text").asText();
            return trimmed;
        } catch (Exception e) {
            return trimmed;
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}

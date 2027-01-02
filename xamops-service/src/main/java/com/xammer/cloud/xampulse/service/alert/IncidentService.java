package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpIncidentEvent;
import com.xammer.cloud.xampulse.dto.XpIncidentAction;
import com.xammer.cloud.xampulse.dto.XpPage;
import com.xammer.cloud.xampulse.dto.XpTimelineEntry;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Incident lifecycle: OPEN -> ACKED / SNOOZED -> RESOLVED. Reads and writes are scoped to accounts the caller can use. */
@Service("xpIncidentService")
public class IncidentService {

    static final Set<String> OPEN_STATES = Set.of("OPEN", "ACKED", "SNOOZED");
    static final Duration MAX_SNOOZE = Duration.ofDays(7);
    static final int PAGE_SIZE = 10;
    static final String ORIGIN_SECURITY = "SECURITY";
    /** Incident origins a list can filter on. */
    static final Set<String> ORIGINS = Set.of("RULE", "PREDEFINED", ORIGIN_SECURITY);
    /** A security finding joins an open SECURITY incident only if that incident had activity this recently. */
    static final Duration SECURITY_JOIN_WINDOW = Duration.ofMinutes(60);
    static final int TITLE_MAX = 300;
    private final XpIncidentRepository incidents;
    private final XpIncidentEventRepository events;
    private final XamPulseAccessGuard guard;
    private final ObjectMapper mapper;
    /** Optional: groups firings on hosts of one tier; without it incidents group by instance and rule only. */
    private com.xammer.cloud.xampulse.service.insight.TopologyService topology;
    /** Optional: tells listeners (XamAI's SRE investigations) that an incident opened. */
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    public IncidentService(XpIncidentRepository incidents, XpIncidentEventRepository events,
                           XamPulseAccessGuard guard, ObjectMapper objectMapper) {
        this.incidents = incidents;
        this.events = events;
        this.guard = guard;
        this.mapper = objectMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEventPublisher(org.springframework.context.ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    private void publishOpened(XpIncident i) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new com.xammer.cloud.xampulse.event.XpIncidentOpenedEvent(i.getCloudAccountId(), i.getId()));
        }
    }

    /** Tells listeners (chat channels) that a person acknowledged or resolved the incident. */
    private void publishStateChanged(XpIncident i, String change, String actor) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new com.xammer.cloud.xampulse.event.XpIncidentStateChangedEvent(
                    i.getCloudAccountId(), i.getId(), change, actor));
        }
    }

    /** A same-host firing joins that host's open predefined incident only if it had activity this recently. */
    private Duration sameHostJoinWindow = IncidentCorrelator.SAME_INSTANCE_WINDOW;

    public void setSameHostJoinWindow(Duration window) {
        this.sameHostJoinWindow = IncidentCorrelator.positiveOr(window, IncidentCorrelator.SAME_INSTANCE_WINDOW);
    }

    @org.springframework.beans.factory.annotation.Value("${xampulse.incidents.same-host-join-window:60m}")
    void sameHostJoinWindowProperty(String window) {
        setSameHostJoinWindow(IncidentCorrelator.duration(window, IncidentCorrelator.SAME_INSTANCE_WINDOW));
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTopology(com.xammer.cloud.xampulse.service.insight.TopologyService topology) {
        this.topology = topology;
    }

    @Transactional(readOnly = true)
    public XpPage<com.xammer.cloud.xampulse.dto.XpIncident> list(ClientUserDetails user, List<Long> accountIds,
                                                                  String state, int page, int size) {
        return list(user, accountIds, state, null, null, page, size);
    }

    @Transactional(readOnly = true)
    public XpPage<com.xammer.cloud.xampulse.dto.XpIncident> list(ClientUserDetails user, List<Long> accountIds,
                                                                  String state, Instant from, Instant to,
                                                                  int page, int size) {
        List<Long> ids = guard.requireAll(user, accountIds);
        if ((from == null) != (to == null) || (from != null && !to.isAfter(from))) {
            throw XamPulseException.invalid("Choose a valid incident time range.");
        }
        // One state or a comma-separated list ("OPEN,ACKED,SNOOZED"); empty means every state.
        LinkedHashSet<String> wanted = new LinkedHashSet<>();
        if (state != null) {
            for (String part : state.split(",")) {
                String s = part.trim().toUpperCase(Locale.ROOT);
                if (s.isEmpty()) continue;
                if (!Set.of("OPEN", "ACKED", "SNOOZED", "RESOLVED").contains(s)) {
                    throw XamPulseException.invalid("Unknown state.");
                }
                wanted.add(s);
            }
        }
        List<String> states = List.copyOf(wanted);
        PageRequest pr = PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size <= 0 ? PAGE_SIZE : size, PAGE_SIZE)),
                Sort.by(Sort.Direction.DESC, "openedAt").and(Sort.by(Sort.Direction.DESC, "id")));
        org.springframework.data.domain.Page<XpIncident> res;
        if (from == null && states.isEmpty()) {
            res = incidents.findByCloudAccountIdIn(ids, pr);
        } else if (from == null) {
            res = incidents.findByCloudAccountIdInAndStateIn(ids, states, pr);
        } else if (states.isEmpty()) {
            res = incidents.findByCloudAccountIdInAndOpenedAtGreaterThanEqualAndOpenedAtLessThan(ids, from, to, pr);
        } else {
            res = incidents.findByCloudAccountIdInAndStateInAndOpenedAtGreaterThanEqualAndOpenedAtLessThan(
                    ids, states, from, to, pr);
        }
        return new XpPage<>(res.getContent().stream().map(i -> toDto(i, false)).toList(), res.getNumber(), res.getSize(), res.getTotalElements());
    }

    /**
     * As {@link #list(ClientUserDetails, List, String, int, int)}, only incidents of one origin (RULE, PREDEFINED or
     * SECURITY, any case). A null or blank origin is the unfiltered list.
     */
    @Transactional(readOnly = true)
    public XpPage<com.xammer.cloud.xampulse.dto.XpIncident> list(ClientUserDetails user, List<Long> accountIds,
                                                                  String state, String origin, int page, int size) {
        if (origin == null || origin.isBlank()) {
            return list(user, accountIds, state, page, size);
        }
        List<Long> ids = guard.requireAll(user, accountIds);
        String wantedOrigin = origin.trim().toUpperCase(Locale.ROOT);
        if (!ORIGINS.contains(wantedOrigin)) {
            throw XamPulseException.invalid("Unknown incident type.");
        }
        LinkedHashSet<String> wanted = new LinkedHashSet<>();
        if (state != null) {
            for (String part : state.split(",")) {
                String st = part.trim().toUpperCase(Locale.ROOT);
                if (st.isEmpty()) continue;
                if (!Set.of("OPEN", "ACKED", "SNOOZED", "RESOLVED").contains(st)) {
                    throw XamPulseException.invalid("Unknown state.");
                }
                wanted.add(st);
            }
        }
        List<String> states = List.copyOf(wanted);
        PageRequest pr = PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size <= 0 ? PAGE_SIZE : size, PAGE_SIZE)),
                Sort.by(Sort.Direction.DESC, "openedAt").and(Sort.by(Sort.Direction.DESC, "id")));
        org.springframework.data.domain.Page<XpIncident> res = states.isEmpty()
                ? incidents.findByCloudAccountIdInAndOrigin(ids, wantedOrigin, pr)
                : incidents.findByCloudAccountIdInAndOriginAndStateIn(ids, wantedOrigin, states, pr);
        return new XpPage<>(res.getContent().stream().map(i -> toDto(i, false)).toList(), res.getNumber(), res.getSize(), res.getTotalElements());
    }

    @Transactional(readOnly = true)
    public com.xammer.cloud.xampulse.dto.XpIncident get(ClientUserDetails user, Long id) {
        return toDto(find(user, id), true);
    }

    @Transactional
    public com.xammer.cloud.xampulse.dto.XpIncident act(ClientUserDetails user, Long id, String action, XpIncidentAction body) {
        XpIncident i = find(user, id);
        Instant now = Instant.now();
        String who = user.getUsername();
        switch (action) {
            case "ack" -> {
                requireNotResolved(i);
                i.setState("ACKED");
                i.setAckBy(who);
                i.setSnoozedUntil(null);
                addEvent(i.getId(), "ACK", who + " acknowledged the incident");
            }
            case "unack" -> {
                if (!"ACKED".equals(i.getState())) {
                    throw XamPulseException.conflict("Only an acknowledged incident can be unacknowledged.");
                }
                i.setState("OPEN");
                i.setAckBy(null);
                i.setPredefinedEmailSentAt(null);
                addEvent(i.getId(), "UNACK", who + " unacknowledged the incident");
            }
            case "snooze" -> {
                requireNotResolved(i);
                Instant until = body == null ? null : body.snoozeUntil();
                if (until == null || !until.isAfter(now) || Duration.between(now, until).compareTo(MAX_SNOOZE) > 0) {
                    throw XamPulseException.invalid("Choose a snooze end within the next 7 days.");
                }
                i.setState("SNOOZED");
                i.setSnoozedUntil(until);
                addEvent(i.getId(), "SNOOZE", who + " snoozed until " + until);
            }
            case "resolve" -> {
                requireNotResolved(i);
                i.setState("RESOLVED");
                i.setResolvedAt(now);
                addEvent(i.getId(), "RESOLVE", who + " resolved the incident");
            }
            case "comment" -> {
                if (body == null || body.comment() == null || body.comment().isBlank()) {
                    throw XamPulseException.invalid("A comment is required.");
                }
                addEvent(i.getId(), "COMMENT", who + ": " + body.comment().trim());
            }
            default -> throw XamPulseException.notFound();
        }
        XpIncident saved = incidents.save(i);
        if ("ack".equals(action)) {
            publishStateChanged(saved, "ACKED", who);
        } else if ("resolve".equals(action)) {
            publishStateChanged(saved, "INCIDENT_RESOLVED", who);
        }
        return toDto(saved, true);
    }

    public List<com.xammer.cloud.xampulse.dto.XpIncident> openForInstance(Long accountId, String instanceId) {
        List<com.xammer.cloud.xampulse.dto.XpIncident> out = new ArrayList<>();
        for (XpIncident i : incidents.findByCloudAccountIdAndStateIn(accountId, OPEN_STATES)) {
            Summary s = summary(i);
            if (s.instanceIds.contains(instanceId)) {
                out.add(toDto(i, false));
            }
        }
        return out;
    }

    /** Open, acknowledged and snoozed incidents for an account, with their instances; callers have already authorised the account. */
    @Transactional(readOnly = true)
    public List<com.xammer.cloud.xampulse.dto.XpIncident> unresolvedFor(Long accountId) {
        return incidents.findByCloudAccountIdAndStateIn(accountId, OPEN_STATES).stream().map(i -> toDto(i, false)).toList();
    }

    /** Open (not acknowledged, not snoozed) incidents for an account; callers have already authorised the account. */
    public List<com.xammer.cloud.xampulse.dto.XpIncident> activeFor(Long accountId) {
        return incidents.findByCloudAccountIdAndStateIn(accountId, Set.of("OPEN")).stream().map(i -> toDto(i, false)).toList();
    }

    public long openCount(Long accountId) {
        return incidents.countByCloudAccountIdAndStateIn(accountId, OPEN_STATES);
    }

    // ---- used by the evaluator (system context, account already established by the rule) ----

    @Transactional
    public XpIncident openOrJoin(Long accountId, String severity, String title, Long ruleId, String instanceId,
                                 String text, IncidentCorrelator correlator, Instant now) {
        List<XpIncident> open = incidents.findByCloudAccountIdAndOriginAndStateIn(accountId, "RULE", OPEN_STATES);
        List<IncidentCorrelator.OpenIncident> views = new ArrayList<>();
        for (XpIncident i : open) {
            Instant last = events.findByIncidentIdOrderByTsAsc(i.getId()).stream().map(XpIncidentEvent::getTs)
                    .max(Instant::compareTo).orElse(i.getOpenedAt());
            Summary s = summary(i);
            views.add(new IncidentCorrelator.OpenIncident(i.getId(), new ArrayList<>(s.instanceIds), new ArrayList<>(s.ruleIds), last));
        }
        var joined = correlator.join(views, instanceId, ruleId, now,
                ids -> topology == null ? java.util.Map.of() : topology.tiers(accountId, ids));
        if (joined.isPresent()) {
            var picked = joined.get().incident();
            XpIncident i = open.stream().filter(x -> x.getId() == picked.id()).findFirst().orElseThrow();
            Summary s = summary(i);
            s.ruleIds.add(ruleId);
            if (instanceId != null) {
                s.instanceIds.add(instanceId);
            }
            i.setSummaryJson(write(s));
            if (rank(severity) > rank(i.getSeverity())) {
                i.setSeverity(severity);
            }
            addEvent(i.getId(), "FIRING", joined.get().reason() == null ? text : text + " (grouped: " + joined.get().reason() + ")");
            return incidents.save(i);
        }
        XpIncident i = new XpIncident();
        i.setCloudAccountId(accountId);
        i.setOrigin("RULE");
        i.setTitle(title);
        i.setSeverity(severity);
        i.setState("OPEN");
        i.setOpenedAt(now);
        Summary s = new Summary();
        s.ruleIds.add(ruleId);
        if (instanceId != null) {
            s.instanceIds.add(instanceId);
        }
        s.text = text;
        i.setSummaryJson(write(s));
        i = incidents.save(i);
        addEvent(i.getId(), "OPENED", text);
        publishOpened(i);
        return i;
    }

    /** Opens or joins only predefined infrastructure conditions on the same account and host. */
    @Transactional
    public XpIncident openOrJoinPredefined(Long accountId, String severity, String title, String conditionKey,
                                           String resourceKey, String instanceId, String text, Instant now) {
        List<XpIncident> open = incidents.findByCloudAccountIdAndOriginAndStateIn(accountId, "PREDEFINED", OPEN_STATES);
        XpIncident joined = instanceId == null ? null : open.stream()
                .filter(i -> summary(i).instanceIds.contains(instanceId))
                .filter(i -> recentlyActive(i, now))
                .min(java.util.Comparator.comparing(XpIncident::getId))
                .orElse(null);
        if (joined != null) {
            Summary s = summary(joined);
            s.conditionKeys.add(conditionKey);
            s.resourceKeys.add(resourceKey);
            s.instanceIds.add(instanceId);
            joined.setSummaryJson(write(s));
            if (rank(severity) > rank(joined.getSeverity())) {
                joined.setSeverity(severity);
            }
            addEvent(joined.getId(), "FIRING", text);
            return incidents.save(joined);
        }
        XpIncident i = new XpIncident();
        i.setCloudAccountId(accountId);
        i.setOrigin("PREDEFINED");
        i.setTitle(title);
        i.setSeverity(severity);
        i.setState("OPEN");
        i.setOpenedAt(now);
        Summary s = new Summary();
        s.conditionKeys.add(conditionKey);
        s.resourceKeys.add(resourceKey);
        if (instanceId != null) {
            s.instanceIds.add(instanceId);
        }
        s.text = text;
        i.setSummaryJson(write(s));
        i = incidents.save(i);
        addEvent(i.getId(), "OPENED", text);
        publishOpened(i);
        return i;
    }

    /**
     * As {@link #openOrJoinPredefined}, but joins only an open PREDEFINED incident of the account that already holds this
     * condition for this resource and host (no join window); otherwise opens its own incident. Used by an alert whose
     * incident must never be folded into another host incident (crypto mining).
     */
    @Transactional
    public XpIncident openOrJoinOwnPredefined(Long accountId, String severity, String title, String conditionKey,
                                              String resourceKey, String instanceId, String text, Instant now) {
        List<XpIncident> open = incidents.findByCloudAccountIdAndOriginAndStateIn(accountId, "PREDEFINED", OPEN_STATES);
        XpIncident joined = open.stream()
                .filter(i -> accountId.equals(i.getCloudAccountId()))
                .filter(i -> {
                    Summary s = summary(i);
                    return s.conditionKeys.contains(conditionKey) && s.resourceKeys.contains(resourceKey)
                            && (instanceId == null || s.instanceIds.contains(instanceId));
                })
                .min(java.util.Comparator.comparing(XpIncident::getId))
                .orElse(null);
        if (joined != null) {
            if (rank(severity) > rank(joined.getSeverity())) {
                joined.setSeverity(severity);
            }
            addEvent(joined.getId(), "FIRING", text);
            return incidents.save(joined);
        }
        XpIncident i = new XpIncident();
        i.setCloudAccountId(accountId);
        i.setOrigin("PREDEFINED");
        i.setTitle(title);
        i.setSeverity(severity);
        i.setState("OPEN");
        i.setOpenedAt(now);
        Summary s = new Summary();
        s.conditionKeys.add(conditionKey);
        s.resourceKeys.add(resourceKey);
        if (instanceId != null) {
            s.instanceIds.add(instanceId);
        }
        s.text = text;
        i.setSummaryJson(write(s));
        i = incidents.save(i);
        addEvent(i.getId(), "OPENED", text);
        publishOpened(i);
        return i;
    }

    /**
     * A CloudWatch alarm entering ALARM: joins the open PREDEFINED incident that already holds this alarm, else opens or
     * joins as {@link #openOrJoinPredefined} does (an alarm on one instance joins that host's recent incident).
     */
    @Transactional
    public XpIncident openOrJoinCloudWatch(Long accountId, String severity, String title, String conditionKey,
                                           String resourceKey, String instanceId, String text, Instant now) {
        XpIncident holding = incidents.findByCloudAccountIdAndOriginAndStateIn(accountId, "PREDEFINED", OPEN_STATES).stream()
                .filter(i -> accountId.equals(i.getCloudAccountId()))
                .filter(i -> {
                    Summary s = summary(i);
                    return s.conditionKeys.contains(conditionKey) && s.resourceKeys.contains(resourceKey);
                })
                .min(java.util.Comparator.comparing(XpIncident::getId))
                .orElse(null);
        if (holding == null) {
            return openOrJoinPredefined(accountId, severity, clip(title, TITLE_MAX), conditionKey, resourceKey, instanceId, text, now);
        }
        if (rank(severity) > rank(holding.getSeverity())) {
            holding.setSeverity(severity);
        }
        addEvent(holding.getId(), "FIRING", text);
        return incidents.save(holding);
    }

    /**
     * A note on an unresolved PREDEFINED incident of this account (a CloudWatch alarm without data); changes nothing
     * else and counts as neither a firing nor a recovery. False when the incident is not this account's or is resolved.
     */
    @Transactional
    public boolean recordNote(Long accountId, Long incidentId, String text) {
        if (accountId == null || incidentId == null || text == null) {
            return false;
        }
        XpIncident i = incidents.findByIdAndCloudAccountIdIn(incidentId, List.of(accountId)).orElse(null);
        if (i == null || !accountId.equals(i.getCloudAccountId()) || !"PREDEFINED".equals(i.getOrigin())
                || !OPEN_STATES.contains(i.getState())) {
            return false;
        }
        addEvent(i.getId(), "CONTEXT", text);
        return true;
    }

    /** What {@link #openOrJoinSecurity} did with a finding. */
    public record SecurityJoin(XpIncident incident, String outcome) {
        public static final String OPENED = "OPENED";
        public static final String JOINED = "JOINED";
        /** The finding is already in an open SECURITY incident of the account (a replayed or reopened finding). */
        public static final String ALREADY_LINKED = "ALREADY_LINKED";
    }

    /**
     * A security finding opens or joins a SECURITY incident of this account. ALREADY_LINKED when an open SECURITY
     * incident already holds the finding row (whatever its age). Otherwise it joins the lowest-id open SECURITY
     * incident with the same host, resource or principal and activity within {@link #SECURITY_JOIN_WINDOW}, else opens
     * one titled "Security: &lt;finding title&gt;" (clipped to the column).
     */
    @Transactional
    public SecurityJoin openOrJoinSecurity(Long accountId, String severity, String findingTitle, Long findingRowId,
                                           String instanceId, String resourceKey, String principal, String text,
                                           Instant now) {
        return openOrJoinSecurity(accountId, severity, findingTitle, findingRowId, instanceId, resourceKey, principal, text, now, false);
    }

    /**
     * As {@link #openOrJoinSecurity(Long, String, String, Long, String, String, String, String, Instant)};
     * {@code newAttack} (newer evidence after a long gap) skips the ALREADY_LINKED check, so the finding joins an open
     * incident active within the join window or opens a new one, even when an older open incident still holds it.
     */
    @Transactional
    public SecurityJoin openOrJoinSecurity(Long accountId, String severity, String findingTitle, Long findingRowId,
                                           String instanceId, String resourceKey, String principal, String text,
                                           Instant now, boolean newAttack) {
        List<XpIncident> open = incidents.findByCloudAccountIdAndOriginAndStateIn(accountId, ORIGIN_SECURITY, OPEN_STATES)
                .stream().filter(i -> accountId.equals(i.getCloudAccountId())).toList();
        String host = blankToNull(instanceId);
        String resource = blankToNull(resourceKey);
        String who = blankToNull(principal);
        if (findingRowId != null && !newAttack) {
            XpIncident linked = open.stream()
                    .filter(i -> summary(i).findingIds.contains(findingRowId))
                    .min(java.util.Comparator.comparing(XpIncident::getId))
                    .orElse(null);
            if (linked != null) {
                return new SecurityJoin(linked, SecurityJoin.ALREADY_LINKED);
            }
        }
        XpIncident joined = open.stream()
                .filter(i -> {
                    Summary s = summary(i);
                    return (host != null && s.instanceIds.contains(host))
                            || (resource != null && s.resourceKeys.contains(resource))
                            || (who != null && s.principals.contains(who));
                })
                .filter(i -> securityRecentlyActive(i, now))
                .min(java.util.Comparator.comparing(XpIncident::getId))
                .orElse(null);
        if (joined != null) {
            Summary s = summary(joined);
            addSecurity(s, findingRowId, host, resource, who);
            joined.setSummaryJson(write(s));
            if (rank(severity) > rank(joined.getSeverity())) {
                joined.setSeverity(severity);
            }
            addEvent(joined.getId(), "FIRING", text);
            return new SecurityJoin(incidents.save(joined), SecurityJoin.JOINED);
        }
        XpIncident i = new XpIncident();
        i.setCloudAccountId(accountId);
        i.setOrigin(ORIGIN_SECURITY);
        i.setTitle(clip("Security: " + (findingTitle == null ? "finding" : findingTitle), TITLE_MAX));
        i.setSeverity(severity);
        i.setState("OPEN");
        i.setOpenedAt(now);
        Summary s = new Summary();
        addSecurity(s, findingRowId, host, resource, who);
        s.text = text;
        i.setSummaryJson(write(s));
        i = incidents.save(i);
        addEvent(i.getId(), "OPENED", text);
        publishOpened(i);
        return new SecurityJoin(i, SecurityJoin.OPENED);
    }

    /** Whether the incident is an open (OPEN, ACKED or SNOOZED) SECURITY incident of this account. */
    @Transactional(readOnly = true)
    public boolean isOpenSecurity(Long accountId, Long incidentId) {
        if (accountId == null || incidentId == null) {
            return false;
        }
        return incidents.findByIdAndCloudAccountId(incidentId, accountId)
                .filter(i -> accountId.equals(i.getCloudAccountId()) && ORIGIN_SECURITY.equals(i.getOrigin())
                        && OPEN_STATES.contains(i.getState()))
                .isPresent();
    }

    /** A linked finding was resolved at the source: a RECOVERED note on each open SECURITY incident of the account that holds it. */
    @Transactional
    public int recordSecurityFindingResolved(Long accountId, Long findingRowId, String text) {
        if (accountId == null || findingRowId == null) {
            return 0;
        }
        int noted = 0;
        for (XpIncident i : incidents.findByCloudAccountIdAndOriginAndStateIn(accountId, ORIGIN_SECURITY, OPEN_STATES)) {
            if (accountId.equals(i.getCloudAccountId()) && summary(i).findingIds.contains(findingRowId)) {
                addEvent(i.getId(), "RECOVERED", text);
                noted++;
            }
        }
        return noted;
    }

    /** Claims the one email allowed in this OPEN phase of a SECURITY incident. */
    @Transactional
    public boolean claimSecurityEmail(Long accountId, Long incidentId, Instant now) {
        return incidents.claimSecurityEmail(accountId, incidentId, now) == 1;
    }

    /** Gives back the claim made at {@code claimedAt} when its email was not sent; a later claim is left alone. */
    @Transactional
    public boolean releaseSecurityEmail(Long accountId, Long incidentId, Instant claimedAt) {
        return incidents.releaseSecurityEmail(accountId, incidentId, claimedAt) == 1;
    }

    private static void addSecurity(Summary s, Long findingRowId, String host, String resource, String who) {
        if (findingRowId != null) {
            s.findingIds.add(findingRowId);
        }
        if (host != null) {
            s.instanceIds.add(host);
        }
        if (resource != null) {
            s.resourceKeys.add(resource);
        }
        if (who != null) {
            s.principals.add(who);
        }
    }

    private boolean securityRecentlyActive(XpIncident i, Instant now) {
        Instant last = events.findTopByIncidentIdOrderByTsDesc(i.getId()).map(XpIncidentEvent::getTs).orElse(i.getOpenedAt());
        return last == null || Duration.between(last, now).compareTo(SECURITY_JOIN_WINDOW) <= 0;
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }

    private static String clip(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }

    /** Last timeline activity (else opened) within the same-host join window; unknown counts as recent. */
    private boolean recentlyActive(XpIncident i, Instant now) {
        Instant last = events.findTopByIncidentIdOrderByTsDesc(i.getId()).map(XpIncidentEvent::getTs).orElse(i.getOpenedAt());
        return last == null || Duration.between(last, now).compareTo(sameHostJoinWindow) <= 0;
    }

    /** Claims the one configured-email attempt allowed in this OPEN predefined incident phase. */
    @Transactional
    public boolean claimPredefinedEmail(Long accountId, Long incidentId, Instant now) {
        return incidents.claimPredefinedEmail(accountId, incidentId, now) == 1;
    }

    @Transactional
    public void recordResolution(Long accountId, Long ruleId, String instanceId, String text) {
        for (XpIncident i : incidents.findByCloudAccountIdAndOriginAndStateIn(accountId, "RULE", OPEN_STATES)) {
            Summary s = summary(i);
            if (s.ruleIds.contains(ruleId) && (instanceId == null || s.instanceIds.contains(instanceId))) {
                addEvent(i.getId(), "RECOVERED", text);
            }
        }
    }

    /**
     * A predefined alert's resource is healthy again: records RECOVERED on its incident, which stays open until every
     * condition in it has stayed clear for the hold time ({@link IncidentAutoResolver}) or a person resolves it. Only an unresolved PREDEFINED incident of this account; false otherwise.
     */
    @Transactional
    public boolean recordPredefinedRecovery(Long accountId, Long incidentId, String text) {
        if (accountId == null || incidentId == null) {
            return false;
        }
        XpIncident i = incidents.findByIdAndCloudAccountIdIn(incidentId, List.of(accountId)).orElse(null);
        if (i == null || !"PREDEFINED".equals(i.getOrigin()) || !OPEN_STATES.contains(i.getState())) {
            return false;
        }
        addEvent(i.getId(), "RECOVERED", text);
        return true;
    }
    /**
     * Adds a CONTEXT event (what EC2 says about a silent host) to an incident of this account that has the host. Once
     * per host: false, and nothing written, when the incident is another account's, does not have the host, or
     * already has a CONTEXT event naming it. Changes nothing else on the incident.
     */
    @Transactional
    public boolean recordContext(Long accountId, Long incidentId, String instanceId, String text) {
        if (accountId == null || incidentId == null || instanceId == null || text == null) {
            return false;
        }
        XpIncident i = incidents.findByIdAndCloudAccountIdIn(incidentId, List.of(accountId)).orElse(null);
        if (i == null || !accountId.equals(i.getCloudAccountId()) || !summary(i).instanceIds.contains(instanceId)) {
            return false;
        }
        for (XpIncidentEvent e : events.findByIncidentIdOrderByTsAsc(incidentId)) {
            if ("CONTEXT".equals(e.getKind()) && e.getPayloadJson() != null && e.getPayloadJson().contains(instanceId)) {
                return false;
            }
        }
        addEvent(incidentId, "CONTEXT", text);
        return true;
    }

    /**
     * System action: resolves every unresolved incident (open, acknowledged or snoozed) whose hosts have all
     * left the account for good. An incident with no host, or with any host not in {@code goneHosts}, is left alone.
     * Returns the number of incidents resolved.
     */
    @Transactional
    public int autoResolveGoneHosts(Long accountId, Set<String> goneHosts, Instant now) {
        if (goneHosts == null || goneHosts.isEmpty()) {
            return 0;
        }
        int resolved = 0;
        for (XpIncident i : incidents.findByCloudAccountIdAndStateIn(accountId, OPEN_STATES)) {
            if (ORIGIN_SECURITY.equals(i.getOrigin())) {
                continue; // closes only when every linked finding is resolved (IncidentAutoResolver) or a person resolves it
            }
            Set<String> hosts = summary(i).instanceIds;
            if (hosts.isEmpty() || !goneHosts.containsAll(hosts)) {
                continue;
            }
            i.setState("RESOLVED");
            i.setResolvedAt(now);
            incidents.save(i);
            addEvent(i.getId(), "RESOLVE", "Auto-resolved: host " + String.join(", ", hosts) + " was terminated");
            resolved++;
        }
        return resolved;
    }

    /**
     * System action: resolves one unresolved incident of this account whose alerts have all recovered and stayed clear
     * (see {@link IncidentAutoResolver}). Records a RESOLVE event with {@code text}; sends and publishes nothing, so no
     * email goes out and no XamAI investigation starts. False when the incident is not this account's or is resolved.
     */
    @Transactional
    public boolean autoResolveRecovered(Long accountId, Long incidentId, String text, Instant now) {
        if (accountId == null || incidentId == null) {
            return false;
        }
        XpIncident i = incidents.findByIdAndCloudAccountId(incidentId, accountId).orElse(null);
        if (i == null || !accountId.equals(i.getCloudAccountId()) || !OPEN_STATES.contains(i.getState())) {
            return false;
        }
        i.setState("RESOLVED");
        i.setResolvedAt(now);
        incidents.save(i);
        addEvent(i.getId(), "RESOLVE", text);
        return true;
    }

    /**
     * The predefined condition keys of one incident of this account, in the order they joined (for its standard fix
     * guidance). Empty when the incident is not this account's. The caller has already checked the user may see it.
     */
    @Transactional(readOnly = true)
    public Set<String> conditionKeysOf(Long accountId, Long incidentId) {
        if (accountId == null || incidentId == null) {
            return Set.of();
        }
        return incidents.findByIdAndCloudAccountIdIn(incidentId, List.of(accountId))
                .filter(i -> accountId.equals(i.getCloudAccountId()))
                .map(i -> (Set<String>) new LinkedHashSet<>(summary(i).conditionKeys))
                .orElse(Set.of());
    }
    /** The incident's rules, hosts and predefined conditions, for the auto-resolver. */
    Summary summaryOf(XpIncident i) {
        return summary(i);
    }
    private void requireNotResolved(XpIncident i) {
        if ("RESOLVED".equals(i.getState())) {
            throw XamPulseException.conflict("The incident is already resolved.");
        }
    }

    private XpIncident find(ClientUserDetails user, Long id) {
        List<Long> accessible = guard.accessibleAccounts(user).stream().map(a -> a.getId()).toList();
        return incidents.findByIdAndCloudAccountIdIn(id, accessible).orElseThrow(XamPulseException::notFound);
    }

    private void addEvent(Long incidentId, String kind, String text) {
        XpIncidentEvent e = new XpIncidentEvent();
        e.setIncidentId(incidentId);
        e.setTs(Instant.now());
        e.setKind(kind);
        e.setPayloadJson(text);
        events.save(e);
    }

    static int rank(String sev) {
        return switch (sev == null ? "" : sev) {
            case "CRITICAL" -> 4;
            case "HIGH" -> 3;
            case "MEDIUM" -> 2;
            default -> 1;
        };
    }

    static final class Summary {
        public Set<Long> ruleIds = new LinkedHashSet<>();
        public Set<String> instanceIds = new LinkedHashSet<>();
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public Set<String> conditionKeys = new LinkedHashSet<>();
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public Set<String> resourceKeys = new LinkedHashSet<>();
        public String text = "";
        /** SECURITY incidents: the cloud_security_finding row ids linked to it. */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public Set<Long> findingIds = new LinkedHashSet<>();
        /** SECURITY incidents: the acting principals its findings named. */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public Set<String> principals = new LinkedHashSet<>();
    }

    private Summary summary(XpIncident i) {
        try {
            Summary s = i.getSummaryJson() == null ? new Summary() : mapper.readValue(i.getSummaryJson(), Summary.class);
            if (s.ruleIds == null) s.ruleIds = new LinkedHashSet<>();
            if (s.instanceIds == null) s.instanceIds = new LinkedHashSet<>();
            if (s.conditionKeys == null) s.conditionKeys = new LinkedHashSet<>();
            if (s.resourceKeys == null) s.resourceKeys = new LinkedHashSet<>();
            if (s.text == null) s.text = "";
            if (s.findingIds == null) s.findingIds = new LinkedHashSet<>();
            if (s.principals == null) s.principals = new LinkedHashSet<>();
            return s;
        } catch (JsonProcessingException e) {
            return new Summary();
        }
    }

    private String write(Summary s) {
        try {
            return mapper.writeValueAsString(s);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write incident summary");
        }
    }

    private com.xammer.cloud.xampulse.dto.XpIncident toDto(XpIncident i, boolean withTimeline) {
        Summary s = summary(i);
        List<XpTimelineEntry> timeline = withTimeline
                ? events.findByIncidentIdOrderByTsAsc(i.getId()).stream().map(e -> new XpTimelineEntry(e.getTs(), e.getKind(), e.getPayloadJson())).toList()
                : List.of();
        return new com.xammer.cloud.xampulse.dto.XpIncident(i.getId(), i.getCloudAccountId(), i.getTitle(), i.getSeverity(),
                i.getState(), i.getOpenedAt(), i.getResolvedAt(), i.getAckBy(), new ArrayList<>(s.ruleIds),
                new ArrayList<>(s.instanceIds), s.text, timeline, i.getOrigin());
    }
}

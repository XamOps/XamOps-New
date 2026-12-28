package com.xammer.cloud.xamai.knowledge;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Review of knowledge entries: the queue, one entry, edit, approve and reject, and the entry plus "seen before"
 * matches for one incident or ticket.
 *
 * <p>Tenant isolation: staff (ROLE_SUPER_ADMIN, ROLE_BILLOPS_ADMIN) see every customer. Everyone else sees only their
 * own client's entries and, of entries with an account, only accounts they may access ({@link
 * CloudAccountAccessService}). An entry the caller cannot see is 404 on every endpoint. Matching never crosses the
 * source's customer.
 *
 * <p>Who may review: an incident entry needs ROLE_XAMOPS or ROLE_SUPER_ADMIN and access to its account (as acting on
 * the incident); a ticket entry needs ROLE_BILLOPS_ADMIN (as closing the ticket).
 */
@Service("xamaiKnowledgeService")
public class KnowledgeService {

    static final int PAGE_SIZE = 25;
    static final String STILL_DRAFTING = "XamAI is still drafting this entry.";
    static final String CHANGED = "This entry was changed by someone else. Reload it and try again.";

    private static final Set<String> STAFF = Set.of("ROLE_SUPER_ADMIN", "ROLE_BILLOPS_ADMIN");
    private static final Set<String> INCIDENT_REVIEWERS = Set.of("ROLE_XAMOPS", "ROLE_SUPER_ADMIN");
    private static final String TICKET_REVIEWER = "ROLE_BILLOPS_ADMIN";

    private final KnowledgeEntryRepository entries;
    private final ObjectProvider<IncidentKnowledgeSource> incidentSource;
    private final ObjectProvider<IncidentService> incidentService;
    private final TicketKnowledgeSource ticketSource;
    private final CloudAccountRepository accounts;
    private final CloudAccountAccessService access;
    private final Clock clock = Clock.systemUTC();

    public KnowledgeService(KnowledgeEntryRepository entries, ObjectProvider<IncidentKnowledgeSource> incidentSource,
                            ObjectProvider<IncidentService> incidentService, TicketKnowledgeSource ticketSource,
                            CloudAccountRepository accounts, CloudAccountAccessService access) {
        this.entries = entries;
        this.incidentSource = incidentSource;
        this.incidentService = incidentService;
        this.ticketSource = ticketSource;
        this.accounts = accounts;
        this.access = access;
    }

    /** One entry as the API returns it. */
    public record EntryDto(Long id, String sourceType, Long sourceId, Long accountId, String category,
                           String sourceTitle, String title, String cause, String fix, String status, String error,
                           String draftedBy, Instant draftedAt, boolean edited, String draftedCause, String draftedFix,
                           String reviewedBy, Instant reviewedAt, String reviewNote, Instant startedAt,
                           Instant resolvedAt, Integer minutesToResolve, String where, boolean canReview) {}

    /** An edit; null fields are left as they are. */
    public record EditRequest(String title, String cause, String fix) {}

    /** What the caller may see. {@code accountIds} null means every account (staff only). */
    record Scope(boolean staff, Long clientId, Set<Long> accountIds) {
        boolean sees(KnowledgeEntry e) {
            if (staff) return true;
            if (clientId == null || !clientId.equals(e.getClientId())) return false;
            return e.getCloudAccountId() == null || accountIds.contains(e.getCloudAccountId());
        }
    }

    // ─── Queue and single entries ─────────────────────────────────

    public Map<String, Object> list(ClientUserDetails user, String status, String type, int page) {
        List<String> statuses = parseStatuses(status);
        String sourceType = parseType(type);
        int p = Math.max(0, page);
        Scope scope = scope(user);
        Set<Long> ids = scope.accountIds() == null || scope.accountIds().isEmpty() ? Set.of(-1L) : scope.accountIds();
        Page<KnowledgeEntry> found = entries.findQueue(scope.staff(), scope.clientId() == null ? -1L : scope.clientId(),
                scope.staff(), ids, statuses, sourceType, PageRequest.of(p, PAGE_SIZE));
        Map<Long, Optional<CloudAccount>> cache = new HashMap<>();
        List<EntryDto> items = new ArrayList<>();
        for (KnowledgeEntry e : found.getContent()) {
            if (scope.sees(e)) items.add(dto(user, e, cache));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("page", p);
        body.put("size", PAGE_SIZE);
        body.put("total", found.getTotalElements());
        return body;
    }

    public EntryDto get(ClientUserDetails user, Long id) {
        return dto(user, visible(user, id), new HashMap<>());
    }

    /**
     * Saves edited text. Allowed on every state but PENDING; an APPROVED entry stays APPROVED and is restamped with
     * the editor. Text is redacted; text over its cap is refused.
     */
    public EntryDto edit(ClientUserDetails user, Long id, EditRequest body) {
        KnowledgeEntry e = reviewable(user, id);
        applyEdits(e, body);
        if (KnowledgeEntry.Status.APPROVED.name().equals(e.getStatus())) {
            stampReview(user, e);
        }
        return save(user, e);
    }

    /** Approves, with optional edits in the same request. Needs a cause and a fix. */
    public EntryDto approve(ClientUserDetails user, Long id, EditRequest body) {
        KnowledgeEntry e = reviewable(user, id);
        if (KnowledgeEntry.Status.APPROVED.name().equals(e.getStatus())) {
            throw KnowledgeException.conflict("This entry is already approved.");
        }
        if (body != null) applyEdits(e, body);
        if (blank(e.getCause()) || blank(e.getFix())) {
            throw KnowledgeException.badRequest("Write a cause and a fix before approving.");
        }
        if (blank(e.getTitle())) {
            e.setTitle(KnowledgeRedactor.cap(KnowledgeRedactor.redact(e.getSourceTitle()), KnowledgeRedactor.TITLE_MAX));
        }
        e.setStatus(KnowledgeEntry.Status.APPROVED.name());
        stampReview(user, e);
        return save(user, e);
    }

    /** Rejects, with an optional note of up to 500 characters. */
    public EntryDto reject(ClientUserDetails user, Long id, String note) {
        KnowledgeEntry e = reviewable(user, id);
        if (KnowledgeEntry.Status.REJECTED.name().equals(e.getStatus())) {
            throw KnowledgeException.conflict("This entry is already rejected.");
        }
        if (note != null && note.length() > KnowledgeRedactor.NOTE_MAX) {
            throw KnowledgeException.badRequest("The note must be at most " + KnowledgeRedactor.NOTE_MAX + " characters.");
        }
        e.setStatus(KnowledgeEntry.Status.REJECTED.name());
        e.setReviewNote(KnowledgeRedactor.cap(KnowledgeRedactor.redact(note), KnowledgeRedactor.NOTE_MAX));
        stampReview(user, e);
        return save(user, e);
    }

    // ─── Per source ───────────────────────────────────────────────

    /** The incident's entry and matches. 404 when XamPulse is off or the user may not read the incident. */
    public Map<String, Object> forIncident(ClientUserDetails user, Long incidentId) {
        IncidentKnowledgeSource src = incidentSource.getIfAvailable();
        IncidentService incidents = incidentService.getIfAvailable();
        if (src == null || incidents == null) throw KnowledgeException.notFound();
        try {
            incidents.get(user, incidentId);
        } catch (XamPulseException | AccessDeniedException e) {
            throw KnowledgeException.notFound();
        }
        XpIncident incident = src.incident(incidentId).orElseThrow(KnowledgeException::notFound);
        Scope scope = scope(user);
        KnowledgeEntry own = entries.findBySourceTypeAndSourceId(KnowledgeEntry.SourceType.INCIDENT.name(), incidentId)
                .filter(scope::sees).orElse(null);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("entry", own == null ? null : dto(user, own, new HashMap<>()));
        body.put("seenBefore", src.matches(incident, scope.staff() ? null : scope.accountIds()));
        return body;
    }

    /** The ticket's entry and matches. 404 when the viewer may not see the ticket. */
    public Map<String, Object> forTicket(ClientUserDetails user, Long ticketId, boolean viewerIsAdmin) {
        try {
            ticketSource.requireViewable(ticketId, viewerIsAdmin);
        } catch (RuntimeException e) {
            throw KnowledgeException.notFound();
        }
        Scope scope = scope(user);
        KnowledgeEntry own = entries.findBySourceTypeAndSourceId(KnowledgeEntry.SourceType.TICKET.name(), ticketId)
                .filter(scope::sees).orElse(null);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("entry", own == null ? null : dto(user, own, new HashMap<>()));
        body.put("seenBefore", ticketSource.matches(ticketId, scope.staff() ? null : scope.accountIds()));
        return body;
    }

    // ─── Internals ────────────────────────────────────────────────

    Scope scope(ClientUserDetails user) {
        if (user == null) throw KnowledgeException.notFound();
        if (hasAny(user, STAFF)) return new Scope(true, user.getClientId(), null);
        Long clientId = user.getClientId();
        if (clientId == null) return new Scope(false, null, Set.of());
        Optional<List<CloudAccount>> restricted = access.restrictedAccounts(user);
        List<CloudAccount> candidates = restricted.isPresent() ? restricted.get() : accounts.findByClientId(clientId);
        Set<Long> ids = new LinkedHashSet<>();
        for (CloudAccount a : candidates) {
            boolean sameClient = a.getClient() == null || clientId.equals(a.getClient().getId());
            if (a.getId() != null && sameClient && access.canAccess(user, a)) ids.add(a.getId());
        }
        return new Scope(false, clientId, ids);
    }

    private KnowledgeEntry visible(ClientUserDetails user, Long id) {
        KnowledgeEntry e = id == null ? null : entries.findById(id).orElse(null);
        if (e == null || !scope(user).sees(e)) throw KnowledgeException.notFound();
        return e;
    }

    /** Visible, the caller may review it, and XamAI is not drafting it. */
    private KnowledgeEntry reviewable(ClientUserDetails user, Long id) {
        KnowledgeEntry e = visible(user, id);
        if (!canReview(user, e, new HashMap<>())) throw KnowledgeException.forbidden();
        if (KnowledgeEntry.Status.PENDING.name().equals(e.getStatus())) throw KnowledgeException.conflict(STILL_DRAFTING);
        return e;
    }

    boolean canReview(ClientUserDetails user, KnowledgeEntry e, Map<Long, Optional<CloudAccount>> cache) {
        if (KnowledgeEntry.SourceType.TICKET.name().equals(e.getSourceType())) {
            return hasAny(user, Set.of(TICKET_REVIEWER));
        }
        if (!hasAny(user, INCIDENT_REVIEWERS) || e.getCloudAccountId() == null) return false;
        Optional<CloudAccount> account = cache.computeIfAbsent(e.getCloudAccountId(), accounts::findById);
        return account.isPresent() && access.canAccess(user, account.get());
    }

    private void applyEdits(KnowledgeEntry e, EditRequest body) {
        if (body == null) return;
        if (body.title() != null) e.setTitle(checked("Title", body.title(), KnowledgeRedactor.TITLE_MAX));
        if (body.cause() != null) e.setCause(checked("Cause", body.cause(), KnowledgeRedactor.CAUSE_MAX));
        if (body.fix() != null) e.setFix(checked("Fix", body.fix(), KnowledgeRedactor.FIX_MAX));
        e.setEdited(!Objects.equals(e.getCause(), e.getDraftedCause()) || !Objects.equals(e.getFix(), e.getDraftedFix()));
    }

    private static String checked(String field, String text, int max) {
        if (text.length() > max) {
            throw KnowledgeException.badRequest(field + " must be at most " + max + " characters.");
        }
        return KnowledgeRedactor.cap(KnowledgeRedactor.redact(text), max);
    }

    private void stampReview(ClientUserDetails user, KnowledgeEntry e) {
        e.setReviewedBy(user.getUsername());
        e.setReviewedAt(clock.instant());
    }

    private EntryDto save(ClientUserDetails user, KnowledgeEntry e) {
        e.setUpdatedAt(clock.instant());
        try {
            return dto(user, entries.save(e), new HashMap<>());
        } catch (ObjectOptimisticLockingFailureException changed) {
            throw KnowledgeException.conflict(CHANGED);
        }
    }

    private EntryDto dto(ClientUserDetails user, KnowledgeEntry e, Map<Long, Optional<CloudAccount>> cache) {
        String where;
        if (KnowledgeEntry.SourceType.INCIDENT.name().equals(e.getSourceType())) {
            IncidentKnowledgeSource src = incidentSource.getIfAvailable();
            where = KnowledgeMatcher.incidentWhere(e, src == null ? KnowledgeMatcher.HostNamer.NONE : src.namer());
        } else {
            where = KnowledgeMatcher.ticketWhere(e);
        }
        return new EntryDto(e.getId(), e.getSourceType(), e.getSourceId(), e.getCloudAccountId(), e.getCategory(),
                e.getSourceTitle(), e.getTitle(), e.getCause(), e.getFix(), e.getStatus(), e.getError(), e.getDraftedBy(),
                e.getDraftedAt(), e.isEdited(), e.getDraftedCause(), e.getDraftedFix(), e.getReviewedBy(),
                e.getReviewedAt(), e.getReviewNote(), e.getStartedAt(), e.getResolvedAt(), e.getMinutesToResolve(),
                where, canReview(user, e, cache));
    }

    static List<String> parseStatuses(String status) {
        if (status == null || status.isBlank()) return List.of(KnowledgeEntry.Status.DRAFT.name());
        List<String> out = new ArrayList<>();
        for (String s : Arrays.stream(status.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList()) {
            String upper = s.toUpperCase(Locale.ROOT);
            try {
                KnowledgeEntry.Status.valueOf(upper);
            } catch (IllegalArgumentException e) {
                throw KnowledgeException.badRequest("Unknown status: " + s);
            }
            if (!out.contains(upper)) out.add(upper);
        }
        return out.isEmpty() ? List.of(KnowledgeEntry.Status.DRAFT.name()) : out;
    }

    static String parseType(String type) {
        if (type == null || type.isBlank() || "ALL".equalsIgnoreCase(type.trim())) return null;
        String upper = type.trim().toUpperCase(Locale.ROOT);
        try {
            return KnowledgeEntry.SourceType.valueOf(upper).name();
        } catch (IllegalArgumentException e) {
            throw KnowledgeException.badRequest("Unknown type: " + type);
        }
    }

    private static boolean hasAny(ClientUserDetails user, Set<String> roles) {
        if (user.getAuthorities() == null) return false;
        for (GrantedAuthority a : user.getAuthorities()) {
            if (roles.contains(a.getAuthority())) return true;
        }
        return false;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}

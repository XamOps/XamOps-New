package com.xammer.cloud.xamai.knowledge;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.Ticket;
import com.xammer.cloud.domain.TicketReply;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.TicketRepository;
import com.xammer.cloud.service.TicketService;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Closed support tickets as knowledge sources. Always on (tickets do not need XamPulse).
 *
 * <p>Isolation: a document is built only from the ticket row and its replies. Internal notes and deleted replies are
 * never read into it: internal notes are staff-only and must never reach a customer through a draft. Reply authors
 * appear only as "customer" or "support". The ticket's account is resolved only among its own client's accounts.
 */
@Component("xamaiTicketKnowledgeSource")
public class TicketKnowledgeSource {

    static final int MAX_DESCRIPTION_CHARS = 3_000;
    static final int MAX_REPLIES = 30;
    static final int MAX_REPLY_CHARS = 800;

    private final TicketRepository tickets;
    private final CloudAccountRepository accounts;
    private final KnowledgeEntryRepository entries;
    private final TicketService ticketService;

    public TicketKnowledgeSource(TicketRepository tickets, CloudAccountRepository accounts,
                                 KnowledgeEntryRepository entries, TicketService ticketService) {
        this.tickets = tickets;
        this.accounts = accounts;
        this.entries = entries;
        this.ticketService = ticketService;
    }

    /** Ids of tickets closed since {@code since}, oldest close first, at most {@code limit}. */
    public List<Long> candidates(Instant since, int limit) {
        return tickets.findClosedTicketIdsSince(LocalDateTime.ofInstant(since, zone()), PageRequest.of(0, limit));
    }

    /**
     * Throws (a RuntimeException, from TicketService) when this viewer may not see the ticket; missing and forbidden
     * look the same.
     */
    public void requireViewable(Long ticketId, boolean viewerIsAdmin) {
        ticketService.getTicketByIdForViewer(ticketId, viewerIsAdmin);
    }

    /**
     * The document for one closed ticket. Transactional: the description is a PostgreSQL large object.
     *
     * @return empty when the ticket does not exist, is not closed, or has no client
     */
    @Transactional(readOnly = true)
    public Optional<KnowledgeSourceDocument> document(Long ticketId) {
        Ticket t = tickets.findByIdWithRepliesAndAuthors(ticketId).orElse(null);
        if (t == null || t.getClient() == null || t.getClient().getId() == null || !"CLOSED".equals(t.getStatus())) {
            return Optional.empty();
        }
        Long clientId = t.getClient().getId();
        CloudAccount account = accountOf(clientId, t.getAccountId());
        KnowledgeMatcher.TicketSignature sig = KnowledgeMatcher.ticketSignature(t);
        Instant started = toInstant(t.getCreatedAt());
        Instant closed = toInstant(t.getClosedAt());
        Integer minutes = KnowledgeSourceDocument.minutesBetween(started, closed);
        String text = KnowledgeRedactor.clip(KnowledgeRedactor.redact(render(t, started, closed)),
                KnowledgeRedactor.DOCUMENT_MAX);
        return Optional.of(new KnowledgeSourceDocument(KnowledgeEntry.SourceType.TICKET.name(), t.getId(), clientId,
                account == null ? null : account.getId(), KnowledgeRedactor.clip(KnowledgeRedactor.redact(t.getSubject()), 300), null, null, null,
                sig.titleNorm(), KnowledgeRedactor.clip(sig.category(), 255), KnowledgeRedactor.clip(sig.service(), 255),
                started, closed, minutes, text, null));
    }

    /**
     * Approved earlier fixes from the ticket's customer.
     *
     * @param allowedAccountIds accounts the viewer may see (entries without an account are always included); null
     *                          means every account of that customer
     */
    @Transactional(readOnly = true)
    public List<KnowledgeMatcher.Match> matches(Long ticketId, Set<Long> allowedAccountIds) {
        Ticket t = tickets.findById(ticketId).orElse(null);
        if (t == null || t.getClient() == null || t.getClient().getId() == null) return List.of();
        Long clientId = t.getClient().getId();
        List<KnowledgeEntry> candidates = entries.findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(
                        clientId, KnowledgeEntry.SourceType.TICKET.name(), KnowledgeEntry.Status.APPROVED.name())
                .stream()
                .filter(e -> clientId.equals(e.getClientId()))
                .filter(e -> e.getCloudAccountId() == null || allowedAccountIds == null
                        || allowedAccountIds.contains(e.getCloudAccountId()))
                .toList();
        return KnowledgeMatcher.matchTicket(t.getId(), KnowledgeMatcher.ticketSignature(t), candidates);
    }

    /** The ticket's account among its own client's accounts only; null when none matches. */
    CloudAccount accountOf(Long clientId, String providerAccountId) {
        if (providerAccountId == null || providerAccountId.isBlank()) return null;
        String wanted = providerAccountId.trim();
        return accounts.findByClientId(clientId).stream()
                .filter(a -> a.getClient() == null || clientId.equals(a.getClient().getId()))
                .filter(a -> wanted.equals(a.getAwsAccountId()) || wanted.equalsIgnoreCase(a.getAzureSubscriptionId())
                        || wanted.equals(a.getGcpProjectId()))
                .findFirst()
                .orElse(null);
    }

    private String render(Ticket t, Instant started, Instant closed) {
        StringBuilder b = new StringBuilder();
        b.append("Source: support ticket ").append(t.getId()).append('\n');
        b.append("Subject: ").append(nz(t.getSubject())).append('\n');
        b.append("Category: ").append(nz(t.getCategory())).append('\n');
        b.append("Service: ").append(nz(t.getService())).append('\n');
        b.append("Severity: ").append(nz(t.getSeverity())).append('\n');
        b.append("Region: ").append(nz(t.getRegion())).append('\n');
        b.append("Opened: ").append(started).append('\n');
        b.append("Closed: ").append(closed).append('\n');
        b.append("Description:\n")
                .append(nz(KnowledgeRedactor.clip(KnowledgeRedactor.stripHtml(t.getDescription()), MAX_DESCRIPTION_CHARS)))
                .append('\n');
        List<TicketReply> visible = (t.getReplies() == null ? List.<TicketReply>of() : t.getReplies()).stream()
                .filter(r -> r != null && !r.isInternal() && !r.isDeleted())
                .sorted(Comparator.comparing(TicketReply::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
        if (visible.size() > MAX_REPLIES) visible = visible.subList(visible.size() - MAX_REPLIES, visible.size());
        if (!visible.isEmpty()) {
            b.append("Conversation (oldest first):\n");
            for (TicketReply r : visible) {
                b.append("- ").append(isSupport(r) ? "support" : "customer").append(": ")
                        .append(nz(KnowledgeRedactor.clip(KnowledgeRedactor.stripHtml(r.getMessage()), MAX_REPLY_CHARS)))
                        .append('\n');
            }
        }
        return b.toString();
    }

    /** Support: an author with an admin role, or no author. */
    private static boolean isSupport(TicketReply r) {
        return r.getAuthor() == null || (r.getAuthor().getRole() != null && r.getAuthor().getRole().contains("ADMIN"));
    }

    private static Instant toInstant(LocalDateTime t) {
        return t == null ? null : t.atZone(zone()).toInstant();
    }

    /** Ticket times are written with LocalDateTime.now(), i.e. in the server's zone. */
    private static ZoneId zone() {
        return ZoneId.systemDefault();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}

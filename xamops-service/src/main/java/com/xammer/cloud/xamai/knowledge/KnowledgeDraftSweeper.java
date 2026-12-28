package com.xammer.cloud.xamai.knowledge;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.service.platform.XpJobLeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds what to draft: incidents resolved and tickets closed recently that have no knowledge entry yet, and entries
 * left PENDING (lost to a restart or a full queue). A sweep rather than hooks in the resolve and close paths, so
 * resolving, closing, their emails and their timing are untouched, and tickets closed by billops are caught too.
 *
 * <p>It only reads incidents, events, investigations and tickets; it writes only knowledge entries (through the
 * drafter). Each candidate is handled on its own, so one failure never stops the sweep.
 */
@Component("xamaiKnowledgeDraftSweeper")
public class KnowledgeDraftSweeper {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeDraftSweeper.class);

    static final int MAX_NEW_PER_RUN = 10;
    static final int CANDIDATES_PER_SOURCE = 200;
    static final int REQUEUE_PER_RUN = 20;
    static final Duration STALE_PENDING = Duration.ofMinutes(10);

    private final ObjectProvider<IncidentKnowledgeSource> incidentSource;
    private final ObjectProvider<XpJobLeader> leader;
    private final ObjectProvider<XpAccountConfigRepository> accountConfigs;
    private final TicketKnowledgeSource ticketSource;
    private final KnowledgeDrafter drafter;
    private final KnowledgeEntryRepository entries;
    private final SchedulingEnvironmentConfig scheduling;
    private final boolean enabled;
    private final int lookbackHours;
    private final Clock clock = Clock.systemUTC();

    public KnowledgeDraftSweeper(ObjectProvider<IncidentKnowledgeSource> incidentSource,
                                 ObjectProvider<XpJobLeader> leader,
                                 ObjectProvider<XpAccountConfigRepository> accountConfigs,
                                 TicketKnowledgeSource ticketSource, KnowledgeDrafter drafter,
                                 KnowledgeEntryRepository entries, SchedulingEnvironmentConfig scheduling,
                                 @Value("${xamai.knowledge.enabled:true}") boolean enabled,
                                 @Value("${xamai.knowledge.lookback-hours:24}") int lookbackHours) {
        this.incidentSource = incidentSource;
        this.leader = leader;
        this.accountConfigs = accountConfigs;
        this.ticketSource = ticketSource;
        this.drafter = drafter;
        this.entries = entries;
        this.scheduling = scheduling;
        this.enabled = enabled;
        this.lookbackHours = lookbackHours;
    }

    @Scheduled(fixedDelayString = "${xamai.knowledge.sweep-ms:120000}", initialDelayString = "${xamai.knowledge.initial-delay-ms:90000}")
    public void sweep() {
        if (!enabled || !scheduling.isSchedulingEnabled()) return;
        XpJobLeader jobLeader = leader.getIfAvailable();
        if (jobLeader != null && !jobLeader.isLeader()) return;

        Instant now = clock.instant();
        requeueStale(now);

        int[] budget = {MAX_NEW_PER_RUN};
        Instant since = now.minus(Duration.ofHours(Math.max(1, lookbackHours)));

        IncidentKnowledgeSource incidents = incidentSource.getIfAvailable();
        XpAccountConfigRepository configs = accountConfigs.getIfAvailable();
        if (incidents != null && configs != null) {
            Set<Long> accountIds = new LinkedHashSet<>();
            try {
                for (XpAccountConfig c : configs.findAll()) {
                    if (c.getCloudAccountId() != null) accountIds.add(c.getCloudAccountId());
                }
            } catch (RuntimeException e) {
                log.warn("XamAI knowledge sweep: could not list XamPulse accounts: {}", e.getClass().getSimpleName());
            }
            for (Long accountId : accountIds) {
                if (budget[0] <= 0) break;
                try {
                    List<Long> ids = incidents.candidates(accountId, since, CANDIDATES_PER_SOURCE);
                    for (Long id : withoutEntry(KnowledgeEntry.SourceType.INCIDENT, ids)) {
                        if (budget[0] <= 0) break;
                        claim(KnowledgeEntry.SourceType.INCIDENT, id, budget,
                                () -> incidents.document(id, null).flatMap(drafter::claim));
                    }
                } catch (RuntimeException e) {
                    log.warn("XamAI knowledge sweep: incidents of account {} failed: {}", accountId, e.getClass().getSimpleName());
                }
            }
        }

        if (budget[0] > 0) {
            try {
                List<Long> ids = ticketSource.candidates(since, CANDIDATES_PER_SOURCE);
                for (Long id : withoutEntry(KnowledgeEntry.SourceType.TICKET, ids)) {
                    if (budget[0] <= 0) break;
                    claim(KnowledgeEntry.SourceType.TICKET, id, budget,
                            () -> ticketSource.document(id).flatMap(drafter::claim));
                }
            } catch (RuntimeException e) {
                log.warn("XamAI knowledge sweep: tickets failed: {}", e.getClass().getSimpleName());
            }
        }
    }

    private void requeueStale(Instant now) {
        try {
            for (KnowledgeEntry e : entries.findByStatusAndCreatedAtBefore(KnowledgeEntry.Status.PENDING.name(),
                    now.minus(STALE_PENDING), PageRequest.of(0, REQUEUE_PER_RUN))) {
                try {
                    drafter.submit(e.getId());
                } catch (RuntimeException ex) {
                    log.warn("XamAI knowledge sweep: requeue of entry {} failed: {}", e.getId(), ex.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException e) {
            log.warn("XamAI knowledge sweep: could not read pending entries: {}", e.getClass().getSimpleName());
        }
    }

    private List<Long> withoutEntry(KnowledgeEntry.SourceType type, List<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        Set<Long> have = new HashSet<>(entries.findExistingSourceIds(type.name(), ids));
        return ids.stream().filter(id -> !have.contains(id)).toList();
    }

    /** One candidate; a failure is logged and the sweep goes on. Only claims that will call the model use budget. */
    private void claim(KnowledgeEntry.SourceType type, Long id, int[] budget,
                       java.util.function.Supplier<java.util.Optional<KnowledgeEntry>> work) {
        try {
            work.get().ifPresent(e -> {
                if (KnowledgeEntry.Status.PENDING.name().equals(e.getStatus())) budget[0]--;
            });
        } catch (RuntimeException e) {
            log.warn("XamAI knowledge sweep: {} {} failed: {}", type, id, e.getClass().getSimpleName());
        }
    }
}

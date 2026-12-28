package com.xammer.cloud.xamai.knowledge;

import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.Ticket;
import com.xammer.cloud.domain.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** The review-queue query on a real (H2) database: who gets drafts and whose tickets. */
@DataJpaTest
@ContextConfiguration(classes = KnowledgeEntryRepositoryQueueTest.Config.class)
@TestPropertySource(properties = {"spring.autoconfigure.exclude=", "spring.flyway.enabled=false"})
class KnowledgeEntryRepositoryQueueTest {

    @Configuration
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"com.xammer.cloud.domain", "com.xammer.cloud.xamai.knowledge"})
    @EnableJpaRepositories(basePackageClasses = KnowledgeEntryRepository.class)
    static class Config {
    }

    private static final List<String> ALL = List.of("DRAFT", "APPROVED", "REJECTED", "SKIPPED", "FAILED");

    @Autowired
    private TestEntityManager em;

    @Autowired
    private KnowledgeEntryRepository repo;

    private KnowledgeEntry entry(String type, long sourceId, Long clientId, String status) {
        KnowledgeEntry e = new KnowledgeEntry();
        e.setSourceType(type);
        e.setSourceId(sourceId);
        e.setClientId(clientId);
        e.setStatus(status);
        e.setDraftedBy("xamai");
        e.setCreatedAt(Instant.now());
        e.setUpdatedAt(Instant.now());
        return em.persist(e);
    }

    private List<Long> queue(Long clientId, boolean ticketDrafts, boolean incidentDrafts, boolean ownTicketsOnly,
                             Long userId) {
        return repo.findQueue(false, clientId, true, Set.of(-1L), ALL, null, ticketDrafts, incidentDrafts,
                        ownTicketsOnly, userId, PageRequest.of(0, 25))
                .getContent().stream().map(KnowledgeEntry::getSourceId).sorted().toList();
    }

    @Test
    void nonReviewersGetOnlyApprovedEntriesAndOnlyOfTheirOwnTickets() {
        Client a = em.persist(new Client("client-a"));
        User pat = new User("pat", "pw", a);
        pat = em.persist(pat);
        User sam = em.persist(new User("sam", "pw", a));
        Ticket mine = new Ticket();
        mine.setClient(a);
        mine.setCreator(pat);
        mine.setSubject("mine");
        mine = em.persist(mine);
        Ticket samsTicket = new Ticket();
        samsTicket.setClient(a);
        samsTicket.setCreator(sam);
        samsTicket.setSubject("sam's");
        samsTicket = em.persist(samsTicket);

        entry("TICKET", mine.getId(), a.getId(), "APPROVED");
        entry("TICKET", samsTicket.getId(), a.getId(), "APPROVED");
        entry("TICKET", mine.getId() + 1000, a.getId(), "DRAFT");
        entry("INCIDENT", 5001, a.getId(), "APPROVED");
        entry("INCIDENT", 5002, a.getId(), "DRAFT");
        entry("TICKET", 3000, a.getId() + 1, "APPROVED");
        em.flush();

        // A customer: no review role at all.
        assertThat(queue(a.getId(), false, false, true, pat.getId())).containsExactlyInAnyOrder(5001L, mine.getId());
        // An incident reviewer who is not a ticket reviewer.
        assertThat(queue(a.getId(), false, true, true, pat.getId()))
                .containsExactlyInAnyOrder(5001L, 5002L, mine.getId());
        // A ticket reviewer.
        assertThat(queue(a.getId(), true, true, false, -1L))
                .containsExactlyInAnyOrder(5001L, 5002L, mine.getId(), samsTicket.getId(), mine.getId() + 1000);
        assertThat(repo.findTicketIdsCreatedBy(pat.getId(), List.of(mine.getId(), samsTicket.getId())))
                .containsExactly(mine.getId());
    }
}

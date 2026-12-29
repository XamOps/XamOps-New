package com.xammer.cloud.repository;

import com.xammer.cloud.domain.Ticket;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface TicketRepository extends JpaRepository<Ticket, Long> {

    /** One client's tickets (XamAI reads only the signed-in user's client). */
    List<Ticket> findByClient_Id(Long clientId);


    // --- START: ADDED METHOD TO FIX 500 ERROR ---
    /**
     * Finds a ticket by its ID, and eagerly fetches its replies and the author of each reply.
     * This prevents LazyInitializationException when accessing reply.getAuthor().
     */
    // @Query("SELECT t FROM Ticket t " +
    //        "LEFT JOIN FETCH t.replies r " +
    //        "LEFT JOIN FETCH r.author " +
    //        "WHERE t.id = :ticketId")
    // Optional<Ticket> findByIdWithRepliesAndAuthors(@Param("ticketId") Long ticketId);
    @Query("SELECT DISTINCT t FROM Ticket t LEFT JOIN FETCH t.replies r LEFT JOIN FETCH r.author WHERE t.category = :category")
    List<Ticket> findAllByCategoryWithRepliesAndAuthors(@Param("category") String category);

    @Query("SELECT COUNT(t) FROM Ticket t WHERE t.category = :category AND t.status != 'CLOSED'")
    long countActiveByCategoryName(@Param("category") String category);
    @Query("SELECT t FROM Ticket t LEFT JOIN FETCH t.replies r LEFT JOIN FETCH r.author WHERE t.id = :id")
Optional<Ticket> findByIdWithRepliesAndAuthors(@Param("id") Long id);

    /**
     * Transactional on purpose. Ticket.description is @Lob over a PostgreSQL oid column, i.e. a
     * real large object, and PostgreSQL refuses to read one in auto-commit mode. Spring Data only
     * wraps SimpleJpaRepository's own CRUD methods in a transaction -- custom @Query methods like
     * this one get none -- so without this the query fails with "Unable to access lob stream" /
     * "Large Objects may not be used in auto-commit mode". Hibernate 5 did not surface this;
     * Hibernate 7 does. The transaction here is what lets Hibernate materialise the large object
     * into a String, after which callers can read it normally.
     */
    @Transactional(readOnly = true)
    @Query("SELECT t FROM Ticket t LEFT JOIN FETCH t.creator " +
           "WHERE t.status != 'CLOSED' " +
           "AND t.lastAdminReplyAt IS NOT NULL " +
           "AND t.lastAdminReplyAt <= :cutoff " +
           "AND t.reminderSentAt IS NULL")
    List<Ticket> findTicketsNeedingReminder(@Param("cutoff") LocalDateTime cutoff);

    /** Ids of tickets closed since a time, oldest close first (XamAI knowledge drafts). Ids only, so no large object is read. */
    @Transactional(readOnly = true)
    @Query("SELECT t.id FROM Ticket t WHERE t.status = 'CLOSED' AND t.closedAt >= :since ORDER BY t.closedAt ASC")
    List<Long> findClosedTicketIdsSince(@Param("since") LocalDateTime since, org.springframework.data.domain.Pageable pageable);

    // --- END: ADDED METHOD ---
}
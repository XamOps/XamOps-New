package com.xammer.cloud.xamai.knowledge;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface KnowledgeEntryRepository extends JpaRepository<KnowledgeEntry, Long> {

    Optional<KnowledgeEntry> findBySourceTypeAndSourceId(String sourceType, Long sourceId);

    /** Which of these sources already have an entry (any status). */
    @Query("select k.sourceId from KnowledgeEntry k where k.sourceType = :t and k.sourceId in :ids")
    List<Long> findExistingSourceIds(@Param("t") String sourceType, @Param("ids") Collection<Long> ids);

    List<KnowledgeEntry> findByStatusAndCreatedAtBefore(String status, Instant before, Pageable pageable);

    /** Matching candidates: approved entries of one customer and one source type, newest first. */
    List<KnowledgeEntry> findTop200ByClientIdAndSourceTypeAndStatusOrderByResolvedAtDesc(Long clientId, String sourceType,
                                                                                         String status);

    long countByCloudAccountIdAndStatusNotAndCreatedAtAfter(Long cloudAccountId, String status, Instant after);

    long countByClientIdAndCloudAccountIdIsNullAndStatusNotAndCreatedAtAfter(Long clientId, String status, Instant after);

    /**
     * The review queue. Staff see every customer; others only their client and, of entries with an account, only the
     * accounts in {@code accountIds} (pass {@code [-1]} when there are none). Entries without an account are visible
     * within the client. {@code type} null means both source types.
     *
     * <p>Statuses: ticket entries in every status only when {@code ticketDrafts}, incident entries only when
     * {@code incidentDrafts}; otherwise only APPROVED. {@code ownTicketsOnly}: ticket entries only of tickets created by
     * {@code userId}. The service re-checks every row, so this only keeps pages and totals close.
     */
    @Query(value = "select k from KnowledgeEntry k where " + QUEUE_WHERE + " order by k.updatedAt desc",
            countQuery = "select count(k) from KnowledgeEntry k where " + QUEUE_WHERE)
    Page<KnowledgeEntry> findQueue(@Param("staff") boolean staff, @Param("clientId") Long clientId,
                                   @Param("allAccounts") boolean allAccounts,
                                   @Param("accountIds") Collection<Long> accountIds,
                                   @Param("statuses") Collection<String> statuses, @Param("type") String type,
                                   @Param("ticketDrafts") boolean ticketDrafts,
                                   @Param("incidentDrafts") boolean incidentDrafts,
                                   @Param("ownTicketsOnly") boolean ownTicketsOnly, @Param("userId") Long userId,
                                   Pageable pageable);

    String QUEUE_WHERE = "(:staff = true or k.clientId = :clientId) "
            + "and (:allAccounts = true or k.cloudAccountId is null or k.cloudAccountId in :accountIds) "
            + "and k.status in :statuses and (:type is null or k.sourceType = :type) "
            + "and (k.sourceType <> 'TICKET' or :ticketDrafts = true or (k.status = 'APPROVED' "
            + "and (:ownTicketsOnly = false or k.sourceId in "
            + "(select t.id from Ticket t where t.creator.id = :userId)))) "
            + "and (k.sourceType <> 'INCIDENT' or :incidentDrafts = true or k.status = 'APPROVED')";

    /** Of these tickets, the ids created by this user. */
    @Query("select t.id from Ticket t where t.creator.id = :userId and t.id in :ids")
    List<Long> findTicketIdsCreatedBy(@Param("userId") Long userId, @Param("ids") Collection<Long> ids);
}

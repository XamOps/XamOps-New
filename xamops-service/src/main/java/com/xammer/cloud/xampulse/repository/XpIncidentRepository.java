package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpIncident;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every finder on a tenant entity carries cloudAccountId (see XamPulseRepositoryScopingTest). */
public interface XpIncidentRepository extends JpaRepository<XpIncident, Long> {
    Page<XpIncident> findByCloudAccountIdIn(Collection<Long> cloudAccountIds, Pageable pageable);
    Page<XpIncident> findByCloudAccountIdInAndStateIn(Collection<Long> cloudAccountIds, Collection<String> states, Pageable pageable);
    Page<XpIncident> findByCloudAccountIdInAndOpenedAtGreaterThanEqualAndOpenedAtLessThan(
            Collection<Long> cloudAccountIds, Instant from, Instant to, Pageable pageable);
    Page<XpIncident> findByCloudAccountIdInAndStateInAndOpenedAtGreaterThanEqualAndOpenedAtLessThan(
            Collection<Long> cloudAccountIds, Collection<String> states, Instant from, Instant to, Pageable pageable);
    List<XpIncident> findByCloudAccountIdAndStateIn(Long cloudAccountId, Collection<String> states);
    List<XpIncident> findByCloudAccountIdAndOriginAndStateIn(Long cloudAccountId, String origin, Collection<String> states);
    Optional<XpIncident> findByIdAndCloudAccountId(Long id, Long cloudAccountId);
    long countByCloudAccountIdAndStateIn(Long cloudAccountId, Collection<String> states);
    Optional<XpIncident> findByIdAndCloudAccountIdIn(Long id, Collection<Long> cloudAccountIds);

    /** One account's incidents in a state resolved since a time (XamAI knowledge drafts). */
    List<XpIncident> findByCloudAccountIdAndStateAndResolvedAtGreaterThanEqual(Long cloudAccountId, String state,
                                                                               Instant since, Pageable pageable);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update XpIncident i set i.predefinedEmailSentAt = :sentAt "
            + "where i.id = :id and i.cloudAccountId = :cloudAccountId and i.origin = 'PREDEFINED' "
            + "and i.state = 'OPEN' and i.predefinedEmailSentAt is null")
    int claimPredefinedEmail(@Param("cloudAccountId") Long cloudAccountId, @Param("id") Long id,
                             @Param("sentAt") java.time.Instant sentAt);
    /** As {@link #claimPredefinedEmail} for SECURITY incidents: one email per OPEN phase (unack clears the column). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update XpIncident i set i.predefinedEmailSentAt = :sentAt "
            + "where i.id = :id and i.cloudAccountId = :cloudAccountId and i.origin = 'SECURITY' "
            + "and i.state = 'OPEN' and i.predefinedEmailSentAt is null")
    int claimSecurityEmail(@Param("cloudAccountId") Long cloudAccountId, @Param("id") Long id,
                           @Param("sentAt") java.time.Instant sentAt);
    /** Undoes this claim (same account, incident and claim time) after its send failed, so Security Center emails the finding. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update XpIncident i set i.predefinedEmailSentAt = null "
            + "where i.id = :id and i.cloudAccountId = :cloudAccountId and i.origin = 'SECURITY' "
            + "and i.predefinedEmailSentAt = :sentAt")
    int releaseSecurityEmail(@Param("cloudAccountId") Long cloudAccountId, @Param("id") Long id,
                             @Param("sentAt") java.time.Instant sentAt);
    /** Of one account's incidents with these ids, those whose one email was claimed (Security Center leaves their findings out). */
    List<XpIncident> findByCloudAccountIdAndIdInAndPredefinedEmailSentAtIsNotNull(Long cloudAccountId, Collection<Long> ids);
    Page<XpIncident> findByCloudAccountIdInAndOrigin(Collection<Long> cloudAccountIds, String origin, Pageable pageable);
    Page<XpIncident> findByCloudAccountIdInAndOriginAndStateIn(Collection<Long> cloudAccountIds, String origin,
                                                               Collection<String> states, Pageable pageable);
}

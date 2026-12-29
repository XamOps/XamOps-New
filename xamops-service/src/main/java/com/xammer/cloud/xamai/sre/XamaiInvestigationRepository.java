package com.xammer.cloud.xamai.sre;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface XamaiInvestigationRepository extends JpaRepository<XamaiInvestigation, Long> {

    Optional<XamaiInvestigation> findByIncidentId(Long incidentId);

    List<XamaiInvestigation> findByIncidentIdIn(Collection<Long> incidentIds);

    long countByCloudAccountIdAndCreatedAtAfter(Long cloudAccountId, Instant after);

    List<XamaiInvestigation> findByStatusIn(Collection<String> statuses);

    /** Investigations of this account created after {@code after} whose incident (of the same account) is a SECURITY one. */
    @Query("select count(i) from XamaiInvestigation i, XpIncident x "
            + "where i.cloudAccountId = :cloudAccountId and i.createdAt > :after "
            + "and x.id = i.incidentId and x.cloudAccountId = :cloudAccountId and x.origin = 'SECURITY'")
    long countSecurityByCloudAccountIdSince(@Param("cloudAccountId") Long cloudAccountId, @Param("after") Instant after);
}

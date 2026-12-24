package com.xammer.cloud.xamai.sre;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface XamaiInvestigationRepository extends JpaRepository<XamaiInvestigation, Long> {

    Optional<XamaiInvestigation> findByIncidentId(Long incidentId);

    List<XamaiInvestigation> findByIncidentIdIn(Collection<Long> incidentIds);

    long countByCloudAccountIdAndCreatedAtAfter(Long cloudAccountId, Instant after);

    List<XamaiInvestigation> findByStatusIn(Collection<String> statuses);
}

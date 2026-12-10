package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpAgent;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Every finder on a tenant entity carries cloudAccountId (see XamPulseRepositoryScopingTest). */
public interface XpAgentRepository extends JpaRepository<XpAgent, Long> {
    List<XpAgent> findByCloudAccountId(Long cloudAccountId);
    Optional<XpAgent> findByCloudAccountIdAndInstanceId(Long cloudAccountId, String instanceId);

    /** When a server last reported, as the staged rollout's health check sees it: no tenant data beyond the AWS account ID. */
    interface RolloutSample {
        String getAwsAccountId();
        String getInstanceId();
        Instant getLastSeenAt();
    }

    /**
     * System-wide on purpose (listed in XamPulseRepositoryScopingTest): the staged rollout compares the servers on a new
     * agent release with all the others. Servers paused or revoked by an administrator are left out.
     */
    @Query("select c.awsAccountId as awsAccountId, a.instanceId as instanceId, a.lastSeenAt as lastSeenAt "
            + "from XpAgent a, com.xammer.cloud.domain.CloudAccount c where c.id = a.cloudAccountId "
            + "and a.lastSeenAt >= :since and a.state not in ('PAUSED', 'REVOKED')")
    List<RolloutSample> findSeenSinceForReleaseRollout(@Param("since") Instant since);

    /**
     * Marks the account's servers that the incident cleanup found terminated or gone, so alert checks stop watching
     * them. Servers already marked keep their first time.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update XpAgent a set a.goneAt = :goneAt where a.cloudAccountId = :cloudAccountId "
            + "and a.instanceId in :instanceIds and a.goneAt is null")
    int markGone(@Param("cloudAccountId") Long cloudAccountId, @Param("instanceIds") Collection<String> instanceIds,
                 @Param("goneAt") Instant goneAt);
}

package com.xammer.cloud.repository;

import com.xammer.cloud.domain.Ec2RightsizingRealized;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

/**
 * Realized EC2 rightsizing savings. Every method takes {@code cloudAccountId}, so no caller can
 * issue an unscoped read.
 */
@Repository
public interface Ec2RightsizingRealizedRepository extends JpaRepository<Ec2RightsizingRealized, Long> {

    /** Whether this exact change was already recorded, so it is never counted twice. */
    boolean existsByCloudAccountIdAndInstanceIdAndOldTypeAndNewType(
            Long cloudAccountId, String instanceId, String oldType, String newType);

    /** One account's rows detected in {@code [from, to)}, newest first. */
    List<Ec2RightsizingRealized> findByCloudAccountIdAndDetectedAtGreaterThanEqualAndDetectedAtLessThanOrderByDetectedAtDesc(
            Long cloudAccountId, Instant from, Instant to);
}

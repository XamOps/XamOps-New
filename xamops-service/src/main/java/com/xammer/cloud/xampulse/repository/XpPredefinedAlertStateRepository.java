package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Every finder on a tenant entity carries cloudAccountId (see XamPulseRepositoryScopingTest). */
public interface XpPredefinedAlertStateRepository extends JpaRepository<XpPredefinedAlertState, Long> {
    Optional<XpPredefinedAlertState> findByCloudAccountIdAndConditionKeyAndResourceKey(
            Long cloudAccountId, String conditionKey, String resourceKey);
    List<XpPredefinedAlertState> findByCloudAccountId(Long cloudAccountId);
}

package com.xammer.cloud.repository;

import com.xammer.cloud.domain.FeatureConnection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Tenant routed like {@link CloudAccountRepository}. Read only by the {@code aws.connection} package. */
@Repository
public interface FeatureConnectionRepository extends JpaRepository<FeatureConnection, Long> {
    Optional<FeatureConnection> findByCloudAccountIdAndFeature(Long cloudAccountId, String feature);

    List<FeatureConnection> findByCloudAccountIdInAndFeature(Collection<Long> cloudAccountIds, String feature);

    List<FeatureConnection> findByFeatureAndStateIn(String feature, Collection<String> states);

    @Transactional
    long deleteByCloudAccountId(Long cloudAccountId);
}

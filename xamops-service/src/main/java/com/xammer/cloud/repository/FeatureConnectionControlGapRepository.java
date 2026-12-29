package com.xammer.cloud.repository;
import com.xammer.cloud.domain.FeatureConnectionControlGap;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.Optional;
/** Tenant routed like {@link FeatureConnectionRepository}. */
@Repository
public interface FeatureConnectionControlGapRepository extends JpaRepository<FeatureConnectionControlGap, Long> {
    Optional<FeatureConnectionControlGap> findFirstByCloudAccountIdAndFeatureAndEndedAtIsNull(Long cloudAccountId, String feature);
}

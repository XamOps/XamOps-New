package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every finder on a tenant entity carries cloudAccountId (see XamPulseRepositoryScopingTest). */
public interface XpAccountConfigRepository extends JpaRepository<XpAccountConfig, Long> {
    Optional<XpAccountConfig> findByCloudAccountId(Long cloudAccountId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from XpAccountConfig c where c.cloudAccountId = :cloudAccountId")
    Optional<XpAccountConfig> findByCloudAccountIdForUpdate(@Param("cloudAccountId") Long cloudAccountId);

    List<XpAccountConfig> findByCloudAccountIdIn(Collection<Long> cloudAccountIds);
}

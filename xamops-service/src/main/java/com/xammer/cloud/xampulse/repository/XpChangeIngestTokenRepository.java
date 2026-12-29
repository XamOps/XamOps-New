package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpChangeIngestToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Change ingest tokens. Every finder carries the tenant except {@link #findByTokenHashAndRevokedAtIsNull}: the ingest
 * endpoint has no account yet and learns it from the token row it finds by hash.
 */
public interface XpChangeIngestTokenRepository extends JpaRepository<XpChangeIngestToken, Long> {
    Optional<XpChangeIngestToken> findByTokenHashAndRevokedAtIsNull(String tokenHash);
    List<XpChangeIngestToken> findByCloudAccountIdAndRevokedAtIsNullOrderByCreatedAtDesc(Long cloudAccountId);
    long countByCloudAccountIdAndRevokedAtIsNull(Long cloudAccountId);
    Optional<XpChangeIngestToken> findByIdAndCloudAccountIdIn(Long id, Collection<Long> cloudAccountIds);
    /**
     * Records a token's last use without touching its other columns, and only while it is active: a revoke that
     * commits at the same moment is never written back to active. Returns the rows updated (0 once revoked).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update XpChangeIngestToken t set t.lastUsedAt = :usedAt where t.id = :id and t.revokedAt is null")
    int touchLastUsed(@Param("id") Long id, @Param("usedAt") Instant usedAt);
}

package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpChangeIngestToken;
import org.springframework.data.jpa.repository.JpaRepository;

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
}

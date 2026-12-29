package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpHostSecurityAllow;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** Host security allow-list entries. Every finder carries the tenant. */
public interface XpHostSecurityAllowRepository extends JpaRepository<XpHostSecurityAllow, Long> {

    List<XpHostSecurityAllow> findByCloudAccountIdOrderByKindAscValueAsc(Long cloudAccountId);

    long deleteByCloudAccountId(Long cloudAccountId);
}

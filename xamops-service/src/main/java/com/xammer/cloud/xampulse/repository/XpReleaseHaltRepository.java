package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpReleaseHalt;
import org.springframework.data.jpa.repository.JpaRepository;

/** Halted agent releases (staged rollout). System-wide: no tenant column. */
public interface XpReleaseHaltRepository extends JpaRepository<XpReleaseHalt, String> {
}

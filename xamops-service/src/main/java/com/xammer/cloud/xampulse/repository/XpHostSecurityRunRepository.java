package com.xammer.cloud.xampulse.repository;
import com.xammer.cloud.xampulse.domain.XpHostSecurityRun;
import org.springframework.data.jpa.repository.JpaRepository;
/** The latest host security rule run per account; the id is the tenant key (cloud_account_id). */
public interface XpHostSecurityRunRepository extends JpaRepository<XpHostSecurityRun, Long> {
}

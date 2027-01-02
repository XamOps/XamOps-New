package com.xammer.cloud.repository;

import com.xammer.cloud.domain.DbFindingStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface DbFindingStatusRepository extends JpaRepository<DbFindingStatus, Long> {

    List<DbFindingStatus> findByCloudAccountId(Long cloudAccountId);

    Optional<DbFindingStatus> findByCloudAccountIdAndFixId(Long cloudAccountId, String fixId);
}

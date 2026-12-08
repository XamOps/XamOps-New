package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface XpPredefinedAlertSettingRepository extends JpaRepository<XpPredefinedAlertSetting, Long> {

    List<XpPredefinedAlertSetting> findByCloudAccountId(Long cloudAccountId);

    Optional<XpPredefinedAlertSetting> findByCloudAccountIdAndConditionKey(Long cloudAccountId, String conditionKey);
}

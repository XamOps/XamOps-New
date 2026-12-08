package com.xammer.billops.repository;

import com.xammer.billops.domain.AccountPrivatePricingRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface AccountPrivatePricingRuleRepository extends JpaRepository<AccountPrivatePricingRule, Long> {

    /** One account's saved rates, in the order they were saved, which is the order they apply in. */
    List<AccountPrivatePricingRule> findByCloudAccountIdOrderByIdAsc(Long cloudAccountId);
}

package com.xammer.billops.repository;

import com.xammer.billops.domain.AccountDefaultDiscount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface AccountDefaultDiscountRepository extends JpaRepository<AccountDefaultDiscount, Long> {

    /** The default discount for one cloud account, if one is set. */
    Optional<AccountDefaultDiscount> findByCloudAccountId(Long cloudAccountId);
}

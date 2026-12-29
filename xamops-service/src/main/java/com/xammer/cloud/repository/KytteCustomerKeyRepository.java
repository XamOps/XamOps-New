package com.xammer.cloud.repository;

import com.xammer.cloud.domain.KytteCustomerKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface KytteCustomerKeyRepository extends JpaRepository<KytteCustomerKey, Long> {
    List<KytteCustomerKey> findByCustomerIdOrderByCreatedAtDesc(Long customerId);

    List<KytteCustomerKey> findByRevokedAtIsNull();

    long countByCustomerIdAndRevokedAtIsNull(Long customerId);

    Optional<KytteCustomerKey> findByIdAndCustomerId(Long id, Long customerId);
}

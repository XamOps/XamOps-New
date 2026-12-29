package com.xammer.cloud.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Optional;

import com.xammer.cloud.domain.KytteCustomer;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface KytteCustomerRepository extends JpaRepository<KytteCustomer, Long> {
    List<KytteCustomer> findAllByOrderByNameAsc();

    boolean existsByNameIgnoreCase(String name);

    /**
     * The customer, with its row locked until the transaction ends. Every write to a customer or its keys takes
     * this first, so two requests cannot both pass the agent-key limit or race a status change.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from KytteCustomer c where c.id = :id")
    Optional<KytteCustomer> findByIdForUpdate(@Param("id") Long id);
}

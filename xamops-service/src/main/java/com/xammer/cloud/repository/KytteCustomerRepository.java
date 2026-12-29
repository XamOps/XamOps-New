package com.xammer.cloud.repository;

import com.xammer.cloud.domain.KytteCustomer;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface KytteCustomerRepository extends JpaRepository<KytteCustomer, Long> {
    List<KytteCustomer> findAllByOrderByNameAsc();

    boolean existsByNameIgnoreCase(String name);
}

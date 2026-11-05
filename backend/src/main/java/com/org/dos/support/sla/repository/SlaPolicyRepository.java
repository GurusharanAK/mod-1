package com.org.dos.support.sla.repository;

import com.org.dos.support.sla.model.SlaPolicy;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository for SlaPolicy entity.
 * Traceability: FR-14, FR-38
 */
@Repository
public interface SlaPolicyRepository extends JpaRepository<SlaPolicy, Long> {

    Optional<SlaPolicy> findByIsDefaultTrue();

    Optional<SlaPolicy> findByPolicyNameIgnoreCase(String policyName);
}

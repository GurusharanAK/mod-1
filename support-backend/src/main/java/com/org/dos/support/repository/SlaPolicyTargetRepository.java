package com.org.dos.support.repository;

import com.org.dos.support.entity.SlaPolicyTarget;
import com.org.dos.support.enums.TicketPriority;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository for SlaPolicyTarget entity.
 * Traceability: FR-14
 */
@Repository
public interface SlaPolicyTargetRepository extends JpaRepository<SlaPolicyTarget, Long> {

    Optional<SlaPolicyTarget> findByPolicyIdAndPriority(Long policyId, TicketPriority priority);
}

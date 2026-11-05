package com.org.dos.support.triage.repository;

import com.org.dos.support.triage.model.TicketAiOverride;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Repository for AI override records.
 * Traceability: FR-10
 */
@Repository
public interface TicketAiOverrideRepository extends JpaRepository<TicketAiOverride, Long> {

    List<TicketAiOverride> findByTicketIdOrderByCreatedAtDesc(Long ticketId);
}

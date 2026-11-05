package com.org.dos.support.triage.repository;

import com.org.dos.support.triage.model.TicketAiTriage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository for AI triage results.
 * Traceability: FR-09, FR-29
 */
@Repository
public interface TicketAiTriageRepository extends JpaRepository<TicketAiTriage, Long> {

    Optional<TicketAiTriage> findByTicketId(Long ticketId);
}

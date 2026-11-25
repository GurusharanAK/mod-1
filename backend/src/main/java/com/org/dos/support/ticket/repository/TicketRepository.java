package com.org.dos.support.ticket.repository;

import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository for Ticket entity.
 * Traceability: FR-01, FR-04, FR-35, FR-36
 */
@Repository
public interface TicketRepository extends JpaRepository<Ticket, Long>, JpaSpecificationExecutor<Ticket> {

    Optional<Ticket> findByTicketNumber(String ticketNumber);

    boolean existsByTicketNumber(String ticketNumber);

    Page<Ticket> findByRequesterIdOrderByCreatedAtDesc(Long requesterId, Pageable pageable);

    Page<Ticket> findByStatusOrderByCreatedAtDesc(TicketStatus status, Pageable pageable);

    @Query("SELECT COUNT(t) FROM Ticket t WHERE t.ticketNumber LIKE :prefix%")
    long countByTicketNumberPrefix(@Param("prefix") String prefix);

    java.util.List<Ticket> findByStatusIn(java.util.Collection<TicketStatus> statuses);

    Page<Ticket> findByStatusIn(java.util.Collection<TicketStatus> statuses, Pageable pageable);

    java.util.List<Ticket> findByStatusAndAutoClosureDeadlineLessThanEqual(TicketStatus status, java.time.Instant deadline);

    java.util.List<Ticket> findByStatusAndPendingRequesterSinceLessThanEqual(TicketStatus status, java.time.Instant threshold);

    java.util.List<Ticket> findByStatusAndClosedAtLessThanEqual(TicketStatus status, java.time.Instant closedBefore);
}

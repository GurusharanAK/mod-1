package com.org.dos.support.integration.repository;

import com.org.dos.support.integration.model.TicketAssignmentHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface TicketAssignmentHistoryRepository extends JpaRepository<TicketAssignmentHistory, Long> {
    List<TicketAssignmentHistory> findByTicketIdOrderByAssignedAtDesc(Long ticketId);
}

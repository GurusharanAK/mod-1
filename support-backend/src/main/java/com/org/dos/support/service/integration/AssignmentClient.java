package com.org.dos.support.service.integration;

import com.org.dos.support.dto.AssignmentDispatchResult;
import com.org.dos.support.entity.Ticket;

/**
 * Interface for dispatching classified tickets to external Assignment System.
 * Traceability: FR-11, FR-12, §8
 */
public interface AssignmentClient {
    AssignmentDispatchResult dispatchTicket(Ticket ticket, String idempotencyKey);
}

package com.org.dos.support.integration.assignment.client;

import com.org.dos.support.ticket.model.Ticket;

/**
 * Interface for dispatching classified tickets to external Assignment System.
 * Traceability: FR-11, FR-12, §8
 */
public interface AssignmentClient {
    AssignmentDispatchResult dispatchTicket(Ticket ticket, String idempotencyKey);
}

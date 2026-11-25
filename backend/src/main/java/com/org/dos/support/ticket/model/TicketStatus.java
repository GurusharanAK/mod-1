package com.org.dos.support.ticket.model;

/**
 * Exact 12-state SRS v1.2 Ticket Lifecycle states (14 enum values including sub-states
 * DUPLICATE and REJECTED / TRIAGE / MANUAL_TRIAGE).
 * Traceability: FR-05, FR-07, FR-17, FR-18, FR-19
 */
public enum TicketStatus {
    SUBMITTED,
    TRIAGE,
    MANUAL_TRIAGE,
    CLASSIFIED,
    ASSIGNMENT_PENDING,
    ASSIGNED,
    IN_PROGRESS,
    PENDING_REQUESTER,
    RESOLVED,
    CLOSED,
    REOPENED,
    CANCELLED,
    DUPLICATE,
    REJECTED
}

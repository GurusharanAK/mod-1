package com.org.dos.support.ticket.model;

/**
 * Ticket lifecycle statuses.
 * Note: 'SLA at Risk' is treated as an indicator flag/event (is_sla_at_risk),
 * strictly separated from lifecycle state per SRS §4.1 / v1.1.
 * Traceability: FR-13, FR-18, FR-32, FR-33, FR-34
 */
public enum TicketStatus {
    NEW,
    TRIAGED,
    MANUAL_TRIAGE,
    ASSIGNED,
    IN_PROGRESS,
    PENDING_REQUESTER,
    RESOLVED,
    CONFIRMED,
    CLOSED,
    REOPENED,
    CANCELLED,
    DUPLICATE,
    REJECTED
}

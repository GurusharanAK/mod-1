package com.org.dos.support.ticket.model;

/**
 * Ticket submission types.
 * Traceability: FR-01, FR-06
 */
public enum TicketType {
    BUG("Software Defect"),
    SERVICE_REQUEST("Service Request"),
    INCIDENT("Operational Incident");

    private final String description;

    TicketType(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}

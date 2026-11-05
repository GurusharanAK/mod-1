package com.org.dos.support.ticket.model;

/**
 * Standard priority scale for tickets.
 * Traceability: FR-08, FR-14, FR-15
 */
public enum TicketPriority {
    P1("Critical"),
    P2("High"),
    P3("Medium"),
    P4("Low");

    private final String label;

    TicketPriority(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}

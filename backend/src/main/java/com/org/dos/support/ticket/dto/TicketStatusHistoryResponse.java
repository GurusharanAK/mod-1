package com.org.dos.support.ticket.dto;

import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketStatusHistory;

import java.time.Instant;

/**
 * Representation of a lifecycle transition audit record.
 * Traceability: FR-13
 */
public record TicketStatusHistoryResponse(
        Long id,
        TicketStatus fromStatus,
        TicketStatus toStatus,
        String actorName,
        String actorType,
        String transitionReason,
        Instant createdAt
) {
    public static TicketStatusHistoryResponse fromEntity(TicketStatusHistory h) {
        return new TicketStatusHistoryResponse(
                h.getId(),
                h.getFromStatus(),
                h.getToStatus(),
                h.getActor() != null ? h.getActor().getFullName() : "System",
                h.getActorType(),
                h.getTransitionReason(),
                h.getCreatedAt()
        );
    }
}

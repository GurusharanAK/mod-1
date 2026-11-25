package com.org.dos.support.ticket.dto;

import com.org.dos.support.ticket.model.Ticket;

/**
 * Immutable requester snapshot details embedded in ticket responses.
 * Traceability: FR-03, P1 §3.1
 */
public record RequesterInfoResponse(
        Long id,
        String empId,
        String name,
        String email,
        String department,
        String location,
        String manager,
        String contactPhone
) {
    public RequesterInfoResponse(
            Long id,
            String empId,
            String name,
            String email,
            String department,
            String location,
            String manager) {
        this(id, empId, name, email, department, location, manager, null);
    }

    public static RequesterInfoResponse fromTicket(Ticket ticket) {
        return new RequesterInfoResponse(
                ticket.getRequester().getId(),
                ticket.getRequesterEmpId(),
                ticket.getRequesterName(),
                ticket.getRequesterEmail(),
                ticket.getRequesterDepartment(),
                ticket.getRequesterLocation(),
                ticket.getRequesterManager(),
                ticket.getRequesterPhone()
        );
    }
}

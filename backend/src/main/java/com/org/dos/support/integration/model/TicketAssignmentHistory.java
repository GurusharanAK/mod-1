package com.org.dos.support.integration.model;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.ticket.model.Ticket;
import jakarta.persistence.*;
import java.time.Instant;

/**
 * Audit history entity tracking ticket assignment, ownership delegation, and reassignments.
 * Traceability: FR-11, FR-12, FR-17, §7
 */
@Entity
@Table(name = "ticket_assignment_history")
public class TicketAssignmentHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "ticket_id", nullable = false)
    private Ticket ticket;

    @Column(name = "assigned_team", length = 100)
    private String assignedTeam;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assigned_user_id")
    private User assignedUser;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assigned_by", nullable = false)
    private User assignedBy;

    @Column(name = "reassignment_reason", length = 500)
    private String reassignmentReason;

    @Column(name = "assigned_at", nullable = false, updatable = false)
    private Instant assignedAt = Instant.now();

    public TicketAssignmentHistory() {
    }

    public TicketAssignmentHistory(Ticket ticket, String assignedTeam, User assignedUser, User assignedBy, String reassignmentReason) {
        this.ticket = ticket;
        this.assignedTeam = assignedTeam;
        this.assignedUser = assignedUser;
        this.assignedBy = assignedBy;
        this.reassignmentReason = reassignmentReason;
        this.assignedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Ticket getTicket() {
        return ticket;
    }

    public void setTicket(Ticket ticket) {
        this.ticket = ticket;
    }

    public String getAssignedTeam() {
        return assignedTeam;
    }

    public void setAssignedTeam(String assignedTeam) {
        this.assignedTeam = assignedTeam;
    }

    public User getAssignedUser() {
        return assignedUser;
    }

    public void setAssignedUser(User assignedUser) {
        this.assignedUser = assignedUser;
    }

    public User getAssignedBy() {
        return assignedBy;
    }

    public void setAssignedBy(User assignedBy) {
        this.assignedBy = assignedBy;
    }

    public String getReassignmentReason() {
        return reassignmentReason;
    }

    public void setReassignmentReason(String reassignmentReason) {
        this.reassignmentReason = reassignmentReason;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }
}

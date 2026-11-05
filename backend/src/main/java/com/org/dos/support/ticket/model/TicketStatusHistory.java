package com.org.dos.support.ticket.model;

import com.org.dos.support.auth.model.User;
import jakarta.persistence.*;
import java.time.Instant;

/**
 * Entity maintaining the complete audit trail of ticket lifecycle state transitions.
 * Traceability: FR-13, FR-18
 */
@Entity
@Table(name = "ticket_status_history", indexes = {
        @Index(name = "idx_status_hist_ticket", columnList = "ticket_id")
})
public class TicketStatusHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false)
    private Ticket ticket;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", nullable = false, length = 50)
    private TicketStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, length = 50)
    private TicketStatus toStatus;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "actor_id", nullable = false)
    private User actor;

    @Column(name = "actor_type", nullable = false, length = 50)
    private String actorType = "USER"; // USER, SYSTEM, INTEGRATION

    @Column(name = "transition_reason", nullable = false, length = 500)
    private String transitionReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public TicketStatusHistory() {}

    public TicketStatusHistory(
            Ticket ticket,
            TicketStatus fromStatus,
            TicketStatus toStatus,
            User actor,
            String actorType,
            String transitionReason) {
        this.ticket = ticket;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.actor = actor;
        this.actorType = actorType != null ? actorType : "USER";
        this.transitionReason = transitionReason;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Ticket getTicket() { return ticket; }
    public void setTicket(Ticket ticket) { this.ticket = ticket; }

    public TicketStatus getFromStatus() { return fromStatus; }
    public void setFromStatus(TicketStatus fromStatus) { this.fromStatus = fromStatus; }

    public TicketStatus getToStatus() { return toStatus; }
    public void setToStatus(TicketStatus toStatus) { this.toStatus = toStatus; }

    public User getActor() { return actor; }
    public void setActor(User actor) { this.actor = actor; }

    public String getActorType() { return actorType; }
    public void setActorType(String actorType) { this.actorType = actorType; }

    public String getTransitionReason() { return transitionReason; }
    public void setTransitionReason(String transitionReason) { this.transitionReason = transitionReason; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}

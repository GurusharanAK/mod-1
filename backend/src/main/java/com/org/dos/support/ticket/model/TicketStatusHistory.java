package com.org.dos.support.ticket.model;

import com.org.dos.support.auth.model.User;
import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * Immutable append-only entity maintaining the complete audit trail of ticket lifecycle state transitions.
 * Traceability: FR-13, FR-18, §3.3
 */
@Entity
@Immutable
@Table(name = "ticket_status_history", indexes = {
        @Index(name = "idx_status_hist_ticket", columnList = "ticket_id")
})
public class TicketStatusHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false, updatable = false)
    private Ticket ticket;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "from_status", nullable = false, updatable = false, length = 50)
    private TicketStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "to_status", nullable = false, updatable = false, length = 50)
    private TicketStatus toStatus;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "actor_id", nullable = false, updatable = false)
    private User actor;

    @Column(name = "actor_type", nullable = false, updatable = false, length = 50)
    private String actorType = "USER"; // USER, SYSTEM, INTEGRATION

    @Column(name = "transition_reason", nullable = false, updatable = false, length = 500)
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
    public Ticket getTicket() { return ticket; }
    public TicketStatus getFromStatus() { return fromStatus; }
    public TicketStatus getToStatus() { return toStatus; }
    public User getActor() { return actor; }
    public String getActorType() { return actorType; }
    public String getTransitionReason() { return transitionReason; }
    public Instant getCreatedAt() { return createdAt; }
}

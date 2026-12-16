package com.org.dos.support.sla.model;

import com.org.dos.support.ticket.model.Ticket;
import jakarta.persistence.*;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Idempotent SLA warning/breach audit record per ticket, target type, and threshold.
 * Traceability: FR-15, FR-16, §3.3
 */
@Entity
@Table(name = "sla_breach_events", uniqueConstraints = {
        @UniqueConstraint(name = "uk_sla_breach_idempotent",
                columnNames = {"ticket_id", "event_type", "target_type", "threshold_pct"})
})
public class SlaBreachEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Ticket ticket;

    @Column(name = "sla_policy_id")
    private Long slaPolicyId;

    @Column(name = "event_type", nullable = false, length = 30)
    private String eventType; // WARNING, BREACH

    @Column(name = "target_type", nullable = false, length = 20)
    private String targetType; // RESPONSE, RESOLUTION

    @Column(name = "threshold_pct", nullable = false)
    private Integer thresholdPct;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "escalation_action", length = 255)
    private String escalationAction;

    public SlaBreachEvent() {}

    public SlaBreachEvent(
            Ticket ticket,
            Long slaPolicyId,
            String eventType,
            String targetType,
            Integer thresholdPct,
            String escalationAction) {
        this.ticket = ticket;
        this.slaPolicyId = slaPolicyId;
        this.eventType = eventType;
        this.targetType = targetType;
        this.thresholdPct = thresholdPct != null ? thresholdPct : 100;
        this.escalationAction = escalationAction;
        this.occurredAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    public Long getId() { return id; }
    public Ticket getTicket() { return ticket; }
    public Long getSlaPolicyId() { return slaPolicyId; }
    public String getEventType() { return eventType; }
    public String getTargetType() { return targetType; }
    public Integer getThresholdPct() { return thresholdPct; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getEscalationAction() { return escalationAction; }
}

package com.org.dos.support.triage.model;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.ticket.model.Ticket;
import jakarta.persistence.*;
import java.time.Instant;

/**
 * Entity tracking human agent overrides of AI recommendations with mandatory justifications.
 * Traceability: FR-10
 */
@Entity
@Table(name = "ticket_ai_overrides")
public class TicketAiOverride {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false)
    private Ticket ticket;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "overridden_by", nullable = false)
    private User overriddenBy;

    @Column(name = "field_name", nullable = false, length = 50)
    private String fieldName;

    @Column(name = "original_value", nullable = false, length = 255)
    private String originalValue;

    @Column(name = "new_value", nullable = false, length = 255)
    private String newValue;

    @Column(name = "override_reason", nullable = false, length = 500)
    private String overrideReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public TicketAiOverride() {}

    public TicketAiOverride(Ticket ticket, User overriddenBy, String fieldName, String originalValue, String newValue, String overrideReason) {
        this.ticket = ticket;
        this.overriddenBy = overriddenBy;
        this.fieldName = fieldName;
        this.originalValue = originalValue;
        this.newValue = newValue;
        this.overrideReason = overrideReason;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Ticket getTicket() { return ticket; }
    public void setTicket(Ticket ticket) { this.ticket = ticket; }

    public User getOverriddenBy() { return overriddenBy; }
    public void setOverriddenBy(User overriddenBy) { this.overriddenBy = overriddenBy; }

    public String getFieldName() { return fieldName; }
    public void setFieldName(String fieldName) { this.fieldName = fieldName; }

    public String getOriginalValue() { return originalValue; }
    public void setOriginalValue(String originalValue) { this.originalValue = originalValue; }

    public String getNewValue() { return newValue; }
    public void setNewValue(String newValue) { this.newValue = newValue; }

    public String getOverrideReason() { return overrideReason; }
    public void setOverrideReason(String overrideReason) { this.overrideReason = overrideReason; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}

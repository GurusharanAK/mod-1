package com.org.dos.support.notification.model;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * Configurable notification rule mapping lifecycle/SLA events to delivery channels.
 * Traceability: FR-25, FR-38, §3.5
 */
@Entity
@Table(name = "notification_rules")
public class NotificationRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_name", nullable = false, length = 100)
    private String ruleName;

    @Column(name = "event_type", nullable = false, length = 60)
    private String eventType;

    @Column(name = "channel", nullable = false, length = 30)
    private String channel; // EMAIL, WEBHOOK

    @Column(name = "recipient_spec", nullable = false, length = 255)
    private String recipientSpec; // REQUESTER, ASSIGNEE, ADMINS, email, or webhook URL

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public NotificationRule() {}

    public NotificationRule(String ruleName, String eventType, String channel, String recipientSpec, boolean active) {
        this.ruleName = ruleName;
        this.eventType = eventType;
        this.channel = channel;
        this.recipientSpec = recipientSpec;
        this.active = active;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getRuleName() { return ruleName; }
    public void setRuleName(String ruleName) { this.ruleName = ruleName; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public String getChannel() { return channel; }
    public void setChannel(String channel) { this.channel = channel; }
    public String getRecipientSpec() { return recipientSpec; }
    public void setRecipientSpec(String recipientSpec) { this.recipientSpec = recipientSpec; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public Instant getCreatedAt() { return createdAt; }
}

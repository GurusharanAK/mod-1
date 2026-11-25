package com.org.dos.support.notification.model;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * Persistent record of notification delivery attempts across Email & Webhook channels.
 * Traceability: FR-25, §3.5
 */
@Entity
@Table(name = "notification_deliveries")
public class NotificationDelivery {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ticket_id")
    private Long ticketId;

    @Column(name = "rule_id")
    private Long ruleId;

    @Column(name = "event_type", nullable = false, length = 60)
    private String eventType;

    @Column(name = "channel", nullable = false, length = 30)
    private String channel;

    @Column(name = "recipient", nullable = false, length = 255)
    private String recipient;

    @Column(name = "subject", length = 255)
    private String subject;

    @Column(name = "payload", nullable = false, columnDefinition = "TEXT")
    private String payload;

    @Column(name = "status", nullable = false, length = 30)
    private String status; // SENT, FAILED, SKIPPED

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public NotificationDelivery() {}

    public NotificationDelivery(
            Long ticketId,
            Long ruleId,
            String eventType,
            String channel,
            String recipient,
            String subject,
            String payload,
            String status,
            String errorMessage,
            Instant sentAt) {
        this.ticketId = ticketId;
        this.ruleId = ruleId;
        this.eventType = eventType;
        this.channel = channel;
        this.recipient = recipient;
        this.subject = subject;
        this.payload = payload;
        this.status = status;
        this.errorMessage = errorMessage;
        this.sentAt = sentAt;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getTicketId() { return ticketId; }
    public Long getRuleId() { return ruleId; }
    public String getEventType() { return eventType; }
    public String getChannel() { return channel; }
    public String getRecipient() { return recipient; }
    public String getSubject() { return subject; }
    public String getPayload() { return payload; }
    public String getStatus() { return status; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getSentAt() { return sentAt; }
    public Instant getCreatedAt() { return createdAt; }
}

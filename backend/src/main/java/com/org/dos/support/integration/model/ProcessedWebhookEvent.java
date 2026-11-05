package com.org.dos.support.integration.model;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Entity for tracking inbound webhook event idempotency keys to ensure exactly-once processing.
 * Traceability: FR-12, FR-22, §8.1
 */
@Entity
@Table(name = "processed_webhook_events")
public class ProcessedWebhookEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 100)
    private String idempotencyKey;

    @Column(name = "source_system", nullable = false, length = 50)
    private String sourceSystem;

    @Column(name = "processed_at", nullable = false, updatable = false)
    private Instant processedAt = Instant.now();

    public ProcessedWebhookEvent() {
    }

    public ProcessedWebhookEvent(String idempotencyKey, String sourceSystem) {
        this.idempotencyKey = idempotencyKey;
        this.sourceSystem = sourceSystem;
        this.processedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public String getSourceSystem() {
        return sourceSystem;
    }

    public void setSourceSystem(String sourceSystem) {
        this.sourceSystem = sourceSystem;
    }

    public Instant getProcessedAt() {
        return processedAt;
    }
}

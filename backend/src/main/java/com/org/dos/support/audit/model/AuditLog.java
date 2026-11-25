package com.org.dos.support.audit.model;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Append-only audit entity secured with cryptographic SHA-256 hash chaining.
 * Strictly immutable once inserted via single atomic INSERT.
 * Traceability: FR-26, NFR-06, §7, §3.4
 */
@Entity
@Immutable
@Table(name = "audit_log", indexes = {
        @Index(name = "idx_audit_entity", columnList = "entity_type, entity_id"),
        @Index(name = "idx_audit_created", columnList = "created_at")
})
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_uuid", nullable = false, updatable = false, unique = true, length = 36)
    private String eventUuid;

    @Column(name = "entity_type", nullable = false, updatable = false, length = 50)
    private String entityType;

    @Column(name = "entity_id", nullable = false, updatable = false, length = 100)
    private String entityId;

    @Column(name = "action", nullable = false, updatable = false, length = 50)
    private String action;

    @Column(name = "actor_id", nullable = false, updatable = false, length = 100)
    private String actorId;

    @Column(name = "actor_type", nullable = false, updatable = false, length = 50)
    private String actorType;

    @Column(name = "actor_role", updatable = false, length = 100)
    private String actorRole;

    @Column(name = "details", nullable = false, updatable = false, columnDefinition = "TEXT")
    private String details;

    @Column(name = "previous_hash", nullable = false, updatable = false, length = 64)
    private String previousHash;

    @Column(name = "current_hash", nullable = false, updatable = false, length = 64)
    private String currentHash;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public AuditLog() {
    }

    public AuditLog(String eventUuid,
                    String entityType,
                    String entityId,
                    String action,
                    String actorId,
                    String actorType,
                    String actorRole,
                    String details,
                    String previousHash,
                    String currentHash,
                    Instant createdAt) {
        this.eventUuid = eventUuid != null ? eventUuid : UUID.randomUUID().toString();
        this.entityType = entityType;
        this.entityId = entityId;
        this.action = action;
        this.actorId = actorId;
        this.actorType = actorType;
        this.actorRole = actorRole;
        this.details = details != null ? details : "{}";
        this.previousHash = previousHash;
        this.currentHash = currentHash;
        this.createdAt = (createdAt != null ? createdAt : Instant.now()).truncatedTo(ChronoUnit.MILLIS);
    }

    public AuditLog(String entityType, String entityId, String action, String actorId, String actorType,
                    String actorRole, String details, String previousHash, String currentHash) {
        this(UUID.randomUUID().toString(), entityType, entityId, action, actorId, actorType,
                actorRole, details, previousHash, currentHash, Instant.now());
    }

    public Long getId() {
        return id;
    }

    public String getEventUuid() {
        return eventUuid;
    }

    public String getEntityType() {
        return entityType;
    }

    public String getEntityId() {
        return entityId;
    }

    public String getAction() {
        return action;
    }

    public String getActorId() {
        return actorId;
    }

    public String getActorType() {
        return actorType;
    }

    public String getActorRole() {
        return actorRole;
    }

    public String getDetails() {
        return details;
    }

    public String getPreviousHash() {
        return previousHash;
    }

    public String getCurrentHash() {
        return currentHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}

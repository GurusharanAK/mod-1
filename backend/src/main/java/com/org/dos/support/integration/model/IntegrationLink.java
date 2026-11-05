package com.org.dos.support.integration.model;

import com.org.dos.support.ticket.model.Ticket;
import jakarta.persistence.*;
import java.time.Instant;

/**
 * Entity tracking external system linkages (Jira, Azure DevOps, Git).
 * Traceability: FR-22, FR-23, FR-24, §8
 */
@Entity
@Table(name = "integration_links", uniqueConstraints = {
        @UniqueConstraint(name = "uk_ticket_integ", columnNames = {"ticket_id", "system_type", "external_key"})
})
public class IntegrationLink {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "ticket_id", nullable = false)
    private Ticket ticket;

    @Column(name = "system_type", nullable = false, length = 50)
    private String systemType;

    @Column(name = "external_id", nullable = false, length = 100)
    private String externalId;

    @Column(name = "external_key", nullable = false, length = 100)
    private String externalKey;

    @Column(name = "external_url", length = 500)
    private String externalUrl;

    @Column(name = "sync_status", nullable = false, length = 50)
    private String syncStatus = "SYNCHRONIZED";

    @Column(name = "last_sync_at", nullable = false)
    private Instant lastSyncAt = Instant.now();

    public IntegrationLink() {
    }

    public IntegrationLink(Ticket ticket, String systemType, String externalId, String externalKey, String externalUrl) {
        this.ticket = ticket;
        this.systemType = systemType;
        this.externalId = externalId;
        this.externalKey = externalKey;
        this.externalUrl = externalUrl;
        this.syncStatus = "SYNCHRONIZED";
        this.lastSyncAt = Instant.now();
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

    public String getSystemType() {
        return systemType;
    }

    public void setSystemType(String systemType) {
        this.systemType = systemType;
    }

    public String getExternalId() {
        return externalId;
    }

    public void setExternalId(String externalId) {
        this.externalId = externalId;
    }

    public String getExternalKey() {
        return externalKey;
    }

    public void setExternalKey(String externalKey) {
        this.externalKey = externalKey;
    }

    public String getExternalUrl() {
        return externalUrl;
    }

    public void setExternalUrl(String externalUrl) {
        this.externalUrl = externalUrl;
    }

    public String getSyncStatus() {
        return syncStatus;
    }

    public void setSyncStatus(String syncStatus) {
        this.syncStatus = syncStatus;
    }

    public Instant getLastSyncAt() {
        return lastSyncAt;
    }

    public void setLastSyncAt(Instant lastSyncAt) {
        this.lastSyncAt = lastSyncAt;
    }
}

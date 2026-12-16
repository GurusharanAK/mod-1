package com.org.dos.support.audit.model;

import com.org.dos.support.audit.service.AuditHashChainService;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Singleton database lock entity used to serialize cryptographic hash chain writes
 * across multiple application nodes and concurrent threads.
 * Traceability: FR-26, NFR-06, F-14
 */
@Entity
@Table(name = "audit_chain_lock")
public class AuditChainLock {

    @Id
    private Long id = 1L;

    @Column(name = "last_locked_at", nullable = false)
    private Instant lastLockedAt = Instant.now();

    @Column(name = "last_hash", nullable = false, length = 64)
    private String lastHash = AuditHashChainService.GENESIS_HASH;

    public AuditChainLock() {}

    public AuditChainLock(Long id) {
        this.id = id;
        this.lastLockedAt = Instant.now();
        this.lastHash = AuditHashChainService.GENESIS_HASH;
    }

    public AuditChainLock(Long id, String lastHash) {
        this.id = id;
        this.lastLockedAt = Instant.now();
        this.lastHash = (lastHash != null && !lastHash.isBlank()) ? lastHash : AuditHashChainService.GENESIS_HASH;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Instant getLastLockedAt() {
        return lastLockedAt;
    }

    public void setLastLockedAt(Instant lastLockedAt) {
        this.lastLockedAt = lastLockedAt;
    }

    public String getLastHash() {
        return lastHash;
    }

    public void setLastHash(String lastHash) {
        this.lastHash = lastHash;
    }
}


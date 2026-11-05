package com.org.dos.support.audit.service;

import com.org.dos.support.audit.dto.AuditLogResponse;
import com.org.dos.support.audit.dto.AuditVerificationResponse;
import com.org.dos.support.audit.model.AuditChainLock;
import com.org.dos.support.audit.model.AuditLog;
import com.org.dos.support.audit.repository.AuditChainLockRepository;
import com.org.dos.support.audit.repository.AuditLogRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Service managing tamper-evident audit logging and cryptographic integrity verification.
 * Uses database-backed pessimistic locking to ensure consistent hash chains across multiple instances.
 * Traceability: FR-26, NFR-06, F-14
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditLogRepository auditRepository;
    private final AuditHashChainService hashChainService;
    private final AuditChainLockRepository lockRepository;

    public AuditService(
            AuditLogRepository auditRepository,
            AuditHashChainService hashChainService,
            @Autowired(required = false) AuditChainLockRepository lockRepository) {
        this.auditRepository = auditRepository;
        this.hashChainService = hashChainService;
        this.lockRepository = lockRepository;
    }

    @PostConstruct
    public void initLock() {
        if (lockRepository != null) {
            try {
                if (!lockRepository.existsById(1L)) {
                    lockRepository.saveAndFlush(new AuditChainLock(1L));
                }
            } catch (Exception e) {
                log.debug("Audit chain lock initialized or already present: {}", e.getMessage());
            }
        }
    }

    /**
     * Appends an audit entry and updates the cryptographic hash chain atomically.
     * Uses database-backed locking instead of JVM-local synchronized to coordinate across nodes.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuditLog logEvent(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorType,
            String actorRole,
            String details) {

        // 1. Database-backed pessimistic locking across all instances
        acquireChainLock();

        // 2. Fetch the latest committed entry to determine previous hash
        Optional<AuditLog> latest = auditRepository.findTopByOrderByIdDesc();
        String previousHash = latest.map(AuditLog::getCurrentHash).orElse(AuditHashChainService.GENESIS_HASH);

        // 3. Pre-persist entry to obtain database-generated ID
        AuditLog entry = new AuditLog(
                entityType,
                entityId,
                action,
                actorId != null ? actorId : "SYSTEM",
                actorType != null ? actorType : "SERVICE",
                actorRole,
                details != null ? details : "{}",
                previousHash,
                AuditHashChainService.GENESIS_HASH
        );
        entry = auditRepository.saveAndFlush(entry);

        // 4. Compute authoritative cryptographic hash
        String currentHash = hashChainService.computeEntryHash(
                previousHash,
                entry.getId(),
                entry.getActorId(),
                entry.getActorType(),
                entry.getAction(),
                entry.getEntityType(),
                entry.getEntityId(),
                entry.getCreatedAt(),
                entry.getDetails()
        );
        entry.setCurrentHash(currentHash);
        entry = auditRepository.saveAndFlush(entry);

        log.debug("Appended audit log [ID: {}] {} on {} [{}] by [{}] - Hash: {}",
                entry.getId(), action, entityType, entityId, actorId, currentHash.substring(0, 16));

        return entry;
    }

    private void acquireChainLock() {
        if (lockRepository != null) {
            Optional<AuditChainLock> lockOpt = lockRepository.findByIdForUpdate(1L);
            if (lockOpt.isEmpty()) {
                try {
                    lockRepository.saveAndFlush(new AuditChainLock(1L));
                } catch (Exception ignored) {
                    // Handled if created concurrently
                }
                lockOpt = lockRepository.findByIdForUpdate(1L);
            }
            lockOpt.ifPresent(lock -> {
                lock.setLastLockedAt(Instant.now());
                lockRepository.save(lock);
            });
        }
    }

    /**
     * Verifies the cryptographic integrity of the entire audit chain from genesis.
     */
    @Transactional(readOnly = true)
    public AuditVerificationResponse verifyChainIntegrity() {
        List<AuditLog> entries = auditRepository.findAllByOrderByIdAsc();

        if (entries.isEmpty()) {
            return new AuditVerificationResponse(true, 0, null, "Audit log is empty; genesis valid.");
        }

        String expectedPreviousHash = AuditHashChainService.GENESIS_HASH;

        for (int i = 0; i < entries.size(); i++) {
            AuditLog entry = entries.get(i);

            // 1. Check previous hash pointer
            if (!expectedPreviousHash.equals(entry.getPreviousHash())) {
                log.error("Audit chain broken at ID [{}]: expected previous hash [{}] but found [{}]",
                        entry.getId(), expectedPreviousHash, entry.getPreviousHash());
                return new AuditVerificationResponse(
                        false,
                        i,
                        entry.getId(),
                        String.format("Chain linkage broken at ID %d: previous hash mismatch", entry.getId())
                );
            }

            // 2. Recompute current hash and verify payload tamper-evidence
            String computedHash = hashChainService.computeEntryHash(
                    entry.getPreviousHash(),
                    entry.getId(),
                    entry.getActorId(),
                    entry.getActorType(),
                    entry.getAction(),
                    entry.getEntityType(),
                    entry.getEntityId(),
                    entry.getCreatedAt(),
                    entry.getDetails()
            );

            if (!computedHash.equals(entry.getCurrentHash())) {
                log.error("Audit entry tampering detected at ID [{}]: stored hash [{}] != recomputed hash [{}]",
                        entry.getId(), entry.getCurrentHash(), computedHash);
                return new AuditVerificationResponse(
                        false,
                        i,
                        entry.getId(),
                        String.format("Data tampering detected at ID %d: entry content does not match cryptographic hash", entry.getId())
                );
            }

            expectedPreviousHash = entry.getCurrentHash();
        }

        log.info("Cryptographic audit chain successfully verified across all {} entries.", entries.size());
        return new AuditVerificationResponse(
                true,
                entries.size(),
                null,
                String.format("Cryptographic hash chain is fully valid and untampered across %d entries.", entries.size())
        );
    }

    @Transactional(readOnly = true)
    public Page<AuditLogResponse> getAuditLogs(String entityType, String entityId, Pageable pageable) {
        Page<AuditLog> page;
        if (entityType != null && entityId != null) {
            page = auditRepository.findByEntityTypeAndEntityId(entityType, entityId, pageable);
        } else if (entityType != null) {
            page = auditRepository.findByEntityType(entityType, pageable);
        } else {
            page = auditRepository.findAll(pageable);
        }

        return page.map(this::toDto);
    }

    private AuditLogResponse toDto(AuditLog entry) {
        return new AuditLogResponse(
                entry.getId(),
                entry.getEntityType(),
                entry.getEntityId(),
                entry.getAction(),
                entry.getActorId(),
                entry.getActorType(),
                entry.getActorRole(),
                entry.getDetails(),
                entry.getPreviousHash(),
                entry.getCurrentHash(),
                entry.getCreatedAt()
        );
    }
}

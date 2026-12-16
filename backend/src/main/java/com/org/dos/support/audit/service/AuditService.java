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
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Service managing tamper-evident audit logging and cryptographic integrity
 * verification.
 * Uses database-backed pessimistic locking to ensure consistent hash chains
 * across multiple instances.
 * Supports both atomic business-operation logging (REQUIRED) and durable
 * failure/security event logging (REQUIRES_NEW).
 * Traceability: FR-26, NFR-06, F-14, F-5A2-03
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditLogRepository auditRepository;
    private final AuditHashChainService hashChainService;
    private final AuditChainLockRepository lockRepository;
    private final TransactionTemplate requiresNewTxTemplate;

    @Autowired
    @Lazy
    private AuditService self;

    public AuditService(
            AuditLogRepository auditRepository,
            AuditHashChainService hashChainService,
            @Autowired(required = false) AuditChainLockRepository lockRepository) {
        this(auditRepository, hashChainService, lockRepository, null);
    }

    @Autowired
    public AuditService(
            AuditLogRepository auditRepository,
            AuditHashChainService hashChainService,
            @Autowired(required = false) AuditChainLockRepository lockRepository,
            @Autowired(required = false) PlatformTransactionManager transactionManager) {
        this.auditRepository = auditRepository;
        this.hashChainService = hashChainService;
        this.lockRepository = lockRepository;
        if (transactionManager != null) {
            TransactionTemplate tt = new TransactionTemplate(transactionManager);
            tt.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.requiresNewTxTemplate = tt;
        } else {
            this.requiresNewTxTemplate = null;
        }
    }

    public void setSelf(AuditService self) {
        this.self = self;
    }

    public AuditService getSelf() {
        return self != null ? self : this;
    }

    @PostConstruct
    public void initLock() {
        if (self == null) {
            self = this;
        }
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
     * Appends an audit entry within the current business transaction
     * (Propagation.REQUIRED).
     * Preserves atomicity with the surrounding business operation: if the business
     * transaction
     * rolls back, the audit record also rolls back.
     */
    @Transactional(propagation = Propagation.REQUIRED, isolation = Isolation.READ_COMMITTED)
    public AuditLog logEvent(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorType,
            String actorRole,
            String details) {

        return doAppendLog(entityType, entityId, action, actorId, actorType, actorRole, details);
    }

    @Transactional(propagation = Propagation.REQUIRED, isolation = Isolation.READ_COMMITTED)
    public AuditLog logEvent(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorType,
            String actorRole,
            java.util.Map<String, ?> details) {

        return doAppendLog(entityType, entityId, action, actorId, actorType, actorRole, details);
    }

    /**
     * Appends a failure, rejection, or error audit entry in an independent
     * transaction (Propagation.REQUIRES_NEW).
     * Ensures that failure records survive rollback of the originating business
     * transaction.
     * Intercepted by Spring transaction proxy to suspend the outer business
     * transaction.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public AuditLog logFailureEvent(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorType,
            String actorRole,
            String details) {

        return doAppendLog(entityType, entityId, action, actorId, actorType, actorRole, details);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public AuditLog logFailureEvent(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorType,
            String actorRole,
            java.util.Map<String, ?> details) {

        return doAppendLog(entityType, entityId, action, actorId, actorType, actorRole, details);
    }

    /**
     * Appends a security audit entry (e.g. authentication failure, authorization
     * rejection,
     * token tampering) in an independent transaction (Propagation.REQUIRES_NEW).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public AuditLog logSecurityEvent(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorType,
            String actorRole,
            String details) {

        return doAppendLog(entityType, entityId, action, actorId, actorType, actorRole, details);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public AuditLog logSecurityEvent(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorType,
            String actorRole,
            java.util.Map<String, ?> details) {

        return doAppendLog(entityType, entityId, action, actorId, actorType, actorRole, details);
    }

    /**
     * Core append logic shared across propagation boundaries.
     * Acquires pessimistic database lock on audit_chain_lock, fetches the latest
     * committed hash,
     * canonicalizes details, computes the deterministic SHA-256 hash, and performs
     * a single atomic INSERT.
     */
    private AuditLog doAppendLog(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorType,
            String actorRole,
            Object details) {

        // 1. Database-backed pessimistic locking across all instances
        AuditChainLock lock = acquireChainLock();

        // 2. Determine previous hash from the FOR UPDATE locked chain head row (avoids
        // MySQL REPEATABLE_READ MVCC stale reads)
        String previousHash;
        if (lock != null && lock.getLastHash() != null && !lock.getLastHash().isBlank()) {
            previousHash = lock.getLastHash();
        } else {
            Optional<AuditLog> latest = auditRepository.findTopByOrderByIdDesc();
            previousHash = latest.map(AuditLog::getCurrentHash).orElse(AuditHashChainService.GENESIS_HASH);
        }

        // 3. Generate deterministic single-INSERT fields (no post-insert UPDATE)
        String normalizedActorId = actorId != null ? actorId : "SYSTEM";
        String normalizedActorType = actorType != null ? actorType : "SERVICE";
        String canonicalDetails = hashChainService.canonicalizeDetails(details);
        String eventUuid = java.util.UUID.randomUUID().toString();
        Instant createdAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);

        String currentHash = hashChainService.computeEntryHash(
                previousHash,
                eventUuid,
                entityType,
                entityId,
                action,
                normalizedActorId,
                normalizedActorType,
                actorRole,
                canonicalDetails,
                createdAt);

        AuditLog entry = new AuditLog(
                eventUuid,
                entityType,
                entityId,
                action,
                normalizedActorId,
                normalizedActorType,
                actorRole,
                canonicalDetails,
                previousHash,
                currentHash,
                createdAt);
        entry = auditRepository.saveAndFlush(entry);

        if (lock != null) {
            lock.setLastHash(currentHash);
            lock.setLastLockedAt(Instant.now());
            lockRepository.saveAndFlush(lock);
        }

        log.debug("Appended audit log [ID: {}] {} on {} [{}] by [{}] - Hash: {}",
                entry.getId(), action, entityType, entityId, actorId, currentHash.substring(0, 16));

        return entry;
    }

    private AuditChainLock acquireChainLock() {
        if (lockRepository == null) {
            return null;
        }
        Optional<AuditChainLock> lockOpt = lockRepository.findByIdForUpdate(1L);
        if (lockOpt.isEmpty()) {
            String headHash = auditRepository.findTopByOrderByIdDesc()
                    .map(AuditLog::getCurrentHash)
                    .orElse(AuditHashChainService.GENESIS_HASH);
            try {
                if (requiresNewTxTemplate != null) {
                    requiresNewTxTemplate.executeWithoutResult(status -> {
                        if (!lockRepository.existsById(1L)) {
                            lockRepository.saveAndFlush(new AuditChainLock(1L, headHash));
                        }
                    });
                } else {
                    lockRepository.saveAndFlush(new AuditChainLock(1L, headHash));
                }
            } catch (Exception ignored) {
                // Handled if created concurrently by another thread/node
            }
            lockOpt = lockRepository.findByIdForUpdate(1L);
        }
        return lockOpt.orElse(null);
    }

    /**
     * Verifies the cryptographic integrity of the entire audit chain from genesis
     * using chunked pagination (500 entries per page).
     */
    @Transactional(readOnly = true)
    public AuditVerificationResponse verifyChainIntegrity() {
        final int pageSize = 500;
        int pageNum = 0;
        int checkedCount = 0;
        String expectedPreviousHash = AuditHashChainService.GENESIS_HASH;

        org.springframework.data.domain.Page<AuditLog> page;
        do {
            page = auditRepository
                    .findAllByOrderByIdAsc(org.springframework.data.domain.PageRequest.of(pageNum, pageSize));
            if (pageNum == 0 && page.isEmpty()) {
                return new AuditVerificationResponse(true, 0, null, "Audit log is empty; genesis valid.");
            }

            for (AuditLog entry : page.getContent()) {
                if (!expectedPreviousHash.equals(entry.getPreviousHash())) {
                    log.error("Audit chain broken at ID [{}]: expected previous hash [{}] but found [{}]",
                            entry.getId(), expectedPreviousHash, entry.getPreviousHash());
                    return new AuditVerificationResponse(
                            false,
                            checkedCount,
                            entry.getId(),
                            String.format("Chain linkage broken at ID %d: previous hash mismatch", entry.getId()));
                }

                String computedHash = hashChainService.computeEntryHash(
                        entry.getPreviousHash(),
                        entry.getEventUuid(),
                        entry.getEntityType(),
                        entry.getEntityId(),
                        entry.getAction(),
                        entry.getActorId(),
                        entry.getActorType(),
                        entry.getActorRole(),
                        entry.getDetails(),
                        entry.getCreatedAt());

                if (!computedHash.equals(entry.getCurrentHash())) {
                    log.error("Audit entry tampering detected at ID [{}]: stored hash [{}] != recomputed hash [{}]",
                            entry.getId(), entry.getCurrentHash(), computedHash);
                    return new AuditVerificationResponse(
                            false,
                            checkedCount,
                            entry.getId(),
                            String.format(
                                    "Data tampering detected at ID %d: entry content does not match cryptographic hash",
                                    entry.getId()));
                }

                expectedPreviousHash = entry.getCurrentHash();
                checkedCount++;
            }
            pageNum++;
        } while (page.hasNext());

        log.info("Cryptographic audit chain successfully verified across all {} entries.", checkedCount);
        return new AuditVerificationResponse(
                true,
                checkedCount,
                null,
                String.format("Cryptographic hash chain is fully valid and untampered across %d entries.",
                        checkedCount));
    }

    /**
     * Alias for verifyChainIntegrity().
     */
    @Transactional(readOnly = true)
    public AuditVerificationResponse verifyChain() {
        return verifyChainIntegrity();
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
                entry.getCreatedAt());
    }
}

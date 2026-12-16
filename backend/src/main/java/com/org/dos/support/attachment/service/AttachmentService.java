package com.org.dos.support.attachment.service;

import com.org.dos.support.attachment.model.AttachmentScanStatus;
import com.org.dos.support.attachment.model.TicketAttachment;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.model.Ticket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Service orchestrating attachment validation, storage, and persistence.
 * Enforces ownership and RBAC authorization policies for attachment downloads (F-06).
 * Traceability: FR-02, FR-27, NFR-01, F-06
 */
@Service
public class AttachmentService {

    private static final Logger log = LoggerFactory.getLogger(AttachmentService.class);

    private final TicketAttachmentRepository attachmentRepository;
    private final FileContentValidator validator;
    private final StorageService storageService;
    private final UserContext userContext;
    private final AuditService auditService;
    private final MalwareScanner malwareScanner;

    public AttachmentService(
            TicketAttachmentRepository attachmentRepository,
            FileContentValidator validator,
            StorageService storageService,
            UserContext userContext) {
        this(attachmentRepository, validator, storageService, userContext, null, null);
    }

    public AttachmentService(
            TicketAttachmentRepository attachmentRepository,
            FileContentValidator validator,
            StorageService storageService,
            UserContext userContext,
            AuditService auditService) {
        this(attachmentRepository, validator, storageService, userContext, auditService, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AttachmentService(
            TicketAttachmentRepository attachmentRepository,
            FileContentValidator validator,
            StorageService storageService,
            UserContext userContext,
            @org.springframework.beans.factory.annotation.Autowired(required = false) AuditService auditService,
            @org.springframework.beans.factory.annotation.Autowired(required = false) MalwareScanner malwareScanner) {
        this.attachmentRepository = attachmentRepository;
        this.validator = validator;
        this.storageService = storageService;
        this.userContext = userContext;
        this.auditService = auditService;
        this.malwareScanner = malwareScanner;
    }

    @Transactional
    public List<TicketAttachment> processAndStoreAttachments(Ticket ticket, MultipartFile[] files, User uploader) {
        return processAndStoreAttachments(ticket, files, uploader, new ArrayList<>());
    }

    /**
     * Processes, validates, uploads, and persists attachments for a ticket with orphan-cleanup support (F-5A1-01).
     * Populates outUploadedKeys with all successfully stored storage keys so callers can coordinate compensating cleanup.
     *
     * @param ticket the parent ticket entity
     * @param files array of multipart files to upload
     * @param uploader authenticated user uploading the files
     * @param outUploadedKeys list populated with storage keys created during this invocation
     * @return list of successfully persisted TicketAttachment entities
     */
    @Transactional
    public List<TicketAttachment> processAndStoreAttachments(Ticket ticket, MultipartFile[] files, User uploader, List<String> outUploadedKeys) {
        if (files == null || files.length == 0) {
            return List.of();
        }

        validator.validateAttachmentCount(ticket.getAttachments().size(), files.length);

        final List<String> trackedKeys = (outUploadedKeys != null) ? outUploadedKeys : new ArrayList<>();
        List<TicketAttachment> savedList = new ArrayList<>();
        registerRollbackCompensation(trackedKeys, ticket.getId());

        try {
            for (MultipartFile file : files) {
                if (file == null || file.isEmpty()) {
                    continue;
                }

                FileContentValidator.ValidationResult result = validator.validateAndInspect(file);

                byte[] payloadBytes;
                try (InputStream is = file.getInputStream()) {
                    payloadBytes = is.readAllBytes();
                } catch (IOException e) {
                    log.error("Failed to read input stream for upload: {}", file.getOriginalFilename(), e);
                    throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to upload attachment");
                }

                byte[] cleaned = validator.sanitizeBytes(payloadBytes, result.detectedContentType());
                byte[] effectiveBytes = (cleaned != null && cleaned.length > 0) ? cleaned : payloadBytes;
                long effectiveSize = (cleaned != null && cleaned.length > 0) ? effectiveBytes.length : result.fileSizeBytes();
                String effectiveChecksum = (cleaned != null && cleaned.length > 0)
                        ? validator.computeSha256(effectiveBytes)
                        : result.sha256Checksum();
                if (effectiveChecksum == null) {
                    effectiveChecksum = result.sha256Checksum();
                }

                AttachmentScanStatus scanStatus = AttachmentScanStatus.CLEAN;
                if (malwareScanner != null) {
                    MalwareScanner.ScanResult scanResult = malwareScanner.scan(
                            effectiveBytes, file.getOriginalFilename(), result.detectedContentType());
                    if (scanResult == null || scanResult.status() == null) {
                        throw new BusinessException(ErrorCode.MALWARE_SCAN_FAILED,
                                "Malware scanner returned empty result; upload rejected");
                    }
                    if (scanResult.status() == AttachmentScanStatus.INFECTED) {
                        throw new BusinessException(ErrorCode.MALWARE_DETECTED,
                                "Attachment rejected by malware scanner: " + scanResult.detail());
                    }
                    if (scanResult.status() != AttachmentScanStatus.CLEAN) {
                        throw new BusinessException(ErrorCode.MALWARE_SCAN_FAILED,
                                "Malware scan failed (" + scanResult.status() + "): " + scanResult.detail());
                    }
                    scanStatus = scanResult.status();
                }

                String safeFileName = sanitizeFileName(file.getOriginalFilename());
                String storageKey = String.format("tickets/%s/%s_%s",
                        ticket.getTicketNumber(),
                        UUID.randomUUID().toString().substring(0, 8),
                        safeFileName
                );

                storageService.storeFile(
                        storageKey,
                        new ByteArrayInputStream(effectiveBytes),
                        result.detectedContentType(),
                        effectiveSize);
                synchronized (trackedKeys) {
                    trackedKeys.add(storageKey);
                }

                TicketAttachment attachment = new TicketAttachment(
                        ticket,
                        safeFileName,
                        storageKey,
                        result.detectedContentType(),
                        effectiveSize,
                        effectiveChecksum,
                        scanStatus,
                        uploader
                );

                attachment = attachmentRepository.save(attachment);
                ticket.addAttachment(attachment);
                savedList.add(attachment);
                if (auditService != null) {
                    auditService.logEvent("TICKET", ticket.getTicketNumber(), "ATTACHMENT_UPLOADED",
                            uploader != null ? uploader.getUsername() : "SYSTEM", "USER",
                            uploader != null ? uploader.getRoles().toString() : null,
                            java.util.Map.of("fileName", safeFileName, "sizeBytes", effectiveSize,
                                    "sha256", effectiveChecksum));
                }
                log.info("Attached file [{}] to ticket [{}] with sha256: {}",
                        safeFileName, ticket.getTicketNumber(), effectiveChecksum);
            }

            return savedList;
        } catch (Throwable t) {
            List<String> keysToClean = List.of();
            if (!TransactionSynchronizationManager.isSynchronizationActive()) {
                synchronized (trackedKeys) {
                    keysToClean = new ArrayList<>(trackedKeys);
                    trackedKeys.clear();
                }
                log.warn("Attachment processing failed for ticket [{}]. Initiating immediate cleanup of {} uploaded object(s): {}",
                        ticket.getTicketNumber(), keysToClean.size(), t.getMessage());
                cleanupOrphanObjects(keysToClean, ticket.getId());
            } else {
                log.warn("Attachment processing failed for ticket [{}]. Deferring orphan cleanup to transaction rollback: {}",
                        ticket.getTicketNumber(), t.getMessage());
            }
            if (auditService != null) {
                auditService.logFailureEvent("TICKET", ticket.getTicketNumber(), "ATTACHMENT_UPLOAD_FAILED",
                        uploader != null ? uploader.getUsername() : "SYSTEM", "USER", null,
                        java.util.Map.of("error", t.getMessage() != null ? t.getMessage() : "unknown"));
            }
            throw t;
        }
    }

    /**
     * Executes compensating cleanup of orphaned objects in storage when a ticket or database operation fails (F-5A1-01).
     * Deletes ONLY objects created by the failed operation.
     * Never deletes objects referenced by successfully persisted attachment records belonging to other tickets.
     * Preserves the original exception and catches cleanup failures without throwing.
     *
     * @param storageKeys list of storage keys to compensate/delete
     * @param failedTicketId optional ID of the ticket that failed (allows deleting uncommitted keys for this ticket)
     */
    public void cleanupOrphanObjects(List<String> storageKeys, Long failedTicketId) {
        if (storageKeys == null || storageKeys.isEmpty()) {
            return;
        }

        for (String key : storageKeys) {
            if (key == null || key.isBlank()) {
                continue;
            }

            try {
                // Safeguard: Never delete objects referenced by a successfully persisted ticket other than the failed one
                try {
                    Optional<TicketAttachment> existing = attachmentRepository.findByStorageKey(key);
                    if (existing.isPresent() && failedTicketId != null
                            && existing.get().getTicket() != null
                            && existing.get().getTicket().getId() != null
                            && !Objects.equals(existing.get().getTicket().getId(), failedTicketId)) {
                        log.warn("Safeguard triggered: Refusing to delete storage key [{}] referenced by existing ticket [{}]",
                                key, existing.get().getTicket().getTicketNumber());
                        continue;
                    }
                } catch (Exception lookupEx) {
                    // During transaction afterCompletion(STATUS_ROLLED_BACK), the JPA session/connection may be closed;
                    // proceed with deleting tracked orphan keys from storage instead of leaking objects.
                    log.debug("Safeguard repository check skipped during rollback cleanup for key [{}]: {}",
                            key, lookupEx.getMessage());
                }

                log.info("Compensating cleanup: Deleting orphaned storage object [{}]", key);
                storageService.deleteFile(key);
            } catch (Exception e) {
                log.error("Compensating cleanup failed for orphaned storage object [{}]: {}", key, e.getMessage(), e);
                // Deliberately do not re-throw so other keys can be cleaned up and original exception is preserved
            }
        }
    }

    public void cleanupOrphanObjects(List<String> storageKeys) {
        cleanupOrphanObjects(storageKeys, null);
    }

    @Transactional(readOnly = true)
    public TicketAttachment getAttachmentById(Long id) {
        TicketAttachment attachment = attachmentRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found"));
        validateAttachmentAccess(attachment);
        return attachment;
    }

    @Transactional(readOnly = true)
    public TicketAttachment getAttachmentByStorageKey(String storageKey) {
        TicketAttachment attachment = attachmentRepository.findByStorageKey(storageKey)
                .orElseThrow(() -> new BusinessException(ErrorCode.ATTACHMENT_NOT_FOUND, "Attachment not found"));
        validateAttachmentAccess(attachment);
        return attachment;
    }

    /**
     * Validates that the current authenticated user has permission to access the attachment.
     * Requesters are restricted to attachments belonging to their own tickets or uploaded by them.
     * Agents, Resolvers, and Administrators hold staff privileges.
     * Identity is derived strictly from Spring Security.
     * Traceability: F-06
     */
    public void validateAttachmentAccess(TicketAttachment attachment) {
        if (attachment.getScanStatus() != AttachmentScanStatus.CLEAN) {
            throw new BusinessException(ErrorCode.MALWARE_DETECTED,
                    "Attachment is quarantined or scan incomplete (" + attachment.getScanStatus() + ")");
        }

        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));

        boolean isStaff = userContext.hasRole("ROLE_ADMINISTRATOR")
                || userContext.hasRole("ROLE_SUPPORT_AGENT")
                || userContext.hasRole("ROLE_RESOLVER");

        if (isStaff) {
            return;
        }

        Long currentUserId = principal.getId();
        Ticket ticket = attachment.getTicket();
        boolean isOwner = (ticket != null && ticket.getRequester() != null && Objects.equals(ticket.getRequester().getId(), currentUserId))
                || (attachment.getUploadedBy() != null && Objects.equals(attachment.getUploadedBy().getId(), currentUserId));

        if (!isOwner) {
            log.warn("IDOR attempt: User [{}] (ID: {}) denied access to attachment [{}] on ticket [{}]",
                    principal.getUsername(), currentUserId, attachment.getId(),
                    ticket != null ? ticket.getTicketNumber() : "unknown");
            if (auditService != null) {
                auditService.logSecurityEvent("ATTACHMENT", String.valueOf(attachment.getId()),
                        "ATTACHMENT_ACCESS_DENIED", principal.getUsername(), "USER", null,
                        java.util.Map.of("ticketNumber", ticket != null ? ticket.getTicketNumber() : "unknown"));
            }
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Access denied: you do not have permission to access this attachment");
        }
    }

    public InputStream getAttachmentStream(TicketAttachment attachment) {
        return storageService.getFile(attachment.getStorageKey());
    }

    public String getDownloadUrl(TicketAttachment attachment) {
        return storageService.generateDownloadUrl(attachment.getStorageKey(), attachment.getFileName());
    }

    public java.util.Map<String, Object> getPresignedDownloadInfo(TicketAttachment attachment) {
        String url;
        long expiresInSeconds = 900L;
        if (storageService instanceof S3StorageService s3) {
            url = s3.generatePresignedDownloadUrl(attachment.getStorageKey(), attachment.getFileName());
            expiresInSeconds = s3.getPresignedUrlExpirationSeconds();
        } else {
            url = storageService.generateDownloadUrl(attachment.getStorageKey(), attachment.getFileName());
        }
        return java.util.Map.of("url", url, "expiresInSeconds", expiresInSeconds);
    }

    public void registerRollbackCompensation(List<String> uploadedKeys, Long ticketId) {
        if (uploadedKeys == null || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        boolean alreadyRegistered = TransactionSynchronizationManager.getSynchronizations().stream()
                .anyMatch(s -> s instanceof RollbackCleanupSynchronization rcs && rcs.uploadedKeys == uploadedKeys);
        if (!alreadyRegistered) {
            TransactionSynchronizationManager.registerSynchronization(
                    new RollbackCleanupSynchronization(uploadedKeys, ticketId));
        }
    }

    private final class RollbackCleanupSynchronization implements TransactionSynchronization {
        private final List<String> uploadedKeys;
        private final Long ticketId;

        private RollbackCleanupSynchronization(List<String> uploadedKeys, Long ticketId) {
            this.uploadedKeys = uploadedKeys;
            this.ticketId = ticketId;
        }

        @Override
        public void afterCompletion(int status) {
            if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                List<String> keysToClean;
                synchronized (uploadedKeys) {
                    if (uploadedKeys.isEmpty()) {
                        return;
                    }
                    keysToClean = new ArrayList<>(uploadedKeys);
                    uploadedKeys.clear();
                }
                cleanupOrphanObjects(keysToClean, ticketId);
            }
        }
    }

    private String sanitizeFileName(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return "attachment_" + System.currentTimeMillis();
        }
        return originalFilename.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}

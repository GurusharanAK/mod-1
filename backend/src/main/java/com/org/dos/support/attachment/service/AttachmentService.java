package com.org.dos.support.attachment.service;

import com.org.dos.support.attachment.model.AttachmentScanStatus;
import com.org.dos.support.attachment.model.TicketAttachment;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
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
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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

    public AttachmentService(
            TicketAttachmentRepository attachmentRepository,
            FileContentValidator validator,
            StorageService storageService,
            UserContext userContext) {
        this.attachmentRepository = attachmentRepository;
        this.validator = validator;
        this.storageService = storageService;
        this.userContext = userContext;
    }

    @Transactional
    public List<TicketAttachment> processAndStoreAttachments(Ticket ticket, MultipartFile[] files, User uploader) {
        if (files == null || files.length == 0) {
            return List.of();
        }

        validator.validateAttachmentCount(ticket.getAttachments().size(), files.length);

        List<TicketAttachment> savedList = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file == null || file.isEmpty()) {
                continue;
            }

            FileContentValidator.ValidationResult result = validator.validateAndInspect(file);

            String safeFileName = sanitizeFileName(file.getOriginalFilename());
            String storageKey = String.format("tickets/%s/%s_%s",
                    ticket.getTicketNumber(),
                    UUID.randomUUID().toString().substring(0, 8),
                    safeFileName
            );

            try (InputStream is = file.getInputStream()) {
                storageService.storeFile(storageKey, is, result.detectedContentType(), result.fileSizeBytes());
            } catch (IOException e) {
                log.error("Failed to read input stream for upload: {}", safeFileName, e);
                throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to upload attachment");
            }

            TicketAttachment attachment = new TicketAttachment(
                    ticket,
                    safeFileName,
                    storageKey,
                    result.detectedContentType(),
                    result.fileSizeBytes(),
                    result.sha256Checksum(),
                    AttachmentScanStatus.CLEAN,
                    uploader
            );

            attachment = attachmentRepository.save(attachment);
            ticket.addAttachment(attachment);
            savedList.add(attachment);
            log.info("Attached file [{}] to ticket [{}] with sha256: {}",
                    safeFileName, ticket.getTicketNumber(), result.sha256Checksum());
        }

        return savedList;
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
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Access denied: you do not have permission to access this attachment");
        }
    }

    public InputStream getAttachmentStream(TicketAttachment attachment) {
        return storageService.getFile(attachment.getStorageKey());
    }

    public String getDownloadUrl(TicketAttachment attachment) {
        return storageService.generateDownloadUrl(attachment.getStorageKey(), attachment.getFileName());
    }

    private String sanitizeFileName(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return "attachment_" + System.currentTimeMillis();
        }
        return originalFilename.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}

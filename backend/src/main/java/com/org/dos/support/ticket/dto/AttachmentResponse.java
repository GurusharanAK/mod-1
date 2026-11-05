package com.org.dos.support.ticket.dto;

import com.org.dos.support.attachment.model.AttachmentScanStatus;
import com.org.dos.support.attachment.model.TicketAttachment;

import java.time.Instant;

/**
 * DTO representing an attached file with its download URL.
 * Traceability: FR-02, NFR-01
 */
public record AttachmentResponse(
        Long id,
        String fileName,
        String storageKey,
        String contentType,
        Long fileSizeBytes,
        String sha256Checksum,
        AttachmentScanStatus scanStatus,
        String downloadUrl,
        Instant createdAt
) {
    public static AttachmentResponse fromEntity(TicketAttachment attachment, String downloadUrl) {
        return new AttachmentResponse(
                attachment.getId(),
                attachment.getFileName(),
                attachment.getStorageKey(),
                attachment.getContentType(),
                attachment.getFileSizeBytes(),
                attachment.getSha256Checksum(),
                attachment.getScanStatus(),
                downloadUrl,
                attachment.getCreatedAt()
        );
    }
}

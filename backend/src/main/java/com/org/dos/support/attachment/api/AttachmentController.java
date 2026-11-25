package com.org.dos.support.attachment.api;

import com.org.dos.support.attachment.model.TicketAttachment;
import com.org.dos.support.attachment.service.AttachmentService;
import com.org.dos.support.ticket.dto.AttachmentResponse;
import com.org.dos.support.ticket.service.TicketService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.util.List;

/**
 * REST controller for retrieving, downloading, and uploading ticket attachments.
 * Traceability: FR-02, FR-36, NFR-01
 */
@RestController
@Tag(name = "Attachments", description = "Endpoints for uploading, downloading, and viewing ticket visual evidence")
@SecurityRequirement(name = "bearerAuth")
public class AttachmentController {

    private final AttachmentService attachmentService;
    private final TicketService ticketService;

    public AttachmentController(AttachmentService attachmentService, TicketService ticketService) {
        this.attachmentService = attachmentService;
        this.ticketService = ticketService;
    }

    @PostMapping(value = "/api/v1/tickets/{id}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Add attachments to an existing ticket (FR-36)", description = "Allows ticket owner or staff to append images up to the max attachments limit")
    public ResponseEntity<List<AttachmentResponse>> addTicketAttachments(
            @PathVariable Long id,
            @RequestPart("files") MultipartFile[] files) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ticketService.addAttachmentsToTicket(id, files));
    }

    @GetMapping("/api/v1/attachments/{id}/presigned-url")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Generate time-limited presigned download URL for an attachment (FR-02, NFR-01)")
    public ResponseEntity<java.util.Map<String, Object>> getPresignedDownloadUrl(@PathVariable Long id) {
        TicketAttachment attachment = attachmentService.getAttachmentById(id);
        return ResponseEntity.ok(attachmentService.getPresignedDownloadInfo(attachment));
    }

    @GetMapping("/api/v1/attachments/{id}/download")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Download attachment file (FR-02, NFR-01)", description = "Streams the visual evidence with appropriate MIME type and disposition headers")
    public ResponseEntity<InputStreamResource> downloadAttachment(@PathVariable Long id) {
        TicketAttachment attachment = attachmentService.getAttachmentById(id);
        InputStream is = attachmentService.getAttachmentStream(attachment);

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(attachment.getContentType()))
                .contentLength(attachment.getFileSizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + attachment.getFileName() + "\"")
                .body(new InputStreamResource(is));
    }

    @GetMapping("/api/v1/attachments/file")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Download attachment file by storage key (FR-02, NFR-01)", description = "Streams the visual evidence with appropriate MIME type and disposition headers")
    public ResponseEntity<InputStreamResource> downloadAttachmentByKey(@RequestParam("key") String key) {
        TicketAttachment attachment = attachmentService.getAttachmentByStorageKey(key);
        InputStream is = attachmentService.getAttachmentStream(attachment);

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(attachment.getContentType()))
                .contentLength(attachment.getFileSizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + attachment.getFileName() + "\"")
                .body(new InputStreamResource(is));
    }

    @GetMapping("/api/v1/attachments/download")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Download attachment file by storage key query (FR-02, NFR-01)", description = "Streams the visual evidence with appropriate MIME type and disposition headers")
    public ResponseEntity<InputStreamResource> downloadAttachmentByDownloadQuery(@RequestParam("key") String key) {
        return downloadAttachmentByKey(key);
    }
}

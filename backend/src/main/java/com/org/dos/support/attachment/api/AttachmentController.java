package com.org.dos.support.attachment.api;

import com.org.dos.support.attachment.model.TicketAttachment;
import com.org.dos.support.attachment.service.AttachmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.InputStream;

/**
 * REST controller for retrieving and downloading ticket attachments.
 * Traceability: FR-02, NFR-01
 */
@RestController
@RequestMapping("/api/v1/attachments")
@Tag(name = "Attachments", description = "Endpoints for downloading and viewing ticket visual evidence")
@SecurityRequirement(name = "bearerAuth")
public class AttachmentController {

    private final AttachmentService attachmentService;

    public AttachmentController(AttachmentService attachmentService) {
        this.attachmentService = attachmentService;
    }

    @GetMapping("/{id}/download")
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

    @GetMapping("/file")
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

    @GetMapping("/download")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Download attachment file by storage key query (FR-02, NFR-01)", description = "Streams the visual evidence with appropriate MIME type and disposition headers")
    public ResponseEntity<InputStreamResource> downloadAttachmentByDownloadQuery(@RequestParam("key") String key) {
        return downloadAttachmentByKey(key);
    }
}

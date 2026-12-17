package com.org.dos.support.controller.admin;

import com.org.dos.support.security.UserPrincipal;
import com.org.dos.support.response.SlaPolicyDocumentResponse;
import com.org.dos.support.service.sla.SlaPolicyDocumentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Administrator endpoints for uploading, activating, listing, and downloading versioned SLA policy documents.
 */
@RestController
@RequestMapping("/api/v1/admin/sla-policy-documents")
@Tag(name = "Admin SLA Policy Documents", description = "Manage versioned SLA policy documents for AI priority derivation")
public class AdminSlaDocumentController {

    private final SlaPolicyDocumentService documentService;

    public AdminSlaDocumentController(SlaPolicyDocumentService documentService) {
        this.documentService = documentService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Upload and activate an SLA policy document (.pdf, .docx, .txt, .md)")
    public ResponseEntity<SlaPolicyDocumentResponse> uploadDocument(
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(documentService.uploadDocument(file, principal));
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List all uploaded SLA policy document versions")
    public ResponseEntity<List<SlaPolicyDocumentResponse>> listDocuments() {
        return ResponseEntity.ok(documentService.listDocuments());
    }

    @PutMapping("/{id}/activate")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Activate a specific SLA policy document version")
    public ResponseEntity<SlaPolicyDocumentResponse> activateDocument(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(documentService.activateDocument(id, principal));
    }

    @GetMapping("/{id}/download")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Download the original uploaded SLA policy document binary")
    public ResponseEntity<InputStreamResource> downloadDocument(@PathVariable Long id) {
        SlaPolicyDocumentService.DownloadedDocument downloaded = documentService.downloadDocument(id);
        String safeFileName = downloaded.document().getFileName().replaceAll("[\\r\\n\"]", "_");
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(downloaded.document().getContentType()))
                .contentLength(downloaded.document().getFileSizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + safeFileName + "\"")
                .body(new InputStreamResource(downloaded.contentStream()));
    }
}

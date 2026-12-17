package com.org.dos.support.response;

import java.time.Instant;

/**
 * Administrative metadata and extracted-text preview for a versioned SLA policy document.
 */
public record SlaPolicyDocumentResponse(
        Long id,
        int versionNumber,
        String fileName,
        String contentType,
        long fileSizeBytes,
        boolean active,
        String uploadedBy,
        Instant uploadedAt,
        int extractedCharCount,
        String extractedTextPreview
) {}

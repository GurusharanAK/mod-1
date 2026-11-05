package com.org.dos.support.attachment.service;

import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import org.apache.tika.Tika;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * File validation service performing deep magic-byte inspection via Apache Tika.
 * Validates allowed MIME types, max file size, file count, and computes SHA-256 checksums.
 * Traceability: FR-02, FR-27, NFR-01
 */
@Component
public class FileContentValidator {

    private static final Logger log = LoggerFactory.getLogger(FileContentValidator.class);
    private final Tika tika = new Tika();

    private final int maxFiles;
    private final long maxSizeBytes;
    private final Set<String> allowedContentTypes;

    public FileContentValidator(
            @Value("${dos.attachments.max-files:5}") int maxFiles,
            @Value("${dos.attachments.max-size-bytes:10485760}") long maxSizeBytes,
            @Value("${dos.attachments.allowed-content-types:image/png,image/jpeg,image/gif,image/webp}") List<String> allowedContentTypes) {
        this.maxFiles = maxFiles;
        this.maxSizeBytes = maxSizeBytes;
        this.allowedContentTypes = Set.copyOf(allowedContentTypes);
    }

    public ValidationResult validateAndInspect(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Attachment file is empty");
        }

        // 1. File Size Verification
        if (file.getSize() > maxSizeBytes) {
            log.warn("Attachment size {} exceeds configured limit of {} bytes", file.getSize(), maxSizeBytes);
            throw new BusinessException(
                    ErrorCode.ATTACHMENT_LIMIT_EXCEEDED,
                    String.format("File '%s' exceeds the maximum allowed size of %d MB",
                            file.getOriginalFilename(), maxSizeBytes / (1024 * 1024))
            );
        }

        // 2. Magic-Byte Content Type Detection via Apache Tika (FR-27)
        String detectedContentType;
        String sha256Hex;
        try (InputStream is = file.getInputStream()) {
            detectedContentType = tika.detect(is, file.getOriginalFilename());
        } catch (IOException e) {
            log.error("Failed to inspect file stream for '{}'", file.getOriginalFilename(), e);
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Unable to inspect file contents");
        }

        // Validate detected MIME type against allowed whitelist
        if (!isAllowedContentType(detectedContentType)) {
            log.warn("File '{}' detected as '{}', which is not in the allowed list: {}",
                    file.getOriginalFilename(), detectedContentType, allowedContentTypes);
            throw new BusinessException(
                    ErrorCode.INVALID_FILE_TYPE,
                    String.format("File '%s' has unsupported format '%s'. Only PNG, JPG, GIF, and WEBP images are permitted",
                            file.getOriginalFilename(), detectedContentType)
            );
        }

        // 3. Compute SHA-256 Checksum for Data Integrity & Anti-Tampering (NFR-01, NFR-06)
        try (InputStream is = file.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = is.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            sha256Hex = HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            log.error("Failed to calculate SHA-256 checksum for '{}'", file.getOriginalFilename(), e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to compute file checksum");
        }

        return new ValidationResult(detectedContentType, file.getSize(), sha256Hex);
    }

    public void validateAttachmentCount(int existingCount, int incomingCount) {
        if (existingCount + incomingCount > maxFiles) {
            log.warn("Total attachments ({}) would exceed limit of {}", existingCount + incomingCount, maxFiles);
            throw new BusinessException(
                    ErrorCode.ATTACHMENT_LIMIT_EXCEEDED,
                    String.format("Exceeded maximum of %d attachments per ticket (current: %d, adding: %d)",
                            maxFiles, existingCount, incomingCount)
            );
        }
    }

    private boolean isAllowedContentType(String mimeType) {
        if (mimeType == null) return false;
        // Normalize (e.g. image/x-png -> image/png)
        String normalized = mimeType.toLowerCase().trim();
        if ("image/x-png".equals(normalized)) normalized = "image/png";
        if ("image/pjpeg".equals(normalized)) normalized = "image/jpeg";
        return allowedContentTypes.contains(normalized);
    }

    public record ValidationResult(String detectedContentType, long fileSizeBytes, String sha256Checksum) {}
}

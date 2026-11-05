package com.org.dos.support.attachment.service;

import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * Local filesystem-backed storage service for local development and integration tests.
 * Traceability: FR-02, NFR-01
 */
@Service
@ConditionalOnProperty(name = "dos.storage.type", havingValue = "local", matchIfMissing = true)
public class LocalStorageService implements StorageService {

    private static final Logger log = LoggerFactory.getLogger(LocalStorageService.class);
    private final Path rootStorageDir;

    public LocalStorageService(@Value("${dos.storage.local-dir:target/storage/attachments}") String localDir) {
        this.rootStorageDir = Paths.get(localDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.rootStorageDir);
            log.info("Initialized local storage directory at: {}", this.rootStorageDir);
        } catch (IOException e) {
            log.error("Failed to initialize local storage directory", e);
        }
    }

    @Override
    public void storeFile(String storageKey, InputStream inputStream, String contentType, long sizeBytes) {
        Path targetPath = rootStorageDir.resolve(sanitizeKey(storageKey)).normalize();
        try {
            Files.createDirectories(targetPath.getParent());
            Files.copy(inputStream, targetPath, StandardCopyOption.REPLACE_EXISTING);
            log.debug("Stored local attachment [{}] at: {}", storageKey, targetPath);
        } catch (IOException e) {
            log.error("Failed to store file locally for key: {}", storageKey, e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to store file on storage backend");
        }
    }

    @Override
    public InputStream getFile(String storageKey) {
        Path targetPath = rootStorageDir.resolve(sanitizeKey(storageKey)).normalize();
        if (!Files.exists(targetPath)) {
            throw new BusinessException(ErrorCode.ATTACHMENT_NOT_FOUND, "Attachment file not found on disk");
        }
        try {
            return Files.newInputStream(targetPath);
        } catch (IOException e) {
            log.error("Failed to read local file: {}", targetPath, e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to retrieve attachment file");
        }
    }

    @Override
    public String generateDownloadUrl(String storageKey, String originalFileName) {
        return "/api/v1/attachments/download?key=" + storageKey;
    }

    @Override
    public void deleteFile(String storageKey) {
        Path targetPath = rootStorageDir.resolve(sanitizeKey(storageKey)).normalize();
        try {
            Files.deleteIfExists(targetPath);
            log.debug("Deleted local file: {}", targetPath);
        } catch (IOException e) {
            log.warn("Could not delete local file: {}", targetPath, e);
        }
    }

    private String sanitizeKey(String key) {
        return key.replace("..", "").replace("\\", "/");
    }
}

package com.org.dos.support.service.attachment;

import java.io.InputStream;

/**
 * Pluggable object storage interface supporting S3/MinIO and local filesystem fallback.
 * Traceability: FR-02, NFR-01
 */
public interface StorageService {

    void storeFile(String storageKey, InputStream inputStream, String contentType, long sizeBytes);

    InputStream getFile(String storageKey);

    String generateDownloadUrl(String storageKey, String originalFileName);

    void deleteFile(String storageKey);
}

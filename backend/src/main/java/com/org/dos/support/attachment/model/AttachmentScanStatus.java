package com.org.dos.support.attachment.model;

/**
 * Malware scan status for attachments.
 * Traceability: FR-02, NFR-01
 */
public enum AttachmentScanStatus {
    CLEAN,
    SCANNING,
    INFECTED,
    FAILED
}

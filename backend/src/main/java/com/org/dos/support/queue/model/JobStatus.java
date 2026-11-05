package com.org.dos.support.queue.model;

/**
 * Status of background durable backup jobs.
 * Traceability: NFR-16
 */
public enum JobStatus {
    PENDING,
    PROCESSING,
    COMPLETED,
    FAILED,
    DEAD_LETTER
}

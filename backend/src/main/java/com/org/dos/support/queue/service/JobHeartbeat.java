package com.org.dos.support.queue.service;

/**
 * Handle representing an active periodic heartbeat for a claimed queue job.
 * Implements AutoCloseable to guarantee safe cleanup without leaking background threads.
 * Traceability: F-5A2-01, NFR-16
 */
public interface JobHeartbeat extends AutoCloseable {

    @Override
    void close();

    /**
     * Checks if the lease renewal was rejected (e.g., job was reclaimed after crash or completed).
     */
    boolean isLost();
}


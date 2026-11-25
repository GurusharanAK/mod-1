-- ============================================================================
-- V4__queue_reliability_lease_and_retry.sql
-- Queue Reliability: Worker lease, heartbeat, and exponential backoff retries
-- Traceability: NFR-04, NFR-16, F-5A2-01, F-5A2-02
-- ============================================================================

ALTER TABLE job_queue_backup
    ADD COLUMN locked_by VARCHAR(100) NULL AFTER status,
    ADD COLUMN lease_expires_at TIMESTAMP NULL AFTER locked_by,
    ADD COLUMN retry_count INT NOT NULL DEFAULT 0 AFTER lease_expires_at,
    ADD COLUMN max_retries INT NOT NULL DEFAULT 3 AFTER retry_count,
    ADD COLUMN next_retry_at TIMESTAMP NULL AFTER max_retries;

CREATE INDEX idx_job_lease_recovery ON job_queue_backup (status, queue_name, lease_expires_at);
CREATE INDEX idx_job_retry ON job_queue_backup (status, queue_name, next_retry_at);


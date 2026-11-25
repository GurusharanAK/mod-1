-- =====================================================================
-- V5: Schema Parity (Hibernate 6.5 validate), Lifecycle & Audit Hardening
-- Traceability: Milestone P0 (§3.1, §3.2, §3.3, §3.4)
-- =====================================================================

-- 1. Users & Roles: explicit VARCHAR role_name length + server-side token revocation watermark
ALTER TABLE users
    ADD COLUMN token_revoked_before TIMESTAMP(6) NULL;

ALTER TABLE user_roles
    MODIFY COLUMN role_name VARCHAR(50) NOT NULL;

-- 2. Ticket attachments: explicit VARCHAR for scan_status
ALTER TABLE ticket_attachments
    MODIFY COLUMN scan_status VARCHAR(50) NOT NULL;

-- 3. SLA policy targets: explicit VARCHAR priority
ALTER TABLE sla_policy_targets
    MODIFY COLUMN priority VARCHAR(10) NOT NULL;

-- 4. Tickets: expand ENUMs to VARCHAR, add SRS lifecycle columns, migrate legacy enum names
ALTER TABLE tickets
    MODIFY COLUMN submission_type VARCHAR(50) NOT NULL,
    MODIFY COLUMN status VARCHAR(50) NOT NULL DEFAULT 'SUBMITTED',
    MODIFY COLUMN priority VARCHAR(10) NULL,
    MODIFY COLUMN closed_at TIMESTAMP(6) NULL,
    ADD COLUMN requester_phone VARCHAR(30) NULL,
    ADD COLUMN duplicate_of_ticket_number VARCHAR(30) NULL;

UPDATE tickets SET submission_type = 'REQUEST' WHERE submission_type = 'SERVICE_REQUEST';
UPDATE tickets SET status = 'SUBMITTED' WHERE status = 'NEW';
UPDATE tickets SET status = 'CLASSIFIED' WHERE status = 'TRIAGED';
UPDATE tickets SET status = 'CLOSED', closed_at = COALESCE(closed_at, updated_at) WHERE status = 'CONFIRMED';

-- 5. Ticket status history: explicit VARCHAR & legacy enum migration
ALTER TABLE ticket_status_history
    MODIFY COLUMN from_status VARCHAR(50) NOT NULL,
    MODIFY COLUMN to_status VARCHAR(50) NOT NULL;

UPDATE ticket_status_history SET from_status = 'SUBMITTED' WHERE from_status = 'NEW';
UPDATE ticket_status_history SET from_status = 'CLASSIFIED' WHERE from_status = 'TRIAGED';
UPDATE ticket_status_history SET from_status = 'CLOSED' WHERE from_status = 'CONFIRMED';
UPDATE ticket_status_history SET to_status = 'SUBMITTED' WHERE to_status = 'NEW';
UPDATE ticket_status_history SET to_status = 'CLASSIFIED' WHERE to_status = 'TRIAGED';
UPDATE ticket_status_history SET to_status = 'CLOSED' WHERE to_status = 'CONFIRMED';

-- 6. AI triage records: VARCHAR & TEXT parity + legacy enum migration
ALTER TABLE ticket_ai_triage
    MODIFY COLUMN recommended_type VARCHAR(50) NOT NULL,
    MODIFY COLUMN recommended_priority VARCHAR(10) NOT NULL,
    MODIFY COLUMN rationale TEXT NOT NULL,
    MODIFY COLUMN extracted_symptoms TEXT NULL,
    MODIFY COLUMN urgency_indicators TEXT NULL,
    MODIFY COLUMN keywords TEXT NULL,
    MODIFY COLUMN raw_response_json TEXT NULL;

UPDATE ticket_ai_triage SET recommended_type = 'REQUEST' WHERE recommended_type = 'SERVICE_REQUEST';

-- 7. Integrations & job queue backup: VARCHAR & TEXT parity
ALTER TABLE failed_integrations
    MODIFY COLUMN payload_json TEXT NOT NULL,
    MODIFY COLUMN error_message TEXT NOT NULL;

ALTER TABLE job_queue_backup
    MODIFY COLUMN status VARCHAR(50) NOT NULL,
    MODIFY COLUMN payload_json TEXT NOT NULL,
    MODIFY COLUMN error_message TEXT NULL;

-- 8. Audit log: single-INSERT deterministic UUID, TEXT details, millisecond/microsecond timestamp parity
ALTER TABLE audit_log
    ADD COLUMN event_uuid VARCHAR(36) NULL AFTER id,
    MODIFY COLUMN details TEXT NOT NULL,
    MODIFY COLUMN created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);

UPDATE audit_log
SET event_uuid = UUID()
WHERE event_uuid IS NULL;

ALTER TABLE audit_log
    MODIFY COLUMN event_uuid VARCHAR(36) NOT NULL,
    ADD CONSTRAINT uk_audit_event_uuid UNIQUE (event_uuid);

-- 9. Distributed UTC ticket number sequence table
CREATE TABLE IF NOT EXISTS ticket_number_sequences (
    seq_date VARCHAR(8) NOT NULL PRIMARY KEY,
    last_seq BIGINT NOT NULL DEFAULT 0
);

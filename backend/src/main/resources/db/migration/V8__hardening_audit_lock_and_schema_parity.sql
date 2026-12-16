-- =====================================================================
-- V8: Audit Chain Lock Head Hash + Schema Parity Hardening
-- =====================================================================

-- 1. Store last_hash on singleton audit_chain_lock row so MySQL 8 REPEATABLE_READ
--    transactions read the latest committed head under FOR UPDATE instead of stale MVCC snapshots (C-1).
ALTER TABLE audit_chain_lock
    ADD COLUMN last_hash VARCHAR(64) NOT NULL DEFAULT '0000000000000000000000000000000000000000000000000000000000000000';

UPDATE audit_chain_lock
SET last_hash = COALESCE(
    (SELECT current_hash FROM audit_log ORDER BY id DESC LIMIT 1),
    '0000000000000000000000000000000000000000000000000000000000000000'
)
WHERE id = 1;

-- 2. Widen business_calendars.work_days to match JPA length=100 (7-day names exceed 50 chars) (M-1).
ALTER TABLE business_calendars
    MODIFY COLUMN work_days VARCHAR(100) NOT NULL;

-- 3. Widen sla_policy_documents.extracted_text to MEDIUMTEXT and enforce unique version_number (M-1).
ALTER TABLE sla_policy_documents
    MODIFY COLUMN extracted_text MEDIUMTEXT NOT NULL;

ALTER TABLE sla_policy_documents
    ADD CONSTRAINT uk_sla_policy_doc_version UNIQUE (version_number);

-- 4. Make sla_breach_events.threshold_pct NOT NULL so MySQL UNIQUE index enforces deduplication (M-1).
UPDATE sla_breach_events
SET threshold_pct = 100
WHERE threshold_pct IS NULL;

ALTER TABLE sla_breach_events
    MODIFY COLUMN threshold_pct INT NOT NULL DEFAULT 100;

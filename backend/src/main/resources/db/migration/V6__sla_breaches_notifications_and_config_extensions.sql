-- =====================================================================
-- V6: SLA Breach Events, Policy Matching Extensions, Notifications & AI/Ticket Parity
-- Traceability: Milestone P1 (§3.2, §3.3, §3.5)
-- =====================================================================

-- 1. Ticket AI triage: persist recommended_affected_service
ALTER TABLE ticket_ai_triage
    ADD COLUMN recommended_affected_service VARCHAR(100) NULL AFTER recommended_category;

-- 2. Tickets: track continuous duration in PENDING_REQUESTER state
ALTER TABLE tickets
    ADD COLUMN pending_requester_since TIMESTAMP(6) NULL;

-- 3. SLA policies: department & submission type matching rules
ALTER TABLE sla_policies
    ADD COLUMN department_id BIGINT NULL,
    ADD COLUMN submission_type VARCHAR(50) NULL,
    ADD COLUMN priority_order INT NOT NULL DEFAULT 0;

-- 4. Idempotent SLA warning & breach events
CREATE TABLE IF NOT EXISTS sla_breach_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ticket_id BIGINT NOT NULL,
    sla_policy_id BIGINT NULL,
    event_type VARCHAR(30) NOT NULL,
    target_type VARCHAR(20) NOT NULL,
    threshold_pct INT NULL,
    occurred_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    escalation_action VARCHAR(255) NULL,
    CONSTRAINT fk_sla_breach_ticket FOREIGN KEY (ticket_id) REFERENCES tickets(id) ON DELETE CASCADE,
    CONSTRAINT uk_sla_breach_idempotent UNIQUE (ticket_id, event_type, target_type, threshold_pct),
    INDEX idx_sla_breach_ticket (ticket_id, occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 5. Notification rules & delivery audit log
CREATE TABLE IF NOT EXISTS notification_rules (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    rule_name VARCHAR(100) NOT NULL,
    event_type VARCHAR(60) NOT NULL,
    channel VARCHAR(30) NOT NULL,
    recipient_spec VARCHAR(255) NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_notif_rule_event (event_type, is_active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS notification_deliveries (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ticket_id BIGINT NULL,
    rule_id BIGINT NULL,
    event_type VARCHAR(60) NOT NULL,
    channel VARCHAR(30) NOT NULL,
    recipient VARCHAR(255) NOT NULL,
    subject VARCHAR(255) NULL,
    payload TEXT NOT NULL,
    status VARCHAR(30) NOT NULL,
    error_message TEXT NULL,
    sent_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_notif_deliv_ticket (ticket_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ============================================================================
-- V2__seed_initial_data.sql - Seed Essential Metadata & Configurations
-- Traceability: FR-07, FR-14, FR-38, FR-42, OQ-02, OQ-03, OQ-06, OQ-10
-- ============================================================================

-- Seed Departments (FR-07, OQ-03)
INSERT INTO departments (code, name, description, is_active) VALUES
('IT_SUPPORT', 'IT Support', 'Hardware, desktop, software licenses and workplace support', TRUE),
('DEVOPS_INFRA', 'DevOps & Cloud Infrastructure', 'CI/CD, Cloud, Kubernetes, Redis, and network services', TRUE),
('ENG_CORE', 'Engineering / Platform Core', 'Core applications, APIs, microservices and product bugs', TRUE),
('INFOSEC', 'Information Security', 'Security incidents, access control reviews and vulnerability remediation', TRUE),
('HR_OPS', 'HR Operations', 'Employee onboarding, HR systems and organizational queries', TRUE);

-- Seed Business Calendar (FR-14, FR-38)
INSERT INTO business_calendars (calendar_name, timezone, work_start_time, work_end_time, work_days, is_default) VALUES
('Default Business Calendar', 'UTC', '09:00:00', '18:00:00', 'MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY', TRUE);

SET @default_cal_id = (SELECT id FROM business_calendars WHERE calendar_name = 'Default Business Calendar');

-- Seed Default SLA Policy (FR-14, FR-15, FR-16, OQ-02)
INSERT INTO sla_policies (policy_name, description, calendar_id, is_default, is_active) VALUES
('Standard Enterprise SLA Policy', 'Default SLA agreements per priority scale', @default_cal_id, TRUE, TRUE);

SET @default_policy_id = (SELECT id FROM sla_policies WHERE policy_name = 'Standard Enterprise SLA Policy');

-- Seed Targets: P1 (15m/4h, 24x7), P2 (1h/8h), P3 (4h/24h), P4 (8h/72h)
INSERT INTO sla_policy_targets (policy_id, priority, response_target_minutes, resolution_target_minutes, warning_threshold_pcts, is_24x7) VALUES
(@default_policy_id, 'P1', 15, 240, '50,75,90', TRUE),
(@default_policy_id, 'P2', 60, 480, '50,75,90', FALSE),
(@default_policy_id, 'P3', 240, 1440, '50,75,90', FALSE),
(@default_policy_id, 'P4', 480, 4320, '50,75,90', FALSE);

-- Seed System Configurations (FR-38, OQ-06, OQ-09, OQ-10, OQ-17)
INSERT INTO system_configurations (config_key, config_value, value_type, description, updated_by) VALUES
('attachment.max-count', '5', 'INTEGER', 'Maximum number of attachments allowed per ticket', 'SYSTEM_SEED'),
('attachment.max-size-bytes', '10485760', 'INTEGER', 'Maximum size per file attachment in bytes (10MB)', 'SYSTEM_SEED'),
('ai.triage.confidence-threshold', '0.75', 'DECIMAL', 'Minimum confidence score for automatic classification', 'SYSTEM_SEED'),
('retention.closed-ticket-days', '2555', 'INTEGER', 'Retention window for closed tickets in days (7 years)', 'SYSTEM_SEED'),
('retention.attachment-days', '90', 'INTEGER', 'Retention window for ticket attachments post closure', 'SYSTEM_SEED'),
('auth.max-failed-attempts', '5', 'INTEGER', 'Consecutive failed login attempts before lockout', 'SYSTEM_SEED'),
('auth.lockout-minutes', '15', 'INTEGER', 'Account lockout duration in minutes', 'SYSTEM_SEED');

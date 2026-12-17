-- =====================================================================
-- V7: SLA Policy Documents & Multi-Provider AI Triage Configuration
-- =====================================================================

CREATE TABLE IF NOT EXISTS sla_policy_documents (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    version_number INT NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    content_type VARCHAR(100) NOT NULL,
    file_size_bytes BIGINT NOT NULL,
    checksum_sha256 VARCHAR(64) NOT NULL,
    storage_key VARCHAR(500) NOT NULL,
    extracted_text TEXT NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT FALSE,
    uploaded_by VARCHAR(150) NOT NULL,
    uploaded_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_sla_doc_active (is_active, uploaded_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT IGNORE INTO system_configurations (config_key, config_value, value_type, description, updated_by) VALUES
('ai.triage.provider', 'CLAUDE', 'STRING', 'Active AI triage provider: CLAUDE or GEMINI', 'SYSTEM_SEED'),
('ai.triage.sla-doc-max-chars', '12000', 'INTEGER', 'Maximum characters from active SLA policy document injected into AI triage prompt', 'SYSTEM_SEED');

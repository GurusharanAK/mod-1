-- =====================================================================
-- V9: Per-User Jira Account Connections & Accept-Link Config
-- =====================================================================

CREATE TABLE IF NOT EXISTS user_jira_connections (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    jira_site_url VARCHAR(255) NOT NULL,
    jira_email VARCHAR(255) NOT NULL,
    jira_account_id VARCHAR(128) NOT NULL,
    api_token_enc TEXT NOT NULL,
    connected_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_user_jira_conn_user UNIQUE (user_id),
    CONSTRAINT fk_user_jira_conn_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

INSERT INTO system_configurations (config_key, config_value, value_type, description, updated_by)
SELECT 'jira.require-link-for-accept',
       'false',
       'BOOLEAN',
       'Require resolvers to link their Jira account before accepting tickets',
       'SYSTEM_SEED'
FROM DUAL
WHERE NOT EXISTS (
    SELECT 1 FROM system_configurations WHERE config_key = 'jira.require-link-for-accept'
);

-- =====================================================================
-- V10: Department Jira Project Key & Auto Department Notification Config
-- =====================================================================

ALTER TABLE departments ADD COLUMN jira_project_key VARCHAR(32) NULL;

INSERT INTO system_configurations (config_key, config_value, value_type, description, updated_by)
SELECT 'jira.auto-notify-on-department-route',
       'true',
       'BOOLEAN',
       'Automatically create a Jira issue and notify linked department resolvers when a ticket is routed to a department',
       'SYSTEM_SEED'
FROM DUAL
WHERE NOT EXISTS (
    SELECT 1 FROM system_configurations WHERE config_key = 'jira.auto-notify-on-department-route'
);

INSERT INTO system_configurations (config_key, config_value, value_type, description, updated_by)
SELECT 'jira.default-project-key',
       'SUP',
       'STRING',
       'Fallback Jira project key when a department has no specific jira_project_key configured',
       'SYSTEM_SEED'
FROM DUAL
WHERE NOT EXISTS (
    SELECT 1 FROM system_configurations WHERE config_key = 'jira.default-project-key'
);

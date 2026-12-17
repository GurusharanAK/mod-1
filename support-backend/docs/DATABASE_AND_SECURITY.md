# Database Schema, Security Controls & Operations Runbook — Module 01

> **Database Engine**: MySQL 8.0 / 8.4 (`utf8mb4_unicode_ci`, `InnoDB`, UTC timestamps)  
> **Schema Validation**: Flyway `V1`–`V10` (`spring.jpa.hibernate.ddl-auto=validate`)

---

## 1. Flyway Migration History (`support-backend/src/main/resources/db/migration`)

| Migration | Script | Summary of Schema & Seed Changes |
|---|---|---|
| **V1** | `V1__initial_schema.sql` | Creates the initial **22** tables: `users`, `user_roles`, `refresh_tokens`, `departments`, `routing_rules`, `system_configurations`, `business_calendars`, `calendar_holidays`, `sla_policies`, `sla_policy_targets`, `tickets`, `ticket_attachments`, `ticket_ai_triage`, `ticket_ai_overrides`, `ticket_status_history`, `ticket_assignment_history`, `ticket_comments`, `integration_links`, `failed_integrations`, `processed_webhook_events`, `audit_log`, and `job_queue_backup`. |
| **V2** | `V2__seed_initial_data.sql` | Seeds 5 resolver departments (`IT_SUPPORT`, `DEVOPS_INFRA`, `ENG_CORE`, `INFOSEC`, `HR_OPS`), `Default Business Calendar` (`UTC`, `09:00`–`18:00`, Mon–Fri), `Standard Enterprise SLA Policy` + `P1`–`P4` targets (`50,75,90` thresholds), and 7 baseline `system_configurations` keys. |
| **V3** | `V3__audit_chain_lock.sql` | Creates singleton pessimistic serializer table `audit_chain_lock` (`id = 1`) for multi-replica hash-chain ordering. |
| **V4** | `V4__queue_reliability_lease_and_retry.sql` | Alters `job_queue_backup` with worker lease & backoff columns (`locked_by`, `lease_expires_at`, `retry_count`, `max_retries`, `next_retry_at`) and composite recovery indexes. |
| **V5** | `V5__schema_parity_lifecycle_and_audit_fixes.sql` | Adds `users.token_revoked_before`, `tickets.requester_phone`, `tickets.duplicate_of_ticket_number`; aligns enum/JSON columns to `VARCHAR`/`TEXT` for Hibernate 6.5 `validate` parity; adds `audit_log.event_uuid` (`uk_audit_event_uuid`) and `TIMESTAMP(6)` precision; creates `ticket_number_sequences`. |
| **V6** | `V6__sla_breaches_notifications_and_config_extensions.sql` | Adds `ticket_ai_triage.recommended_affected_service`, `tickets.pending_requester_since`, and scoped `sla_policies` columns (`department_id`, `submission_type`, `priority_order`); creates `sla_breach_events`, `notification_rules`, and `notification_deliveries`. |
| **V7** | `V7__sla_policy_documents_and_ai_provider.sql` | Creates `sla_policy_documents` (28th table, with `idx_sla_doc_active`) and idempotently seeds `ai.triage.provider` (`CLAUDE`) and `ai.triage.sla-doc-max-chars` (`12000`) in `system_configurations` (also mirrored in `DataSeeder.java` for H2 `local` mode). |
| **V8** | `V8__hardening_audit_lock_and_schema_parity.sql` | Adds `audit_chain_lock.last_hash VARCHAR(64)` (backfilled from latest `audit_log.current_hash`) to prevent MySQL 8 `REPEATABLE_READ` MVCC snapshot forks; widens `business_calendars.work_days` to `VARCHAR(100)`; widens `sla_policy_documents.extracted_text` to `MEDIUMTEXT` with `UNIQUE uk_sla_policy_doc_version (version_number)`; normalizes `sla_breach_events.threshold_pct INT NOT NULL DEFAULT 100`. |
| **V9** | `V9__user_jira_connections.sql` | Creates `user_jira_connections` (29th table: `user_id` unique FK to `users(id) ON DELETE CASCADE`, `jira_site_url`, `jira_email`, `jira_account_id`, AES-256-GCM encrypted `api_token_enc`, `connected_at`, `updated_at`) and idempotently seeds `jira.require-link-for-accept` (`false`, `BOOLEAN`). |
| **V10** | `V10__department_jira_project_and_auto_notify.sql` | Adds nullable `departments.jira_project_key VARCHAR(32)` and idempotently seeds `jira.auto-notify-on-department-route` (`true`, `BOOLEAN`) and `jira.default-project-key` (`SUP`, `STRING`) in `system_configurations`. |

---

## 2. Entity-Relationship Overview & Complete Table Inventory

### 2.1 Core ER Diagram

```mermaid
erDiagram
    USERS ||--o{ USER_ROLES : "has roles"
    USERS ||--o{ REFRESH_TOKENS : "sessions"
    USERS ||--o| USER_JIRA_CONNECTIONS : "links Jira"
    USERS ||--o{ TICKETS : "submits / owns / resolves"
    DEPARTMENTS ||--o{ ROUTING_RULES : "routes to"
    DEPARTMENTS ||--o{ TICKETS : "assigned dept"
    BUSINESS_CALENDARS ||--o{ CALENDAR_HOLIDAYS : "excludes dates"
    BUSINESS_CALENDARS ||--o{ SLA_POLICIES : "governs window"
    SLA_POLICIES ||--o{ SLA_POLICY_TARGETS : "priority targets"
    SLA_POLICIES ||--o{ TICKETS : "applied policy"
    TICKETS ||--o{ TICKET_ATTACHMENTS : "evidence"
    TICKETS ||--o| TICKET_AI_TRIAGE : "AI analysis"
    TICKETS ||--o{ TICKET_AI_OVERRIDES : "human overrides"
    TICKETS ||--o{ TICKET_STATUS_HISTORY : "lifecycle log"
    TICKETS ||--o{ TICKET_ASSIGNMENT_HISTORY : "ownership log"
    TICKETS ||--o{ TICKET_COMMENTS : "public & internal notes"
    TICKETS ||--o{ SLA_BREACH_EVENTS : "warnings & breaches"
    TICKETS ||--o{ INTEGRATION_LINKS : "Jira / ADO links"
    TICKETS ||--o{ FAILED_INTEGRATIONS : "DLQ retries"
```

### 2.2 Complete 29-Table Reference

| # | Table | Primary Key | Foreign Keys & Unique Constraints | Key Columns & Purpose |
|---|---|---|---|---|
| 1 | `users` | `id BIGINT` | `UNIQUE(username)`, `UNIQUE(employee_id)`, `UNIQUE(email)` | `password_hash`, `full_name`, `department`, `location`, `manager_name`, `contact_phone`, `is_active`, `failed_login_attempts`, `lockout_until`, `token_revoked_before`. |
| 2 | `user_roles` | `(user_id, role_name)` | `FK user_id -> users(id) ON DELETE CASCADE` | Element collection storing `ROLE_REQUESTER`, `ROLE_SUPPORT_AGENT`, `ROLE_RESOLVER`, `ROLE_ADMINISTRATOR`. |
| 3 | `refresh_tokens` | `id BIGINT` | `UNIQUE(token_hash)`, `FK user_id -> users(id) ON DELETE CASCADE` | SHA-256 `token_hash` (never raw token), `expires_at`, `is_revoked`, `revoked_at`, `replaced_by_hash`. |
| 4 | `departments` | `id BIGINT` | `UNIQUE(code)` | `code`, `name`, `description`, `is_active`, `jira_project_key` — whitelist & Jira project mapping for AI triage & manual routing (`FR-07`, `V10`). |
| 5 | `routing_rules` | `id BIGINT` | `FK target_department_id -> departments(id)` | `rule_name`, `category_pattern`, `keyword_pattern`, `priority_order`, `is_active`. |
| 6 | `system_configurations` | `config_key VARCHAR(100)` | — | `config_value`, `value_type` (`INTEGER`, `DECIMAL`, `STRING`, `BOOLEAN`), `description`, `updated_by`, `updated_at`. |
| 7 | `business_calendars` | `id BIGINT` | `UNIQUE(calendar_name)` | `timezone`, `work_start_time`, `work_end_time`, `work_days`, `is_default`. |
| 8 | `calendar_holidays` | `id BIGINT` | `UNIQUE(calendar_id, holiday_date)`, `FK calendar_id -> business_calendars(id) ON DELETE CASCADE` | `holiday_date`, `holiday_name` excluded from business-hours SLA calculations. |
| 9 | `sla_policies` | `id BIGINT` | `UNIQUE(policy_name)`, `FK calendar_id -> business_calendars(id)` | `is_default`, `is_active`, `department_id`, `submission_type`, `priority_order`. |
| 10 | `sla_policy_targets` | `id BIGINT` | `UNIQUE(policy_id, priority)`, `FK policy_id -> sla_policies(id) ON DELETE CASCADE` | `priority` (`P1`–`P4`), `response_target_minutes`, `resolution_target_minutes`, `warning_threshold_pcts`, `is_24x7`. |
| 11 | `sla_breach_events` | `id BIGINT` | `UNIQUE uk_sla_breach_idempotent (ticket_id, event_type, target_type, threshold_pct)`, `FK ticket_id -> tickets(id) ON DELETE CASCADE` | `sla_policy_id`, `event_type` (`WARNING`/`BREACH`), `target_type` (`RESPONSE`/`RESOLUTION`), `threshold_pct`, `occurred_at`, `escalation_action`. |
| 12 | `tickets` | `id BIGINT` | `UNIQUE(ticket_number)`, FKs to `users` (`requester_id`, `assigned_user_id`, `resolver_id`), `departments`, `sla_policies` | Optimistic `@Version` `version`, `submission_type`, `status`, `priority`, immutable requester snapshot, ownership fields, SLA deadlines & pause counters, resolution/closure/reopen/duplicate fields. |
| 13 | `ticket_number_sequences` | `seq_date VARCHAR(8)` | — | UTC `yyyyMMdd` key + `last_seq BIGINT` locked via `PESSIMISTIC_WRITE` for `DOS-YYYYMMDD-XXXX` generation. |
| 14 | `ticket_attachments` | `id BIGINT` | `UNIQUE(storage_key)`, `FK ticket_id -> tickets(id) ON DELETE CASCADE`, `FK uploaded_by -> users(id)` | `file_name`, `content_type`, `file_size_bytes`, `sha256_checksum`, `scan_status` (`CLEAN`, `SCANNING`, `INFECTED`, `FAILED`). |
| 15 | `ticket_ai_triage` | `id BIGINT` | `UNIQUE(ticket_id)`, `FK ticket_id -> tickets(id) ON DELETE CASCADE`, `FK recommended_department_id -> departments(id)` | `recommended_type`, `recommended_category`, `recommended_affected_service`, `recommended_priority`, `confidence_score`, `rationale`, `extracted_symptoms`, `urgency_indicators`, `keywords`, `model_version`, `prompt_version`, `raw_response_json`, `is_auto_applied`. |
| 16 | `ticket_ai_overrides` | `id BIGINT` | `FK ticket_id -> tickets(id) ON DELETE CASCADE`, `FK overridden_by -> users(id)` | `field_name`, `original_value`, `new_value`, `override_reason`, `created_at` (`FR-10`). |
| 17 | `ticket_status_history` | `id BIGINT` | `FK ticket_id -> tickets(id) ON DELETE CASCADE`, `FK actor_id -> users(id)` | `@Immutable` append-only transitions: `from_status`, `to_status`, `actor_type`, `transition_reason`, `created_at`. |
| 18 | `ticket_assignment_history` | `id BIGINT` | `FK ticket_id -> tickets(id) ON DELETE CASCADE`, FKs `assigned_user_id`, `assigned_by -> users(id)` | `assigned_team`, `reassignment_reason` (including `SELF_ACCEPT:` & `ESCALATED:`), `assigned_at`. |
| 19 | `ticket_comments` | `id BIGINT` | `FK ticket_id -> tickets(id) ON DELETE CASCADE`, `FK author_id -> users(id)` | `comment_text`, `is_internal` (filtered out for non-staff), `created_at`. |
| 20 | `integration_links` | `id BIGINT` | `UNIQUE(ticket_id, system_type, external_key)`, `FK ticket_id -> tickets(id) ON DELETE CASCADE` | `system_type` (`JIRA`, `AZURE_DEVOPS`), `external_id`, `external_key`, `external_url`, `sync_status`, `last_sync_at`. |
| 21 | `failed_integrations` | `id BIGINT` | `FK ticket_id -> tickets(id) ON DELETE CASCADE`, `FK resolved_by -> users(id)` | Outbound integration DLQ: `system_type`, `operation`, `payload_json`, `error_message`, `attempt_count`, `max_retries` (default 5), `next_retry_at`, `is_resolved`. |
| 22 | `processed_webhook_events` | `id BIGINT` | `UNIQUE(idempotency_key)` | Inbound webhook replay ledger: `idempotency_key`, `source_system`, `processed_at`. |
| 23 | `notification_rules` | `id BIGINT` | — | `rule_name`, `event_type`, `channel` (`EMAIL`, `WEBHOOK`), `recipient_spec` (`REQUESTER`, `ASSIGNEE`, `ADMINS`, or explicit address/URL), `is_active`. |
| 24 | `notification_deliveries` | `id BIGINT` | — | Delivery audit log: `ticket_id`, `rule_id`, `event_type`, `channel`, `recipient`, `subject`, `payload`, `status`, `error_message`, `sent_at`. |
| 25 | `job_queue_backup` | `id BIGINT` | `UNIQUE(job_id)` | Durable queue store: `queue_name`, `payload_json`, `status` (`PENDING`, `PROCESSING`, `COMPLETED`, `FAILED`, `DEAD_LETTER`), `locked_by`, `lease_expires_at`, `retry_count`, `max_retries`, `next_retry_at`, `error_message`. |
| 26 | `audit_log` | `id BIGINT` | `UNIQUE uk_audit_event_uuid (event_uuid)` | Tamper-evident ledger: `entity_type`, `entity_id`, `action`, `actor_id`, `actor_type`, `actor_role`, `details`, `previous_hash`, `current_hash`, `created_at TIMESTAMP(6)`. |
| 27 | `audit_chain_lock` | `id BIGINT` | Singleton row `id = 1` | Pessimistic write lock target (`SELECT ... FOR UPDATE`) storing `last_hash` (`V8`) to serialize hash-chain appends across replicas. |
| 28 | `sla_policy_documents` | `id BIGINT` | `UNIQUE uk_sla_policy_doc_version (version_number)`, `INDEX idx_sla_doc_active (is_active, uploaded_at)` | Versioned AI SLA policy files: `version_number`, `file_name`, `content_type`, `file_size_bytes`, `checksum_sha256`, `storage_key`, `extracted_text` (`MEDIUMTEXT`), `is_active`, `uploaded_by`, `uploaded_at`. |
| 29 | `user_jira_connections` | `id BIGINT` | `UNIQUE uk_user_jira_conn_user (user_id)`, `FK user_id -> users(id) ON DELETE CASCADE` | Per-user linked Jira Cloud credentials (`V9`): `jira_site_url`, `jira_email`, `jira_account_id`, `api_token_enc` (AES-256-GCM ciphertext), `connected_at`, `updated_at`. |

---

## 3. Defense-in-Depth Security Architecture

### 3.1 JWT Key Rotation (`kid`) & Immediate Session Revocation (`NFR-17`)
- **Multi-Key Rotation (`JwtTokenProvider`):** Configure `JWT_SECRETS=k2:<newBase64Key>,k1:<oldBase64Key>`. All newly minted tokens carry header `"kid": "k2"` signed with `k2`, while in-flight tokens signed with `k1` continue verifying seamlessly until their 15-minute expiry. Keys shorter than 256 bits (32 bytes) or matching the known development secret in `prod` cause immediate startup failure.
- **Dual-Layer Denylist + Watermark (`RedisTokenDenylistService` & `JwtAuthFilter`):**
  - Individual logout revokes `dos:auth:denylist:{jti}` in Redis **and** mirrors the revocation into a bounded (`10,000`-entry) local `ConcurrentHashMap` fail-safe so revocations remain enforced even during a transient Redis outage (`dos.auth.denylist.redis_fallback` counter).
  - Password changes (`POST /api/v1/auth/change-password`), refresh-token reuse detection, admin role updates (`PUT /api/v1/admin/users/{userId}/roles`), and explicit admin revocations (`POST /api/v1/admin/users/{userId}/revoke-tokens`) atomically revoke all DB `refresh_tokens`, advance `users.token_revoked_before`, and publish `dos:auth:revoked-before:{userId}` in Redis + local cache. Freshly minted tokens bump `iat` past `tokenRevokedBefore` to prevent sub-second clock collision.

### 3.2 Rate Limiting, Timing-Safe Auth & Atomic Lockouts
- **Sliding-Window Rate Limiting (`LoginRateLimitFilter`):** Enforces 60-second Redis ZSET windows (with bounded local fallback) at `10 req/min/IP` on `/login` & `/refresh` and `5 req/min/username` on `/login`, returning `429 Too Many Requests` + `Retry-After: 60` + `AUTH_RATE_LIMITED` security audit.
- **Timing-Safe Unknown User Mitigation (`AuthService`):** Executes a dummy BCrypt hash check when a username does not exist to prevent user-enumeration timing side channels.
- **Atomic Account Lockout:** Failed logins execute atomic SQL `UserRepository.incrementFailedLoginAttempts`. Reaching `auth.max-failed-attempts` (default `5`) sets `lockout_until = now + 15m` (`auth.lockout-minutes`), logs `ACCOUNT_LOCKED` (`REQUIRES_NEW`), and rejects requests with `403 ACCOUNT_LOCKED` until expiry.

### 3.3 Attachment Security Pipeline (`FileContentValidator`, `DefaultMalwareScanner`, `S3StorageService`)
1. **Count & Size Enforcement:** `FileContentValidator` queries `DynamicConfigService` keys `attachment.max-count` and `attachment.max-size-bytes` (falling back to `dos.attachments.max-files` = `5` and `dos.attachments.max-size-bytes` = `10485760` bytes / 10 MB) alongside Spring multipart limits (`10MB` file / `50MB` request) and Nginx `client_max_body_size 50M`.
2. **Pure Magic-Byte Detection:** Inspects raw byte streams via `org.apache.tika.Tika#detect(InputStream)` without filename hints, allowing **only** `image/png`, `image/jpeg`, `image/gif`, and `image/webp`. Polyglot or spoofed extensions throw `400 INVALID_FILE_TYPE`.
3. **EXIF / Metadata Stripping (`sanitizeBytes`):**
   - `image/png`: Strips `eXIf`, `tEXt`, `zTXt`, and `iTXt` chunks and re-encodes via `ImageIO`.
   - `image/jpeg`: Strips `APP1` (EXIF/XMP), `APP2` (ICC/FPXR), `APP13` (IPTC), and `COM` (`0xFE`) segments via `stripJpegAppSegments`, then re-encodes via `ImageIO` (falling back to segment-stripped bytes).
   - `image/webp`: Parses the RIFF container and removes `EXIF` and `XMP ` chunks while recomputing the RIFF payload length header.
4. **Malware Scanning (`DefaultMalwareScanner`):** Scans sanitized bytes for EICAR signatures and optionally streams bytes over TCP (`zINSTREAM\0`) to a ClamAV daemon (`dos.attachments.malware-scan.clamav-enabled=true`). Uploads fail closed (`400 MALWARE_DETECTED` on hit or `503 MALWARE_SCAN_FAILED` if scanner errors) and non-`CLEAN` files are never served by `AttachmentService`.
5. **Object Storage & Compensation Cleanup (`AttachmentService`, `S3StorageService`):** Computes SHA-256 checksums, stores objects with path-style addressing (`dos-attachments` bucket), supports time-limited S3 presigned URLs (`presigned-url-expiration-seconds: 900`), and deletes already-uploaded S3 keys if a multi-file upload batch fails mid-transaction.

### 3.4 Log Redaction & Data Retention
- **Automatic Log Scrubbing (`SanitizingMessageConverter`):** Wired into Logback (`logback-spring.xml`) to redact `Bearer <token>`, `password|passwd|secret|api_key|access_token|refresh_token=<val>`, SSNs (`\d{3}-\d{2}-\d{4}`), and 13–16 digit payment card numbers before log lines reach stdout or disk.
- **Data Retention (`DataRetentionScheduler`):** Executes daily at `02:00` (`0 0 2 * * *`) under distributed lock `dos:locks:data-retention`, isolating each ticket in `PROPAGATION_REQUIRES_NEW`. Decouples attachment cleanup (`retention.attachment-days`, logging `RETENTION_ATTACHMENTS_PURGED`) from closed-ticket requester PII anonymization (`retention.closed-ticket-days`, redacting requester fields and logging `RETENTION_PII_ANONYMIZED`).

### 3.5 Admin Governance, SLA Policy Documents & Multi-Provider AI / Integration Auth
- **Administrator Member Controls (`AdminUserService`):** Onboarding (`POST /api/v1/admin/users`) generates a 14-character `SecureRandom` temporary password that is BCrypt-hashed before persistence, returned once in `CreateMemberResponse`, and never written to application logs or audit payloads (`USER_CREATED`). Role mutations (`PUT /api/v1/admin/users/{userId}/roles`) enforce self-lockout protection (an Administrator cannot remove their own `ROLE_ADMINISTRATOR`), write `USER_ROLES_UPDATED` audit entries, and immediately revoke all active user sessions so stale JWT role claims cannot be reused.
- **SLA Policy Document Security (`SlaPolicyDocumentService` & `PromptSanitizer`):** Uploads validate extension and Apache Tika magic bytes for `.pdf`, `.docx`, `.txt`, and `.md` (10 MB limit), scan via `MalwareScanner`, extract clean UTF-8 text via Apache PDFBox 3.0.3 / Apache POI 5.3.0, compute SHA-256 checksums, persist binaries via `StorageService` with `TransactionSynchronization.afterCompletion(STATUS_ROLLED_BACK)` cleanup, audit `SLA_POLICY_DOC_UPLOADED` / `SLA_POLICY_DOC_ACTIVATED`, and escape `</?sla_policy_document>` closing tags before prompt injection.
- **AI Provider, Per-User Jira Encryption & Integration Auth (`GeminiTriageClient`, `JiraTokenEncryptionService`, `UserJiraConnectionService`, `HttpJiraClient`):** `GeminiTriageClient` transmits `GEMINI_API_KEY` exclusively in the `x-goog-api-key` HTTP header (never in URL query parameters). `JiraTokenEncryptionService` encrypts per-user Jira API tokens at rest using `AES/GCM/NoPadding` with a 12-byte `SecureRandom` IV and 128-bit GCM auth tag (`Base64(iv || ciphertext)`), requiring a 32-byte Base64 `JIRA_TOKEN_ENCRYPTION_KEY` in `prod` (failing fast on startup if missing/invalid) while using a deterministic dev-only fallback in non-`prod`. `UserJiraConnectionService` enforces HTTPS and blocks private/loopback/link-local targets in `prod` (SSRF guard) before verifying `/rest/api/2/myself` outside DB transactions, auditing `JIRA_ACCOUNT_CONNECTED` / `JIRA_ACCOUNT_DISCONNECTED` without ever returning or logging tokens. Resolver issue create/link calls use the acting user's decrypted token, whereas automated department routing (`JIRA_ISSUE_AUTO_CREATED`), ownership comments, and SLA deadline alerts authenticate with the shared service account (`JIRA_USERNAME` + `JIRA_AUTH_TOKEN`) and tag resolvers via `[~accountid:<jiraAccountId>]`.

---

## 4. Production Deployment Runbook & Checklist

### 4.1 Mandatory Secrets & `prod` Fail-Fast Guards
Before starting with `SPRING_PROFILES_ACTIVE=prod`, verify every item below (`SupportApplication` intentionally aborts startup if any `prod` guard fails):
- [ ] **`JWT_SECRET` (or `JWT_SECRETS`):** Cryptographically random Base64 secret >= 32 decoded bytes (`openssl rand -base64 32`), distinct from the `dev` secret.
- [ ] **`ASSIGNMENT_WEBHOOK_SECRET`:** Non-blank high-entropy HMAC secret, distinct from the `dev` secret, with `ASSIGNMENT_WEBHOOK_SIGNATURE_VERIFICATION_ENABLED=true`.
- [ ] **`JIRA_TOKEN_ENCRYPTION_KEY`:** Mandatory 32-byte Base64 AES-256-GCM key (`openssl rand -base64 32`) in `prod` for `user_jira_connections` encryption.
- [ ] **`JIRA_WEBHOOK_SECRET` & `ADO_WEBHOOK_SECRET`:** Non-blank shared/HMAC secrets whenever `JIRA_MOCK_ENABLED=false` / `ADO_MOCK_ENABLED=false` in `prod`.
- [ ] **`CORS_ALLOWED_ORIGINS`:** Explicit comma-separated HTTPS origin URLs (wildcard `*` is rejected in `prod` because `allowCredentials=true`).
- [ ] **`COOKIE_SECURE=true`:** Ensure TLS termination (`https://` or `X-Forwarded-Proto: https`) is active in front of Nginx/Ingress so `Secure; HttpOnly; SameSite=Strict` cookies transmit properly.
- [ ] **Database, Redis & S3 Credentials:** Strong `MYSQL_ROOT_PASSWORD`, `MYSQL_PASSWORD`, `REDIS_PASSWORD` (with `--appendonly yes`), `S3_ACCESS_KEY`, and `S3_SECRET_KEY`.
- [ ] **AI Provider Credentials (`ANTHROPIC_API_KEY` / `GEMINI_API_KEY`):** Valid API key for the configured/runtime `ai.triage.provider` (`prod` disables silent fallback so missing keys fail with `AI_TRIAGE_FAILED` and route tickets safely to `MANUAL_TRIAGE`).
- [ ] **Initial Admin Provisioning:** Because `DataSeeder` disables demo personas outside `dev`, set `BOOTSTRAP_ADMIN_ENABLED=true`, `BOOTSTRAP_ADMIN_USERNAME`, and `BOOTSTRAP_ADMIN_PASSWORD` on first boot only, then rotate password via `POST /api/v1/auth/change-password` and set `BOOTSTRAP_ADMIN_ENABLED=false`.

### 4.2 External Webhook Endpoints to Register
| Upstream System | Target Callback URL | Required Authentication Headers |
|---|---|---|
| **Assignment System** | `POST https://<host>/api/v1/integrations/assignment/callback` | `X-Timestamp: <epochSeconds>`, `X-Signature: sha256=<HMAC_SHA256(ASSIGNMENT_WEBHOOK_SECRET, timestamp + "." + rawBody)>`, `Idempotency-Key: <uuid>` |
| **Atlassian Jira** | `POST https://<host>/api/v1/integrations/jira/webhook` | `X-Hub-Signature-256: sha256=<HMAC_SHA256(JIRA_WEBHOOK_SECRET, rawBody)>` (or `X-Webhook-Secret`), `Idempotency-Key: <uuid>` |
| **Azure DevOps** | `POST https://<host>/api/v1/integrations/ado/webhook` | `X-Hub-Signature-256: sha256=<HMAC_SHA256(ADO_WEBHOOK_SECRET, rawBody)>` (or `X-Webhook-Secret`), `Idempotency-Key: <uuid>` |

### 4.3 Observability & Health Monitoring (`NFR-09`)
- **Container Liveness/Readiness:** `GET /actuator/health` (`permitAll()`, proxied by Nginx at `= /actuator/health`).
- **Custom Micrometer Metrics (`SupportMetricsService` & `RedisTokenDenylistService`):**
  - `dos.tickets.submitted` (counter, tag `submission_type`)
  - `dos.ai.triage.duration` (timer, tag `outcome`) & `dos.ai.triage.outcome` (counter, tag `result`)
  - `dos.sla.warnings` & `dos.sla.breaches` (counters, tags `priority`, `target_type`)
  - `dos.integrations.failures` (counter, tag `system`)
  - `dos.queue.redis.outage` (gauge `0`/`1`) & `dos.queue.dead_letter.count` (gauge)
  - `dos.auth.lockouts` (counter) & `dos.auth.denylist.redis_fallback` (counter, tag `operation`)
  - **Prometheus & Actuator Scrape Endpoint (`NFR-09`):** `prod` exposes `management.endpoints.web.exposure.include: health,metrics,prometheus` (`show-details: never`), with `/actuator/**` beyond `/actuator/health` protected behind `ROLE_ADMINISTRATOR` in `SecurityConfig`.

### 4.4 Schema & Testcontainers Parity Verification
- `MySqlFlywayAndAuditParityTest` executes Flyway `V1`–`V10` and Hibernate `ddl-auto=validate` against MySQL 8.4 (via Testcontainers when Docker is available, or `DOS_MYSQL_TEST_URL` when supplied). `support-backend/src/test/resources/docker-java.properties` pins `api.version=1.44` for Docker Engine 29+ Testcontainers compatibility.

# Delivery Operations Suite — Module 01: Support & Bug Raising

> **Module**: Module 01 — Support & Bug Raising  
> **Specification**: Module 01 SRS v1.2  
> **Stack**: Java 21 · Spring Boot 3.3.4 · MySQL 8.0 · Redis 7 / Redisson · MinIO / AWS S3 · Anthropic Claude & Google Gemini APIs · React 19 + TypeScript 6 + Vite 8

---

## 1. Executive Summary

**Module 01 (Support & Bug Raising)** is the unified enterprise intake, classification, SLA tracking, engineering escalation, and governance platform within the **Delivery Operations Suite (DOS)**. It enables employees to submit operational incidents, software defects, and service requests with visual evidence while automating downstream triage, assignment, SLA enforcement, and auditability:

- **Single-Screen Intake & Sanitized Evidence (`FR-01`–`FR-04`, `FR-27`, `FR-28`):** Captures text descriptions up to 10,000 characters and up to 5 image attachments (`PNG`, `JPEG`, `GIF`, `WEBP`, up to 10 MB each), enforces Apache Tika magic-byte verification, strips EXIF/XMP metadata, scans for malware signatures, snapshots immutable requester attributes, allocates UTC date-scoped IDs (`DOS-YYYYMMDD-XXXX`), and acknowledges submissions asynchronously (`201 Created`).
- **Multi-Provider Safety-Hardened AI Triage & Policy-Driven Priority (`FR-05`–`FR-10`, `FR-29`, `FR-31`):** Executes prompt-sanitized, PII-redacted classification via **Anthropic Claude** (`claude-3-5-sonnet-20241022`) or **Google Gemini** (`gemini-3.5-flash-lite`)—configured via `DOS_AI_PROVIDER` and switchable at runtime via `ai.triage.provider` (with deterministic rule fallback in non-production environments)—incorporates active versioned **SLA Policy Documents** (`.pdf`, `.docx`, `.txt`, `.md` extracted via Apache PDFBox/POI) to derive ticket priority (`P1`–`P4`), validates strict RFC 8259 JSON outputs against active departments and priority scales, auto-routes tickets meeting the configurable confidence threshold (`0.75`), and routes low-confidence or failed analyses to the Support Agent Manual Triage Queue.
- **12-State Lifecycle, Ownership Acceptance & SLA Engine (`FR-11`–`FR-20`, `FR-32`–`FR-34`, `NFR-14`):** Enforces role- and department-scoped transitions with optimistic concurrency (`@Version` / `ETag` / `If-Match`), explicit `POST /api/v1/tickets/{ticketId}/accept` ownership claiming, business-hours & holiday deadline calculations, `PENDING_REQUESTER` clock pausing/resuming, `50%/75%/90%` warning & breach events, and 5-business-day auto-closure.
- **Bi-Directional Engineering Integrations & Durable Queues (`FR-22`, `FR-23`, `FR-25`, `NFR-07`, `NFR-15`, `NFR-16`):** Connects with the external Assignment System, Atlassian Jira Cloud (supporting dual authentication: AES-256-GCM encrypted per-user API tokens in `user_jira_connections` for Resolver issue creation/linking, and a shared service account `JIRA_USERNAME` + `JIRA_AUTH_TOKEN` for automated post-commit department routing notifications, ownership acceptance comments, and SLA alerts via `[~accountid:...]`, plus native nested Cloud webhooks), and Azure DevOps (with numeric Work Item ID normalization/validation) using idempotency keys, HMAC-SHA256 / shared-secret webhooks, exponential backoff dead-letter retries, MySQL-backed Redis job queues (`job_queue_backup` + post-commit enqueue), and Redisson distributed scheduler locks.
- **Tamper-Evident Cryptographic Audit & Runtime Governance (`FR-26`, `FR-38`, `FR-41`, `NFR-06`, `NFR-17`):** Records state, security, SLA, membership, and configuration mutations in an append-only SHA-256 hash-chained `audit_log` verifiable from genesis, alongside zero-redeploy runtime configuration, versioned SLA policy document management, and Administrator member/role management with immediate session revocation and self-lockout protection.

### Documentation Suite
- [Backend Module Guide](support-backend/README.md)
- [Frontend Module Guide](support-frontend/README.md)
- [System Architecture & Core Engines](support-backend/docs/ARCHITECTURE.md)
- [REST API & Webhook Reference](support-backend/docs/API_REFERENCE.md)
- [Database Schema, Security Controls & Production Runbook](support-backend/docs/DATABASE_AND_SECURITY.md)
- [Docker Deployment Guide](support-backend/docs/DEPLOYMENT.md)
- [SRS v1.2 Requirements Traceability Matrix](support-backend/docs/TRACEABILITY.md)
- [Architectural Assumptions (OQ-01–OQ-18)](support-backend/docs/ASSUMPTIONS.md)

### Repository Structure
- `support-backend/` — Java 21 / Spring Boot 3.3.4 REST API & async workers (`SupportApplication`, Maven Wrapper `mvnw`/`mvnw.cmd`, layered `config/`, `controller/<feature>/`, `service/<feature>/`, `repository/`, `entity/`, `enums/`, `request/`, `response/`, `dto/`, `security/`, `exception/`, `util/`, Flyway `V1`–`V10`, and `support-backend/docs/`).
- `support-frontend/` — React 19 / TypeScript 6 / Vite 8 SPA (`routes/`, `pages/{login,requester,agent,resolver,admin}/`, `components/{common,layout,ticket}/`, `services/{apiClient,*Service}.ts`, `context/`, `hooks/`, `styles/`).

---

## 2. High-Level System Architecture

```mermaid
flowchart LR
    subgraph Client["Browser Client (React 19 + TypeScript 6)"]
        RP["Requester Portal"]
        AGC["Support Agent Console"]
        RSC["Resolver Console"]
        ADC["Administrator Console"]
    end

    subgraph Edge["Ingress / Reverse Proxy"]
        NGX["Nginx 1.27 / Vite Dev Proxy"]
    end

    subgraph App["Spring Boot 3.3.4 API & Workers (Java 21)"]
        SEC["Security Chain\n(CSRF + RateLimit + JWT + RBAC)"]
        API["REST & Webhook Controllers\n(/api/v1/**)"]
        WRK["Async Workers & Schedulers\n(Triage, Assignment, Notification, SLA, AutoClose, Retry, Retention)"]
    end

    subgraph Data["Persistence & Coordination"]
        MYSQL[("MySQL 8.0\n29 Application Tables + Flyway V1-V10")]
        REDIS[("Redis 7 + Redisson\nQueues, Token Denylist, Rate Limits, Distributed Locks")]
        S3[("MinIO / AWS S3\nSanitized Attachments & SLA Policy Docs")]
    end

    subgraph Ext["External Services"]
        CLAUDE["Anthropic Claude / Google Gemini APIs\n(claude-3-5-sonnet / gemini-3.5-flash-lite)"]
        ASGN["External Assignment System\n(Dispatch + HMAC Callback)"]
        JIRA["Atlassian Jira\n(REST + Webhook)"]
        ADO["Azure DevOps\n(Work Items + Service Hook)"]
    end

    RP & AGC & RSC & ADC -->|HTTPS + Bearer JWT + XSRF-TOKEN| NGX
    NGX -->|/api/v1/** & /actuator/health| SEC
    SEC --> API
    API --> MYSQL
    API --> REDIS
    API --> S3
    API -.->|After-Commit Enqueue| WRK
    WRK <--> MYSQL
    WRK <--> REDIS
    WRK --> S3
    WRK -->|HTTPS JSON| CLAUDE
    WRK <-->|REST + HMAC Webhook| ASGN
    API & WRK <-->|REST + Webhook| JIRA
    API & WRK <-->|REST + Webhook| ADO
```

---

## 3. Prerequisites

| Tool | Required Version | Purpose |
|---|---|---|
| **Java JDK** | `21` (Eclipse Temurin recommended) | Spring Boot 3.3.4 compilation and runtime |
| **Apache Maven** | `3.9+` | Backend build, Flyway migrations, and JUnit 5 test execution |
| **Node.js & npm** | Node `22+`, npm `10+` | React 19 + TypeScript 6 + Vite 8 build, lint (`oxlint`), and Vitest suite |
| **Docker & Docker Compose** | Docker `24+`, Compose `v2+` | Containerized MySQL 8.0, Redis 7, MinIO, Backend, and Nginx Frontend |
| **MySQL / Redis / MinIO** *(optional for native run)* | MySQL `8.0`, Redis `7.x`, MinIO | Required when running the `dev` profile directly against local infrastructure (not required when using the `local,dev` H2 profile) |

---

## 4. Local Startup & Execution Guide

### Option A: Zero-Docker Quickstart (H2 In-Memory + Local Filesystem Storage)
For rapid local development and UI walkthroughs without external MySQL, Redis, or MinIO services, combine the `local` and `dev` Spring profiles (`local` configures H2 in MySQL compatibility mode and local disk attachments; `dev` seeds the persona users and enables `/api/v1/auth/dev-login`). Note that base `application.properties` is fail-closed with no default `dev` profile—always pass an explicit profile (`application-dev.properties`, `application-qa.properties`, `application-prod.properties`, or `application-local.properties`):

1. **Start the Spring Boot Backend (`http://localhost:8080`):**
   ```bash
   # Linux/macOS (or use .\support-backend\mvnw.cmd on Windows PowerShell)
   ./support-backend/mvnw -f support-backend/pom.xml spring-boot:run \
     -Dspring-boot.run.profiles=local,dev \
     -Dspring-boot.run.useTestClasspath=true
   ```
2. **Start the Vite Frontend Dev Server (`http://localhost:3000`):**
   ```bash
   cd support-frontend
   npm install
   npm run dev
   ```
   Vite automatically proxies `/api` and `/actuator` requests to `http://localhost:8080` (`support-frontend/vite.config.ts`).

### Option B: Native Development Against Local MySQL 8, Redis 7 & MinIO
1. Ensure MySQL 8.0 (`localhost:3306`, database `dos_support`), Redis 7 (`localhost:6379`), and optionally MinIO (`localhost:9000`) are running.
2. Export environment variables (or rely on `application-dev.properties` defaults) and start the backend under the explicit `dev` profile (Flyway automatically applies migrations `V1`–`V10`):
   ```bash
   ./support-backend/mvnw -f support-backend/pom.xml spring-boot:run -Dspring-boot.run.profiles=dev
   ```
3. Start the frontend in a second terminal:
   ```bash
   cd support-frontend
   npm install
   npm run dev
   ```

### Option C: Full Production-Like Stack via Docker Compose
`docker-compose.yml` provisions 5 health-checked containers (`dos-mysql`, `dos-redis`, `dos-minio`, `dos-backend` running with `SPRING_PROFILES_ACTIVE=prod`, and `dos-frontend` Nginx on port `80`):

1. Copy `.env.example` to `.env` and populate all required secrets:
   ```bash
   cp .env.example .env
   ```
   > **Important:** `docker-compose.yml` enforces `:?` fail-fast checks on `MYSQL_ROOT_PASSWORD`, `MYSQL_USER`, `MYSQL_PASSWORD`, `REDIS_PASSWORD`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `JWT_SECRET` (Base64-encoded >= 256-bit secret, e.g. `openssl rand -base64 32`, distinct from the dev default), and `ASSIGNMENT_WEBHOOK_SECRET`. It also wires `BOOTSTRAP_ADMIN_*`, `ASSIGNMENT_*`, `JIRA_*`, `ADO_*`, `SPRING_MAIL_*`, `S3_ENDPOINT`, and `APP_PUBLIC_BASE_URL` directly from `.env`. For plain HTTP local testing on `http://localhost`, keep `COOKIE_SECURE=false` (the backend honors explicit `false` and logs a security reminder in `prod`); in `prod` profile demo accounts are disabled (`SEC-02`), so set `BOOTSTRAP_ADMIN_ENABLED=true`, `BOOTSTRAP_ADMIN_USERNAME`, and `BOOTSTRAP_ADMIN_PASSWORD` when bootstrapping an initial administrator on an empty database.
2. Build and launch the stack:
   ```bash
   docker compose up -d --build
   ```
3. Verify service health:
   ```bash
   docker compose ps
   curl -f http://localhost/actuator/health
   ```

### Running Automated Verification Suites
- **Backend:** **317 tests** across **52 test files** (`0` failures, `0` errors, `0` skips — including `MySqlFlywayAndAuditParityTest` validating Flyway `V1`–`V10` and Hibernate `ddl-auto=validate` against MySQL 8.4 via Testcontainers; `support-backend/src/test/resources/docker-java.properties` sets `api.version=1.44` for Docker Engine 29+ compatibility).
- **Frontend:** **63 tests** across **12 test files** (`npx tsc --noEmit`, `oxlint`, `vitest`, and `vite build` clean).

```bash
# Backend unit, integration & MySQL 8.4 Testcontainers parity suite
./support-backend/mvnw -f support-backend/pom.xml clean test

# Frontend type-check, lint, unit/component tests, and production bundle build
cd support-frontend
npx tsc --noEmit && npm run lint && npm test -- --run && npm run build
```

---

## 5. Seeded `dev` Profile Accounts & Roles

When the `dev` profile is active and the `users` table is empty (`DataSeeder.java`), four persona accounts are seeded automatically. All demo accounts are strictly disabled outside the `dev` profile (`FR-42`).

| Username | Password | Role (`user_roles`) | Employee ID | Full Name | Department | Console Access |
|---|---|---|---|---|---|---|
| `requester` | `Password@123` | `ROLE_REQUESTER` | `EMP-001` | Alice Requester | `Engineering / Platform Core` | Requester Portal |
| `agent` | `Password@123` | `ROLE_SUPPORT_AGENT` | `EMP-002` | Bob Support Agent | `IT Support` | Requester Portal, Support Agent Console |
| `resolver` | `Password@123` | `ROLE_RESOLVER` | `EMP-003` | Charlie Resolver | `DevOps & Cloud Infrastructure` | Requester Portal, Resolver Console |
| `admin` | `Password@123` | `ROLE_ADMINISTRATOR` | `EMP-004` | Dana Administrator | `IT Operations` | All 4 Consoles (Requester, Agent, Resolver, Administrator) |

In `dev` mode (`dos.auth.dev-login-enabled=true`), rapid role-switching is also available via `POST /api/v1/auth/dev-login` with `{"role": "REQUESTER" | "AGENT" | "RESOLVER" | "ADMIN"}`.

---

## 6. Environment Variable Reference

Extracted directly from `support-backend/src/main/resources/application.properties`, `.env.example`, and `docker-compose.yml`:

| Environment Variable | Spring Property | Default (`application.properties`) | Description |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `spring.profiles.active` | *(none; fail-closed)* (`prod` in Docker) | Active runtime profile (`dev`, `local,dev`, `prod`, `test`). |
| `FRONTEND_PORT` | *(Docker Compose)* | `80` | Host port mapped to the `dos-frontend` Nginx container. |
| `DB_URL` | `spring.datasource.url` | `jdbc:mysql://localhost:3306/dos_support?...` | JDBC connection URL for MySQL 8.0 (`UTC` timezone). |
| `DB_USER` / `MYSQL_USER` | `spring.datasource.username` | `dos_user` | MySQL application username. |
| `DB_PASSWORD` / `MYSQL_PASSWORD` | `spring.datasource.password` | `dos_password` | MySQL application password. |
| `MYSQL_ROOT_PASSWORD` | *(Docker Compose)* | *(Required in Compose)* | MySQL 8.0 container root password. |
| `MYSQL_DATABASE` | *(Docker Compose)* | `dos_support` | MySQL schema name created on container initialization. |
| `REDIS_SCHEME` | `redisson.address` | `redis` | Redisson protocol scheme (`redis` or `rediss` for TLS). |
| `REDIS_HOST` | `spring.data.redis.host` | `localhost` | Redis server hostname. |
| `REDIS_PORT` | `spring.data.redis.port` | `6379` | Redis server TCP port. |
| `REDIS_PASSWORD` | `spring.data.redis.password` | `""` *(Required in Compose)* | Redis authentication password (`--requirepass`). |
| `REDIS_SSL` | `spring.data.redis.ssl.enabled` | `false` | Enables TLS for Spring Data Redis connections. |
| `CORS_ALLOWED_ORIGINS` | `dos.cors.allowed-origins` | `""` *(explicit localhost list)* | Comma-separated allowed browser origins (`*` rejected in `prod`). |
| `JWT_SECRET` | `dos.auth.jwt-secret` | `""` *(dev key in `dev` profile)* | Base64-encoded >= 256-bit HMAC-SHA256 signing key (mandatory in `prod`). |
| `JWT_SECRETS` | `dos.auth.jwt-secrets` | `""` | Optional multi-key rotation ring (`kid1:base64Key1,kid2:base64Key2`); first entry signs new tokens. |
| `COOKIE_SECURE` | `dos.auth.cookie-secure` | `false` (`true` in Compose) | Marks `refreshToken` and `XSRF-TOKEN` cookies `Secure`. |
| `COOKIE_SAME_SITE` | `dos.auth.cookie-same-site` | `Strict` | `SameSite` attribute for authentication and CSRF cookies. |
| `BOOTSTRAP_ADMIN_ENABLED` | `dos.auth.bootstrap-admin.enabled` | `false` | Enables one-time creation of an initial admin in non-`dev` profiles when `users` is empty. |
| `BOOTSTRAP_ADMIN_USERNAME` | `dos.auth.bootstrap-admin.username` | `""` | Username for the initial bootstrap administrator. |
| `BOOTSTRAP_ADMIN_PASSWORD` | `dos.auth.bootstrap-admin.password` | `""` | Password for the initial bootstrap administrator. |
| `STORAGE_TYPE` | `dos.storage.type` | `local` (`s3` in `prod`) | Attachment storage backend (`local` or `s3`). |
| `LOCAL_STORAGE_DIR` | `dos.storage.local-dir` | `target/storage/attachments` | Filesystem root when `STORAGE_TYPE=local`. |
| `S3_ENDPOINT` | `dos.storage.s3.endpoint` | `http://localhost:9000` | MinIO or AWS S3 endpoint URI. |
| `S3_REGION` | `dos.storage.s3.region` | `us-east-1` | AWS S3 / MinIO region identifier. |
| `S3_ACCESS_KEY` | `dos.storage.s3.access-key` | `""` (`minioadmin` in `dev`/`local`) | S3 access key ID (IAM role fallback when empty in `prod`). |
| `S3_SECRET_KEY` | `dos.storage.s3.secret-key` | `""` (`minioadmin` in `dev`/`local`) | S3 secret access key (IAM role fallback when empty in `prod`). |
| `S3_BUCKET` | `dos.storage.s3.bucket` | `dos-attachments` | Target bucket name (auto-created by `S3StorageService` on startup if missing). |
| `DOS_AI_PROVIDER` | `dos.ai.provider` | `CLAUDE` | Default AI triage provider (`CLAUDE` or `GEMINI`; runtime-overridable via `ai.triage.provider`). |
| `ANTHROPIC_API_KEY` / `AI_API_KEY` / `DOS_AI_API_KEY` | `dos.ai.api-key` | `""` | Anthropic Claude API key (`prod` or `CLAUDE` runtime config requires a valid key; non-`prod` falls back when unconfigured). |
| `GEMINI_API_KEY` | `dos.ai.gemini.api-key` | `""` | Google Gemini API key sent via `x-goog-api-key` header. |
| `GEMINI_MODEL` | `dos.ai.gemini.model` | `gemini-3.5-flash-lite` | Google Gemini model identifier used by `GeminiTriageClient`. |
| `GEMINI_BASE_URL` | `dos.ai.gemini.base-url` | `https://generativelanguage.googleapis.com` | Base URL for Google Gemini REST `generateContent` requests. |
| `GEMINI_TIMEOUT_SECONDS` | `dos.ai.gemini.timeout-seconds` | `30` | HTTP client timeout (seconds) for Google Gemini API requests. |
| `INTEGRATION_CONFLICT_STRATEGY` | `dos.integrations.conflict-strategy` | `MODULE_01_WINS` | Inbound Jira/ADO status conflict resolution (`MODULE_01_WINS`, `EXTERNAL_WINS`, `LATEST_WINS`; runtime-overridable via `integrations.conflict.strategy`). |
| `ASSIGNMENT_BASE_URL` | `dos.integrations.assignment.base-url` | `http://localhost:8089/assignment` | Outbound Assignment System REST base URL. |
| `ASSIGNMENT_MOCK_ENABLED` | `dos.integrations.assignment.mock-enabled` | `true` (`false` in `prod`) | Uses deterministic local mock assignment adapter in non-`prod`. |
| `ASSIGNMENT_API_TOKEN` | `dos.integrations.assignment.api-token` | `""` | Bearer token for outbound Assignment System requests. |
| `ASSIGNMENT_WEBHOOK_SECRET` | `dos.integrations.assignment.webhook.secret` | `""` *(mandatory in `prod`)* | HMAC-SHA256 shared secret verifying `/api/v1/integrations/assignment/callback`. |
| `ASSIGNMENT_WEBHOOK_TIMESTAMP_TOLERANCE_SECONDS` | `dos.integrations.assignment.webhook.timestamp-tolerance-seconds` | `300` | Replay window tolerance (seconds) for assignment webhook timestamps. |
| `ASSIGNMENT_WEBHOOK_SIGNATURE_VERIFICATION_ENABLED` | `dos.integrations.assignment.webhook.signature-verification-enabled` | `true` | Enforces HMAC verification (`prod` refuses startup if `false`). |
| `JIRA_BASE_URL` | `dos.integrations.jira.base-url` | `http://localhost:8088/jira` | Jira REST API base URL. |
| `JIRA_MOCK_ENABLED` | `dos.integrations.jira.mock-enabled` | `true` (`false` in `prod`) | Toggles local mock Jira client vs live HTTP client. |
| `JIRA_USERNAME` | `dos.integrations.jira.username` | `""` | Shared Jira Cloud service-account email/username; paired with `JIRA_AUTH_TOKEN` (`Basic Base64(username:token)`) for automated department routing notifications, ownership comments, and SLA alerts (`[~accountid:...]`) without self-notification suppression. |
| `JIRA_AUTH_TOKEN` | `dos.integrations.jira.auth-token` | `""` | Outbound Jira service-account API token or explicit `Basic `/`Bearer ` credential header value. |
| `JIRA_TOKEN_ENCRYPTION_KEY` | `dos.integrations.jira.token-encryption-key` | `""` *(mandatory in `prod`)* | 32-byte Base64 AES-256-GCM key used to encrypt per-user Jira API tokens at rest in `user_jira_connections` (non-`prod` falls back to a deterministic dev key). |
| `JIRA_WEBHOOK_SECRET` | `dos.integrations.jira.webhook.secret` | `""` *(mandatory in `prod` when live)* | Shared secret / HMAC key verifying `/api/v1/integrations/jira/webhook`. |
| `ADO_BASE_URL` | `dos.integrations.ado.base-url` | `http://localhost:8087/ado` | Azure DevOps organization/project base URL. |
| `ADO_MOCK_ENABLED` | `dos.integrations.ado.mock-enabled` | `true` (`false` in `prod`) | Toggles local mock Azure DevOps client vs live HTTP client. |
| `ADO_PAT` | `dos.integrations.ado.pat` | `""` | Azure DevOps Personal Access Token. |
| `ADO_WEBHOOK_SECRET` | `dos.integrations.ado.webhook.secret` | `""` *(mandatory in `prod` when live)* | Shared secret / HMAC key verifying `/api/v1/integrations/ado/webhook`. |
| `APP_PUBLIC_BASE_URL` | `dos.app.public-base-url` | `http://localhost` | Public base URL embedded in outbound links and payloads. |
| `SPRING_MAIL_HOST` | `spring.mail.host` | `""` | SMTP relay hostname for `EmailNotificationChannel`. |
| `SPRING_MAIL_PORT` | `spring.mail.port` | `587` | SMTP server port. |
| `SPRING_MAIL_USERNAME` | `spring.mail.username` | `""` | Optional SMTP authentication username. |
| `SPRING_MAIL_PASSWORD` | `spring.mail.password` | `""` | Optional SMTP authentication password. |
| `MAIL_FROM` | `dos.notifications.mail-from` | `noreply@dos.local` | Sender address used by `EmailNotificationChannel`. |
| `QUEUE_LEASE_DURATION_SECONDS` | `dos.queue.lease-duration-seconds` | `60` | Worker processing lease duration on `job_queue_backup` rows. |
| `QUEUE_HEARTBEAT_INTERVAL_SECONDS` | `dos.queue.heartbeat-interval-seconds` | `15` | Background worker lease heartbeat renewal interval. |
| `QUEUE_MAX_RETRIES` | `dos.queue.max-retries` | `3` | Max attempts before a queue job moves to `DEAD_LETTER`. |
| `QUEUE_RETRY_INITIAL_DELAY_SECONDS` | `dos.queue.retry-initial-delay-seconds` | `5` | Initial backoff delay (seconds) for failed queue jobs. |
| `QUEUE_RETRY_MAX_DELAY_SECONDS` | `dos.queue.retry-max-delay-seconds` | `300` | Maximum exponential backoff cap (seconds) for queue jobs. |
| `QUEUE_RETRY_BACKOFF_MULTIPLIER` | `dos.queue.retry-backoff-multiplier` | `2.0` | Exponential multiplier between queue retry attempts. |

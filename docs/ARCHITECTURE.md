# System Architecture & Core Engines — Module 01 (Support & Bug Raising)

> **Source of Truth**: Live codebase (`backend/src/main/**`, `frontend/src/**`) aligned with **Module 01 SRS v1.2**

---

## High-Level System Architecture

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
        MYSQL[("MySQL 8.0\n28 Application Tables + Flyway V1-V7")]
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

## 1. Modular Package & Console Architecture

### 1.1 Backend Domain Packages (`com.org.dos.support`)
The Spring Boot 3.3.4 monolith is structured as domain-aligned vertical modules under `backend/src/main/java/com/org/dos/support`:

| Package | Responsibility & Key Classes |
|---|---|
| `auth` | Stateless JWT issuing & `kid` key rotation (`JwtTokenProvider`), dual-layer Redis + in-memory revocation (`RedisTokenDenylistService`), filter chain (`SecurityConfig`, `JwtAuthFilter`, `CsrfOriginValidationFilter`, `LoginRateLimitFilter`), refresh-token rotation & lockouts (`AuthService`), `AuthController`, `DevLoginController`. |
| `ticket` | Core `Ticket`, `TicketComment`, `TicketStatusHistory`, and `TicketNumberSequence` entities; UTC date sequence generator (`TicketNumberGenerator`, with `PROPAGATION_REQUIRES_NEW` sequence isolation); dynamic JPA Specifications (`TicketSpecifications`); IDOR-guarded `TicketService` & `TicketCommentService`; 14-enum-value lifecycle state machine (`TicketStateMachineService`); 5-business-day auto-close & 72h `PENDING_REQUESTER` timeout scheduler (`ticket.scheduler.AutoCloseScheduler`). |
| `attachment` | Magic-byte inspection via Apache Tika & EXIF/XMP chunk stripping (`FileContentValidator`), EICAR + optional ClamAV TCP `INSTREAM` scanning (`DefaultMalwareScanner`), `LocalStorageService` & MinIO/AWS `S3StorageService` (with presigned URL support and compensation cleanup on failed uploads), `AttachmentService`. |
| `triage` | Three-phase non-blocking AI pipeline (`TriageService`, `+sla-doc-vN` prompt versioning), prompt boundary isolation, SLA policy injection & PII/secret redaction (`PromptSanitizer`), strict RFC 8259 output schema validator (`TriageOutputValidator`), `RoutingTriageClient` (`@Primary` runtime router via `ai.triage.provider`), `ClaudeTriageClient`, `GeminiTriageClient`, non-prod `LocalFallbackTriageClient`, `TriageQueueWorker`, `ManualTriageController`. |
| `sla` | Business-hours & holiday deadline math (`SlaDeadlineCalculator`), policy target resolution, `PENDING_REQUESTER` pause/resume shifting, idempotent `50%/75%/90%` warning & breach emission (`SlaCalculationService`), versioned AI SLA policy documents (`SlaPolicyDocument`, `SlaPolicyDocumentRepository`, `SlaPolicyDocumentService`), `sla.scheduler.SlaEvaluationScheduler`. |
| `integration` | External Assignment dispatch, explicit Resolver/Admin ownership acceptance (`acceptTicket`), reassignment & escalation (`AssignmentService`, `AssignmentDispatchWorker`, `AssignmentWebhookSecurityService`); Jira (`JiraService`, `HttpJiraClient`, `JiraWebhookController`); Azure DevOps (`AdoService`, `HttpAzureDevOpsClient`, `AdoWebhookController`); conflict resolution (`IntegrationConflictResolver`); Phase 2 Git stub (`GitIntegrationClient`); DLQ exponential retry (`IntegrationRetryService`). |
| `notification` | Event-driven rule matching (`NotificationRule`, `NotificationDelivery`), `EmailNotificationChannel`, `WebhookNotificationChannel`, `NotificationService`, durable async `NotificationDispatchWorker`. |
| `queue` | MySQL-durable Redis queue (`JobQueueService`, `JobQueueBackup`), post-commit Redis push (`TransactionSynchronization.afterCommit`), atomic worker leases, 15s heartbeats, and `DEAD_LETTER` replay. |
| `audit` | Append-only tamper-evident ledger (`AuditLog`), singleton pessimistic serializer (`AuditChainLock`), canonical sorted-key JSON & SHA-256 chain computation (`AuditHashChainService`), chunked chain verifier (`AuditService`). |
| `admin` | Runtime parameter management with Redis cache eviction (`DynamicConfigService`, `AdminConfigService`), department/routing/calendar/SLA/notification/DLQ APIs (`AdminConfigController`), member onboarding/role management & session revocation (`AdminUserService`, `AdminUserController`), SLA policy document management (`AdminSlaDocumentController`). |
| `retention` | Scheduled attachment purge (`retention.attachment-days`) and decoupled closed-ticket requester PII anonymization (`retention.closed-ticket-days`, `RETENTION_PII_ANONYMIZED`) on expired `CLOSED` tickets with per-ticket `PROPAGATION_REQUIRES_NEW` isolation (`DataRetentionScheduler`). |
| `common` | Seeded baseline data (`DataSeeder`), Redisson wrapper (`DistributedLockService`), 6-thread `SchedulingConfig`, Micrometer Prometheus counters/timers (`SupportMetricsService`), Logback PII/secret scrubber (`SanitizingMessageConverter`), `GlobalExceptionHandler`. |

### 1.2 Frontend Console Architecture (`frontend/src`)
The React 19 + TypeScript 6 single-page application uses an Axios client (`services/api.ts`) with in-memory JWT storage, automatic `401` single-flight `/auth/refresh` queue replay, and `XSRF-TOKEN` -> `X-XSRF-TOKEN` propagation:

- **App Shell & Sticky Sidebar (`App.tsx`, `components/Header.tsx`, `index.css`):** Desktop layout uses `.app-shell { display: flex; align-items: flex-start; min-height: 100dvh }` with `.app-sidebar` locked to `position: sticky; top: 0; height: 100dvh; overflow-y: auto` and `.sidebar-footer { margin-top: auto }`, keeping navigation and `Sign Out` permanently visible regardless of `<main class="main-workspace">` scroll height while collapsing cleanly below `768px`.
- **Role-Scoped Consoles:**
  - `RequesterPortal.tsx` — Single-screen ticket submission with client-side image preview/validation, own-ticket search, public comment replies, closure confirmation, cancellation, and 14-day reopening.
  - `AgentConsole.tsx` — Manual Triage Queue (`MANUAL_TRIAGE`) and global ticket search, AI confidence/rationale/symptom inspection, human classification overrides (`ModalDialog`), AI confirmation, and reassignments.
  - `ResolverConsole.tsx` — Split-pane department/assigned queue, ownership badges (`Owned by You`, `Assigned: <name>`, `Unassigned (Dept Queue)`), one-click **Accept Ticket** (`If-Match` concurrency-guarded), lifecycle transitions (`IN_PROGRESS`, `PENDING_REQUESTER`, `RESOLVED`, `DUPLICATE`, `REJECTED`), internal/public notes, and 1-click Jira / Azure DevOps linking & sync (enforcing numeric ADO Work Item IDs, accepting optional `#` or `ADO-` prefix).
  - `AdminConsole.tsx` — 8 governance tabs: **Cryptographic Audit Trail** (live SHA-256 chain verification), **Ticket Queue & Ownership** (cross-department ownership acceptance & inspection modal), **Members** (searchable organization directory, **Add Member** modal displaying a one-time temporary password banner, and **Edit Roles** modal with self-lockout protection and immediate session revocation), **Dynamic Configurations** (including a `<select>` dropdown for `ai.triage.provider`: `CLAUDE` / `GEMINI`), **Resolver Departments & Routing Rules**, **SLA Policies & Calendars** (including the **AI SLA Policy Document** panel for uploading `.pdf`/`.docx`/`.txt`/`.md` policy documents, inspecting extracted text previews, activating versions, and downloading originals), **Dead-Letter Queue (DLQ)** (integration & job queue replay), and **Notification Rules**.
- **Accessible Primitives:** `ModalDialog.tsx` implements `role="dialog"`, `aria-modal="true"`, focus trapping, `Escape` dismissal, and trigger focus restoration without stealing focus across controlled state re-renders.

---

## 2. Ticket Lifecycle & State Machine (`§4.1`–`§4.2`)

SRS v1.2 defines 12 conceptual lifecycle states, represented in `TicketStatus.java` as **14 enum constants** (`CANCELLED`, `DUPLICATE`, and `REJECTED` are distinct terminal states for audit clarity). **SLA Risk** (`isSlaAtRisk`, `isSlaBreached`) is tracked as orthogonal boolean attributes on `Ticket` rather than a lifecycle status, so SLA escalations never overwrite operational workflow state.

### 2.1 Lifecycle State Diagram

```mermaid
stateDiagram-v2
    [*] --> SUBMITTED
    SUBMITTED --> TRIAGE: AI Worker starts analysis
    SUBMITTED --> MANUAL_TRIAGE: Immediate manual review
    SUBMITTED --> CANCELLED: Requester / Agent / Admin

    TRIAGE --> CLASSIFIED: Confidence >= threshold & valid JSON
    TRIAGE --> MANUAL_TRIAGE: Low confidence or AI error
    TRIAGE --> CANCELLED: Requester / Agent / Admin

    MANUAL_TRIAGE --> CLASSIFIED: Agent confirm / override
    MANUAL_TRIAGE --> ASSIGNMENT_PENDING: Direct dispatch
    MANUAL_TRIAGE --> REJECTED: Agent / Admin (reason)
    MANUAL_TRIAGE --> DUPLICATE: Agent / Admin (target + reason)
    MANUAL_TRIAGE --> CANCELLED: Requester / Agent / Admin

    CLASSIFIED --> ASSIGNMENT_PENDING: SLA matched & queued
    CLASSIFIED --> ASSIGNED: Direct assignment
    CLASSIFIED --> MANUAL_TRIAGE: Missing SLA policy (FR-31)
    CLASSIFIED --> REJECTED: Agent / Admin (reason)
    CLASSIFIED --> DUPLICATE: Agent / Admin (target + reason)
    CLASSIFIED --> CANCELLED: Requester / Agent / Admin

    ASSIGNMENT_PENDING --> ASSIGNED: Webhook callback or Accept Ticket
    ASSIGNMENT_PENDING --> MANUAL_TRIAGE: Exhausted dispatch retries
    ASSIGNMENT_PENDING --> CANCELLED: Requester / Agent / Admin

    ASSIGNED --> IN_PROGRESS: Accept Ticket / Start Investigation
    ASSIGNED --> PENDING_REQUESTER: Request info (SLA paused)
    ASSIGNED --> ASSIGNMENT_PENDING: Reassignment
    ASSIGNED --> CANCELLED: Requester / Agent / Admin
    ASSIGNED --> DUPLICATE: Mandatory target + reason
    ASSIGNED --> REJECTED: Mandatory reason

    IN_PROGRESS --> PENDING_REQUESTER: Request info (SLA paused)
    IN_PROGRESS --> RESOLVED: Resolution summary + root cause
    IN_PROGRESS --> ASSIGNMENT_PENDING: Reassignment
    IN_PROGRESS --> ASSIGNED: Step back to assigned
    IN_PROGRESS --> CANCELLED: Agent / Admin
    IN_PROGRESS --> DUPLICATE: Mandatory target + reason
    IN_PROGRESS --> REJECTED: Mandatory reason

    PENDING_REQUESTER --> IN_PROGRESS: Requester reply or 72h timeout (SLA resumed)
    PENDING_REQUESTER --> RESOLVED: Resolver / Agent / Admin
    PENDING_REQUESTER --> CLOSED: Agent / Admin
    PENDING_REQUESTER --> CANCELLED: Requester / Agent / Admin

    RESOLVED --> CLOSED: Requester confirm or 5-biz-day auto-close
    RESOLVED --> REOPENED: Within 14-day reopen window

    CLOSED --> REOPENED: Within 14-day reopen window

    REOPENED --> IN_PROGRESS: Accept Ticket / Resume work
    REOPENED --> ASSIGNED: Re-assign owner
    REOPENED --> ASSIGNMENT_PENDING: Re-dispatch
    REOPENED --> TRIAGE: Re-triage

    CANCELLED --> [*]
    DUPLICATE --> [*]
    REJECTED --> [*]
```

### 2.2 Transition & Role Permission Matrix (`TicketStateMachineService.java`)

Role permissions are evaluated **before** the state-matrix check (`validateRolePermissions`, `TicketStateMachineService.java:148, 405-494`). Multi-role users holding `ROLE_REQUESTER` retain requester rights on their own submitted tickets (`L416-419`).

| From Status | Permitted Target Statuses | Authorized Actors | Preconditions & Side Effects |
|---|---|---|---|
| `SUBMITTED` | `TRIAGE`, `MANUAL_TRIAGE`, `CANCELLED` | `AI_WORKER` (`TRIAGE`/`MANUAL_TRIAGE`); `REQUESTER` (own, `CANCELLED` only); `SUPPORT_AGENT`, `ADMINISTRATOR` | `CANCELLED` requires mandatory `reason` (`cancellationReason`). |
| `TRIAGE` | `CLASSIFIED`, `MANUAL_TRIAGE`, `CANCELLED` | `AI_WORKER`; `REQUESTER` (own, `CANCELLED`); `SUPPORT_AGENT`, `ADMINISTRATOR` | `CLASSIFIED` sets department, priority, category, affectedService. |
| `MANUAL_TRIAGE` | `CLASSIFIED`, `ASSIGNMENT_PENDING`, `REJECTED`, `DUPLICATE`, `CANCELLED` | `REQUESTER` (own, `CANCELLED`); `SUPPORT_AGENT`, `ADMINISTRATOR` | `DUPLICATE` requires `reason` + `duplicateOfTicketNumber`; `REJECTED`/`CANCELLED` require `reason`. |
| `CLASSIFIED` | `ASSIGNMENT_PENDING`, `ASSIGNED`, `MANUAL_TRIAGE`, `REJECTED`, `DUPLICATE`, `CANCELLED` | `AI_WORKER`; `REQUESTER` (own, `CANCELLED`); `SUPPORT_AGENT`, `ADMINISTRATOR` | `applySlaToTicketIfAvailable` computes response & resolution deadlines; missing SLA routes back to `MANUAL_TRIAGE` (`FR-31`). |
| `ASSIGNMENT_PENDING` | `ASSIGNED`, `MANUAL_TRIAGE`, `CANCELLED` | `WEBHOOK`/`SYSTEM`; `RESOLVER` (same dept via `/accept` -> `ASSIGNED -> IN_PROGRESS`); `REQUESTER` (own, `CANCELLED`); `SUPPORT_AGENT`, `ADMINISTRATOR` | Exhausted assignment retries route back to `MANUAL_TRIAGE` (`IntegrationRetryService`). |
| `ASSIGNED` | `IN_PROGRESS`, `PENDING_REQUESTER`, `ASSIGNMENT_PENDING`, `ASSIGNED`, `CANCELLED`, `DUPLICATE`, `REJECTED` | `RESOLVER` (assigned or matching dept: `IN_PROGRESS`, `PENDING_REQUESTER`, `DUPLICATE`, `REJECTED`); `REQUESTER` (own: `CANCELLED`); `SUPPORT_AGENT`, `ADMINISTRATOR` (all) | Entering `IN_PROGRESS` or `PENDING_REQUESTER` records `firstRespondedAt` (stopping Response SLA clock); `DUPLICATE`/`REJECTED` require mandatory justification (`FR-34`). |
| `IN_PROGRESS` | `PENDING_REQUESTER`, `RESOLVED`, `CANCELLED`, `ASSIGNMENT_PENDING`, `ASSIGNED`, `DUPLICATE`, `REJECTED` | `RESOLVER` (assigned or matching dept: `PENDING_REQUESTER`, `RESOLVED`, `ASSIGNED`, `DUPLICATE`, `REJECTED`); `SUPPORT_AGENT`, `ADMINISTRATOR` (all) | Entering `PENDING_REQUESTER` sets `slaLastPausedAt` & `pendingRequesterSince`; `RESOLVED` requires `resolutionSummary` + `rootCauseCategory`, sets `resolvedAt`, `reopenEligibleUntil` (+14d), and `autoClosureDeadline` (+5 business days). |
| `PENDING_REQUESTER` | `IN_PROGRESS`, `RESOLVED`, `CLOSED`, `CANCELLED` | `REQUESTER` (own: `IN_PROGRESS`, `CANCELLED` — also auto-resumed on public comment); `RESOLVER` (assigned/dept: `IN_PROGRESS`, `RESOLVED`); `SUPPORT_AGENT`, `ADMINISTRATOR`; `AutoCloseScheduler` (72h timeout -> `IN_PROGRESS`) | Leaving `PENDING_REQUESTER` invokes `resumeSlaAfterRequesterReply`, shifting deadlines forward by paused business minutes. |
| `RESOLVED` | `CLOSED`, `REOPENED` | `REQUESTER` (own: `CLOSED`, `REOPENED`); `SUPPORT_AGENT`, `ADMINISTRATOR`; `AutoCloseScheduler` (`CLOSED` after 5 business days) | `CLOSED` sets `closedAt`; `REOPENED` checks `now <= reopenEligibleUntil` and clears `resolvedAt`/`closedAt`/`autoClosureDeadline`. |
| `CLOSED` | `REOPENED` | `REQUESTER` (own); `SUPPORT_AGENT`, `ADMINISTRATOR` | Permitted only before `reopenEligibleUntil` (`ticket.reopen-window-days`, default `14` days). |
| `REOPENED` | `ASSIGNED`, `ASSIGNMENT_PENDING`, `IN_PROGRESS`, `TRIAGE` | `RESOLVER` (assigned/dept: `IN_PROGRESS`, or via `/accept`); `SUPPORT_AGENT`, `ADMINISTRATOR` | Resumes active SLA resolution tracking without resetting historical audit records. |
| `CANCELLED`, `DUPLICATE`, `REJECTED` | *(None — terminal)* | N/A | Immutable terminal states (`PERMITTED_TRANSITIONS = Set.of()`). |

---

## 3. SLA & Escalation Engine (`com.org.dos.support.sla`)

### 3.1 Policy Matching Rules (`SlaCalculationService.resolvePolicy`)
When a ticket is classified or escalated, `SlaCalculationService` selects an active `SlaPolicy` in deterministic precedence order:
1. Explicit active policy matching `ticket.slaPolicyId` (if already bound).
2. Active policies ordered by `priorityOrder ASC, id ASC` matching `departmentId` and/or `submissionType` (`V6` policy scoping).
3. Default active policy (`isDefault = true` — seeded as *Standard Enterprise SLA Policy*).
4. First remaining active policy; if no policy or `SlaPolicyTarget` exists for `ticket.priority`, `applySlaToTicketIfAvailable` returns `false` and `TriageService` routes the ticket to `MANUAL_TRIAGE` (`FR-31`).

### 3.2 Business-Hours & Holiday Calculation (`SlaDeadlineCalculator`)
- **24x7 Targets (`is24x7 = true`, seeded for `P1` — 15m response / 240m resolution):** Deadlines are computed directly as `startInstant + Duration.ofMinutes(targetMinutes)`.
- **Business-Window Targets (`is24x7 = false`, seeded for `P2`: 60m/480m, `P3`: 240m/1440m, `P4`: 480m/4320m):** Evaluates day-by-day in `BusinessCalendar.timezone` (default `UTC`, `09:00`–`18:00`, `MONDAY..FRIDAY`) with a `MAX_CALENDAR_DAYS = 3650` loop guard:
  - Weekends (non-`workDays`) and dates in `calendar_holidays` are skipped to the next day's `workStartTime`.
  - Arrivals prior to `workStartTime` clamp forward to `workStartTime`; arrivals at or after `workEndTime` roll over to the next working day's `workStartTime`.
  - Remaining target minutes are consumed slice-by-slice across each working day's `[currentTime, workEndTime]` window.

### 3.3 Pause & Resume Semantics in `PENDING_REQUESTER` (`FR-33`)
- Entering `PENDING_REQUESTER` stamps `slaLastPausedAt = now` and `pendingRequesterSince = now`. Tickets in `PENDING_REQUESTER` are excluded from `ACTIVE_EVALUATION_STATUSES` so warning/breach sweeps never fire while waiting on the requester.
- When the requester posts a public comment (`TicketCommentService`), manually resumes, or the 72-hour timeout (`sla.pending-requester-timeout-hours`) fires in `AutoCloseScheduler`, `resumeSlaAfterRequesterReply`:
  1. Adds wall-clock duration to `slaPausedTotalSeconds`.
  2. Calculates `pausedBizMinutes = calculateBusinessMinutesElapsed(pausedAt, now, calendar, holidays, is24x7)`.
  3. Shifts unfulfilled `responseDeadline` and `resolutionDeadline` forward by `pausedBizMinutes` business minutes via `calculateDeadline`.

### 3.4 Warning Thresholds (`50% / 75% / 90%`), Breach Detection & Auto-Closure
- **`SlaEvaluationScheduler`** runs every `60,000ms` (`app.sla.sweep-interval-ms`) under Redisson lock `"dos:locks:sla-sweep"`, scanning active tickets in pages of `100` with per-ticket `Propagation.REQUIRES_NEW` isolation.
- Elapsed percentage for `RESPONSE` (while `firstRespondedAt == null`) and `RESOLUTION` (while `resolvedAt == null`):
  $$\text{Elapsed \%} = \frac{\text{BusinessMinutes}(createdAt, now) - \lfloor slaPausedTotalSeconds / 60 \rfloor}{targetMinutes} \times 100$$
- Crossing each configured threshold in `warning_threshold_pcts` (`50,75,90`) inserts an idempotent `sla_breach_events` row (`uk_sla_breach_idempotent (ticket_id, event_type, target_type, threshold_pct)`), writes an `SLA_WARNING` audit entry, and dispatches notifications. At `>= 75%`, `ticket.slaAtRisk` becomes `true`. Passing a deadline sets `ticket.slaBreached = true` and emits a `(BREACH, RESPONSE|RESOLUTION, 100)` event (`SLA_BREACH`).
- **`AutoCloseScheduler`** runs every `900,000ms` (15 minutes) under Redisson lock `"dos:locks:auto-close"`, closing `RESOLVED` tickets whose `autoClosureDeadline` (`resolvedAt + 5 business days`) has elapsed (`FR-20`).

---

## 4. AI Triage & Safety Pipeline (`com.org.dos.support.triage`)

```mermaid
flowchart TD
    Q["TriageQueueWorker\n(queue:ticket:triage)"] --> TX1["Phase 1 TX: prepareTriage()\nSUBMITTED -> TRIAGE\nLoad Departments, RoutingRules, SLA targets & active SlaPolicyDocument"]
    TX1 --> SAN["PromptSanitizer\nInject <sla_policy_document> (max ai.triage.sla-doc-max-chars)\nRedact API keys, JWTs, secrets, emails, SSNs, PANs, phones\nWrap user fields in <untrusted_user_text>"]
    SAN --> LLM["Phase 2 (No DB TX): RoutingTriageClient (ai.triage.provider)\nCLAUDE -> api.anthropic.com/v1/messages | GEMINI -> generativelanguage.googleapis.com\n(Non-prod blank key on default fallback -> LocalFallbackTriageClient)"]
    LLM --> VAL["TriageOutputValidator\nStrip fences, parse RFC 8259 JSON\nValidate TicketType, active Department, Priority P1-P4, Confidence 0..1"]
    VAL -->|Valid & confidence >= 0.75| AUTO["Phase 3 TX: completeTriage()\nPersist TicketAiTriage (autoApplied=true, +sla-doc-vN)\nCLASSIFIED -> applySla -> ASSIGNMENT_PENDING\nEnqueue queue:assignment:dispatch"]
    VAL -->|confidence < 0.75 or Missing SLA or Error| MAN["Phase 3 TX: completeTriage()\nRoute to MANUAL_TRIAGE\nNotify Support Agents + Audit"]
```

1. **Prompt Boundary, SLA Policy Injection & Redaction (`PromptSanitizer.java`):** System instructions, allowed department codes, active routing rules, and P1–P4 definitions are placed in the trusted `system` prompt. When an active `SlaPolicyDocument` exists, `TriageService.prepareTriage` truncates its extracted text to `ai.triage.sla-doc-max-chars` (default `12000`), escapes `</?sla_policy_document>` tags in `PromptSanitizer`, embeds `<sla_policy_document>...</sla_policy_document>` in the system prompt so the model derives priority directly from the organization policy, and records `+sla-doc-v{N}` in `promptVersion`. Untrusted ticket fields (`title`, `description`, `requesterDepartment`, `category`, `affectedService`) have `</?untrusted_user_text>` breakout attempts escaped, ASCII control characters stripped, and sensitive patterns (`sk-ant-*`, `AKIA*`, `ghp_*`, `eyJ*` JWTs, `password/secret/token=...`, emails, SSNs, 13–16 digit payment cards, phone numbers) redacted before wrapping inside `<untrusted_user_text>...</untrusted_user_text>`.
2. **Multi-Provider Routing & Non-Transactional LLM Execution (`RoutingTriageClient.java`, `GeminiTriageClient.java`, `ClaudeTriageClient.java`, `TriageService.java`):** Database transactions are split into `prepareTriage` and `completeTriage` around the external HTTP call so HikariCP connections are never held during network I/O. `RoutingTriageClient` (`@Primary`) reads `ai.triage.provider` from `DynamicConfigService` (falling back to `dos.ai.provider`, default `CLAUDE`) and dispatches to either `ClaudeTriageClient` or `GeminiTriageClient`. `GeminiTriageClient` authenticates via the `x-goog-api-key` header, requests structured JSON output (`responseMimeType: "application/json"` + `responseJsonSchema`), skips thinking parts (`thought: true`), sets `modelVersion = "gemini:" + modelName`, and throws `AI_TRIAGE_FAILED` in `prod` or whenever `GEMINI` is explicitly active with a missing key (causing `TriageService` to route the ticket safely to `MANUAL_TRIAGE`).
3. **Strict Output Validation (`TriageOutputValidator.java`):** Rejects non-JSON text, unknown departments, out-of-scale priorities (zero coercive defaults), or confidence values outside `[0.0, 1.0]`.
4. **Human Override Auditability (`FR-10`):** When a Support Agent overrides AI recommendations via `POST /api/v1/triage/{id}/override`, `TriageService.overrideTriage` writes field-level `TicketAiOverride` records (`fieldName`, `originalValue`, `newValue`, `overrideReason`, `overriddenBy`) and logs `MANUAL_TRIAGE_OVERRIDE` in `audit_log`.

---

## 5. Queue Durability & Distributed Coordination

### 5.1 Transactional Dual-Write & Post-Commit Push (`JobQueueService`)
To satisfy `NFR-16` without race conditions between Redis consumers and uncommitted MySQL transactions:
1. Inside the caller's `@Transactional` method, `JobQueueService.enqueue(queueName, jobId, payload)` inserts a `JobQueueBackup` row (`status = PENDING`) into MySQL.
2. It registers a `TransactionSynchronization.afterCommit()` callback that pushes the serialized job envelope (`rightPush`) onto the Redis list (`queue:ticket:triage`, `queue:assignment:dispatch`, `queue:notification:dispatch`) **only after** the database transaction commits. If Redis is unreachable, `SupportMetricsService.setRedisOutage(true)` is flagged and the MySQL backup row guarantees zero job loss.

### 5.2 Atomic Worker Leases, Heartbeats & Dead-Letter Replay
- **Claiming:** Workers (`TriageQueueWorker`, `AssignmentDispatchWorker`, `NotificationDispatchWorker`) poll Redis every `1s` (`leftPop`) and run a fallback DB recovery sweep every `2s`, executing an atomic conditional SQL `UPDATE` (`claimJob`) that transitions `PENDING` or expired-lease `PROCESSING` rows (`lease_expires_at < now`) to `PROCESSING` with `locked_by = workerId` and `lease_expires_at = now + 60s`.
- **Heartbeats:** A daemon heartbeat thread renews `lease_expires_at` every `15s` while processing. If lease ownership is lost, the worker aborts completion to prevent split-brain duplicate side effects.
- **Retries & DLQ:** Transient failures schedule `status = FAILED` with exponential backoff $\min(300\text{s},\ 5\text{s} \times 2^{\text{retryCount}})$ up to `maxRetries = 3`, after which the job transitions to `DEAD_LETTER` for administrator inspection and one-click replay (`POST /api/v1/admin/queue/dead-letter/{jobId}/replay`).

### 5.3 Redisson Distributed Locks (`DistributedLockService`)
All cluster-wide periodic tasks run on a 6-thread `ThreadPoolTaskScheduler` (`SchedulingConfig`) serialized across replicas via Redisson locks (with graceful local fallback when Redisson is disabled in standalone `local`/`test` profiles):
- `dos:locks:sla-sweep` (`SlaEvaluationScheduler`, every 60s, lease 55s)
- `dos:locks:auto-close` (`AutoCloseScheduler`, every 15m, lease 120s)
- `dos:locks:data-retention` (`DataRetentionScheduler`, daily `0 0 2 * * *`, lease 300s)
- `lock:integration:retry-sweep` (`IntegrationRetryService`, every 60s, lease 55s)

---

## 6. Tamper-Evident Cryptographic Audit Log (`com.org.dos.support.audit`)

Every ticket lifecycle mutation, triage decision, assignment/acceptance, SLA warning/breach, integration action, security event, and admin configuration update is recorded in `audit_log` via `AuditService` + `AuditHashChainService`:

1. **Cluster-Wide Chain Serialization:** `AuditService.acquireChainLock()` acquires a pessimistic write lock (`SELECT ... FOR UPDATE`, 5s timeout) on singleton row `audit_chain_lock.id = 1` before reading the latest entry's `current_hash`, preventing chain forks under concurrent multi-instance writes.
2. **Genesis Seed:** The first record chains from the 64-zero genesis hash:
   `0000000000000000000000000000000000000000000000000000000000000000`
3. **Deterministic Single-Insert Hashing:** Each entry generates an immutable `eventUuid` (`UUID.randomUUID()`), canonicalizes `details` into alphabetically key-sorted JSON (`ORDER_MAP_ENTRIES_BY_KEYS` + `SORT_PROPERTIES_ALPHABETICALLY`), truncates `createdAt` to UTC milliseconds (`ChronoUnit.MILLIS`), and computes:
   ```text
   currentHash = SHA-256_hex(
     previousHash + "|" +
     eventUuid    + "|" +
     entityType   + "|" +
     entityId     + "|" +
     action       + "|" +
     actorId      + "|" +
     actorType    + "|" +
     actorRole    + "|" +
     sortedDetailsJson + "|" +
     createdAtMillisIso8601
   )
   ```
   Excluding the auto-increment database `id` from the hash input enables a single atomic `INSERT` with zero post-insert row updates.
4. **Dual Propagation Modes:** Domain mutations call `logEvent` (`Propagation.REQUIRED`) so rolled-back business operations do not leave phantom audit entries; security/failure events (`ACCOUNT_LOCKED`, `REFRESH_TOKEN_REUSED`, `AUTH_RATE_LIMITED`) call `logSecurityEvent` / `logFailureEvent` (`Propagation.REQUIRES_NEW`) so forensic evidence survives transaction rollbacks.
5. **Chunked Integrity Verification:** `POST /api/v1/admin/audit-logs/verify` streams `audit_log` ordered by `id ASC` in chunks of **500 rows**, recomputing both `previousHash` linkage (detecting deletions or reordering) and `currentHash` digests (detecting column modifications) in constant heap memory.

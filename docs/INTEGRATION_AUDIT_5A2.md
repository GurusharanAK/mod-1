# SupportHub — Batch 5A.2: Security and Backend Reliability Audit Report

**Audit Date:** 2026-11-05  
**Auditor:** Antigravity Agent  
**Scope:** Authentication, Role-Based Access Control (RBAC), Queue Reliability, and Cryptographic Audit Chain  
**Status:** Audit Complete — No source code, tests, Docker configurations, or database schemas modified  

---

## 1. Executive Summary

This integration audit reviews the security architecture and backend reliability mechanisms across SupportHub:
1. **Authentication & Session Lifecycle:** JWT validation, rotating refresh tokens with reuse detection, account lockouts, token denylisting, and HttpOnly/SameSite/Secure cookie attributes.
2. **Authorization & RBAC Enforcement:** Controller method security, requester ticket ownership validation (IDOR defense), attachment download permissions, ticket transition state machine controls, and external webhook signature verification with replay protection.
3. **Queue Reliability:** Asynchronous Redis dual-write with MySQL durable backup, atomic claiming, crash recovery, stuck-job detection, worker concurrency, and lease expiration race conditions.
4. **Cryptographic Audit Chain:** Database-backed pessimistic row locking, multi-instance concurrency safety, SHA-256 hash chain continuity, and transaction rollback resilience.
5. **Verification & Testing:** Execution and evaluation of 47 targeted backend tests verifying zero regressions.

---

## 2. Authentication Architecture & Token Security

### 2.1 Workflow Review

```
[User / Client]
       │  POST /api/v1/auth/login { username, password }
       ▼
[AuthController.login()]
       │  AuthService.login()
       │  ├── AuthenticationManager.authenticate()
       │  ├── On failure: increment failedLoginAttempts (lockout after 5 attempts)
       │  └── On success: reset counter, generate access token & random refresh token
       ▼
[Token Issuance & Cookie Packaging]
       │  Body: TokenResponse { accessToken (15m), expiresIn (900), userProfile }
       │  Header: Set-Cookie: refreshToken={randomHex}; HttpOnly; Secure; SameSite=Strict; Path=/api/v1/auth; Max-Age=7d
       ▼
[Subsequent API Requests]
       │  Header: Authorization: Bearer {accessToken}
       ▼
[JwtAuthFilter.doFilterInternal()]
       │  1. Parse & validate signature via HMAC-SHA256 (JwtTokenProvider)
       │  2. Check Redis token denylist (TokenDenylistService.isRevoked)
       │  3. Set SecurityContextHolder authentication
       ▼
[Token Refresh (POST /api/v1/auth/refresh)]
       │  1. Read HttpOnly 'refreshToken' cookie
       │  2. Hash token (SHA-256) and query 'refresh_tokens' in MySQL
       │  3. If token.isRevoked() -> REUSE DETECTED: revoke all user sessions immediately (FR-40)
       │  4. If token.isExpired() -> revoke and reject
       │  5. Atomically rotate: revoke old token with replacement hash, issue new refresh token & access token
```

### 2.2 Component Findings

1. **JWT Access Token Validation (`JwtTokenProvider.java`):**
   - **Signing Algorithm:** HMAC-SHA256 with base64-decoded secret (`Keys.hmacShaKeyFor`).
   - **Claims Injected:** `subject` (username), `jti` (unique UUID), `userId`, `employeeId`, `fullName`, `email`, `department`, `roles`, `issuedAt`, `expiration`.
   - **Lifespan:** 15 minutes (`dos.auth.access-token-expiration-ms: 900000`).
   - **Revocation Check:** `JwtAuthFilter` checks every non-empty JWT against `TokenDenylistService` backed by Redis before setting the Spring `SecurityContext`.

2. **Refresh Token Rotation & Reuse Detection (`AuthService.java` lines 106–148):**
   - **Token Generation:** 64-character cryptographically random string (`UUID + UUID`).
   - **Storage Security:** Plaintext tokens are **never** stored in MySQL. Only the SHA-256 hash (`tokenHash`) is persisted.
   - **Single-Use Rotation:** When a refresh token is used, `token.revoke(newHash)` marks it revoked, recording the hash of the replacing token.
   - **Reuse Detection (RFC 6749 / OAuth 2.0 BCP):** If an already-revoked refresh token is presented (indicating token theft or replay), `AuthService` logs a security alert and calls `refreshTokenRepository.revokeAllUserTokens(user, Instant.now())`, instantly invalidating all active sessions for that account.

3. **Account Lockout Protection (`AuthService.java` lines 75–104, 220–230):**
   - Tracks `user.failedLoginAttempts`.
   - On 5 consecutive failed attempts (`dos.auth.max-failed-attempts: 5`), the account is locked for 15 minutes (`dos.auth.lockout-duration-ms: 900000`).
   - Successful authentication resets `failedLoginAttempts = 0` and clears `lockoutUntil`.

4. **Cookie Security Attributes (`AuthController.java` lines 115–151):**
   - **HttpOnly:** `true` — inaccessible to JavaScript, protecting against XSS credential exfiltration.
   - **Path:** `/api/v1/auth` — scoped strictly to authentication routes; browsers omit the cookie on standard API calls (`/api/v1/tickets`, `/api/v1/attachments`), limiting CSRF exposure surface.
   - **SameSite:** `Strict` — prevents cross-site request transmission.
   - **Secure Flag:** Dynamically evaluated via `isSecure(request)`:
     ```java
     private boolean isSecure(HttpServletRequest request) {
         if (cookieSecure) return true;
         if (request != null) {
             if (request.isSecure()) return true;
             String proto = request.getHeader("X-Forwarded-Proto");
             if (proto != null && "https".equalsIgnoreCase(proto.trim())) return true;
         }
         return Arrays.asList(environment.getActiveProfiles()).contains("prod");
     }
     ```
     Guarantees `Secure=true` in `prod` Spring profile, under TLS reverse proxy (`X-Forwarded-Proto: https`), or when `dos.auth.cookie-secure: true`.

5. **Logout Revocation (`AuthService.java` lines 151–170):**
   - Extracts the access token and pushes its `jti` to the Redis denylist with a TTL equal to its remaining lifespan.
   - Hashes the refresh token and sets its status to revoked in MySQL.
   - Clears the client cookie with `maxAge(0)`.

---

## 3. Authorization & RBAC Enforcement

### 3.1 Role Hierarchy & Permissions

SupportHub enforces four distinct roles via `@EnableMethodSecurity(prePostEnabled = true)`:
- `ROLE_REQUESTER`: Internal employee submitting tickets and tracking personal issues.
- `ROLE_SUPPORT_AGENT`: First-line support triaging, overriding AI classifications, reassigning departments.
- `ROLE_RESOLVER`: Specialized engineer investigating, resolving issues, pausing/resuming SLAs, creating external bug links (Jira/ADO).
- `ROLE_ADMINISTRATOR`: Superuser managing system configurations, SLA policies, DLQ retries, audit logs, and departments.

### 3.2 Endpoint Access Control Matrix

| Controller / Endpoint | Method | Permitted Roles | Additional Security Enforcement | Status |
|---|---|---|---|---|
| `POST /api/v1/tickets` (Multipart/JSON) | POST | Requester, Agent, Resolver, Admin | Automatically captures immutable requester identity from Spring Security `UserPrincipal` (FR-03). | **Passed** |
| `GET /api/v1/tickets` | GET | Agent, Resolver, Admin | **Requesters forbidden (403).** Requesters cannot list global tickets. | **Passed** |
| `GET /api/v1/tickets/my` | GET | All authenticated | Returns only tickets where `requester_id = principal.getId()`. | **Passed** |
| `GET /api/v1/tickets/{id}` | GET | All authenticated | `TicketService.validateTicketReadAccess`: Requesters can only access tickets they own; cross-user returns 403. Staff roles have global visibility. | **Passed** |
| `GET /api/v1/tickets/number/{num}` | GET | All authenticated | `validateTicketReadAccess`: Requester ownership check enforced. Cross-user returns 403. | **Passed** |
| `POST /api/v1/tickets/{id}/transitions` | POST | All authenticated | `TicketStateMachineService.validateRolePermissions`: Requesters can only cancel or confirm/reopen their own tickets. Resolvers can only start/resolve. Agents/Admins manage triage and overrides. | **Passed** |
| `GET /api/v1/tickets/{id}/history` | GET | All authenticated | `TicketStateMachineService.getTicketHistory`: Requester ownership check enforced. Cross-user returns 403. Staff roles have global visibility. | **Passed** |
| `GET /api/v1/attachments/{id}/download` | GET | All authenticated | `AttachmentService.validateAttachmentAccess`: Requesters can only download attachments belonging to their own tickets. Cross-user returns 403. | **Passed** |
| `GET /api/v1/attachments/file?key=` | GET | All authenticated | `validateAttachmentAccess`: Key lookup verified against MySQL before storage access. Cross-user returns 403. | **Passed** |
| `POST /api/v1/assignments/{id}/reassign` | POST | Agent, Admin | Requesters and Resolvers denied (403). | **Passed** |
| `POST /api/v1/assignments/{id}/escalate` | POST | Resolver, Agent, Admin | Requesters denied (403). | **Passed** |
| `POST /api/v1/audit/verify` | POST | Admin only | Non-admin roles denied (403). | **Passed** |
| `POST /api/v1/integrations/assignment/callback` | POST | Public (PermitAll) | **Secured via HMAC-SHA256 signature verification, 300s timestamp tolerance, and idempotency key replay protection.** | **Passed** |

### 3.3 Webhook Security (`AssignmentWebhookSecurityService.java`)

Inbound external assignment callbacks are protected against forgery and replay attacks without session cookies:
1. **Signature Verification:** Computes `HmacSHA256(timestamp + "." + rawPayload, secret)`.
2. **Timing Attack Protection:** Compares computed and provided signatures using `MessageDigest.isEqual(...)` (constant-time byte comparison).
3. **Timestamp Tolerance:** Rejects requests where `|now - timestamp| > 300` seconds (prevents expired replays and future timestamp manipulation).
4. **Replay Protection:** Deduplicates requests via `ProcessedWebhookEventRepository` in MySQL. Duplicate submissions with an identical idempotency key are acknowledged idempotently without re-triggering assignment workflows.

---

## 4. Redis Queue Reliability & Worker Concurrency

### 4.1 Queue Architecture

```
[Ticket Submission]
       │
       ├── 1. INSERT INTO job_queue_backup (status = 'PENDING') [MySQL]
       └── 2. RPUSH queue:ticket:triage [Redis]
              │
      ┌───────┴────────────────────────┐
      ▼                                ▼
[Redis Consumer]             [MySQL Backup Sweep]
(Every 1s poll)              (Every 2s poll)
      │                                │
      │  claimJob(jobId, 60s)          │  findRecoverableJobs()
      │  (Atomic UPDATE ... PENDING)   │  (status=PENDING > 15s OR
      ▼                                │   status=PROCESSING > 60s)
[Atomic Claim: Winner Executes]        │  claimJob(jobId, 60s)
      │                                ▼
      │                      [Atomic Claim: Winner Executes]
      ▼
[TriageService.processTicketTriage()]
      │
      ├── Idempotency check: findByTicketId()
      ├── Call Claude AI API (timeout: 30s)
      └── UPDATE status = 'COMPLETED'
```

### 4.2 Concurrency & Coordination Review

1. **Dual-Write Guarantee (NFR-16):**
   - Tickets are guaranteed zero data loss because the job is committed to MySQL `job_queue_backup` before or alongside the Redis push.
   - If Redis is unavailable, the push failure is logged and the job is automatically swept from MySQL.

2. **Atomic Claiming via Conditional Update (`JobQueueBackupRepository.java`):**
   ```sql
   UPDATE JobQueueBackup j SET j.status = :newStatus, j.updatedAt = :now
   WHERE j.jobId = :jobId AND (j.status = :pendingStatus
   OR (j.status = :processingStatus AND j.updatedAt < :stuckThreshold))
   ```
   - Operates at row level in MySQL (`READ_COMMITTED` or `REPEATABLE_READ`).
   - If two consumers attempt to claim the same job simultaneously, exactly one row is updated (`rowsUpdated == 1`). The loser receives `rowsUpdated == 0` and skips processing.
   - Tested in `QueueReliabilityIntegrationTest.testTwoConsumersAttemptingToProcessSameJob` and `testRedisAndMysqlRecoveryClaimRace`.

3. **Stuck Job Recovery & Crash Resilience:**
   - If a worker crashes or is abruptly killed (`kill -9`), the job remains in `PROCESSING` status.
   - The scheduled backup sweep (`sweepPendingJobs()`) checks for jobs where `status = PROCESSING AND updatedAt < now - 60s`.
   - The job is atomically reclaimed and reprocessed.
   - Tested in `QueueReliabilityIntegrationTest.testWorkerFailureAndSubsequentRecovery`.

### 4.3 Detailed Reliability Analysis & Edge Cases

#### Finding F-5A2-01: Premature Reclamation Race on Long-Running AI Jobs (Lease Expiration)
- **Mechanism:**
  - `stuckTimeoutSeconds` is configured as 60 seconds (`@Value("${dos.triage.worker.stuck-timeout-seconds:60}")`).
  - When Worker 1 claims a job, `updatedAt` is set to $t_0$.
  - Worker 1 calls `TriageService.processTicketTriage(ticketId)`, which calls `triageClient.classify(...)`.
  - While Claude API has a configured timeout of 30 seconds (`dos.triage.ai.timeout-seconds: 30`), socket connect delays, TLS handshakes, internal HTTP client retry policies, or heavy JVM GC pauses can extend execution past 60 seconds.
  - **No Heartbeat:** Worker 1 does not update `updatedAt` during processing.
  - At $t_0 + 61\text{s}$, the database sweep on Worker 2 detects that `updatedAt < now - 60s`.
  - Worker 2 issues `claimJob(...)`, which succeeds because `updatedAt < stuckThreshold`.
  - Worker 2 begins executing `processTicketTriage(ticketId)`.
  - At this exact moment, Worker 1 has not yet completed its Claude API call and has not persisted `TicketAiTriage`.
  - Worker 2 checks `triageRepository.findByTicketId(ticketId)`: **not found**. Worker 2 also initiates an external Claude API call!
  - Both workers execute duplicate AI classifications and race to save records and update ticket status.
- **Severity:** **Medium**
- **Impact:** Duplicate external API calls, redundant token costs, and race conditions on ticket triage persistence.
- **Recommended Remediation:**
  1. *Configuration Change:* Increase `dos.triage.worker.stuck-timeout-seconds` to at least 180 seconds (3x the worst-case HTTP client timeout).
  2. *Code Change:* Implement an asynchronous heartbeat task (e.g. `jobQueueService.heartbeat(jobId)`) that updates `updatedAt = Instant.now()` every 15–20 seconds while the worker thread is actively processing.
  3. *Code Change:* Ensure a unique database constraint exists on `ticket_ai_triage(ticket_id)` so duplicate insertion fails cleanly.

#### Finding F-5A2-02: Absence of Automated Retry Backoff and DLQ for Failed Triage Jobs
- **Mechanism:**
  - In `TriageQueueWorker.java` (lines 88, 125):
    ```java
    } catch (Exception e) {
        log.error("Failed to process triage job [{}]: {}", jobId, e.getMessage());
        jobQueueService.markJobStatus(jobId, JobStatus.FAILED, e.getMessage());
    }
    ```
  - When a job fails (e.g. transient network timeout or Claude API rate limit 429), its status is set to `FAILED`.
  - The database sweep query (`findRecoverableJobs`) **only** selects `status = PENDING` and `status = PROCESSING`. It deliberately excludes `FAILED` jobs.
  - `JobQueueBackup` lacks `retry_count` and `max_retries` columns.
  - Once marked `FAILED`, the job is dead and will never be retried automatically.
  - Although `JobQueueService.recoverFailedJob(jobId)` exists, there is no scheduled retry processor or admin API endpoint exposing it.
- **Severity:** **Low**
- **Impact:** Transient external failures permanently strand triage jobs in `FAILED` status, requiring manual database intervention to reprocess.
- **Recommended Remediation:**
  1. *Code Change:* Add `retry_count` (int) and `max_retries` (int) to `JobQueueBackup`.
  2. *Code Change:* Add a retry sweep in `TriageQueueWorker` that selects `status = FAILED AND retry_count < max_retries` with exponential backoff (e.g. 1m, 5m, 15m).
  3. *Code Change:* Expose an admin REST endpoint (`POST /api/v1/queue/failed/{id}/retry`) to manually trigger retries.

---

## 5. Cryptographic Audit Chain Concurrency & Integrity

### 5.1 Concurrency Architecture

In `AuditService.java` (lines 63–131):
- **Problem Solved (F-14):** Previously, audit locking used JVM-local `synchronized (this)`, which failed across multi-node or clustered deployments.
- **Database Row Lock:** `acquireChainLock()` executes:
  ```java
  Optional<AuditChainLock> lockOpt = lockRepository.findByIdForUpdate(1L);
  ```
  `AuditChainLockRepository.java` specifies `@Lock(LockModeType.PESSIMISTIC_WRITE)`:
  ```sql
  SELECT * FROM audit_chain_lock WHERE id = 1 FOR UPDATE
  ```
- **Clustered Mutual Exclusion:** In MySQL/InnoDB, `SELECT ... FOR UPDATE` acquires an exclusive row lock at the database level. Any concurrent thread or other backend container instance attempting to log an audit event blocks until the active transaction commits or rolls back.

### 5.2 Cryptographic Verification (`AuditService.java` lines 136–195)

- **Hash Construction:**
  `SHA-256(previousHash + ":" + id + ":" + actorId + ":" + actorType + ":" + action + ":" + entityType + ":" + entityId + ":" + createdAt + ":" + details)`
- **Genesis Block:** The initial entry anchors to `0000000000000000000000000000000000000000000000000000000000000000`.
- **Integrity Check:** `verifyChainIntegrity()` performs an $O(N)$ sequential scan:
  1. Confirms `entry[i].previousHash == entry[i-1].currentHash`.
  2. Recomputes SHA-256 over all fields of `entry[i]` and asserts equality with `entry[i].currentHash`.
  3. Returns `AuditVerificationResponse` with exact failure index and mismatched entity ID if compromised.

### 5.3 Transaction Rollback Behaviour

- `AuditService.logEvent` is annotated `@Transactional(isolation = Isolation.READ_COMMITTED)`.
- Default propagation is `Propagation.REQUIRED`.
- **When a transaction containing an audit log rolls back:**
  - The newly inserted `AuditLog` row is rolled back by MySQL.
  - The row lock on `audit_chain_lock` is released.
  - The subsequent transaction fetches the last committed entry via `findTopByOrderByIdDesc()`.
  - **Result:** The cryptographic hash chain remains **100% continuous and uncorrupted**. No orphaned hashes or broken pointers are created.
- **Finding F-5A2-03 (Low Severity): Audit Logs Discarded on Business Rollback:**
  - Because `logEvent` joins the caller's transaction, if a business service writes an audit entry and subsequently throws an unhandled exception, the audit log entry is rolled back alongside the business data.
  - For operations where audit logs must record failure attempts (e.g. security violations or failed transactions), the audit entry will not persist unless executed in a separate transaction (`Propagation.REQUIRES_NEW`) or after transaction completion.

---

## 6. Testing Verification & Evidence

Targeted test execution was executed via Maven:

```powershell
mvn test "-Dtest=AuthServiceTest,RbacSecurityIntegrationTest,SecurityAuthorizationIntegrationTest,QueueReliabilityIntegrationTest,AuditConcurrencyIntegrationTest,AuditHashChainIntegrationTest,AssignmentIntegrationTest" -f backend/pom.xml
```

### Test Suite Execution Summary

| Test Class | Tests Run | Failures | Errors | Focus Area |
|---|---|---|---|---|
| `AuthServiceTest` | 5 | 0 | 0 | Authentication, lockout after 5 attempts, token rotation, reuse token revocation of all sessions, expired tokens. |
| `RbacSecurityIntegrationTest` | 8 | 0 | 0 | Role-based endpoint authorization across Admin, Agent, Resolver, Requester. |
| `SecurityAuthorizationIntegrationTest` | 13 | 0 | 0 | IDOR protection on tickets, ticket history, and attachments; cross-user 403 enforcement. |
| `QueueReliabilityIntegrationTest` | 5 | 0 | 0 | Atomic claiming, Redis vs MySQL recovery races, worker crash recovery, manual reset, triage idempotency. |
| `AuditConcurrencyIntegrationTest` | 2 | 0 | 0 | 50 concurrent threads logging to audit chain; verifies 100% unbroken cryptographic hash chain under heavy contention. |
| `AuditHashChainIntegrationTest` | 4 | 0 | 0 | Genesis hash, payload tamper detection, broken linkage detection, multi-entry audit verification. |
| `AssignmentIntegrationTest` | 10 | 0 | 0 | Webhook HMAC-SHA256 verification, replay tolerance, expired timestamp, payload tampering, duplicate idempotency, RBAC reassignment/escalation. |

**Cumulative Results:** `Tests run: 47, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS` in 29.815s).

---

## 7. Findings & Classification Summary

| ID | Area | Severity | Classification | Evidence & Impact | Remediation | Change Type |
|---|---|---|---|---|---|---|
| **F-5A2-01** | Queue Reliability | **Medium** | Open Risk | **Premature Job Reclamation on Long-Running AI Triage:** `stuckTimeoutSeconds` (60s) lacks a worker heartbeat. If an external AI call exceeds 60s, a second worker reclaims the job while the first is still running, triggering duplicate AI classifications. | 1. Increase `dos.triage.worker.stuck-timeout-seconds` to 180s.<br>2. Implement worker heartbeat updating `updatedAt`.<br>3. Enforce DB unique constraint on `ticket_ai_triage(ticket_id)`. | Configuration & Code |
| **F-5A2-02** | Queue Reliability | **Low** | Open Risk | **Stranded FAILED Jobs:** Triage jobs marked `FAILED` are excluded from `findRecoverableJobs` and lack automated retry counters or backoff schedules. | Add `retry_count` to `JobQueueBackup` and schedule an automated retry sweep with exponential backoff. | Code & Schema |
| **F-5A2-03** | Audit Chain | **Low** | Architectural Consideration | **Audit Discarded on Business Rollback:** `AuditService.logEvent` uses `Propagation.REQUIRED`. Audit entries recording failed business operations roll back if the parent transaction fails. | Use `Propagation.REQUIRES_NEW` or `@TransactionalEventListener(phase = AFTER_COMPLETION)` for security-critical audit logs. | Code |
| **F-5A2-04** | Authentication | **Passed** | Fully Verified | **JWT & Token Rotation:** HMAC-SHA256 signed access tokens, single-use refresh token rotation with SHA-256 storage, automatic revocation of all sessions on reuse detection, Redis token denylist on logout, and 5-attempt account lockout. | None required. | N/A |
| **F-5A2-05** | Cookie Security | **Passed** | Fully Verified | **HttpOnly & SameSite Scoped Cookies:** Refresh cookies enforce `HttpOnly=true`, `SameSite=Strict`, `Path=/api/v1/auth`, and dynamic `Secure` enforcement in `prod` and TLS environments. | None required. | N/A |
| **F-5A2-06** | Authorization | **Passed** | Fully Verified | **Method-Level RBAC & IDOR Defense:** Requesters strictly restricted to owned tickets, attachments, and history. Staff granted authorized operational visibility. Identities derived exclusively from Spring Security `UserPrincipal`. | None required. | N/A |
| **F-5A2-07** | Webhook Security | **Passed** | Fully Verified | **HMAC-SHA256 & Replay Protection:** Inbound callbacks enforce constant-time signature comparison, 300s timestamp window, and idempotency key deduplication in MySQL. | None required. | N/A |
| **F-5A2-08** | Audit Concurrency | **Passed** | Fully Verified | **Database-Backed Pessimistic Locking:** `SELECT FOR UPDATE` on `audit_chain_lock` coordinates serial hash-chain writes across multi-node instances with 100% verified continuity. | None required. | N/A |
| **F-5A2-09** | Dev Authentication | **Passed** | Fully Verified | **Dev-Login Guarded:** `DevLoginController` is guarded with `@ConditionalOnProperty(name = "dos.auth.dev-login-enabled", havingValue = "true", matchIfMissing = false)`. Disabled by default in production. | None required. | N/A |

---

## 8. Conclusion

SupportHub demonstrates a mature security posture and solid backend reliability foundations:
- Authentication, refresh token rotation, reuse detection, and session security operate in full conformance with OAuth 2.0 Security Best Current Practice (BCP).
- Authorization, RBAC, and IDOR protections are strictly anchored to server-side Spring Security principals and verified across all ticket, transition, and attachment retrieval paths.
- The cryptographic audit log successfully transitioned from JVM-local synchronization to database row-level locking, ensuring multi-instance deployment safety.
- The queue architecture guarantees zero data loss via durable MySQL dual-writes and atomic conditional updates.

One medium-severity reliability risk (premature job reclamation during long-running AI API calls due to lack of worker heartbeat) and two low-severity items (automated retry backoff for failed queue jobs and `REQUIRES_NEW` audit logging) have been identified with precise remediation paths.


# SupportHub — Batch 5F.3: Attachments and Integrations Runtime Verification Report

**Batch:** 5F.3  
**Date:** 2026-11-05  
**Scope:** End-to-end verification of Ticket Attachments, Storage (MinIO/S3), Download Authorization & IDOR Defenses, Compensating Cleanup, Jira Integration (Mock/WireMock), Azure DevOps Integration (Mock/WireMock), GitHub Phase 2 Stub Status, Webhook Security (HMAC-SHA256, Replay Protection, Idempotency), and Dead-Letter Retry Management.  
**Status:** Verification Complete — 100% Tests Passing (**221/221 backend tests across 30 test classes**, **35/35 frontend tests across 6 suites**, **5/5 Docker containers healthy**).

---

## 1. Executive Summary

Batch 5F.3 completed a focused end-to-end runtime verification of visual attachment evidence management, object storage reliability, external tool integrations, inbound webhook security, and integration dead-letter queues in SupportHub:
- **Attachment Submission & Storage:** Verified multipart ticket submission with attached image files, magic-byte format validation, size/count limits, SHA-256 checksum calculation, and metadata persistence.
- **Storage Backends:** Verified S3-compatible MinIO object storage (`S3StorageService`) and local disk storage (`LocalStorageService`).
- **Download Authorization & IDOR Defense:** Verified that ticket attachments can only be retrieved by authorized actors (ticket requester, support agent, resolver, administrator). Requests by other requesters to access another user's attachments are strictly rejected with HTTP 403 Forbidden (`ACCESS_DENIED`).
- **Compensating Cleanup:** Confirmed that database failures occurring after an S3 upload trigger compensating deletion of orphaned objects without deleting previously persisted attachments or hiding the root exception.
- **Jira Integration (Mock Mode):** Verified configuration loading, simulated issue creation (`DOS-101`), payload mapping, `IntegrationLink` persistence, and idempotent re-linking without live internet credentials.
- **Azure DevOps Integration (Mock Mode):** Verified JSON Patch work-item construction, simulated issue linking (`ADO-50042`), `IntegrationLink` persistence, and non-blocking failure recording.
- **GitHub Integration Status:** Architecturally inspected `DefaultGitIntegrationClient.java`. Confirmed it is an internal Phase 2 contract stub (FR-24) returning simulated commit and PR metadata; it is not exposed on public production endpoints and is not invoked in production ticket workflows.
- **Inbound Webhook Security (HMAC-SHA256):** Verified constant-time `MessageDigest.isEqual` signature verification (`X-Signature`), rejecting missing or modified signatures (HTTP 401 `INVALID_SIGNATURE`), rejecting timestamps outside the 300-second tolerance window (HTTP 401 `WEBHOOK_REPLAY_DETECTED`), and safely acknowledging duplicate deliveries (`Idempotency-Key`) without double-processing.
- **Integration Dead-Letter & Retry Queue:** Verified failure recording in `FailedIntegration`, bounded retry attempts (max 5), exponential backoff ($2^{\text{attempt}}$ minutes), and manual administrative resolution.
- **Docker Runtime & Storage Persistence:** Verified all 5 containers are healthy (`dos-backend`, `dos-frontend`, `dos-mysql`, `dos-minio`, `dos-redis`). Tested MinIO persistence by restarting `dos-minio` without deleting Docker named volumes (`minio_data`).

---

## 2. Attachment Upload & Multipart Submission Verification

### 2.1 Multipart Ticket Submission
- **Contract & Endpoint:** `POST /api/v1/tickets` accepting `multipart/form-data`:
  - `ticket`: JSON part containing title, description, submission type, category, and system.
  - `files`: Optional array of binary image files.
- **Processing Flow (`AttachmentService.processAndStoreAttachments`):**
  1. Inspects uploaded files using `FileContentValidator`.
  2. Verifies total attachment count does not exceed limit (5).
  3. Computes SHA-256 checksum over content stream.
  4. Stores file in storage backend under prefix `tickets/{ticketNumber}/{uuid}_{fileName}`.
  5. Persists metadata record in `ticket_attachments` table with scan status `CLEAN`.
- **Runtime Test Verification:**
  - `AttachmentsAndIntegrationsRuntimeVerificationTest.testMultipartAttachmentUploadAndAuthorizedDownload`: Submits valid PNG with ticket JSON $\to$ HTTP 201 Created with persisted attachment array containing `id`, `fileName`, `contentType`, `fileSizeBytes`, `sha256Checksum`, and `downloadUrl`.

---

## 3. Magic-Byte Validation & Attachment Safeguards

### 3.1 Format & Size Enforcement (`FileContentValidator.java`)
- **Inspection Mechanism:** Evaluates raw file header magic bytes using Apache Tika rather than trusting client-provided filename extensions or `Content-Type` headers.
- **Allowed Formats:** `image/png`, `image/jpeg`, `image/gif`, `image/webp`.
- **Enforced Limits:**
  - Maximum file size: 10 MB per attachment.
  - Maximum attachment count: 5 attachments per ticket.
- **Verified Scenarios:**
  - **Disguised Text File:** A text payload disguised as `fake.png` is rejected with HTTP 400 Bad Request (`ErrorCode.INVALID_FILE_TYPE`).
  - **Size Limit Exceeded:** Files exceeding 10 MB are rejected with HTTP 400 Bad Request (`ErrorCode.ATTACHMENT_LIMIT_EXCEEDED`).
  - **Count Limit Exceeded:** Uploading more than 5 files rejects the batch with HTTP 400 Bad Request (`ErrorCode.ATTACHMENT_LIMIT_EXCEEDED`).

---

## 4. Attachment Authorization & IDOR Defense

### 4.1 Access Control Matrix (`AttachmentService.validateAttachmentAccess`)
- **Owner Access:** The user who submitted the ticket can download its attachments.
- **Operational Roles:** Users holding `ROLE_SUPPORT_AGENT`, `ROLE_RESOLVER`, or `ROLE_ADMINISTRATOR` can access any ticket's attachments for diagnostic purposes.
- **IDOR Defense:** If a user with `ROLE_REQUESTER` attempts to download attachments associated with another user's ticket, `validateAttachmentAccess` throws `BusinessException(ErrorCode.ACCESS_DENIED, ...)`.
- **Runtime Verification:**
  - Verified in `AttachmentsAndIntegrationsRuntimeVerificationTest.testUnauthorizedUserCannotDownloadAttachment`: Requester Bob querying Requester Alice's attachment receives HTTP 403 Forbidden (`ACCESS_DENIED`).
  - Verified in `AttachmentsAndIntegrationsRuntimeVerificationTest.testMissingAttachmentReturns404`: Non-existent attachment IDs or storage keys return HTTP 404 Not Found (`ATTACHMENT_NOT_FOUND`).

---

## 5. Storage Backend (MinIO vs Local Storage) Verification

### 5.1 Storage Service Implementations
1. **S3StorageService (Active in Docker / Production Profile):**
   - Implements `StorageService` using AWS SDK v2 `S3Client` in path-style mode (`http://minio:9000`).
   - Bucket: `dos-attachments`. Auto-created on startup if not present (`ensureBucketExists`).
   - Translates `NoSuchKeyException` into `BusinessException(ErrorCode.ATTACHMENT_NOT_FOUND)`.
   - Verified in `S3StorageServiceTest.java` (10 tests passing).
2. **LocalStorageService (Active in Local / Test Profile):**
   - Filesystem fallback storing attachments in directory `target/test-storage`.
   - Validates paths against directory traversal attacks.
3. **Compensating Cleanup on Database Failure (`F-5A1-01`):**
   - In `AttachmentService.processAndStoreAttachments`: If database persistence throws an exception after S3 upload, `cleanupOrphanObjects()` executes to delete only the newly created S3 objects from that failed operation.
   - Preserves original exception and refuses to delete objects referenced by already-persisted attachments.
   - Verified in `AttachmentCompensationAndSecurityTest.java` (6 tests passing).

---

## 6. Frontend Attachment Experience (`TicketAttachmentsView.tsx`)

### 6.1 Frontend Verification
- **Component:** `frontend/src/components/TicketAttachmentsView.tsx`.
- **Capabilities:**
  - Displays list of visual attachments with filenames, human-readable file sizes (`formatFileSize`), MIME types, and clean scan status badges.
  - Safe filename sanitization (`sanitizeDownloadFileName`) protecting against path traversal characters (`..`, `\`, `/`, null bytes).
  - One-click file downloading with loading spinner states and error boundary feedback.
- **Test Verification:**
  - `frontend/src/__tests__/TicketAttachmentsView.test.tsx` (8 tests passing):
    - Path traversal sanitization (`../../etc/passwd` $\to$ `etc_passwd`).
    - File size formatting (B, KB, MB).
    - Multi-attachment rendering with download button triggers.

---

## 7. Jira Integration Verification (Mock Mode vs Live)

### 7.1 Integration Overview & Classification
- **Environment Status:** **Mock Mode Active** (`dos.integrations.jira.mock-enabled: true`). No live Atlassian API keys configured.
- **Client Implementation:** `HttpJiraClient.java` & `JiraService.java`.
- **Payload Mapping:**
  - Ticket title $\to$ Jira `summary`.
  - Ticket description $\to$ Jira `description`.
  - Department/Priority $\to$ Jira priority (`P1` $\to$ `Highest`, `P2` $\to$ `High`, etc.).
  - Header: `Idempotency-Key: JIRA-{ticketNumber}`.
- **Failure Resilience (§8, FR-22):**
  - External Jira failure does **not** fail or roll back the ticket workflow.
  - When live Jira is unavailable or returns errors, `JiraService` records the failure in `IntegrationRetryService` as a dead-letter item and returns a queued status (`FAILED_QUEUED_FOR_RETRY`).
- **Verified Tests:**
  - `AttachmentsAndIntegrationsRuntimeVerificationTest.testJiraMockIntegrationAndIdempotency`: Creates linked issue `DOS-101`, saves `IntegrationLink`, and idempotently returns existing link on repeat calls.
  - `JiraIntegrationWireMockTest.java` (2 tests passing): Verifies HTTP-level WireMock payload delivery and non-blocking failure recording on connection errors.

---

## 8. Azure DevOps Integration Verification (Mock Mode vs Live)

### 8.1 Integration Overview & Classification
- **Environment Status:** **Mock Mode Active** (`dos.integrations.ado.mock-enabled: true`). No live Azure DevOps Personal Access Tokens configured.
- **Client Implementation:** `HttpAzureDevOpsClient.java` & `AdoService.java`.
- **Payload Mapping:**
  - Constructs JSON Patch document (`application/json-patch+json`) setting `/fields/System.Title`, `/fields/System.Description`, and `/fields/Microsoft.VSTS.Common.Priority`.
  - Header: `Idempotency-Key: ADO-{ticketNumber}`.
- **Failure Resilience (§8, FR-23):**
  - Non-blocking failure handling: records dead-letter record in `IntegrationRetryService` without impeding internal ticket workflow.
- **Verified Tests:**
  - `AttachmentsAndIntegrationsRuntimeVerificationTest.testAdoMockIntegrationAndIdempotency`: Creates linked work item `ADO-50042`, saves `IntegrationLink`, and handles repeat requests idempotently.
  - `AdoIntegrationWireMockTest.java` (2 tests passing): Verifies JSON Patch delivery and error isolation using WireMock.

---

## 9. GitHub Integration Architectural Status (Phase 2 Stub)

### 9.1 Architectural Status & Verification (FR-24)
- **Component Inspected:** `DefaultGitIntegrationClient.java` implementing `GitIntegrationClient.java`.
- **Role & Scope:**
  - Phase 2 stub fulfilling the contract requirement (FR-24, OQ-04) for commit and PR linking.
  - Methods: `getAssociatedCommits(ticketNumber)` and `getAssociatedPullRequests(ticketNumber)`.
- **Production Status:**
  - **Not wired to public production endpoints** and not referenced in production ticket state transitions.
  - No secret or token dependencies.
  - Clear contract behavior: returns simulated commit and pull request DTOs without side effects.
- **Test Verification:**
  - `AttachmentsAndIntegrationsRuntimeVerificationTest.testGitIntegrationClientPhase2StubStatus`: Confirms `DefaultGitIntegrationClient` Spring bean injection and valid DTO returned values.

---

## 10. Assignment Webhook HMAC-SHA256 Security

### 10.1 Webhook Verification Protocol (`AssignmentWebhookSecurityService.java`)
- **Signature Headers:** Evaluates `X-Signature`, `X-Hub-Signature-256`, or `X-Assignment-Signature`.
- **Canonical Payload:** `canonicalData = timestamp + "." + rawBody`.
- **Algorithm:** `HmacSHA256` computed with server secret (`dos.integrations.assignment.webhook.secret`).
- **Timing Attack Defense:** Compares expected and provided signature bytes using `MessageDigest.isEqual` (constant-time).
- **Verified Tests:**
  - `AttachmentsAndIntegrationsRuntimeVerificationTest.testValidWebhookWithSignatureAndFreshTimestamp`: Valid signature and fresh timestamp updates ticket status to `ASSIGNED` and populates assignee details.
  - `AttachmentsAndIntegrationsRuntimeVerificationTest.testCorruptedSignatureWebhookIsRejected`: Modified signature header rejected with HTTP 401 Unauthorized (`INVALID_SIGNATURE`).
  - `AssignmentWebhookSecurityServiceTest.java` (4 tests passing): Production profile fails startup if webhook secret is missing, blank, or set to dev default (SEC-03).

---

## 11. Webhook Replay Protection & Drift Tolerance

### 11.1 Replay Window Evaluation
- **Timestamp Headers:** `X-Timestamp` or `X-Signature-Timestamp` (epoch seconds or milliseconds).
- **Configured Tolerance:** 300 seconds (`dos.integrations.assignment.webhook.timestamp-tolerance-seconds: 300`).
- **Replay Detection:** If $|now - timestamp| > 300\text{s}$, the request is rejected with HTTP 401 Unauthorized (`WEBHOOK_REPLAY_DETECTED`).
- **Verified Tests:**
  - `AttachmentsAndIntegrationsRuntimeVerificationTest.testExpiredTimestampWebhookIsRejected`: Request timestamped 600s in the past rejected with HTTP 401 Unauthorized (`WEBHOOK_REPLAY_DETECTED`).

---

## 12. Webhook Idempotency & Duplicate Delivery Defense

### 12.1 Duplicate Event Protection (`ProcessedWebhookEventRepository`)
- **Tracking Mechanism:** Tracks processed events by `Idempotency-Key` header (or derived signature key `SIG-{hash}`).
- **Duplicate Handling:**
  - When duplicate event delivery occurs, `AssignmentService.handleAssignmentCallback` verifies `webhookEventRepository.existsByIdempotencyKey(key)`.
  - Acknowledges duplicate safely (HTTP 200 `ACKNOWLEDGED`) without re-transitioning the ticket or creating redundant `ticket_assignment_history` records.
- **Verified Tests:**
  - `AttachmentsAndIntegrationsRuntimeVerificationTest.testDuplicateWebhookDeliveryIsIdempotent`: Sending identical callback twice acknowledges both requests while keeping assignment history count strictly at 1.

---

## 13. Integration Retry Service & Dead-Letter Recovery

### 13.1 Dead-Letter Management (`IntegrationRetryService.java`)
- **Dead-Letter Storage:** `failed_integrations` table captures `ticket_id`, `system_type` (JIRA, AZURE_DEVOPS), `operation`, `payload_json`, `error_message`, and `attempt_count`.
- **Exponential Backoff:** Next retry scheduled at $2^{\text{attempt}}$ minutes.
- **Bounded Retries:** Maximum 5 attempts. If attempt count reaches 5, `next_retry_at` is cleared to prevent infinite loops, awaiting administrative intervention.
- **Administrative Recovery:** Endpoint `POST /api/v1/integrations/failed/{id}/retry` allows administrators to trigger immediate retry.
- **Verified Tests:**
  - `AttachmentsAndIntegrationsRuntimeVerificationTest.testIntegrationDeadLetterAndRetryHandling`: Records failure $\to$ triggers manual retry $\to$ marks record `isResolved = true` and updates `IntegrationLink`.
  - `IntegrationRetryServiceTest.java` (3 tests passing): Bounded retry, admin retry execution, and pagination.

---

## 14. Docker Runtime & MinIO Container Persistence Verification

### 14.1 Container Health & Persistence Verification
- **Docker Compose Cluster:**
  - `dos-backend`: UP (healthy)
  - `dos-frontend`: UP (healthy, port 80 proxying `/api/v1/...` to backend)
  - `dos-mysql`: UP (healthy)
  - `dos-minio`: UP (healthy)
  - `dos-redis`: UP (healthy)
- **Container Restart & Data Persistence Test:**
  - Executed `docker restart dos-minio` without `-v` (preserving named volume `minio_data`).
  - Container restarted cleanly and resumed `healthy` state within 8 seconds.
  - Actuator health check via Nginx (`http://localhost/actuator/health`) confirmed full system health: `{"status":"UP"}`.

---

## 15. Full Test Suite Execution Results (Backend + Frontend)

### 15.1 Complete Backend Test Suite
Executed via Maven wrapper:
```
mvn test -f backend/pom.xml
```
- **Results:** **221 tests run, 0 failures, 0 errors, 0 skipped** (BUILD SUCCESS in 51.937s).
- **Key Test Suites Included:**
  - `AttachmentsAndIntegrationsRuntimeVerificationTest`: 12 passed
  - `AttachmentCompensationAndSecurityTest`: 6 passed
  - `S3StorageServiceTest`: 10 passed
  - `FileContentValidatorTest`: 6 passed
  - `JiraIntegrationWireMockTest`: 2 passed
  - `AdoIntegrationWireMockTest`: 2 passed
  - `AssignmentIntegrationTest`: 10 passed
  - `AssignmentWebhookSecurityServiceTest`: 4 passed
  - `IntegrationRetryServiceTest`: 3 passed
  - `TicketLifecycleAndSlaRuntimeVerificationTest`: 18 passed
  - `AuthenticationAndRbacRuntimeVerificationTest`: 17 passed
  - `SecurityAuthorizationIntegrationTest`: 13 passed
  - `TicketTransitionIntegrationTest`: 12 passed
  - `TicketStateMachineTest`: 16 passed
  - `TicketSubmissionIntegrationTest`: 8 passed
  - `AdminConfigurationIntegrationTest`: 5 passed
  - `AuditTransactionReliabilityIntegrationTest`: 5 passed
  - `AuditHashChainIntegrationTest`: 4 passed
  - `AuditConcurrencyIntegrationTest`: 2 passed
  - `QueueReliabilityIntegrationTest`: 7 passed

### 15.2 Complete Frontend Test Suite & Quality Gates
Executed via npm:
```
npm --prefix frontend test -- --run
npm --prefix frontend run lint
npm --prefix frontend run build
```
- **Vitest Unit & Component Tests:** **35 passed across 6 test files, 0 failures, 0 errors**.
  - `TicketAttachmentsView.test.tsx`: 8 passed
  - `api.test.ts`: 8 passed
  - `TicketHistoryView.test.tsx`: 5 passed
  - `AuthContext.test.tsx`: 5 passed
  - `Login.test.tsx`: 5 passed
  - `AppRouting.test.tsx`: 4 passed
- **Linter (`oxlint`):** 0 errors across 23 source files.
- **Production Build (`tsc -b && vite build`):** Built successfully in 840ms.


# SupportHub — Batch 5D: Attachment Reliability and Download UI Report

**Date:** 2026-11-05  
**Application:** SupportHub (Module 01 - Support & Bug Raising)  
**Batch:** 5D — Attachment Reliability & Download UI  
**Status:** Complete — All 9 Required Test Cases + Regression Suites Passing (43 backend tests, 35 frontend tests)

---

## 1. Executive Summary

Batch 5D remediates the two attachment findings identified during the integration audit (`docs/INTEGRATION_AUDIT_5A1.md`):
1. **MinIO Orphan-Object Compensating Cleanup (F-5A1-01):** When a multipart ticket submission or attachment upload fails midway (e.g. invalid file format, storage upload failure, database constraint error, or queue enqueue exception), files previously uploaded to MinIO/S3 or local storage are now safely deleted in a compensating transaction. Compensating cleanup only deletes objects created during the failed operation, protects successfully persisted attachment records from other tickets, and preserves the original exception.
2. **Frontend Attachment Download UI (F-5A1-02):** Although backend ticket endpoints return `attachments` metadata and download URLs, the single-page application lacked user-facing download controls. We implemented a dedicated, secure `TicketAttachmentsView` component integrated across the Requester Portal, Agent Console, and Resolver Console. Downloads use the authenticated Axios client to stream Blobs with Bearer tokens, sanitize file names against directory traversal, and immediately revoke temporary browser object URLs.

---

## 2. Modified and Created Files

| File Path | Change Type | Purpose |
|---|---|---|
| `backend/src/main/java/com/org/dos/support/attachment/service/AttachmentService.java` | Modified | Added compensating cleanup (`cleanupOrphanObjects`), upload tracking (`outUploadedKeys`), safe deletion guards, and try-catch compensation in `processAndStoreAttachments` |
| `backend/src/main/java/com/org/dos/support/ticket/service/TicketService.java` | Modified | Integrated upload tracking and compensating cleanup into `submitTicket` workflow |
| `backend/src/test/java/com/org/dos/support/attachment/service/AttachmentCompensationAndSecurityTest.java` | **Created** | Unit and integration tests covering database failure cleanup, multi-file partial cleanup, persisted object protection, cleanup exception preservation, and RBAC/ownership checks |
| `frontend/src/types/index.ts` | Modified | Updated `TicketAttachment` type to include `createdAt`, `storageKey`, `scanStatus`, and `sha256Checksum` |
| `frontend/src/utils/fileUtils.ts` | **Created** | Safe download filename sanitization (`sanitizeDownloadFileName`) and human-readable byte formatting (`formatFileSize`) |
| `frontend/src/services/api.ts` | Modified | Implemented authenticated Blob download methods (`downloadAttachment` and `downloadAttachmentByUrl`) using Axios with Bearer token injection |
| `frontend/src/components/TicketAttachmentsView.tsx` | **Created** | Reusable visual attachment component rendering filename, file size, content-type, clean scan badge, per-item download button, loading spinner, and error alert |
| `frontend/src/components/RequesterPortal.tsx` | Modified | Integrated `TicketAttachmentsView` into requester ticket detail modal |
| `frontend/src/components/AgentConsole.tsx` | Modified | Integrated `TicketAttachmentsView` and updated `selectTicket` to fetch full `TicketDetail` |
| `frontend/src/components/ResolverConsole.tsx` | Modified | Integrated `TicketAttachmentsView` into resolver ticket workspace |
| `frontend/src/__tests__/TicketAttachmentsView.test.tsx` | **Created** | Vitest suite testing attachment rendering, download loading state, error display, filename sanitization, and empty states |
| `frontend/src/__tests__/api.test.ts` | Modified | Unit tests verifying Axios blob retrieval, object URL creation, anchor download triggering, and URL revocation |
| `docs/REMEDIATION_BATCH_5D.md` | **Created** | Detailed Batch 5D architectural and verification report |
| `docs/REMEDIATION_BASELINE.md` | Modified | Appended Section 15 documenting Batch 5D execution |

---

## 3. Technical Implementation Details

### 3.1 MinIO Orphan-Object Compensating Cleanup (F-5A1-01)

#### The Problem
In distributed architectures where object storage (MinIO/S3) is updated alongside an ACID relational database (MySQL), storage uploads are non-transactional. If a client uploads 3 files and file 3 fails validation or storage upload, or if MySQL throws a constraint error during `ticketRepository.save` or `attachmentRepository.save`, the database transaction rolls back. However, files 1 and 2 already written to MinIO would remain as unreferenced orphans in storage.

#### The Solution
1. **Upload Tracking:**
   `AttachmentService.processAndStoreAttachments` tracks every storage key written to `storageService.storeFile`:
   ```java
   List<String> currentUploadedKeys = new ArrayList<>();
   for (MultipartFile file : files) {
       ...
       storageService.storeFile(storageKey, is, result.detectedContentType(), result.fileSizeBytes());
       currentUploadedKeys.add(storageKey);
       if (outUploadedKeys != null) {
           outUploadedKeys.add(storageKey);
       }
       ...
   }
   ```
2. **Immediate Compensation on Exception:**
   If any exception occurs within `processAndStoreAttachments` (such as file read error, MIME type rejection, or database constraint violation):
   ```java
   catch (Throwable t) {
       log.warn("Attachment processing failed for ticket [{}]. Initiating compensating cleanup of {} uploaded object(s): {}",
               ticket.getTicketNumber(), currentUploadedKeys.size(), t.getMessage());
       cleanupOrphanObjects(currentUploadedKeys, ticket.getId());
       throw t;
   }
   ```
3. **End-to-End Coordination in `TicketService.submitTicket`:**
   If attachment storage succeeds but subsequent operations in `TicketService` fail (e.g., ticket update or Redis queue dual-write failure):
   ```java
   catch (Throwable t) {
       if (!newlyUploadedKeys.isEmpty()) {
           log.warn("Compensating cleanup triggered for ticket [{}] due to post-upload failure: {}",
                   ticket.getTicketNumber(), t.getMessage());
           attachmentService.cleanupOrphanObjects(newlyUploadedKeys, ticket.getId());
       }
       throw t;
   }
   ```
4. **Safeguard for Persisted Objects:**
   `cleanupOrphanObjects` verifies whether any candidate key is referenced by a committed attachment belonging to a different ticket:
   ```java
   Optional<TicketAttachment> existing = attachmentRepository.findByStorageKey(key);
   if (existing.isPresent() && failedTicketId != null
           && existing.get().getTicket() != null
           && existing.get().getTicket().getId() != null
           && !Objects.equals(existing.get().getTicket().getId(), failedTicketId)) {
       log.warn("Safeguard triggered: Refusing to delete storage key [{}] referenced by existing ticket [{}]",
               key, existing.get().getTicket().getTicketNumber());
       continue;
   }
   storageService.deleteFile(key);
   ```
5. **Preservation of Original Exception:**
   In `cleanupOrphanObjects`, any unexpected storage failure during deletion is caught and logged as an error without throwing. This guarantees that `throw t;` in the caller preserves the root cause exception (e.g. `DataIntegrityViolationException`, `BusinessException`) rather than masking it with a secondary deletion error.

---

### 3.2 Frontend Attachment Download UI (F-5A1-02)

#### Security & Architecture
- **Bearer Token Injection:** Attachment endpoints (`/api/v1/attachments/{id}/download` and `/api/v1/attachments/download?key=...`) are protected by Spring Security RBAC. Standard `<a href="...">` anchor navigation does not send authorization headers. `ApiService.downloadAttachment` uses the configured Axios client:
  ```typescript
  const res = await this.client.get(`/attachments/${attachmentId}/download`, {
    responseType: 'blob',
  });
  ```
- **Blob Object URL Lifecycle:** The received binary data is wrapped in a `Blob`, converted to a transient URL via `window.URL.createObjectURL(blob)`, triggered via programmatic anchor click, and immediately revoked in a `finally` block via `window.URL.revokeObjectURL(url)`.
- **Filename Sanitization:** The filename is sanitized using `sanitizeDownloadFileName` to prevent path traversal (`..`), strip directory separators (`/`, `\`), and eliminate non-printable control characters.
- **Zero Credential Exposure:** Neither MinIO credentials, internal MinIO bucket names, nor raw S3 endpoints are exposed to the client. All downloads flow through the authenticated Spring Boot backend.

#### Component UI & UX (`TicketAttachmentsView`)
- Displays an "Attached Visual Evidence" card with item count.
- Each attachment card shows:
  - File icon (`ImageIcon` for images, `FileText` for other types).
  - Truncated filename with native tooltip (`title={att.fileName}`).
  - Formatted file size (e.g. `245.2 KB`, `1.5 MB`).
  - MIME type (e.g. `image/png`, `image/jpeg`).
  - Verified scan status (`CLEAN` badge).
  - Explicit "Download" button with download icon.
- **State Handling:**
  - **Loading:** When download is active, the button displays a spinner (`RefreshCw animate-spin`), changes text to "Downloading...", and disables clicks.
  - **Error:** If download fails (e.g. HTTP 403 Forbidden on IDOR violation), an alert badge appears under the card detailing the error message.
  - **Multiple Attachments:** Renders in a responsive grid (`repeat(auto-fill, minmax(260px, 1fr))`).
- Integrated into:
  - `RequesterPortal.tsx` ticket detail drawer.
  - `AgentConsole.tsx` ticket triage inspection panel.
  - `ResolverConsole.tsx` ticket workbench.

---

## 4. Verification and Test Results

### 4.1 Backend Test Execution

Command executed:
```powershell
mvn test "-Dtest=AttachmentCompensationAndSecurityTest,S3StorageServiceTest,FileContentValidatorTest,TicketSubmissionIntegrationTest,SecurityAuthorizationIntegrationTest" -f backend/pom.xml
```

**Results:** **43 tests run, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESS` in 21.179s).

| Test Class | Tests Run | Pass | Fail | Error | Purpose |
|---|---|---|---|---|---|
| `AttachmentCompensationAndSecurityTest` | **6** | 6 | 0 | 0 | Compensating cleanup on DB failure, multi-file failure cleanup isolation, persisted object safeguard, cleanup exception preservation, RBAC staff access, IDOR cross-requester rejection |
| `S3StorageServiceTest` | **10** | 10 | 0 | 0 | S3Client putObject, getObject streaming, missing key 404, deleteObject, bucket auto-creation |
| `FileContentValidatorTest` | **6** | 6 | 0 | 0 | Apache Tika magic-byte detection, disguise detection, 10MB limit, 5-attachment count limit |
| `TicketSubmissionIntegrationTest` | **8** | 8 | 0 | 0 | End-to-end multipart submission, single/multiple attachments, empty file parts, unauthenticated rejection |
| `SecurityAuthorizationIntegrationTest` | **13** | 13 | 0 | 0 | IDOR protection on `/attachments/{id}/download`, `/attachments/file`, ticket history, and ticket detail |
| **Total Backend** | **43** | **43** | **0** | **0** | **100% Passing** |

### 4.2 Frontend Test Execution

Command executed:
```powershell
npm --prefix frontend test
```

**Results:** **35 tests run across 6 test suites, 0 failures, 0 errors** (`vitest run` in 3.94s).

| Test Suite | Tests Run | Status | Key Coverage |
|---|---|---|---|
| `TicketAttachmentsView.test.tsx` | **8** | **PASS** | Renders multiple attachments, displays filename, formatted size, MIME badge, clean status; triggers authenticated download; displays loading state; displays error state; sanitizes dangerous filenames; empty states |
| `api.test.ts` | **8** | **PASS** | Authenticated blob download, object URL creation/revocation, fallback relative URL download, token refresh interceptor |
| `TicketHistoryView.test.tsx` | **5** | **PASS** | Lifecycle history rendering, loading, empty, and error states |
| `Login.test.tsx` | **5** | **PASS** | Credential login form, validation, loading, error alerts |
| `AuthContext.test.tsx` | **5** | **PASS** | In-memory token management, session restoration, logout |
| `AppRouting.test.tsx` | **4** | **PASS** | Role-based portal navigation, protected routes |
| **Total Frontend** | **35** | **PASS** | **100% Passing** |

### 4.3 Frontend Lint & Build

- **Linter (`oxlint`):** `Found 1 warning and 0 errors` across 23 files (existing fast-refresh warning in `AuthContext.tsx`). Zero errors.
- **Production Build (`tsc -b && vite build`):** Built successfully in 761ms producing optimized production bundles in `frontend/dist/`.

---

## 5. Security and Authorization Review

1. **Spring Security Enforcement:** Backend attachment endpoints strictly enforce `@PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")`.
2. **IDOR Ownership Validation:** In `AttachmentService.validateAttachmentAccess`, requesters can only download attachments if they submitted the parent ticket or uploaded the file. Cross-tenant access attempts immediately fail with HTTP 403 Forbidden.
3. **No Direct MinIO URLs:** MinIO credentials, internal endpoints, and raw S3 URLs are strictly private to the backend. The frontend only communicates with `/api/v1/attachments/...` using standard Bearer token authorization.
4. **Filename Sanitization:** The client sanitizes filenames before creating browser download anchors, stripping directory traversal patterns (`..`, `/`, `\`) and non-printable control characters.

---

## 6. Remaining Risks & Operational Notes

1. **Long-Term Storage Lifecycle:**
   While compensating cleanup ensures failed operations do not leave orphan objects, cancelled or permanently closed tickets currently retain their stored attachments. A scheduled retention pruning policy (e.g. archiving attachments after ticket closure) may be evaluated in future operational phases.
2. **MinIO Outages During Cleanup:**
   If MinIO experiences a total network disconnection during compensating cleanup, the deletion failure is logged with detailed error metadata (`log.error("Compensating cleanup failed...")`), while the original exception is returned to the user.


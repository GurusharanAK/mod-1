# SupportHub — Batch 5E: Audit Transaction Reliability Remediation Report

**Batch:** 5E  
**Date:** 2026-11-05  
**Scope:** Cryptographic Audit Trail Transaction Propagation, Hash-Chain Integrity, and Concurrency Reliability  
**Status:** Completed & Verified — 100% Tests Passing (174/174 backend tests)

---

## 1. Executive Summary

In Batch 5A.2, finding **F-5A2-03** identified an architectural limitation in `AuditService.logEvent()`:
- Audit entries were previously logged exclusively with standard transaction propagation (`Propagation.REQUIRED`).
- If an enclosing business transaction failed and rolled back (e.g., unauthorized access, invalid state transition, validation error, or business rule violation), any audit record created within that transaction was also rolled back and discarded.
- Consequently, critical failure and security rejection logs were lost upon transaction rollback.

Batch 5E remediates this limitation by establishing **selective independent persistence**:
1. **Preserved Atomic Business Operations:** Successful business transactions continue to use `Propagation.REQUIRED` so that successful operations and their audit logs commit atomically.
2. **Independent Failure & Security Persistence:** Introduced `logFailureEvent(...)` and `logSecurityEvent(...)` utilizing `Propagation.REQUIRES_NEW`. When invoked, Spring suspends the active business transaction, opens a new isolated transaction, acquires the pessimistic row lock on `audit_chain_lock`, appends the audit entry linking to the latest committed SHA-256 hash, and commits immediately before resuming the outer transaction.
3. **Survives Rollback:** When the outer business transaction subsequently rolls back, the failure/security audit log remains durably persisted in MySQL.
4. **Unbroken Cryptographic Hash Chain:** Because `REQUIRES_NEW` transactions immediately commit and release `audit_chain_lock`, subsequent transactions see the failure log as the latest committed record and chain directly off it. The hash chain retains continuous sequential linkage with zero gaps, forks, or corrupted hashes.
5. **Proxy Self-Invocation Defense:** `AuditService` employs self-injection (`@Autowired @Lazy private AuditService self;`) to guarantee that all calls pass through Spring's CGLIB transaction interceptor without internal self-invocation bypass.
6. **Deadlock & Contention Prevention:** All transactions acquire database locks in strictly uniform order (`audit_chain_lock` -> `audit_log`) and utilize JPA `@QueryHints` lock timeouts (`jakarta.persistence.lock.timeout = 5000`) to eliminate indefinite thread blocking.

---

## 2. Implementation Details

### 2.1 AuditService (`backend/src/main/java/com/org/dos/support/audit/service/AuditService.java`)

- **Method Separation & Propagation:**
  - `logEvent(...)`: Annotated with `@Transactional(propagation = Propagation.REQUIRED, isolation = Isolation.READ_COMMITTED)`. Preserves atomic rollback behavior with the business transaction.
  - `logFailureEvent(...)`: Annotated with `@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)`. Commits failure, rejection, or error events in an independent transaction.
  - `logSecurityEvent(...)`: Annotated with `@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)`. Dedicated entrypoint for authentication failures, authorization denials, and token violations.
  - `verifyChain()`: Added as a clean public alias for `verifyChainIntegrity()`.
- **Spring Proxy Interception:**
  - Configured `@Autowired @Lazy private AuditService self;` to prevent bypass of Spring transaction proxies during internal calls.
- **Lock Ordering & Hash Continuity:**
  - `doAppendLog(...)`:
    1. Acquires database-backed pessimistic lock: `AuditChainLock` (id=1).
    2. Queries latest committed record: `auditRepository.findTopByOrderByIdDesc()`.
    3. Initialises `AuditLog` row with database-generated ID and `previousHash`.
    4. Computes deterministic SHA-256: `Hn = SHA-256(Hn-1 || id || actorId || actorType || action || entityType || entityId || timestamp || details)`.
    5. Saves `currentHash` and flushes.
    6. Commits independently (in `REQUIRES_NEW`) or atomically (in `REQUIRED`).

### 2.2 AuditChainLockRepository (`backend/src/main/java/com/org/dos/support/audit/repository/AuditChainLockRepository.java`)

- Configured `@QueryHints({@QueryHint(name = "jakarta.persistence.lock.timeout", value = "5000")})` on `findByIdForUpdate(1L)` to prevent thread starvation and enforce bounded lock waits.

---

## 3. Test Coverage & Verification

### 3.1 Scenario Validation (`AuditTransactionReliabilityIntegrationTest.java`)

| Scenario | Objective | Verification Result |
|---|---|---|
| **Scenario 1** | Failure audit event persists after surrounding business transaction rolls back | **Passed:** Business entity (`SystemConfiguration`) rolled back completely; `logFailureEvent` record persisted durably in MySQL; chain valid. |
| **Scenario 2** | Successful business transaction and its audit event remain atomic (`REQUIRED`) | **Passed:** Successful transaction committed both entity and audit log; failed transaction rolled back both entity and audit log atomically. |
| **Scenario 3** | Concurrent audit writes preserve continuous hash-chain linkage | **Passed:** 10 threads logged 60 mixed events (interleaving `logEvent` in transactions and `logFailureEvent` in rolled-back transactions); all 60 entries strictly linked with 0 forks or broken hashes. |
| **Scenario 4** | Independently committed failure events do not corrupt the chain | **Passed:** Interleaved Success $\to$ Failure (rolled back) $\to$ Failure (rolled back) $\to$ Success; all 4 entries chained sequentially from genesis with 100% hash validity. |
| **Scenario 5** | Existing audit hash verification (`verifyChain()`) passes and detects tampering | **Passed:** Empty chain valid; normal/failure mixed chain valid; detected simulated tampering on failure record ID and pinpointed exact compromised record ID. |

### 3.2 Test Results Summary

1. **Targeted Audit Test Suites (`mvn test -Dtest=...`):**
   - `AuditTransactionReliabilityIntegrationTest`: 5 passed.
   - `AuditConcurrencyIntegrationTest`: 2 passed (50 concurrent threads, 0 forks).
   - `AuditHashChainIntegrationTest`: 4 passed (tamper detection, RBAC verification endpoint, genesis verification).
   - **Audit Total:** 11 passed, 0 failures, 0 errors (`BUILD SUCCESS` in 20.782s).

2. **Full Backend Test Suite:**
   - **174 passed, 0 failures, 0 errors** across all 28 test classes (`BUILD SUCCESS` in 45.083s).

---

## 4. Modified and Created Files

| File | Change Type | Purpose |
|---|---|---|
| `backend/src/main/java/com/org/dos/support/audit/service/AuditService.java` | Modified | Added `logFailureEvent`, `logSecurityEvent`, `verifyChain`, proxy self-injection, and propagation separation |
| `backend/src/main/java/com/org/dos/support/audit/repository/AuditChainLockRepository.java` | Modified | Added `@QueryHints` lock timeout (5000ms) on `findByIdForUpdate` |
| `backend/src/main/java/com/org/dos/support/queue/service/JobQueueService.java` | Modified | Normalized retry limit resolution between caller defaults and job backup state |
| `backend/src/test/java/com/org/dos/support/audit/AuditTransactionReliabilityIntegrationTest.java` | **Created** | Comprehensive 5-scenario integration test suite for Batch 5E requirements |
| `docs/REMEDIATION_BATCH_5E.md` | **Created** | Dedicated Batch 5E technical documentation and audit report |
| `docs/REMEDIATION_BASELINE.md` | Modified | Updated Section 16 tracking Batch 5E implementation and test results |

---

## 5. Remaining Limitations & Operational Considerations

1. **Database-Level Deadlock Avoidance:**
   - Callers should avoid calling `logEvent()` (`REQUIRED`) and subsequently calling `logFailureEvent()` (`REQUIRES_NEW`) within the same uncommitted transaction thread. In standard business service patterns, `logEvent()` is invoked at the conclusion of a successful operation, whereas `logFailureEvent()` is invoked in failure/exception blocks.
2. **Database Auto-Increment Gaps:**
   - Standard relational databases (MySQL/PostgreSQL/H2) advance auto-increment ID counters even when a transaction rolls back. The cryptographic audit chain is anchored on sequential SHA-256 hash chaining (`previousHash` matching the preceding committed row's `currentHash`) rather than assuming contiguous integer ID progression.


# SupportHub — Batch 5C: Queue Reliability and Retry Management Report

**Date:** 2026-11-05  
**Application:** SupportHub (Module 01 - Support & Bug Raising)  
**Batch:** 5C — Queue Reliability & Retry Policy Remediation  
**Status:** Complete — All 10 Required Test Cases + Regression Suites Passing (14/14 tests)

---

## 1. Executive Summary

Batch 5C addresses findings **F-5A2-01** (Worker Lease & Heartbeat) and **F-5A2-02** (Failed-Job Retry Policy & Backoff) identified during the security and backend reliability audit (`docs/INTEGRATION_AUDIT_5A2.md`). 

Previously, background jobs in the dual-write Redis/MySQL queue relied on a coarse 60-second stuck-worker timeout without heartbeat renewal or worker ownership. Workers executing long-running AI triage jobs could have their jobs prematurely reclaimed by another worker while still actively executing. Furthermore, failed jobs lacked structured retry management, exponential backoff, or differentiation between transient failures and non-recoverable domain exceptions.

In Batch 5C:
1. **Worker Lease and Periodic Heartbeat (F-5A2-01):** Implemented worker ownership tracking (`locked_by`), explicit lease timestamps (`lease_expires_at`), and an `AutoCloseable` periodic heartbeat mechanism that renews leases in the background via transaction-managed scheduled tasks.
2. **Exponential Backoff & Dead-Letter Retry Policy (F-5A2-02):** Implemented retry tracking (`retry_count`, `max_retries`, `next_retry_at`), exponential backoff calculation with configurable caps, automated scheduled retry claims, and exception classification directing permanent domain errors directly to `DEAD_LETTER`.
3. **Dual-Write Consistency & Idempotency:** Maintained strict MySQL + Redis dual-write semantics, non-destructive conditional SQL transitions, and verified ticket-level idempotency in `TriageService`.

---

## 2. Modified and Created Files

| File Path | Change Type | Purpose |
|---|---|---|
| `backend/src/main/resources/db/migration/V4__queue_reliability_lease_and_retry.sql` | **Created** | Flyway schema migration adding lease and retry columns + composite indexes to `job_queue_backup` |
| `backend/src/main/java/com/org/dos/support/queue/model/JobQueueBackup.java` | Modified | Entity mappings for `lockedBy`, `leaseExpiresAt`, `retryCount`, `maxRetries`, `nextRetryAt` and composite JPA indexes |
| `backend/src/main/java/com/org/dos/support/queue/service/JobHeartbeat.java` | **Created** | Clean `AutoCloseable` interface providing lease cancellation and loss detection |
| `backend/src/main/java/com/org/dos/support/queue/repository/JobQueueBackupRepository.java` | Modified | Atomic conditional SQL update queries for lease claiming, heartbeat renewal, retry scheduling, terminal failure, and retry queries |
| `backend/src/main/java/com/org/dos/support/queue/service/JobQueueService.java` | Modified | Daemon heartbeat scheduler, transactional lease claim/renew/complete, retry backoff calculation, terminal DLQ transitions |
| `backend/src/main/java/com/org/dos/support/triage/service/TriageQueueWorker.java` | Modified | Integration of worker heartbeat lifecycle, exception classification (`isRetryableException`), and sweep scheduling for retries and expired leases |
| `backend/src/test/java/com/org/dos/support/queue/QueueReliabilityIntegrationTest.java` | Modified | Full integration suite covering all 10 required lease, heartbeat, backoff, concurrency, and idempotency test cases |
| `docs/REMEDIATION_BATCH_5C.md` | **Created** | Comprehensive Batch 5C implementation and verification report |
| `docs/REMEDIATION_BASELINE.md` | Modified | Updated baseline with Section 14 detailing Batch 5C execution |

---

## 3. Architecture & Technical Implementation

### 3.1 Worker Lease & Periodic Heartbeat (F-5A2-01)

- **Worker Ownership & Atomic Claim:** When a worker attempts to claim a job (either from Redis dequeue or MySQL recovery sweep), it generates a unique worker identifier (e.g., `worker-triage-node1-...`) and executes `JobQueueBackupRepository.claimJobWithLease`:
  ```sql
  UPDATE job_queue_backup j
  SET j.status = 'PROCESSING',
      j.locked_by = :workerId,
      j.lease_expires_at = :leaseExpiresAt,
      j.updated_at = :now
  WHERE j.job_id = :jobId AND (
      j.status = 'PENDING'
      OR (j.status = 'PROCESSING' AND (
          (j.lease_expires_at IS NOT NULL AND j.lease_expires_at < :now)
          OR (j.lease_expires_at IS NULL AND j.updated_at < :stuckThreshold)
      ))
  )
  ```
  This ensures:
  - Jobs with active, non-expired leases cannot be claimed by any other worker.
  - Expired or abandoned leases can be reclaimed safely.

- **Background Heartbeat (`JobHeartbeat`):**
  - An `AutoCloseable` heartbeat handle is started via `jobQueueService.startHeartbeat(...)`.
  - Runs on a dedicated daemon scheduled thread pool (`heartbeatScheduler`).
  - Executes lease renewal queries inside a Spring `TransactionTemplate`:
    ```sql
    UPDATE job_queue_backup j
    SET j.lease_expires_at = :newLeaseExpiresAt,
        j.updated_at = :now
    WHERE j.job_id = :jobId
      AND j.status = 'PROCESSING'
      AND j.locked_by = :workerId
      AND (j.lease_expires_at IS NULL OR j.lease_expires_at >= :now)
    ```
  - Only the worker that originally claimed the lease can renew it.
  - If renewal fails (e.g. lease expired or database connectivity lost), `heartbeat.isLost()` flags true.
  - Wrapping in a `try-with-resources` block guarantees immediate cancellation of scheduled tasks upon worker completion or error without thread leaks.

- **Atomic Job Completion:**
  - Upon successful processing, the worker calls `completeJob(jobId, workerId)`.
  - Enforces `WHERE locked_by = :workerId AND status = 'PROCESSING'`. If another worker reclaimed the job after lease expiration, the stale worker's completion is rejected.

### 3.2 Failed-Job Retry Policy & Exponential Backoff (F-5A2-02)

- **Exception Classification:**
  - In `TriageQueueWorker.isRetryableException(Exception ex)`:
    - **Non-retryable Permanent Errors:** Business validation errors (`ErrorCode.VALIDATION_FAILED`), missing tickets (`ErrorCode.TICKET_NOT_FOUND`), unrecoverable formatting errors. These bypass retries and transition immediately to `DEAD_LETTER`.
    - **Retryable Transient Errors:** AI API rate limits, network timeouts, transient database locks, temporary HTTP 5xx errors.
- **Exponential Backoff Calculation:**
  $$\text{delaySeconds} = \min\left(\text{initialBackoff} \times \text{backoffMultiplier}^{\text{currentRetries}}, \text{maxBackoff}\right)$$
  - Default parameters: `initialBackoff = 5s`, `backoffMultiplier = 2.0`, `maxBackoff = 300s`, `maxRetries = 3`.
  - Next eligible retry timestamp: `next_retry_at = now + delaySeconds`.
- **Max Retries & Terminal Failure:**
  - When `retry_count + 1 >= max_retries`, the job transitions to `DEAD_LETTER` with detailed diagnostics (`Exceeded max retries (3): ...`).
- **Automated Retry Sweep:**
  - `TriageQueueWorker.sweepPendingJobs()` periodically queries `JobQueueService.getEligibleRetryJobs(...)` (`status = 'FAILED' AND next_retry_at <= now`).
  - Workers atomically claim eligible retries using `claimFailedJobForRetry`:
    ```sql
    UPDATE job_queue_backup j
    SET j.status = 'PROCESSING',
        j.locked_by = :workerId,
        j.lease_expires_at = :leaseExpiresAt,
        j.updated_at = :now
    WHERE j.job_id = :jobId
      AND j.status = 'FAILED'
      AND j.retry_count < j.max_retries
      AND (j.next_retry_at IS NULL OR j.next_retry_at <= :now)
    ```
    Exactly one concurrent worker wins the retry claim.

### 3.3 Ticket Triage Idempotency

- Database schema enforces `ticket_ai_triage.ticket_id BIGINT NOT NULL UNIQUE` (from `V1__initial_schema.sql`).
- In `TriageService.processTicketTriage(Long ticketId)`:
  - If a triage record already exists for the ticket (`triageRepository.findByTicketId(ticketId).isPresent()`), it logs and returns the existing record immediately.
  - If the ticket has already transitioned out of `NEW` (`ticket.getStatus() != TicketStatus.NEW`), processing aborts cleanly.
  - Retried or reclaimed jobs cannot duplicate classifications or overwrite completed triage records.

---

## 4. Database Migration Details

**File:** `backend/src/main/resources/db/migration/V4__queue_reliability_lease_and_retry.sql`

```sql
-- V4: Queue Reliability - Worker Lease Tracking and Exponential Backoff Retry Support
ALTER TABLE job_queue_backup
    ADD COLUMN locked_by VARCHAR(64) NULL AFTER status,
    ADD COLUMN lease_expires_at TIMESTAMP(6) NULL AFTER locked_by,
    ADD COLUMN retry_count INT NOT NULL DEFAULT 0 AFTER lease_expires_at,
    ADD COLUMN max_retries INT NOT NULL DEFAULT 3 AFTER retry_count,
    ADD COLUMN next_retry_at TIMESTAMP(6) NULL AFTER max_retries;

CREATE INDEX idx_job_lease_recovery ON job_queue_backup (queue_name, status, lease_expires_at, updated_at);
CREATE INDEX idx_job_retry ON job_queue_backup (queue_name, status, next_retry_at, retry_count);
```

### Backward Compatibility & Rollback Safety
- All newly added columns are either `NULL` or provide conservative defaults (`retry_count = 0`, `max_retries = 3`).
- Existing rows in `job_queue_backup` are immediately valid and compatible.
- Composite indexes support index-only scans for both the expired-lease recovery sweep and the eligible-retry sweep.

---

## 5. Test Execution & Verification

### 5.1 Targeted Integration Test Suite

Executed command:
```powershell
mvn test "-Dtest=QueueReliabilityIntegrationTest,AuditConcurrencyIntegrationTest" -f backend/pom.xml
```

**Results:** `14 tests run, 0 failures, 0 errors, 0 skipped` (`BUILD SUCCESS` in 21.238s).

| # | Test Class | Test Method | Covered Requirement | Result |
|---|---|---|---|---|
| 1 | `QueueReliabilityIntegrationTest` | `testHeartbeatRenewsActiveLease` | F-5A2-01: Heartbeat extends `leaseExpiresAt` during active processing | **PASS** |
| 2 | `QueueReliabilityIntegrationTest` | `testSecondWorkerCannotClaimJobWithValidLease` | F-5A2-01: Worker B cannot claim job while Worker A holds active lease | **PASS** |
| 3 | `QueueReliabilityIntegrationTest` | `testExpiredLeaseCanBeRecovered` | F-5A2-01: Worker B claims job after Worker A lease expiration | **PASS** |
| 4 | `QueueReliabilityIntegrationTest` | `testCrashedWorkerJobBecomesRecoverable` | F-5A2-01: Crashed worker job discovered by recovery sweep | **PASS** |
| 5 | `QueueReliabilityIntegrationTest` | `testJobExceedingRetryLimitEntersDeadLetter` | F-5A2-02: Retries exceeding `maxRetries` transition to `DEAD_LETTER` | **PASS** |
| 6 | `QueueReliabilityIntegrationTest` | `testPermanentFailureEntersDeadLetterImmediately` | F-5A2-02: Permanent failures transition to `DEAD_LETTER` without retry | **PASS** |
| 7 | `QueueReliabilityIntegrationTest` | `testExponentialBackoffDelaysRetries` | F-5A2-02: Exponential backoff calculation and cap verification | **PASS** |
| 8 | `QueueReliabilityIntegrationTest` | `testConcurrentWorkersCannotClaimSameRetry` | F-5A2-02: Concurrent workers race on retry claim; exactly one wins | **PASS** |
| 9 | `QueueReliabilityIntegrationTest` | `testRetriedJobDoesNotCreateDuplicateTriageResults` | Idempotency: Retries do not create duplicate `TicketAiTriage` records | **PASS** |
| 10 | `QueueReliabilityIntegrationTest` | `testSuccessfulJobIsNotRetried` | Completeness: `COMPLETED` jobs excluded from sweeps and claims | **PASS** |
| 11 | `QueueReliabilityIntegrationTest` | `testTwoConsumersAttemptingToProcessSameJob` | Concurrency: Two consumers racing on initial claim; one succeeds | **PASS** |
| 12 | `QueueReliabilityIntegrationTest` | `testRedisAndMysqlRecoveryClaimRace` | Concurrency: Race between Redis consumer and DB recovery sweep | **PASS** |
| 13 | `AuditConcurrencyIntegrationTest` | `testConcurrentAuditWritesAndHashChainIntegrity` | Regression: 50 concurrent threads writing audit logs; chain verified | **PASS** |
| 14 | `AuditConcurrencyIntegrationTest` | `testTransactionRollbackBehavior` | Regression: Rollback does not corrupt audit sequence or hash chain | **PASS** |

---

## 6. Configuration Reference

The following application properties govern queue reliability, lease durations, and retry policies:

| Property Key | Default Value | Description |
|---|---|---|
| `queue.worker.lease-duration` | `PT60S` (60s) | Duration of worker lease granted upon claiming a job |
| `queue.worker.heartbeat-interval` | `PT15S` (15s) | Interval between worker heartbeat lease renewal calls |
| `queue.worker.heartbeat-extension` | `PT60S` (60s) | Lease extension added on each successful heartbeat renewal |
| `queue.retry.max-attempts` | `3` | Maximum retry attempts before transitioning to `DEAD_LETTER` |
| `queue.retry.initial-backoff` | `PT5S` (5s) | Base delay for the first retry attempt |
| `queue.retry.max-backoff` | `PT300S` (300s) | Maximum exponential backoff ceiling delay |
| `queue.retry.backoff-multiplier` | `2.0` | Multiplier applied per retry attempt ($5s \to 10s \to 20s \dots$) |

---

## 7. Remaining Risks & Operational Notes

1. **Clock Synchronization:**
   Worker nodes and MySQL should maintain synchronized clocks (e.g. via NTP) to ensure `lease_expires_at` evaluations remain accurate within sub-second tolerances across multi-instance deployments.
2. **Dead-Letter Queue Alerting:**
   Jobs entering `DEAD_LETTER` status remain durably recorded in `job_queue_backup`. An administrative DLQ inspection API or alerting webhook can be connected in future operations to notify on-call personnel of permanent failures.
3. **No External Infrastructure Required:**
   The architecture preserves the existing Redis + MySQL dual-write topology without introducing external queue message brokers like Kafka or RabbitMQ.


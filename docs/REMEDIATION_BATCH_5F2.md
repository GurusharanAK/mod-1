# SupportHub — Batch 5F.2: Ticket Lifecycle and SLA Runtime Verification Report

**Batch:** 5F.2  
**Date:** 2026-11-05  
**Scope:** End-to-end verification of Ticket Lifecycle, AI Triage, External Assignment, SLA Deadlines, Escalation, State Machine, and Transition History.  
**Status:** Verification Complete — 100% Tests Passing (86/86 backend ticket/SLA/triage tests, 35/35 frontend tests, 5/5 Docker containers healthy).

---

## 1. Executive Summary

Batch 5F.2 performed a focused end-to-end runtime verification of the complete SupportHub ticket lifecycle, from submission through AI triage, assignment, SLA evaluation, work execution, resolution, and closure:
- **Ticket Submission:** Verified input validation, rejection of blank/malformed tickets (HTTP 400), unique ticket number generation (`DOS-YYYYMMDD-XXXX`), immutable requester snapshotting, owner access, and strict IDOR protection blocking unauthorized requesters (HTTP 403).
- **AI Triage & Classification:** Verified queue dispatch, AI classification engine, department and priority recommendations, confidence threshold evaluation ($\ge 0.75$ auto-applies to `TRIAGED`, $< 0.75$ routes to `MANUAL_TRIAGE`), human agent manual override with audit justification, and idempotent triage execution.
- **AI Provider Verification:** Confirmed that the application operates in **Deterministic Rule-Based Fallback Mode** (`LocalFallbackTriageClient` with model version `"dos-fallback-rules-v1.0"`) because `ANTHROPIC_API_KEY` is unconfigured. The fallback classifies clear technical keywords with high confidence ($\ge 0.75$) and sparse/ambiguous inputs with low confidence ($0.55$) to exercise manual triage queues.
- **SLA Calculation & Deadlines:** Verified 24x7 targets (P1: 15m response / 240m resolution) and business-hour calendar targets (P2: 60m / 480m, P3: 240m / 1440m, P4: 480m / 4320m) observing business hours (09:00 - 18:00 UTC) while skipping weekends and calendar holidays.
- **SLA Clock Pause & Resume:** Verified that moving to `PENDING_REQUESTER` pauses the SLA clock and records `sla_last_paused_at`. Resuming to `IN_PROGRESS` accumulates paused duration in `sla_paused_total_seconds` and shifts response and resolution deadlines forward.
- **SLA Status Sweep:** Verified that the periodic evaluation sweep flags tickets at risk ($\ge 75\%$ time consumed) and breaches (deadlines passed without response/resolution).
- **External Assignment & Escalation:** Verified inbound webhook callback idempotency, assignment history tracking, agent reassignment across teams, priority escalation with SLA risk flagging and target recalculation.
- **State Machine & Transition History:** Verified the strict 12-state transition matrix, mandatory resolution summaries and root cause categories upon resolution, mandatory reasons upon cancellation/rejection/duplicate, and chronological status transition history with requester IDOR defenses.
- **Defects Remediated:**
  1. `SlaCalculationService.applySlaToTicket()` was implemented but never invoked when priority was assigned during AI triage, manual override, confirmation, or escalation. Deadlines remained `null` across all tickets.
  2. First response tracking (`firstRespondedAt`) was never recorded when agents or resolvers began work on tickets.
  3. `SlaCalculationService.applySlaToTicket()` did not persist updated deadlines to MySQL.

---

## 2. Defects Identified and Remediated

### Defect 1: SLA Deadlines Unapplied on Ticket Triage, Override, Confirmation, and Escalation
- **Root Cause:** In `TriageService.java`, `processTicketTriage()`, `overrideTriage()`, and `confirmAiTriage()` set `ticket.setPriority(...)` and transitioned status to `TRIAGED`, but never invoked `slaCalculationService.applySlaToTicket(ticket)`. Similarly, in `AssignmentService.escalateTicket()`, priority was updated without recalculating SLA deadlines.
- **Impact:** All tickets in the system had `response_deadline = null` and `resolution_deadline = null`. Consequently:
  - Frontend detail views could not display target SLA deadlines.
  - The SLA evaluation sweep (`evaluateSlaStatuses()`) could not calculate elapsed time ratios or detect SLA risks ($\ge 75\%$) or breaches.
  - Pausing and resuming in `PENDING_REQUESTER` could not shift deadlines because deadlines did not exist.
- **Remediation:**
  1. Injected `SlaCalculationService` into `TriageService` and `AssignmentService`.
  2. In `TriageService`: invoked `slaCalculationService.applySlaToTicket(ticket)` immediately after priority assignment in autonomous triage, agent override, and agent confirmation.
  3. In `AssignmentService.escalateTicket`: invoked `slaCalculationService.applySlaToTicket(ticket)` when priority changes.
  4. In `SlaCalculationService.applySlaToTicket()`: added `ticketRepository.save(ticket)` to immediately persist calculated deadlines.

### Defect 2: Missing First Response Timestamp Tracking
- **Root Cause:** `SlaCalculationService.recordFirstResponse()` was never called by any service during ticket lifecycle transitions.
- **Impact:** Even after resolvers began work or resolved a ticket, `firstRespondedAt` remained `null`. As a result, the SLA sweep continued to evaluate the Response SLA against the ticket and would falsely flag an attended ticket as breached once the response deadline elapsed.
- **Remediation:**
  In `TicketStateMachineService.transitionTicket()`, added first response tracking: when transitioning to `IN_PROGRESS`, `PENDING_REQUESTER`, or `RESOLVED`, if `ticket.getFirstRespondedAt() == null`, set `ticket.setFirstRespondedAt(now)`.

---

## 3. Detailed Verification Results by Phase

### Phase 2: Ticket Creation
- **Valid Text Submission:** Requester submits title and description $\to$ HTTP 201 Created, assigned unique number `DOS-YYYYMMDD-XXXX`, status `NEW`, immutable requester snapshot populated.
- **Input Validation:** Blank or missing title/description returns HTTP 400 Bad Request with field validation error map (`$.fieldErrors.title`, `$.fieldErrors.description`).
- **Owner Visibility & IDOR Protection:** Submitting requester can query ticket via `/my` and `/{id}`. Different requester querying the same ticket receives HTTP 403 Forbidden (`ACCESS_DENIED`). Support staff (Agents, Resolvers, Admins) retain authorized operational visibility.
- **Queue Enqueueing:** `TicketService.submitTicket()` enqueues triage jobs dual-written to Redis (`queue:ticket:triage`) and MySQL backup (`job_queue_backup`).

### Phase 3: AI Triage & Classification
- **AI Provider Verification:**
  - Active Provider: **Local Fallback Engine** (`LocalFallbackTriageClient`).
  - Model Version: `"dos-fallback-rules-v1.0"`.
  - Reason: `ANTHROPIC_API_KEY` is not configured in the local deployment environment. The client safely fell back to deterministic rule-based classification per design.
- **Autonomous Application ($\ge 0.75$):** Tickets matching defined keyword domains (Infosec, DevOps, Platform, HR) produce confidence scores $\ge 0.75$, move to `TRIAGED`, assign department/priority, and apply SLA deadlines.
- **Manual Review Queue ($< 0.75$):** Sparse or ambiguous tickets produce confidence $0.55$, move to `MANUAL_TRIAGE`, and appear in `/api/v1/triage/manual-queue`.
- **Manual Override:** Support agents can override department and priority with mandatory audit justification (`overrideReason`), which is recorded in `ticket_ai_override` and updates SLA deadlines.
- **Idempotency:** Re-processing an already-triaged ticket returns the existing triage entity without duplicate processing or duplicate database entries.

### Phase 4: SLA Verification
- **Target Accuracies:**
  - P1: 15-minute response, 240-minute resolution (24x7 direct offset).
  - P2: 60-minute response, 480-minute resolution (business hours calendar).
  - P3: 240-minute response, 1440-minute resolution (business hours calendar).
  - P4: 480-minute response, 4320-minute resolution (business hours calendar).
- **Business Calendar Calculation:** Non-working hours (before 09:00, after 18:00 UTC), weekends (Saturday, Sunday), and registered calendar holidays are skipped when computing business deadlines.
- **First Response Tracking:** Transitions to `IN_PROGRESS` or `PENDING_REQUESTER` record `firstRespondedAt`.
- **Clock Pausing & Resuming:** Moving to `PENDING_REQUESTER` pauses the clock (`sla_last_paused_at`). Resuming to `IN_PROGRESS` computes elapsed pause time, adds it to `sla_paused_total_seconds`, and shifts `response_deadline` and `resolution_deadline` forward by the exact pause duration.
- **SLA Evaluation Sweep:** `SlaCalculationService.evaluateSlaStatuses()` correctly identifies and flags active tickets as `is_sla_at_risk` ($\ge 75\%$ elapsed) and `is_sla_breached` (deadline exceeded).

### Phase 5: Assignment & Escalation
- **Webhook Callback:** External dispatch callback assigns team and resolver user, transitions status to `ASSIGNED`, and writes `ticket_assignment_history`.
- **Webhook Idempotency:** Duplicate callbacks presenting identical idempotency keys are acknowledged safely without duplicate history entries.
- **Reassignment:** Support agents can reassign tickets to another team or resolver with a mandatory reason.
- **Priority Escalation:** Escalation updates priority, flags `is_sla_at_risk = true`, recalculates SLA deadlines for the tighter priority tier, and records audit history.
- **RBAC Enforcement:** Requesters attempting to call assignment or escalation endpoints receive HTTP 403 Forbidden.

### Phase 6: Lifecycle State Machine & Audit History
- **Full Lifecycle Verified:**
  $$\text{NEW} \xrightarrow{\text{Triage}} \text{TRIAGED} \xrightarrow{\text{Callback}} \text{ASSIGNED} \xrightarrow{\text{Work}} \text{IN\_PROGRESS} \xrightarrow{\text{Resolve}} \text{RESOLVED} \xrightarrow{\text{Confirm}} \text{CONFIRMED} \xrightarrow{\text{Close}} \text{CLOSED}$$
- **Resolution Validation:** Transition to `RESOLVED` enforces non-blank `resolutionSummary` and `rootCauseCategory`.
- **Closure Window:** Resolving sets a 14-day reopen eligibility window (`reopen_eligible_until`) and a 5-day auto-closure deadline (`auto_closure_deadline`).
- **Illegal Transitions Blocked:** Arbitrary status transitions (e.g., `NEW` $\to$ `RESOLVED`) are rejected with HTTP 400 `ILLEGAL_STATE_TRANSITION`.
- **Chronological History:** Endpoint `/api/v1/tickets/{id}/history` returns every transition with from-status, to-status, actor username, timestamps, and reason.
- **History IDOR Defense:** Requesters querying history for tickets they do not own are denied with HTTP 403 Forbidden.

---

## 4. Test Execution Summary

### 4.1 Backend Test Suites (`mvn test`)

| Test Suite Class | Tests Run | Result | Key Coverage |
|---|:---:|:---:|---|
| `TicketLifecycleAndSlaRuntimeVerificationTest` | 18 | **PASSED** | End-to-end lifecycle, triage, SLA pause/resume, sweep, escalation, IDOR, state machine |
| `AssignmentIntegrationTest` | 10 | **PASSED** | Dispatch, callback, idempotency, reassignment, escalation RBAC |
| `TicketSubmissionIntegrationTest` | 8 | **PASSED** | Multipart attachments, magic bytes validation, queue dual-write |
| `TicketTransitionIntegrationTest` | 11 | **PASSED** | Role-based transitions, resolution fields, reopen window, cancellation |
| `TicketStateMachineTest` | 16 | **PASSED** | Matrix rules, permitted transitions, illegal transitions |
| `ManualTriageIntegrationTest` | 4 | **PASSED** | Agent review queue, override, confirmation, requester 403 guard |
| `TriageServiceTest` | 4 | **PASSED** | Autonomous triage, confidence threshold, fallback rules |
| `SlaDeadlineCalculatorTest` | 10 | **PASSED** | 24x7 calculation, working day rollover, weekends, holidays |
| `TicketNumberGeneratorTest` | 1 | **PASSED** | Date format, sequence increment, zero padding, uniqueness |
| `TriageOutputValidatorTest` | 4 | **PASSED** | JSON parsing, department normalization, priority bounds |
| **Total Backend Verification** | **86** | **100% PASSED** | **86 passed, 0 failures, 0 errors, 0 skipped** (34.1s) |

### 4.2 Frontend Quality Gates

- **Vitest Test Suite (`npm test`):**
  - `api.test.ts`: 8 passed
  - `TicketAttachmentsView.test.tsx`: 8 passed
  - `TicketHistoryView.test.tsx`: 5 passed
  - `AuthContext.test.tsx`: 5 passed
  - `Login.test.tsx`: 5 passed
  - `AppRouting.test.tsx`: 4 passed
  - **Total: 35 passed across 6 test files, 0 failures, 0 errors**.
- **Linter (`oxlint`):** 0 errors across 23 files.
- **Production Build (`tsc -b && vite build`):** Built successfully in 737ms.

### 4.3 Docker Runtime Environment

All 5 containers running healthy under Docker Compose:
- `dos-backend`: Up (healthy)
- `dos-frontend`: Up (healthy)
- `dos-mysql`: Up (healthy)
- `dos-minio`: Up (healthy)
- `dos-redis`: Up (healthy)
- Live probe: `GET http://localhost/actuator/health` $\to$ HTTP 200 `{"status":"UP"}`.
- Live probe: `GET http://localhost/api/v1/tickets` $\to$ HTTP 401 `{"errorCode":"INVALID_TOKEN","message":"Authentication required"}`.

---

## 5. Modified Files Summary

| File Path | Change Type | Purpose |
|---|---|---|
| `backend/src/main/java/com/org/dos/support/triage/service/TriageService.java` | Modified | Injected `SlaCalculationService`; invokes `applySlaToTicket` on autonomous triage, agent override, and confirmation |
| `backend/src/main/java/com/org/dos/support/integration/assignment/service/AssignmentService.java` | Modified | Injected `SlaCalculationService`; recalculates SLA deadlines upon priority escalation |
| `backend/src/main/java/com/org/dos/support/ticket/statemachine/TicketStateMachineService.java` | Modified | Records `firstRespondedAt` on first transition to `IN_PROGRESS`, `PENDING_REQUESTER`, or `RESOLVED` |
| `backend/src/main/java/com/org/dos/support/sla/service/SlaCalculationService.java` | Modified | Persists ticket immediately upon applying calculated SLA deadlines |
| `backend/src/test/java/com/org/dos/support/ticket/TicketLifecycleAndSlaRuntimeVerificationTest.java` | **Created** | Comprehensive 18-scenario end-to-end integration test suite verifying Batch 5F.2 requirements |
| `docs/REMEDIATION_BATCH_5F2.md` | **Created** | Dedicated technical verification and audit report for Batch 5F.2 |
| `docs/REMEDIATION_BASELINE.md` | Modified | Appended Section 18 tracking Batch 5F.2 results |


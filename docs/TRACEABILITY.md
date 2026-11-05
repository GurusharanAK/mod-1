# Requirements Traceability Matrix — Module 01 (Support & Bug Raising)

> **Document Version**: 1.0  
> **Source Specification**: `Module_01_Support_Bug_Raising_SRS_v1.1.docx` / `v1.2`  
> **System**: Delivery Operations Suite (DOS)

---

## 1. Milestone 1 — Foundation & Authentication (Complete)

| Requirement ID | Summary & Scope | Implementing Class(es) | Database Table(s) | Endpoint / Interface | Test Suite |
|---|---|---|---|---|---|
| **FR-39** | JWT access token (15m expiry) + refresh token (7d) | `auth.security.JwtTokenProvider`, `auth.service.AuthService` | `refresh_tokens`, `users` | `POST /api/v1/auth/login`, `POST /api/v1/auth/refresh` | `JwtTokenProviderTest`, `AuthServiceTest` |
| **FR-40** | Refresh token rotation & Redis denylist revocation | `auth.service.AuthService`, `auth.security.RedisTokenDenylistService` | `refresh_tokens`, Redis Denylist | `POST /api/v1/auth/refresh`, `POST /api/v1/auth/logout` | `AuthServiceTest` |
| **FR-41** | Server-side RBAC for 4 roles on every API | `auth.security.SecurityConfig`, Spring Security `@PreAuthorize` | `roles`, `user_roles` | All `/api/v1/**` endpoints | `RbacSecurityIntegrationTest` |
| **FR-42** | Replaceable token provider interface & dev login | `auth.security.TokenProvider` (interface), `auth.api.DevLoginController` | `users`, `roles` | `POST /api/v1/auth/dev-login` | `AuthServiceTest`, `RbacSecurityIntegrationTest` |
| **NFR-17** | Token Security: immediate revocation, no secret leaks | `auth.security.RedisTokenDenylistService`, `auth.security.JwtAuthFilter` | Redis Denylist | `POST /api/v1/auth/logout` | `AuthServiceTest` |

---

## 2. Milestone 2 — Ticket Submission, S3 Attachments & Async Queuing (Complete)

| Requirement ID | Summary & Scope | Implementing Class(es) | Database Table(s) | Endpoint / Interface | Test Suite |
|---|---|---|---|---|---|
| **FR-01** | Create text ticket (title, desc up to 10k chars) | `ticket.service.TicketService` | `tickets` | `POST /api/v1/tickets` | `TicketSubmissionIntegrationTest` |
| **FR-02** | Attach up to 5 images (PNG/JPG/GIF/WEBP, 10MB) | `attachment.service.AttachmentService`, `FileContentValidator` | `ticket_attachments` | `POST /api/v1/tickets` | `FileContentValidatorTest`, `TicketSubmissionIntegrationTest` |
| **FR-03** | Auto-associate requester attributes (immutable) | `ticket.service.TicketService`, `auth.security.UserContext` | `tickets` | `POST /api/v1/tickets` | `TicketSubmissionIntegrationTest` |
| **FR-04** | Unique immutable ticket identifier (DOS-YYYYMMDD-XXXX) | `ticket.service.TicketNumberGenerator` | `tickets.ticket_number` | `POST /api/v1/tickets`, `GET /api/v1/tickets/number/{num}` | `TicketNumberGeneratorTest`, `TicketSubmissionIntegrationTest` |
| **FR-27** | Magic-byte inspection via Apache Tika & validation | `FileContentValidator`, `GlobalExceptionHandler` | N/A | `POST /api/v1/tickets` | `FileContentValidatorTest`, `TicketSubmissionIntegrationTest` |
| **FR-28** | Immediate submission acknowledgement (p95 < 2s) | `ticket.api.TicketController`, `TicketService` | `tickets`, `job_queue_backup` | `POST /api/v1/tickets` | `TicketSubmissionIntegrationTest` |
| **NFR-01** | Security: Encryption in transit & at rest, SHA-256 checksums | `LocalStorageService`, `AttachmentService` | `ticket_attachments` | `POST /api/v1/tickets`, `GET /api/v1/attachments/**` | `FileContentValidatorTest`, `TicketSubmissionIntegrationTest` |
| **NFR-04** | Performance: Submission ack p95 < 2s | `JobQueueService` (Redis queue & MySQL backup) | `job_queue_backup` | `POST /api/v1/tickets` | `TicketSubmissionIntegrationTest` |
| **NFR-14** | Concurrency: Optimistic locking on tickets | `@Version` on `Ticket` entity | `tickets.version` | `PUT /api/v1/tickets/**` | `TicketSubmissionIntegrationTest` |
| **NFR-16** | Queue Durability: Dual-write backup for Redis | `JobQueueService` | `job_queue_backup` | `queue:ticket:triage` | `TicketSubmissionIntegrationTest` |

---

## 3. Milestone 3 — AI Triage Engine, Prompt Safety & Manual Queue (Complete)

| Requirement ID | Summary & Scope | Implementing Class(es) | Database Table(s) | Endpoint / Interface | Test Suite |
|---|---|---|---|---|---|
| **FR-05** | Send text + metadata to AI triage (prompt safe) | `triage.safety.PromptSanitizer`, `triage.client.ClaudeTriageClient` | `ticket_ai_triage` | `queue:ticket:triage` | `PromptSanitizerTest` |
| **FR-06** | AI returns structured classification | `triage.safety.TriageOutputValidator`, `TriageClassificationResult` | `ticket_ai_triage` | Internal Service | `TriageOutputValidatorTest` |
| **FR-07** | AI recommends department from configured list | `triage.model.Department`, `DepartmentRepository`, `TriageService` | `departments`, `ticket_ai_triage` | `GET /api/v1/triage/departments` | `TriageOutputValidatorTest`, `TriageServiceTest` |
| **FR-08** | AI recommends priority from configured scale (P1..P4) | `ticket.model.TicketPriority`, `TriageOutputValidator`, `TriageService` | `ticket_ai_triage`, `tickets` | Internal Service | `TriageOutputValidatorTest`, `TriageServiceTest` |
| **FR-09** | Store AI classification, rationale, confidence | `triage.model.TicketAiTriage`, `TicketAiTriageRepository`, `TriageService` | `ticket_ai_triage` | `GET /api/v1/triage/{id}` | `TriageServiceTest`, `ManualTriageIntegrationTest` |
| **FR-10** | Support agent overrides AI results with mandatory reason | `triage.model.TicketAiOverride`, `TicketAiOverrideRepository`, `TriageService` | `ticket_ai_overrides`, `tickets` | `POST /api/v1/triage/{id}/override` | `TriageServiceTest`, `ManualTriageIntegrationTest` |
| **FR-29** | Apply AI recommendation if confidence >= threshold (0.75) | `triage.service.TriageService`, `triage.service.TriageQueueWorker` | `tickets`, `ticket_ai_triage` | Async Triage Worker | `TriageServiceTest` |
| **FR-31** | Manual triage review queue | `triage.api.ManualTriageController`, `TriageService` | `tickets` | `GET /api/v1/triage/manual-queue` | `TriageServiceTest`, `ManualTriageIntegrationTest` |

---

## 4. Milestone 4 — State Machine, SLA Engine & Redis Distributed Lock (Pending)

| Requirement ID | Summary & Scope | Implementing Class(es) | Database Table(s) | Endpoint / Interface | Test Suite |
|---|---|---|---|---|---|
| **FR-13** | Maintain current status & complete transition history | `ticket.statemachine.TicketStateMachineService` | `tickets`, `ticket_status_history` | `POST /api/v1/tickets/{id}/transitions` | `TicketStateMachineTest` |
| **FR-14** | Calculate deadlines (business hours & holidays) | `sla.calculator.SlaDeadlineCalculator` | `sla_policies`, `business_calendars`, `calendar_holidays` | `GET /api/v1/tickets/{id}` | `SlaCalculatorTest` |
| **FR-15** | SLA warning thresholds (50%, 75%, 90%) | `sla.scheduler.SlaEvaluationScheduler` | `tickets.is_sla_at_risk` | Background `@Scheduled` | `SlaWarningThresholdTest` |
| **FR-16** | Detect & record SLA breaches & escalations | `sla.scheduler.SlaEvaluationScheduler`, `AuditService` | `tickets.is_sla_breached`, `audit_log` | Background `@Scheduled` | `SlaBreachDetectionTest` |
| **FR-18** | Enforce RBAC & permitted status transitions | `ticket.statemachine.TicketStateMachineService` | `ticket_status_history` | `POST /api/v1/tickets/{id}/transitions` | `TransitionPermittedTest` |
| **FR-19** | Resolver records resolution details & root cause | `ticket.service.TicketService` | `tickets` | `POST /api/v1/tickets/{id}/transitions` | `TicketResolutionTest` |
| **FR-20** | Ticket closure upon confirmation or auto-close | `ticket.service.TicketClosureScheduler` | `tickets` | `POST /api/v1/tickets/{id}/transitions` | `TicketClosureTest` |
| **FR-32** | Reopen Resolved/Closed ticket (14-day window) | `ticket.statemachine.TicketStateMachineService` | `tickets` | `POST /api/v1/tickets/{id}/transitions` | `TicketReopenTest` |
| **FR-33** | Pending Requester status & SLA pause | `ticket.statemachine.TicketStateMachineService`, `SLASvc` | `tickets` | `POST /api/v1/tickets/{id}/transitions` | `SlaPauseResumeTest` |
| **FR-34** | Cancel ticket / mark Duplicate / Reject | `ticket.statemachine.TicketStateMachineService` | `tickets` | `POST /api/v1/tickets/{id}/transitions` | `TicketCancellationTest` |
| **NFR-15** | Distributed Lock: Redisson lock on SLA sweep | `DistributedLockService` (`dos:locks:sla-sweep`) | Redis | Scheduled Sla Sweep | `DistributedLockTest` |

---

## 5. Milestone 5 — External Integrations, Notifications & Search (Pending)

| Requirement ID | Summary & Scope | Implementing Class(es) | Database Table(s) | Endpoint / Interface | Test Suite |
|---|---|---|---|---|---|
| **FR-11** | Send classified ticket to Assignment System | `assignment.service.AssignmentService` | `tickets`, `ticket_assignment_history` | `queue:ticket:assignment` | `AssignmentClientTest` |
| **FR-12** | Store assigned owner, timestamp, history | `assignment.service.AssignmentService` | `ticket_assignment_history` | `POST /api/v1/integrations/assignment/callback` | `AssignmentCallbackTest` |
| **FR-17** | Reassignment & escalation handling | `assignment.service.EscalationService` | `ticket_assignment_history` | `POST /api/v1/assignments/{id}/reassign` | `EscalationTest` |
| **FR-21** | Retain complete ticket historical record | `ticket.service.TicketQueryService` | `tickets`, attachments, triage, history | `GET /api/v1/tickets/{id}` | `TicketFullRecordRetentionTest` |
| **FR-22** | Jira issue create, link, and status sync | `integration.jira.HttpJiraClient` | `integration_links`, `failed_integrations` | `POST /api/v1/integrations/jira/{id}/create` | `JiraIntegrationWireMockTest` |
| **FR-23** | Azure DevOps create, link, and status sync | `integration.ado.HttpAdoClient` | `integration_links`, `failed_integrations` | `POST /api/v1/integrations/ado/{id}/create` | `AdoIntegrationWireMockTest` |
| **FR-24** | Git association (Phase 2 stub) | `integration.git.GitIntegrationClient` | `integration_links` | Stub Interface | `GitStubTest` |
| **FR-25** | Multi-channel notifications | `notification.service.NotificationService` | `system_configurations` | Internal Event Bus | `NotificationDispatchTest` |
| **FR-30** | Duplicate detection (Phase 2 stub) | `ticket.service.DuplicateDetectionStub` | N/A | Stub Interface | `DuplicateStubTest` |
| **FR-35** | Search & filter tickets (multi-attribute) | `ticket.service.TicketQueryService` | `tickets` | `GET /api/v1/tickets` | `TicketSearchFilterTest` |
| **FR-36** | Requester portal (own tickets, public notes) | `ticket.service.TicketQueryService` | `tickets`, `ticket_comments` | `GET /api/v1/tickets/{id}` | `RequesterSecurityFilterTest` |
| **FR-37** | Operational reporting (Phase 2 stub) | `admin.service.ReportingStub` | N/A | Stub Interface | `ReportingStubTest` |
| **NFR-07** | Reliability: Exponential retry (max 5) | `integration.retry.ExponentialBackoffHandler` | `failed_integrations` | Background Worker | `IntegrationRetryTest` |

---

## 6. Milestone 6 — Tamper-Evident Audit Trail & Dynamic Admin Configuration (Pending)

| Requirement ID | Summary & Scope | Implementing Class(es) | Database Table(s) | Endpoint / Interface | Test Suite |
|---|---|---|---|---|---|
| **FR-26** / **NFR-06** | Append-only tamper-evident audit log with SHA-256 hash chaining | `audit.service.AuditService`, `AuditHashChainService` | `audit_log` | `GET /api/v1/admin/audit-logs`, `/verify` | `AuditHashChainTest` |
| **FR-38** | Admin configuration without code releases | `admin.service.AdminConfigService` | `system_configurations`, `sla_policies` | `GET/PUT /api/v1/admin/**` | `AdminConfigTest` |
| **NFR-11** | Data Retention: Configurable archival rules | `admin.service.DataRetentionTask` | `system_configurations` | Scheduled Task | `DataRetentionTest` |

---

## 7. Milestone 7 — Frontend Application, Role Portals & Demo Script (Pending)

| Requirement ID | Summary & Scope | Implementing Component(s) | Test Suite |
|---|---|---|---|
| **NFR-10** | Usability & Accessibility (WCAG 2.1 AA) | Accessible React UI, keyboard navigation, ARIA attributes | `A11yLighthouseTest` |
| **NFR-12** | Browser Compatibility & Responsive Layout | React 18, Tailwind/Vanilla CSS, Mobile + Desktop views | End-to-end Browser Walkthrough |

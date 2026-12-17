# REST API & Webhook Reference — Module 01 (Support & Bug Raising)

> **Base Path**: `/api/v1`  
> **OpenAPI / Swagger UI (non-`prod` only)**: `/swagger-ui.html` · `/v3/api-docs`

---

## 1. Cross-Cutting Protocol Conventions

### 1.1 Authentication, Cookies & CSRF Protection
1. **Access Token (`Authorization` Header):**
   - Protected endpoints require `Authorization: Bearer <accessToken>`.
   - Access tokens are `HS256`-signed JWTs (`expiresIn = 900` seconds / 15 minutes) carrying `kid` header and claims `jti`, `sub`, `userId`, `employeeId`, `fullName`, `email`, `department`, `roles`, `iat`, `exp`.
   - Every request passes a 4-stage check in `JwtAuthFilter`: signature/expiry -> Redis/local `jti` denylist -> Redis/local user revocation watermark -> live database `isActive && !isLocked` and `users.token_revoked_before` watermark.
2. **Refresh Token & CSRF Cookies (`Set-Cookie`):**
   - `POST /api/v1/auth/login`, `/refresh`, and `/dev-login` issue two cookies:
     - `refreshToken=<opaque-base64url>; Path=/api/v1/auth; Max-Age=604800; HttpOnly; SameSite=Strict[; Secure]` (single-use rotated on `/refresh`; reuse triggers session-wide revocation `REFRESH_TOKEN_REUSED`).
     - `XSRF-TOKEN=<uuid>; Path=/; Max-Age=604800; SameSite=Strict[; Secure]` (readable by the SPA).
   - `CsrfOriginValidationFilter` validates `Origin`/`Referer` against `dos.cors.allowed-origins` on state-changing requests (`POST`, `PUT`, `PATCH`, `DELETE`, excluding `/login`, `/dev-login`, and external webhooks) and requires cookie-bearing requests to echo `X-XSRF-TOKEN: <XSRF-TOKEN>` (or trusted `Origin` + `X-Requested-With` when only `refreshToken` is present). Pure stateless `Bearer` requests without cookies pass directly.
3. **Authentication Rate Limiting (`LoginRateLimitFilter`):**
   - Sliding 60-second window on `POST /api/v1/auth/login` and `POST /api/v1/auth/refresh`: **10 requests/min per IP** and **5 requests/min per username** (`/login`). Exceeding either returns `429 Too Many Requests` with `Retry-After: 60`.

### 1.2 Optimistic Concurrency (`ETag` & `If-Match`)
- `GET /api/v1/tickets/{id}`, `GET /api/v1/tickets/number/{ticketNumber}`, `POST /api/v1/tickets/{id}/transitions`, and `POST /api/v1/tickets/{ticketId}/accept` return `ETag: "<version>"` alongside `version` in `TicketResponse`.
- Clients pass `If-Match: "<version>"` (and/or `expectedVersion` in the JSON body) when accepting ownership or transitioning status. Any stale version or header/body mismatch returns `409 Conflict` (`errorCode: "CONCURRENT_MODIFICATION"`).

### 1.3 Standard Error Envelope (`ErrorResponse`)
All business, validation, security, and concurrency errors return a structured JSON envelope (`@JsonInclude(NON_NULL)`):

```json
{
  "timestamp": "2026-11-25T15:50:07.123Z",
  "status": 400,
  "error": "Bad Request",
  "errorCode": "VALIDATION_FAILED",
  "message": "Field validation failed. Please correct the highlighted errors.",
  "path": "/api/v1/tickets",
  "fieldErrors": {
    "title": "Title is required"
  }
}
```

| HTTP Status | `errorCode` Values | Typical Trigger |
|---|---|---|
| `400 Bad Request` | `VALIDATION_FAILED`, `ILLEGAL_STATE_TRANSITION`, `ATTACHMENT_LIMIT_EXCEEDED`, `INVALID_FILE_TYPE`, `MALWARE_DETECTED`, `JIRA_CREDENTIALS_INVALID` | Bean validation errors (`fieldErrors`), invalid JSON/If-Match, disallowed transition, >5 files / >10 MB, invalid magic bytes, EICAR/ClamAV hit, or invalid Jira credentials on `/myself` verification. |
| `401 Unauthorized` | `INVALID_CREDENTIALS`, `INVALID_TOKEN`, `TOKEN_REVOKED`, `REFRESH_TOKEN_EXPIRED`, `REFRESH_TOKEN_REUSED`, `INVALID_SIGNATURE`, `WEBHOOK_REPLAY_DETECTED` | Bad credentials, expired/revoked JWT or refresh token, refresh token reuse, invalid webhook HMAC or stale timestamp. |
| `403 Forbidden` | `ACCESS_DENIED`, `ACCOUNT_LOCKED` | RBAC role denial, requester IDOR violation, cross-department resolver accept, CSRF failure, or 5-strike account lockout. |
| `404 Not Found` | `TICKET_NOT_FOUND`, `ATTACHMENT_NOT_FOUND`, `DEPARTMENT_NOT_FOUND`, `USER_NOT_FOUND`, `RESOURCE_NOT_FOUND` | Unknown entity ID, business key, or unmapped path. |
| `409 Conflict` | `CONCURRENT_MODIFICATION`, `DATA_CONFLICT` | Stale `If-Match`/`expectedVersion`, ticket already accepted by another resolver, or unique constraint violation. |
| `412 Precondition Failed` | `JIRA_ACCOUNT_NOT_LINKED` | Resolver attempts to create/link a Jira issue (or accept a ticket when `jira.require-link-for-accept=true`) without a linked Jira account. |
| `429 Too Many Requests` | `RATE_LIMIT_EXCEEDED` | Sliding-window auth rate limit exceeded (`Retry-After: 60`). |
| `502 Bad Gateway` | `INTEGRATION_UNAVAILABLE` | Downstream Jira / Azure DevOps / Assignment HTTP failure. |
| `503 Service Unavailable` | `AI_TRIAGE_FAILED`, `MALWARE_SCAN_FAILED` | Missing AI triage record on `/confirm`, unrecoverable AI client error, or malware scanner unavailable (fail-closed rejection). |
| `500 Internal Server Error` | `INTERNAL_SERVER_ERROR` | Unhandled server or storage exception. |

---

## 2. Endpoint Reference by Controller (All 19 `@RestController`s — 80 Endpoints)

Role abbreviations in tables below: `REQ` = `ROLE_REQUESTER`, `AGT` = `ROLE_SUPPORT_AGENT`, `RES` = `ROLE_RESOLVER`, `ADM` = `ROLE_ADMINISTRATOR`, `ALL_AUTH` = any authenticated role (`REQ`, `AGT`, `RES`, `ADM`).

### 2.1 `AuthController` (`/api/v1/auth`)
| Method | Path | Access | Request Body / Params | Response |
|---|---|---|---|---|
| `POST` | `/api/v1/auth/login` | Public (Rate-limited) | `LoginRequest { username, password }` | `200 OK` `TokenResponse { accessToken, tokenType, expiresIn, user }` + `Set-Cookie: refreshToken, XSRF-TOKEN` |
| `POST` | `/api/v1/auth/refresh` | Public (Cookie + CSRF + Rate-limited) | `Cookie: refreshToken` | `200 OK` `TokenResponse` + rotated `Set-Cookie` headers |
| `POST` | `/api/v1/auth/logout` | Public (CSRF if cookies) | Optional `Authorization: Bearer`, `Cookie: refreshToken` | `204 No Content` (revokes JTI & refresh token; clears cookies) |
| `POST` | `/api/v1/auth/change-password` | Authenticated | `ChangePasswordRequest { currentPassword, newPassword }` | `204 No Content` (revokes all user sessions & clears cookies) |
| `GET` | `/api/v1/auth/me` | Authenticated | — | `200 OK` `UserProfileResponse { id, username, employeeId, fullName, email, department, location, managerName, contactPhone, roles }` |

### 2.2 `DevLoginController` (`/api/v1/auth` — `@Profile("dev")` & `dos.auth.dev-login-enabled=true` only)
| Method | Path | Access | Request Body | Response |
|---|---|---|---|---|
| `POST` | `/api/v1/auth/dev-login` | Public (`dev` only) | `DevLoginRequest { role }` (`REQUESTER`, `AGENT`, `RESOLVER`, `ADMIN`) | `200 OK` `TokenResponse` + `Set-Cookie: refreshToken, XSRF-TOKEN` |

### 2.3 `TicketController` (`/api/v1/tickets`)
| Method | Path | Required Roles | Request Body / Query Params | Response |
|---|---|---|---|---|
| `POST` | `/api/v1/tickets` (`multipart/form-data`) | `ALL_AUTH` | `@RequestPart("ticket") TicketSubmitRequest { title, description, submissionType?, category?, affectedService? }`, `@RequestPart(value="files", required=false) MultipartFile[]` | `201 Created` `TicketResponse` |
| `POST` | `/api/v1/tickets` (`application/json`) | `ALL_AUTH` | `TicketSubmitRequest` | `201 Created` `TicketResponse` |
| `GET` | `/api/v1/tickets/{id}` | `ALL_AUTH` (`REQ` own only) | Path `id: Long` | `200 OK` `TicketResponse` + `ETag` |
| `GET` | `/api/v1/tickets/number/{ticketNumber}` | `ALL_AUTH` (`REQ` own only) | Path `ticketNumber: String` (`DOS-YYYYMMDD-XXXX`) | `200 OK` `TicketResponse` + `ETag` |
| `GET` | `/api/v1/tickets/my` | `ALL_AUTH` (scoped to caller) | Query: `ticketNumber?`, `status?` (`List<TicketStatus>`), `departmentId?`, `priority?`, `slaState?` (`BREACHED`/`AT_RISK`/`ON_TRACK`), `createdFrom?` (ISO `Instant`), `createdTo?` (ISO `Instant`), `keyword?`, `page`, `size`, `sort` | `200 OK` `Page<TicketResponse>` |
| `GET` | `/api/v1/tickets` | `AGT`, `RES`, `ADM` | Query: all `/my` params + `requesterId?`, `assigneeId?` | `200 OK` `Page<TicketResponse>` |

### 2.4 `TicketTransitionController` (`/api/v1/tickets`)
| Method | Path | Required Roles | Headers / Request Body | Response |
|---|---|---|---|---|
| `POST` | `/api/v1/tickets/{id}/transitions` | `ALL_AUTH` (subject to RBAC & state matrix) | Header `If-Match?`; `StatusTransitionRequest { targetStatus, reason?, resolutionSummary?, rootCauseCategory?, duplicateOfTicketNumber?, expectedVersion? }` | `200 OK` `TicketResponse` + `ETag` |
| `GET` | `/api/v1/tickets/{id}/history` | `ALL_AUTH` (`REQ` own only) | Path `id: Long` | `200 OK` `List<TicketStatusHistoryResponse>` |

### 2.5 `TicketCommentController` (`/api/v1/tickets/{ticketId}/comments`)
| Method | Path | Required Roles | Request Body | Response |
|---|---|---|---|---|
| `GET` | `/api/v1/tickets/{ticketId}/comments` | `ALL_AUTH` (`REQ` own only; `isInternal=true` hidden from `REQ`) | Path `ticketId: Long` | `200 OK` `List<TicketCommentResponse>` |
| `POST` | `/api/v1/tickets/{ticketId}/comments` | `ALL_AUTH` (`REQ` own only & `isInternal` must be `false`) | `TicketCommentRequest { commentText, isInternal }` | `201 Created` `TicketCommentResponse` |

### 2.6 `AttachmentController`
| Method | Path | Required Roles | Params / Parts | Response |
|---|---|---|---|---|
| `POST` | `/api/v1/tickets/{id}/attachments` | `ALL_AUTH` (`REQ` own only) | Multipart `files: MultipartFile[]` | `201 Created` `List<AttachmentResponse>` |
| `GET` | `/api/v1/attachments/{id}/presigned-url` | `ALL_AUTH` (`REQ` own only; `CLEAN` scan required) | Path `id: Long` | `200 OK` `{ url, expiresInSeconds }` |
| `GET` | `/api/v1/attachments/{id}/download` | `ALL_AUTH` (`REQ` own only; `CLEAN` scan required) | Path `id: Long` | `200 OK` `InputStreamResource` (`Content-Disposition: inline`) |
| `GET` | `/api/v1/attachments/file` | `ALL_AUTH` (`REQ` own only; `CLEAN` scan required) | Query `key: String` | `200 OK` `InputStreamResource` |
| `GET` | `/api/v1/attachments/download` | `ALL_AUTH` (`REQ` own only; `CLEAN` scan required) | Query `key: String` | `200 OK` `InputStreamResource` |

### 2.7 `ManualTriageController` (`/api/v1/triage`)
| Method | Path | Required Roles | Request Body / Params | Response |
|---|---|---|---|---|
| `GET` | `/api/v1/triage/manual-queue` | `AGT`, `ADM` | `Pageable` (`page`, `size=20`) | `200 OK` `Page<TicketResponse>` |
| `GET` | `/api/v1/triage/{id}` | `AGT`, `RES`, `ADM` | Path `id: Long` (`ticketId`) | `200 OK` `TriageDetailsResponse` |
| `POST` | `/api/v1/triage/{id}/override` | `AGT`, `ADM` | `ManualTriageOverrideRequest { departmentId, priority, category?, affectedService?, overrideReason, submissionType? }` (`TicketType`) | `200 OK` `TicketResponse` |
| `POST` | `/api/v1/triage/{id}/confirm` | `AGT`, `ADM` | Path `id: Long` (`ticketId`) | `200 OK` `TicketResponse` |
| `GET` | `/api/v1/triage/departments` | `AGT`, `RES`, `ADM` | — | `200 OK` `List<DepartmentResponse { id, code, name, description, isActive, jiraProjectKey }>` |

### 2.8 `AssignmentController`
| Method | Path | Required Roles | Headers / Request Body / Params | Response |
|---|---|---|---|---|
| `POST` | `/api/v1/tickets/{ticketId}/accept` | `RES` (same dept / unassigned), `ADM` (any dept) | Header `If-Match?`; optional `AcceptTicketRequest { expectedVersion?, reason? }` (checks `jira.require-link-for-accept`; triggers non-blocking post-commit `JiraService.notifyOwnershipAccepted`) | `200 OK` `TicketResponse` + `ETag` |
| `POST` | `/api/v1/assignments/{ticketId}/reassign` | `AGT`, `RES`, `ADM` | Header `If-Match?`; `ReassignTicketRequest { targetDepartmentId?, assignedTeam?, targetUsername?, reason }` | `200 OK` `{ status: "REASSIGNED", ticketId }` |
| `POST` | `/api/v1/assignments/{ticketId}/escalate` | `AGT`, `RES`, `ADM` | Header `If-Match?`; `EscalateTicketRequest { newPriority?, escalationReason }` | `200 OK` `{ status: "ESCALATED", ticketId }` |
| `GET` | `/api/v1/assignments/assignees` | `AGT`, `RES`, `ADM` | Query: `departmentId?: Long` | `200 OK` `List<AssigneeOptionResponse>` |
| `GET` | `/api/v1/assignments/{ticketId}/history` | `AGT`, `RES`, `ADM` | Path `ticketId: Long` | `200 OK` `List<AssignmentHistoryResponse>` |

### 2.9 `AssignmentWebhookController` (`/api/v1/integrations/assignment`)
| Method | Path | Security | Headers & Payload | Response |
|---|---|---|---|---|
| `POST` | `/api/v1/integrations/assignment/callback` | HMAC-SHA256 + Replay Window + Idempotency | Headers: `X-Signature` (or `X-Hub-Signature-256` / `X-Assignment-Signature` = `HMAC_SHA256(secret, timestamp + "." + rawBody)`), `X-Timestamp` (or `X-Signature-Timestamp`), `Idempotency-Key` (or `X-Idempotency-Key`); Body: `AssignmentCallbackRequest { ticketNumber, assignedTeam, assignedUsername?, assignmentNotes?, assignedAt? }` | `200 OK` `{ status: "ACKNOWLEDGED", ticketNumber }` |

### 2.10 `JiraIntegrationController`, `UserJiraConnectionController` & `JiraWebhookController` (`/api/v1/integrations/jira`)
| Method | Path | Access / Security | Request Body / Headers | Response |
|---|---|---|---|---|
| `GET` | `/api/v1/integrations/jira/connection/me` | `ALL_AUTH` (`isAuthenticated()`) | — | `200 OK` `JiraConnectionStatusResponse { connected, jiraSiteUrl, jiraEmail, jiraAccountId, connectedAt }` |
| `PUT` | `/api/v1/integrations/jira/connection/me` | `ALL_AUTH` (`isAuthenticated()`) | `ConnectJiraAccountRequest { jiraSiteUrl?, jiraEmail, apiToken }` (verifies `/rest/api/2/myself` outside TX, encrypts token via AES-256-GCM; `400 JIRA_CREDENTIALS_INVALID` on invalid creds) | `200 OK` `JiraConnectionStatusResponse` |
| `DELETE` | `/api/v1/integrations/jira/connection/me` | `ALL_AUTH` (`isAuthenticated()`) | — | `204 No Content` |
| `POST` | `/api/v1/integrations/jira/{ticketId}/create` | `AGT`, `RES`, `ADM` | `CreateJiraIssueRequest { projectKey, issueType, summary }` (`RES` requires linked Jira account or `412 JIRA_ACCOUNT_NOT_LINKED`) | `200 OK` `JiraIssueResponse { externalId, externalKey, externalUrl, status }` |
| `POST` | `/api/v1/integrations/jira/{ticketId}/link` | `AGT`, `RES`, `ADM` | `LinkJiraIssueRequest { externalKey, externalUrl? }` (`RES` requires linked Jira account or `412 JIRA_ACCOUNT_NOT_LINKED`) | `200 OK` `JiraIssueResponse` |
| `POST` | `/api/v1/integrations/jira/{ticketId}/sync` | `AGT`, `RES`, `ADM` | Path `ticketId: Long` | `204 No Content` |
| `POST` | `/api/v1/integrations/jira/webhook` | Shared Secret / HMAC (`X-Webhook-Secret`, `X-Hub-Signature-256`, or `X-Hub-Signature`) | Optional `Idempotency-Key` (deterministic SHA-256 fallback key stored in `processed_webhook_events`); JSON body supporting native Jira Cloud nested payloads (`issue.key`, `issue.fields.status.name`, `changelog.items[field=="status"].toString`, `issue.fields.updated`) and flat payloads (`issueKey`, `status`, `timestamp`/`updatedAt`); returns `400 VALIDATION_FAILED` if key or status is missing | `200 OK` `{ status: "processed", applied: true\|false, ticketNumber }` \| `{ status: "duplicate_ignored" }` (`404 RESOURCE_NOT_FOUND` if unlinked) |

**Automated Post-Commit Jira Routing & Ownership Flow:**
- `TriageService` (auto-triage and `overrideTriage`) schedules `JiraService.notifyDepartmentOnTicketRouted(ticketId)` via `TransactionSynchronization.afterCommit()` when `jira.auto-notify-on-department-route=true`: using the **shared service account** (`JIRA_USERNAME` + `JIRA_AUTH_TOKEN`), it auto-creates a Jira issue if no `JIRA` link exists yet (targeting `department.jiraProjectKey` or fallback `jira.default-project-key`, auditing `JIRA_ISSUE_AUTO_CREATED`) and posts a `[~accountid:...]` mention comment for all linked `ROLE_RESOLVER` members in the assigned department.
- `AssignmentService.acceptTicket` schedules non-blocking post-commit `JiraService.notifyOwnershipAccepted(ticketId, actorId)` to comment with the accepting resolver's `[~accountid:...]` mention on an existing linked Jira issue.
- Outbound failures never roll back ticket transitions or triage; failures are logged and queued in `failed_integrations` for exponential retry.

### 2.11 `AdoIntegrationController` & `AdoWebhookController` (`/api/v1/integrations/ado`)
| Method | Path | Access / Security | Request Body / Headers | Response |
|---|---|---|---|---|
| `POST` | `/api/v1/integrations/ado/{ticketId}/create` | `AGT`, `RES`, `ADM` | `CreateAdoWorkItemRequest { project, workItemType, title }` | `200 OK` `AdoWorkItemResponse { externalId, externalKey, externalUrl, state }` |
| `POST` | `/api/v1/integrations/ado/{ticketId}/link` | `AGT`, `RES`, `ADM` | `LinkAdoWorkItemRequest { externalKey, externalUrl? }` (normalizes optional `#` or `ADO-` prefix; validates numeric Work Item ID `^\d+$`, returning `400 VALIDATION_FAILED` otherwise; stores numeric `externalId` while preserving `ADO-` prefix in `externalKey` if provided) | `200 OK` `AdoWorkItemResponse` |
| `POST` | `/api/v1/integrations/ado/{ticketId}/sync` | `AGT`, `RES`, `ADM` | Path `ticketId: Long` | `204 No Content` |
| `POST` | `/api/v1/integrations/ado/webhook` | Shared Secret / HMAC (`X-Webhook-Secret` or `X-Hub-Signature-256`) | Optional `Idempotency-Key`; Azure DevOps JSON (`workItemId` / `externalKey` / `resource.id` / `resource.workItemId`, `status` / `state` / `resource.fields['System.State']`, optional `updatedAt` / `resource.revisedDate`) | `200 OK` `{ status: "processed", applied: true\|false, ticketNumber }` \| `{ status: "duplicate_ignored" }` (`404 RESOURCE_NOT_FOUND` if unlinked) |

### 2.12 `FailedIntegrationController` (`/api/v1/integrations/failed`)
| Method | Path | Required Roles | Params | Response |
|---|---|---|---|---|
| `GET` | `/api/v1/integrations/failed` | `ADM` | Query `systemType?`, `Pageable` (`size=20`) | `200 OK` `Page<FailedIntegrationResponse>` |
| `POST` | `/api/v1/integrations/failed/{id}/retry` | `ADM` | Path `id: Long` | `200 OK` `FailedIntegrationResponse` |

### 2.13 `AdminConfigController` (`/api/v1/admin` — All 25 Endpoints Require `ADM`)
| Method | Path | Request Body / Params | Response |
|---|---|---|---|
| `GET` | `/api/v1/admin/configs` | — | `200 OK` `List<SystemConfigResponse>` |
| `PUT` | `/api/v1/admin/configs/{key}` | `UpdateConfigRequest { configValue, reason }` | `200 OK` `SystemConfigResponse` |
| `GET` | `/api/v1/admin/departments` | — | `200 OK` `List<DepartmentResponse { id, code, name, description, isActive, jiraProjectKey }>` |
| `POST` | `/api/v1/admin/departments` | `CreateDepartmentRequest { code, name, description? }` | `201 Created` `DepartmentResponse` |
| `PUT` | `/api/v1/admin/departments/{id}` | `UpdateDepartmentRequest { name?, description?, isActive? }` | `200 OK` `DepartmentResponse` |
| `GET` | `/api/v1/admin/routing-rules` | — | `200 OK` `List<RoutingRuleResponse>` |
| `POST` | `/api/v1/admin/routing-rules` | `RoutingRuleRequest { ruleName, categoryPattern, keywordPattern?, targetDepartmentId, priorityOrder?, active? }` | `201 Created` `RoutingRuleResponse` |
| `PUT` | `/api/v1/admin/routing-rules/{id}` | `RoutingRuleRequest` | `200 OK` `RoutingRuleResponse` |
| `DELETE` | `/api/v1/admin/routing-rules/{id}` | Path `id: Long` | `204 No Content` |
| `GET` | `/api/v1/admin/sla-policies` | — | `200 OK` `List<SlaPolicyResponse>` |
| `POST` | `/api/v1/admin/sla-policies` | `CreateSlaPolicyRequest { policyName, description?, calendarId, isDefault?, isActive?, departmentId?, submissionType?, priorityOrder? }` | `201 Created` `SlaPolicyResponse` |
| `PUT` | `/api/v1/admin/sla-policies/{id}` | `UpdateSlaPolicyRequest { policyName, description?, calendarId?, isDefault?, isActive? }` | `200 OK` `SlaPolicyResponse` |
| `PUT` | `/api/v1/admin/sla-policies/{id}/targets` | `List<SlaPolicyTargetRequest { priority, responseTargetMinutes, resolutionTargetMinutes, warningThresholdPcts?, is24x7? }>` | `200 OK` `List<SlaPolicyTargetResponse>` |
| `GET` | `/api/v1/admin/calendars` | — | `200 OK` `List<BusinessCalendarResponse>` |
| `POST` | `/api/v1/admin/calendars` | `BusinessCalendarRequest { calendarName, timezone, workStartTime, workEndTime, workDays, isDefault? }` | `201 Created` `BusinessCalendarResponse` |
| `PUT` | `/api/v1/admin/calendars/{id}` | `BusinessCalendarRequest` | `200 OK` `BusinessCalendarResponse` |
| `GET` | `/api/v1/admin/calendars/{calendarId}/holidays` | Path `calendarId: Long` | `200 OK` `List<HolidayResponse>` |
| `POST` | `/api/v1/admin/calendars/holidays` | `CreateHolidayRequest { calendarId, holidayDate, holidayName }` | `201 Created` `HolidayResponse` |
| `DELETE` | `/api/v1/admin/calendars/holidays/{id}` | Path `id: Long` | `204 No Content` |
| `GET` | `/api/v1/admin/notification-rules` | — | `200 OK` `List<NotificationRuleResponse>` |
| `POST` | `/api/v1/admin/notification-rules` | `NotificationRuleRequest { ruleName, eventType, channel, recipientSpec, active? }` | `201 Created` `NotificationRuleResponse` |
| `PUT` | `/api/v1/admin/notification-rules/{id}` | `NotificationRuleRequest` | `200 OK` `NotificationRuleResponse` |
| `DELETE` | `/api/v1/admin/notification-rules/{id}` | Path `id: Long` | `204 No Content` |
| `GET` | `/api/v1/admin/queue/dead-letter` | `Pageable` (`size=20`) | `200 OK` `Page<DeadLetterJobResponse>` |
| `POST` | `/api/v1/admin/queue/dead-letter/{jobId}/replay` | Path `jobId: String` | `200 OK` `DeadLetterJobResponse` |

### 2.14 `AdminUserController` (`/api/v1/admin/users`)
| Method | Path | Required Roles | Request Body / Params | Response |
|---|---|---|---|---|
| `GET` | `/api/v1/admin/users` | `ADM` | Query: `keyword?` | `200 OK` `List<AdminMemberResponse { id, username, fullName, email, employeeId, department, roles, active, locked, createdAt, jiraConnected, jiraEmail }>` |
| `POST` | `/api/v1/admin/users` | `ADM` | `CreateMemberRequest { name, email, roles, department? }` | `201 Created` `CreateMemberResponse { member: AdminMemberResponse, temporaryPassword }` (`409 DATA_CONFLICT` on duplicate email) |
| `PUT` | `/api/v1/admin/users/{userId}/roles` | `ADM` | Path `userId: Long`; `UpdateMemberRolesRequest { roles }` | `200 OK` `AdminMemberResponse` (enforces self-lockout guard + immediately revokes user's active sessions) |
| `POST` | `/api/v1/admin/users/{userId}/revoke-tokens` | `ADM` | Path `userId: Long` | `204 No Content` (revokes all refresh tokens & advances user watermark in DB + Redis) |

### 2.15 `AuditLogController` (`/api/v1/admin/audit-logs`)
| Method | Path | Required Roles | Query Params | Response |
|---|---|---|---|---|
| `GET` | `/api/v1/admin/audit-logs` | `ADM` | `entityType?`, `entityId?`, `Pageable` (`size=50`) | `200 OK` `Page<AuditLogResponse { id, entityType, entityId, action, actorId, actorType, actorRole, details, previousHash, currentHash, createdAt }>` |
| `POST` | `/api/v1/admin/audit-logs/verify` | `ADM` | — | `200 OK` `AuditVerificationResponse { isChainValid, verifiedEntries, brokenAtId, message }` |

### 2.16 `AdminSlaDocumentController` (`/api/v1/admin/sla-policy-documents`)
| Method | Path | Required Roles | Request Body / Params | Response |
|---|---|---|---|---|
| `POST` | `/api/v1/admin/sla-policy-documents` | `ADM` | `multipart/form-data` `file: MultipartFile` (`.pdf`, `.docx`, `.txt`, `.md`) | `201 Created` `SlaPolicyDocumentResponse { id, versionNumber, fileName, contentType, fileSizeBytes, active, uploadedBy, uploadedAt, extractedCharCount, extractedTextPreview }` |
| `GET` | `/api/v1/admin/sla-policy-documents` | `ADM` | — | `200 OK` `List<SlaPolicyDocumentResponse>` |
| `PUT` | `/api/v1/admin/sla-policy-documents/{id}/activate` | `ADM` | Path `id: Long` | `200 OK` `SlaPolicyDocumentResponse` |
| `GET` | `/api/v1/admin/sla-policy-documents/{id}/download` | `ADM` | Path `id: Long` | `200 OK` `InputStreamResource` (`Content-Disposition: attachment`) |

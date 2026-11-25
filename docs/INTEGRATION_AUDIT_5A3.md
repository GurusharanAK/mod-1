# SupportHub — Batch 5A.3: Production Configuration and Integration Audit Report

**Audit Date:** 2026-11-05  
**Auditor:** Antigravity Agent  
**Scope:** Deployment Configuration, Production Readiness, Secrets Management, Docker Hardening, and External Integrations  
**Status:** Audit Complete — No application code, tests, database schemas, Docker files, or secrets modified  

---

## 1. Executive Summary

This integration audit reviews the production readiness, deployment architecture, secrets management, and external integration posture of the SupportHub platform:

1. **Production Secrets Management:** Inspection of cryptographic keys, API tokens, database credentials, MinIO storage keys, and webhook secrets across `application.yml`, `docker-compose.yml`, `.env.example`, and Git repository tracking history.
2. **Production Application Configuration:** Evaluation of the `prod` Spring profile, account seeding behavior in `DataSeeder`, default credentials, debug/development endpoints, CORS policies, error message safety, and logging hygiene.
3. **Docker Deployment Architecture:** Assessment of multi-stage container builds, non-root user privileges, service dependencies, health checks, named persistent volumes, network isolation, published ports, restart policies, and Nginx reverse proxy configuration.
4. **External Integrations Assessment:** Formal classification of Jira, Azure DevOps, GitHub, Anthropic Claude API, and MinIO S3 object storage based on their implementation state, operational readiness, and fallback mechanisms.
5. **Testing & Verification Status:** Clear documentation of baseline project test counts (141 backend tests passed, 25 frontend tests passed, 0 lint errors, production build clean) versus targeted integration tests executed during this audit (4 WireMock integration tests, 25 frontend unit tests, frontend lint, and production build).

---

## 2. Production Secrets Audit

### 2.1 Inventory and Default Analysis

| Secret / Credential | Configured Locations | Default Value Present? | Risk Classification | Impact Summary |
|---|---|---|---|---|
| `JWT_SECRET` | `application.yml`, `docker-compose.yml`, `.env.example` | **Yes (Hardcoded Base64 Secret)** | **CRITICAL** | If deployed without `.env` override, an attacker can forge HMAC-SHA256 tokens and gain administrative access to all APIs. |
| `ASSIGNMENT_WEBHOOK_SECRET` | `application.yml`, `docker-compose.yml`, `AssignmentWebhookSecurityService.java` | **Yes (Hardcoded String)** | **HIGH** | If unchanged, external attackers can forge HMAC-SHA256 signatures for assignment callbacks, arbitrarily reassigning tickets and altering ticket states. |
| Database Passwords (`MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD`) | `application.yml`, `docker-compose.yml` | **Yes (Hardcoded Default Passwords)** | **HIGH** | Unchanged defaults allow database compromise if MySQL becomes reachable; moreover, MySQL health check hardcodes default password in command line. |
| MinIO Credentials (`S3_ACCESS_KEY`, `S3_SECRET_KEY`) | `application.yml`, `docker-compose.yml` | **Yes (`minioadmin` / `minioadmin`)** | **MEDIUM** | Standard default credentials for object storage. In production, unrotated MinIO root keys permit full access to bucket attachments. |
| Claude API Key (`ANTHROPIC_API_KEY`) | `application.yml`, `docker-compose.yml` | **No Default (Empty String)** | **PASSED** | Cleanly defaults to empty string. No active API key is leaked; system safely falls back to local rule-based heuristic triage. |
| Initial User Passwords | `DataSeeder.java` | **Yes (`Password@123`)** | **CRITICAL** | Seeded persona accounts use a fixed, well-known password across all roles (`admin`, `agent`, `resolver`, `requester`). |

### 2.2 Git Exclusion and `.env` Hygiene
- **`.gitignore` Verification:** The root `.gitignore` explicitly excludes `.env` and `.env*.local` (`lines 1–4`).
- **Committed Secrets Check:** Full Git commit history analysis confirmed that `.env` has never been committed to the repository.
- **`.env.example` Template Inspection:** 
  - Most keys contain descriptive placeholder text (`your_root_password_here`, `your_secure_db_password_here`, `your_minio_access_key_here`, `your_anthropic_api_key_here`).
  - **Exception (`JWT_SECRET`):** Line 26 of `.env.example` contains an actual, pre-generated 256-bit base64 secret instead of a placeholder. Operators deploying by simply copying `.env.example` inherit this known secret.

### 2.3 Secret Logging Hygiene
- **Startup Password Logging:** In `DataSeeder.java` (line 192), the application logs the default password in plaintext at `INFO` level:
  ```java
  log.info("Successfully seeded 4 personas: requester, agent, resolver, admin (default password: Password@123)");
  ```
  In production log aggregation systems (e.g. CloudWatch, Datadog, ELK), this records administrative credentials in searchable plain text.
- **Token Logging:** `AuthController.java` and `JwtAuthFilter.java` only log token identifiers (`jti` UUIDs) rather than raw JWT or refresh token strings.

---

## 3. Production Application Configuration

### 3.1 `COOKIE_SECURE` and HTTPS Alignment
- **Configuration Defaults:**
  - `application.yml`: `dos.auth.cookie-secure: ${COOKIE_SECURE:false}`
  - `docker-compose.yml`: `COOKIE_SECURE: ${COOKIE_SECURE:-false}`
  - `.env.example`: `COOKIE_SECURE=false`
- **Code Override Discrepancy:**
  In `AuthController.java` (lines 115–129) and `DevLoginController.java` (lines 74–88):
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
- **Operational Impact:**
  Because `isSecure()` unconditionally returns `true` whenever the `prod` profile is active, the refresh token cookie is always issued with the `Secure` attribute in Docker Compose. When evaluating the stack over plain HTTP on host port 80 (`http://localhost`), web browsers reject or refuse to transmit cookies marked `Secure`. This discrepancy causes session restoration failures unless TLS termination is configured at Nginx or a browser bypass flag is set.

### 3.2 Spring Production Profile (`prod`) Coverage
- **Profile Activation:** `backend/Dockerfile` and `docker-compose.yml` set `SPRING_PROFILES_ACTIVE=prod`.
- **Configuration Deficiencies in `application.yml` (`on-profile: prod`):**
  Under the `prod` document in `application.yml`:
  ```yaml
  spring:
    config:
      activate:
        on-profile: prod
  dos:
    storage:
      type: ${STORAGE_TYPE:s3}
  ```
  The production profile only switches storage to `s3`. It fails to:
  1. Restrict Actuator endpoint exposure or disable verbose health details (`management.endpoint.health.show-details: always`).
  2. Disable Swagger UI and OpenAPI JSON documentation (`/swagger-ui.html`, `/v3/api-docs`).
  3. Enforce that mandatory production secrets (`JWT_SECRET`, `DB_PASSWORD`) differ from default fallbacks.
  4. Restrict CORS origins.

### 3.3 `DataSeeder` Behavior & Persona Accounts
- **Missing Profile Restriction:** `DataSeeder.java` is declared as an unconditional `@Component` without `@Profile("!prod")`.
- **Auto-Seeding on Fresh Deployment:**
  When deployed against a fresh database where `userRepository.count() == 0`, `DataSeeder` runs automatically:
  - Creates 4 user personas (`admin`, `agent`, `resolver`, `requester`).
  - Assigns each account the default password `Password@123`.
- **Impact:** Any fresh production installation is immediately seeded with active administrative and agent credentials using a published default password.

### 3.4 Debug and Development Endpoints
- **Dev-Login Controller (`/api/v1/auth/dev-login`):**
  - Controller Guard: Guarded with `@ConditionalOnProperty(name = "dos.auth.dev-login-enabled", havingValue = "true", matchIfMissing = false)`.
  - Profile Behavior: In `application-dev.yml` and `application-local.yml`, `dev-login-enabled` is `true`. In `application.yml` and `prod`, the property is absent, preventing bean registration.
  - Security Filter Configuration: In `SecurityConfig.java` (line 52), `/api/v1/auth/dev-login` is explicitly permitted (`permitAll()`). While safe when the bean is disabled, keeping it public in security rules introduces accidental exposure risk if the property is toggled.

### 3.5 CORS Configuration
- **Current Setup (`SecurityConfig.java` lines 104–113):**
  ```java
  configuration.setAllowedOriginPatterns(List.of("*"));
  configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
  configuration.setAllowedHeaders(List.of("*"));
  configuration.setAllowCredentials(true);
  ```
- **Vulnerability:**
  Setting `allowedOriginPatterns("*")` while `allowCredentials(true)` is enabled allows any origin to make cross-origin authenticated requests if the browser or proxy permits it. In production, CORS must be restricted to explicit trusted frontend origins.

### 3.6 Error Handling and Response Masking
- **Exception Masking (`GlobalExceptionHandler.java`):**
  - Unhandled server exceptions (`Exception.class`) return generic error responses (`ErrorCode.INTERNAL_SERVER_ERROR`) without leaking stack traces or internal filenames.
  - Domain validation and authorization exceptions return clean JSON payloads with standard HTTP status codes.
- **Minor Leakage:** In `handleMessageNotReadable()`, `ex.getMostSpecificCause().getMessage()` is appended directly to the error message, potentially exposing internal Java class names upon malformed JSON input.

---

## 4. Docker Deployment Audit

### 4.1 Container Build Specifications

| Component | Base Image | Multi-Stage? | User Privileges | Artifact Isolation |
|---|---|---|---|---|
| **Backend** | `eclipse-temurin:21-jre-alpine` | Yes (Maven builder -> JRE runtime) | **Non-root (`appuser:appgroup` 1001:1001)** | Minimal (copies only built `app.jar`) |
| **Frontend** | `nginx:1.27-alpine` | Yes (Node 22 builder -> Nginx runtime) | **Root (Nginx default master process)** | Minimal (copies only compiled static `dist/`) |

### 4.2 Docker Compose Service Orchestration

```mermaid
flowchart TD
    subgraph "External Host Network"
        Browser["User Browser / Client"]
    end

    subgraph "Bridge Network: dos-network"
        Frontend["frontend:80 (Nginx Reverse Proxy & Static SPA)"]
        Backend["backend:8080 (Spring Boot 3.3.4, Java 21)"]
        MySQL[("mysql:3306 (MySQL 8.0)")]
        Redis[("redis:6379 (Redis 7 Alpine)")]
        MinIO[("minio:9000 (MinIO S3)")]
    end

    subgraph "Named Persistent Volumes"
        V1[("dos_mysql_data")]
        V2[("dos_redis_data")]
        V3[("dos_minio_data")]
    end

    Browser -->|"Host Port 80:80"| Frontend
    Frontend -->|"/api/ & /actuator/"| Backend
    Backend --> MySQL
    Backend --> Redis
    Backend --> MinIO
    MySQL --- V1
    Redis --- V2
    MinIO --- V3
```

- **Service Dependencies & Startup Ordering:**
  - `backend` depends on `mysql`, `redis`, and `minio` with `condition: service_healthy`.
  - `frontend` depends on `backend` with `condition: service_healthy`.
- **Health Checks:**
  - `backend`: `wget -q --spider http://localhost:8080/actuator/health || exit 1` (interval 10s, timeout 5s, retries 5, start_period 30s).
  - `frontend`: `wget -q --spider http://127.0.0.1:80 || exit 1` (interval 10s, timeout 5s, retries 3, start_period 10s).
  - `redis`: `redis-cli ping` (interval 10s, timeout 5s, retries 5).
  - `minio`: `mc ready local` (interval 10s, timeout 5s, retries 5, start_period 20s).
  - `mysql`: `mysqladmin ping -h localhost -u dos_user -pdos_password`.
    - **Healthcheck Flaw:** The MySQL health check hardcodes `-pdos_password`. If an operator customizes `MYSQL_PASSWORD` in `.env`, the health check fails, preventing the backend from starting.
- **Persistent Storage Volumes:**
  - `mysql_data` maps to named volume `dos_mysql_data`.
  - `redis_data` maps to named volume `dos_redis_data` with AOF (`--appendonly yes`).
  - `minio_data` maps to named volume `dos_minio_data`.
  - All application state, ticket data, audit logs, and file uploads survive container restarts and recreations.
- **Network Isolation & Published Ports:**
  - All containers share the custom bridge network `dos-network`.
  - Only `frontend` publishes a host port (`${FRONTEND_PORT:-80}:80`).
  - `backend`, `mysql`, `redis`, and `minio` do NOT publish ports to the host network, preventing unauthorized direct external access.
- **Restart Policies:**
  - Infrastructure services (`mysql`, `redis`, `minio`): `restart: always`.
  - Application services (`backend`, `frontend`): `restart: on-failure`.

### 4.3 Nginx Reverse Proxy & Observability Exposure
- **Static Assets & SPA Routing:** Correctly serves assets under `/assets/` with 1-year immutable caching, and provides `try_files $uri $uri/ /index.html` for React SPA client routing.
- **API Reverse Proxying:** Correctly routes `/api/` to `http://backend:8080` with streaming upload support (`proxy_request_buffering off`) and 50MB upload limits.
- **Actuator Public Exposure Vulnerability:**
  `nginx.conf` (lines 51–63) defines:
  ```nginx
  location /actuator/ {
      proxy_pass http://backend:8080;
      ...
  }
  ```
  Combined with `management.endpoints.web.exposure.include: health,info,metrics,prometheus`, `management.endpoint.health.show-details: always`, and Spring Security's `.requestMatchers("/actuator/**").permitAll()`, any public user can access internal component status, database versions, Prometheus metrics, and memory usage without authentication.
- **Missing HTTP Security Headers:**
  `nginx.conf` lacks standard browser protection headers:
  - `X-Frame-Options: SAMEORIGIN` (Clickjacking mitigation)
  - `X-Content-Type-Options: nosniff` (MIME sniffing prevention)
  - `Referrer-Policy: strict-origin-when-cross-origin`
  - `Content-Security-Policy`

---

## 5. External Integrations Assessment

### 5.1 Formal Classification Summary

| Integration | Classification | Implemented Component | Operational Readiness & Configuration Status |
|---|---|---|---|
| **Jira** | **Implemented (Mock Mode Default, Unconfigured for Live)** | `HttpJiraClient.java`, `JiraService.java`, `JiraIntegrationController.java` | Implements issue creation, idempotency headers, and dead-letter retry recording. Defaults to `mock-enabled=true` and `baseUrl=http://localhost:8088/jira`. Lacks production API authentication (no API token / Bearer header in client). |
| **Azure DevOps** | **Implemented (Mock Mode Default, Unconfigured for Live)** | `HttpAzureDevOpsClient.java`, `AdoService.java`, `AdoIntegrationController.java` | Implements JSON Patch work item creation, idempotency headers, and dead-letter retry recording. Defaults to `mock-enabled=true` and `baseUrl=http://localhost:8087/ado`. Lacks Personal Access Token (PAT) authentication configuration. |
| **GitHub / Git** | **Stub (Unimplemented Phase 2)** | `DefaultGitIntegrationClient.java` | Clean Phase 2 stub interface implementation returning static commit and pull request objects. No active Git provider REST/GraphQL client, OAuth token management, or webhook processing. |
| **Claude API** | **Local Fallback (Active Fallback Mechanism)** | `ClaudeTriageClient.java`, `LocalFallbackTriageClient.java` | Fully implemented client targeting `https://api.anthropic.com/v1/messages` with prompt sanitization and output validation. Automatically degrades to `LocalFallbackTriageClient` (rule-based keyword heuristic) when API key is blank, unconfigured, or failing. Fallback is active by default. |
| **MinIO** | **Configured and Operational** | `S3StorageService.java`, `docker-compose.yml` (`minio`) | S3 client using AWS SDK v2 with path-style access pointing to `http://minio:9000`. Docker Compose provisions `minio:latest` backed by persistent volume `dos_minio_data`. Health check, bucket auto-initialization, multipart uploads, and presigned URLs are operational. |

### 5.2 Integration Deep-Dives

1. **Jira Integration (`HttpJiraClient.java`):**
   - **Code Implementation:** Full REST client communicating with Jira REST API v2/v3 (`/rest/api/2/issue`). Implements idempotency key passing via `Idempotency-Key` header and maps responses to `JiraIssueResponse`.
   - **Failure Resilience:** Failures are caught and logged, delegating to `IntegrationRetryService` to persist records in `failed_integrations` for asynchronous retry without blocking ticket triage.
   - **Configuration Gap:** `@Value("${dos.integrations.jira.mock-enabled:true}")` defaults to mock mode. `application.yml` lacks configuration properties for Jira base URL, project key, and API authentication token.

2. **Azure DevOps Integration (`HttpAzureDevOpsClient.java`):**
   - **Code Implementation:** Full REST client communicating with Azure DevOps Work Item tracking API (`_apis/wit/workitems/${type}?api-version=7.0`) using `application/json-patch+json`.
   - **Failure Resilience:** Non-blocking dead-letter recording via `IntegrationRetryService`.
   - **Configuration Gap:** `@Value("${dos.integrations.ado.mock-enabled:true}")` defaults to mock mode. `application.yml` lacks configuration properties for ADO organization, project, and Personal Access Token (PAT).

3. **Git Integration (`DefaultGitIntegrationClient.java`):**
   - **Code Implementation:** Returns hardcoded dummy data (`a1b2c3d4`, PR #42).
   - **Architectural Recommendation (from Batch 4B):** Retain as a clean Phase 2 interface. Do not remove or bind to unauthenticated live endpoints until Git provider webhooks and OAuth authentication are formally scheduled.

4. **Claude AI Triage (`ClaudeTriageClient.java`):**
   - **Security Boundaries:** Enforces strict boundary markers in `PromptSanitizer.java` to prevent prompt injection and validates outputs with `TriageOutputValidator.java`.
   - **Resilience:** If `dos.ai.api-key` is missing or empty, or if Anthropic returns non-200 or times out (30s), it cleanly delegates to `LocalFallbackTriageClient`.

5. **MinIO Object Storage (`S3StorageService.java`):**
   - **Bucket Lifecycle:** Automatically checks for bucket existence (`headBucket`) and creates `dos-attachments` on initialization if absent.
   - **Persistence:** Volume `dos_minio_data` guarantees file upload survival across container restarts and recreations.

---

## 6. Comprehensive Findings Summary Table

| Finding ID | Classification | Affected Component / File | Description & Potential Impact | Recommended Remediation | Change Type |
|---|---|---|---|---|---|
| **SEC-01** | **CRITICAL** | `application.yml`, `docker-compose.yml`, `.env.example` | Hardcoded default `JWT_SECRET` allows token forgery and administrator impersonation if unconfigured. | Remove default secret fallback in YAML/Compose; enforce minimum 256-bit entropy validator on startup in `prod`. | Code & Config |
| **SEC-02** | **CRITICAL** | `DataSeeder.java` | Missing `@Profile("!prod")` causes demo persona accounts (`admin`, `agent`, etc.) with default password `Password@123` to be seeded on fresh production databases. | Restrict `seedUsers()` with `@Profile("!prod")` or separate development persona seeding into a dev-only seeder. | Code |
| **SEC-03** | **HIGH** | `application.yml`, `AssignmentWebhookSecurityService.java` | Insecure default fallback for `ASSIGNMENT_WEBHOOK_SECRET` allows signature spoofing on assignment callbacks. | Disallow default fallback; require explicit high-entropy secret in production profile. | Code & Config |
| **SEC-04** | **HIGH** | `DataSeeder.java` (line 192) | Plaintext password logged at `INFO` level during application startup. | Remove password string from log statement; configure log masking. | Code |
| **SEC-05** | **HIGH** | `SecurityConfig.java` (lines 104–113) | CORS configuration permits wildcard origin patterns with credentials (`allowedOriginPatterns("*")` + `allowCredentials(true)`). | Restrict `allowedOriginPatterns` to explicitly configured domain names in production. | Code & Config |
| **SEC-06** | **HIGH** | `nginx.conf` (lines 51–63), `SecurityConfig.java` | Public Nginx reverse proxy routes `/actuator/` with unauthenticated access, leaking internal system health and Prometheus metrics. | Remove `/actuator/` proxy block from `nginx.conf` or restrict access to internal monitoring CIDRs; disable verbose health details in `prod`. | Config |
| **SEC-07** | **MEDIUM** | `docker-compose.yml` (line 14) | MySQL health check hardcodes `-pdos_password`, causing container health failure if `MYSQL_PASSWORD` is customized. | Update healthcheck command to reference `$$MYSQL_PASSWORD` variable or test connection without hardcoded password argument. | Config |
| **SEC-08** | **MEDIUM** | `AuthController.java`, `DevLoginController.java`, `application.yml` | `isSecure()` forces `Secure=true` in `prod` profile regardless of `COOKIE_SECURE=false`, breaking sessions over non-HTTPS Docker deployments. | Terminate TLS on Nginx or make cookie `Secure` flag strictly adhere to explicit environment variable configuration. | Code & Config |
| **SEC-09** | **MEDIUM** | `nginx.conf` | Missing standard HTTP security headers (HSTS, CSP, X-Frame-Options, X-Content-Type-Options). | Add security header directives to `nginx.conf` server block. | Config |
| **SEC-10** | **LOW** | `frontend/Dockerfile` | Frontend Nginx container runs as root master process. | Adopt unprivileged Nginx image (`nginxinc/nginx-unprivileged:alpine`) or configure non-root runtime user. | Config |
| **SEC-11** | **LOW** | `GlobalExceptionHandler.java` (line 73) | Malformed JSON exception message echoes parser cause, potentially disclosing internal Java types. | Sanitize JSON parsing error descriptions. | Code |
| **INT-01** | **PASSED** | `ClaudeTriageClient.java`, `LocalFallbackTriageClient.java` | Claude API gracefully falls back to deterministic rule-based triage when API key is unconfigured or unavailable. | None required; working as designed. | Passed |
| **INT-02** | **PASSED** | `S3StorageService.java`, `docker-compose.yml` | MinIO storage operational with named persistent volume `dos_minio_data` and automatic bucket creation. | None required; working as designed. | Passed |
| **DEP-01** | **PASSED** | `backend/Dockerfile` | Backend Dockerfile employs multi-stage build, minimal JRE runtime, and unprivileged user `appuser:appgroup` (1001:1001). | None required; working as designed. | Passed |
| **DEP-02** | **PASSED** | `docker-compose.yml` | Internal services (`mysql`, `redis`, `minio`, `backend`) do not publish host ports; network traffic isolated via `dos-network`. | None required; working as designed. | Passed |

---

## 7. Testing and Verification Status

### 7.1 Baseline Test Metrics (Prior Batches)
Prior remediation and integration batches established the following baseline:
- **Backend Test Suite:** 141 tests passed (0 failures, 0 errors, 0 skipped).
- **Frontend Test Suite:** 25 tests passed across 5 test files (`api.test.ts`, `TicketHistoryView.test.tsx`, `AuthContext.test.tsx`, `Login.test.tsx`, `AppRouting.test.tsx`).
- **Frontend Linter (`oxlint`):** 0 errors, 1 fast-refresh warning.
- **Frontend Production Build:** Successfully compiled with Vite 8.3.5 (401.56 kB bundle).

### 7.2 Targeted Tests Executed During Audit (Batch 5A.3)
During this audit, targeted, non-destructive tests were executed to verify integration clients and frontend integrity:

1. **Backend Integration WireMock Tests:**
   - **Command:** `mvn test -Dtest=JiraIntegrationWireMockTest,AdoIntegrationWireMockTest`
   - **Results:**
     - `com.org.dos.support.integration.AdoIntegrationWireMockTest`: 2 tests passed (WireMock work item creation & DLQ failure recording).
     - `com.org.dos.support.integration.JiraIntegrationWireMockTest`: 2 tests passed (WireMock issue creation & DLQ failure recording).
     - **Total:** 4 tests run, 0 failures, 0 errors, 0 skipped. Time: 17.56s.
2. **Frontend Unit Test Suite:**
   - **Command:** `npm test -- --run`
   - **Results:** 5 test files passed, 25 tests passed. Time: 3.49s.
3. **Frontend Linter:**
   - **Command:** `npm run lint`
   - **Results:** 0 errors, 1 fast-refresh warning across 20 files.
4. **Frontend Production Build:**
   - **Command:** `npm run build`
   - **Results:** Clean production build completed in 694ms.

---

## 8. Prioritized Remediation Roadmap

To prepare SupportHub for production release, remediation should proceed in the following order:

### Phase 1: High-Priority Security Fixes (Immediate)
1. **Disable Demo Seeding in Production (`SEC-02`):** Annotate `DataSeeder.seedUsers()` with `@Profile("!prod")` to prevent demo accounts (`Password@123`) from being provisioned on production databases.
2. **Eliminate Insecure Secret Fallbacks (`SEC-01`, `SEC-03`):** Remove hardcoded fallbacks for `JWT_SECRET` and `ASSIGNMENT_WEBHOOK_SECRET` in `application.yml` and `docker-compose.yml`. Introduce a startup validator bean that terminates startup if secrets are default or shorter than 256 bits.
3. **Remove Plaintext Password Logging (`SEC-04`):** Delete default password strings from `DataSeeder.java` log statements.
4. **Harden Actuator Exposure (`SEC-06`):** Remove `location /actuator/` from `nginx.conf` and configure `management.endpoint.health.show-details: never` under `prod` profile.
5. **Lock Down CORS Origins (`SEC-05`):** Replace wildcard origin patterns with explicit configured domains in `SecurityConfig.java`.

### Phase 2: Deployment & Configuration Hardening (Next Batch)
1. **Fix MySQL Health Check (`SEC-07`):** Parameterize the MySQL container healthcheck to avoid hardcoded `-pdos_password`.
2. **Align HTTPS & Cookie Flags (`SEC-08`):** Add TLS termination to Nginx or configure `COOKIE_SECURE` strictly based on environment variables.
3. **Inject HTTP Security Headers (`SEC-09`):** Add `X-Frame-Options`, `X-Content-Type-Options`, and `Referrer-Policy` to `nginx.conf`.
4. **Unprivileged Frontend Container (`SEC-10`):** Migrate `frontend/Dockerfile` to an unprivileged Nginx base image.

### Phase 3: Live Integration Enablement (Future Release)
1. **Jira Live Configuration (`INT-Jira`):** Add configuration properties for Jira base URL, project key, and Bearer/Basic API token, and disable mock mode when configured.
2. **Azure DevOps Live Configuration (`INT-ADO`):** Add configuration properties for ADO organization, project, and PAT token, and disable mock mode when configured.
3. **Git Integration Implementation (`INT-Git`):** Implement full GitHub/GitLab REST API client to replace Phase 2 stub.


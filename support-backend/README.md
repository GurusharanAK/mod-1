# SupportHub Backend (`support-backend`)

Spring Boot 3.3.4 / Java 21 REST service for **Delivery Operations Suite — Module 01 (Support & Bug Raising)**.

## Architecture & Layered Package Layout
Under `src/main/java/com/org/dos/support/`:
- `SupportApplication.java` — Spring Boot entrypoint (`@SpringBootApplication`, `@EnableScheduling`)
- `config/` — `DataSeeder`, `RedisConfig`, `RestClientConfig`, `SchedulingConfig`
- `controller/<feature>/` — REST & webhook endpoints (`admin`, `attachment`, `audit`, `auth`, `integration`, `ticket`, `triage`)
- `service/<feature>/` — Domain services, outbound integration clients, notification channels, schedulers, state machine
- `repository/` — Spring Data JPA repositories & specifications
- `entity/` — JPA `@Entity` models (**29 tables** across Flyway `V1`–`V10`)
- `enums/` — Shared domain & error enums (`ErrorCode`, `TicketStatus`, `TicketPriority`, etc.)
- `request/` & `response/` — Validated HTTP API contracts
- `dto/` — Internal & integration transfer objects
- `security/` — JWT auth, token denylist, rate-limiting, CSRF origin checks, Jira/Assignment webhook & AES-256-GCM token encryption (`JiraTokenEncryptionService`)
- `exception/` — `GlobalExceptionHandler`, `BusinessException`, `TransientTriageException`
- `util/` — `DistributedLockService`, `SanitizingMessageConverter`, `SupportMetricsService`, `SlaDeadlineCalculator`, `PromptSanitizer`, `TriageOutputValidator`

## Profiles (`.properties`)
Base `src/main/resources/application.properties` is fail-closed (no default `dev` profile):
- **`dev`** (`application-dev.properties`): Local development with MySQL + Redis (`dev-login-enabled=true`, S3 fallback `minioadmin` for MinIO).
- **`local,dev`** (`application-local.properties` + `application-dev.properties`): Zero-dependency local run using in-memory H2 (`MODE=MySQL`) with Redis/Redisson excluded.
- **`qa`** (`application-qa.properties`): Fail-closed staging profile (`swagger-ui` disabled, `cookie-secure=true`, live integrations).
- **`prod`** (`application-prod.properties`): Fail-closed production profile (default in Docker). Requires `JWT_SECRET`, `DB_*`, `REDIS_PASSWORD`, `S3_*`, `CORS_ALLOWED_ORIGINS`, `ASSIGNMENT_WEBHOOK_SECRET`, `JIRA_TOKEN_ENCRYPTION_KEY`, and live AI/integration credentials when enabled.
- **`test`** (`src/test/resources/application-test.properties`): Automated JUnit/MockMvc test profile.

## Jira Dual-Auth & Environment Variables
- **Per-user encrypted API tokens (`user_jira_connections`):** Resolvers connect their personal Jira Cloud email + API token via `/api/v1/integrations/jira/connection/me` (verified against `/rest/api/2/myself` and encrypted with AES-256-GCM via `JIRA_TOKEN_ENCRYPTION_KEY`). Resolver-initiated Jira issue creation/linking uses that user's token.
- **Shared service account (`JIRA_USERNAME` + `JIRA_AUTH_TOKEN`):** Automated post-commit department routing notifications (`TriageService` / `JiraService.notifyDepartmentOnTicketRouted`), ownership acceptance comments, and SLA deadline alerts authenticate with the shared service account and mention linked resolvers via `[~accountid:<jiraAccountId>]` so Jira does not suppress self-notifications.
- Key Jira variables: `JIRA_MOCK_ENABLED`, `JIRA_BASE_URL`, `JIRA_USERNAME`, `JIRA_AUTH_TOKEN`, `JIRA_WEBHOOK_SECRET`, `JIRA_TOKEN_ENCRYPTION_KEY`.

## Running Locally
```powershell
# Using Maven Wrapper (with local H2 + dev profile; use ./mvnw on Linux/macOS)
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local,dev" "-Dspring-boot.run.useTestClasspath=true"
```

## Running Tests
```powershell
# Full backend suite: 317 tests across 52 test files (0 failures, 0 errors, 0 skips)
# Includes MySqlFlywayAndAuditParityTest validating V1–V10 + ddl-auto=validate on MySQL 8.4 via Testcontainers
# (src/test/resources/docker-java.properties sets api.version=1.44 for Docker Engine 29+ compatibility)
.\mvnw.cmd clean test
```

Documentation suite:
- [System Architecture](docs/ARCHITECTURE.md)
- [REST API & Webhook Reference](docs/API_REFERENCE.md)
- [Database Schema & Security Runbook](docs/DATABASE_AND_SECURITY.md)
- [Docker Deployment Guide](docs/DEPLOYMENT.md)
- [Requirements Traceability Matrix](docs/TRACEABILITY.md)
- [Assumptions Register](docs/ASSUMPTIONS.md)

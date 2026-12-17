# SupportHub Backend (`support-backend`)

Spring Boot 3.3.4 / Java 21 REST service for **Delivery Operations Suite — Module 01 (Support & Bug Raising)**.

## Architecture & Layered Package Layout
Under `src/main/java/com/org/dos/support/`:
- `SupportApplication.java` — Spring Boot entrypoint (`@SpringBootApplication`, `@EnableScheduling`)
- `config/` — `DataSeeder`, `RedisConfig`, `RestClientConfig`, `SchedulingConfig`
- `controller/<feature>/` — REST & webhook endpoints (`admin`, `attachment`, `audit`, `auth`, `integration`, `ticket`, `triage`)
- `service/<feature>/` — Domain services, outbound integration clients, notification channels, schedulers, state machine
- `repository/` — Spring Data JPA repositories & specifications
- `entity/` — JPA `@Entity` models (28 tables across Flyway `V1`–`V10`)
- `enums/` — Shared domain & error enums
- `request/` & `response/` — Validated HTTP API contracts
- `dto/` — Internal & integration transfer objects
- `security/` — JWT auth, token denylist, rate-limiting, CSRF origin checks, Jira/Assignment webhook & encryption helpers
- `exception/` — `GlobalExceptionHandler`, `BusinessException`, `TransientTriageException`
- `util/` — `DistributedLockService`, `SanitizingMessageConverter`, `SupportMetricsService`, `SlaDeadlineCalculator`, `PromptSanitizer`, `TriageOutputValidator`

## Profiles
- **`dev`**: Local development with MySQL + Redis (`dev-login-enabled=true`, S3 fallback `minioadmin` for MinIO).
- **`local,dev`**: Zero-dependency local run using in-memory H2 (`MODE=MySQL`) and Redis/Redisson excluded.
- **`qa`**: Fail-closed staging profile (`swagger-ui` disabled, `cookie-secure=true`, live integrations).
- **`prod`**: Fail-closed production profile (default in Docker). Requires `JWT_SECRET`, `DB_*`, `REDIS_PASSWORD`, `S3_*`, `CORS_ALLOWED_ORIGINS`, `ASSIGNMENT_WEBHOOK_SECRET`, `JIRA_TOKEN_ENCRYPTION_KEY`, and live AI/integration credentials when enabled.

## Running Locally
```powershell
# Using Maven Wrapper (with local H2 + dev profile)
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local,dev" "-Dspring-boot.run.useTestClasspath=true"
```

## Running Tests
```powershell
# Full backend unit + integration + MySQL 8.4 Testcontainers Flyway parity suite
.\mvnw.cmd clean test
```

See [docs/](docs/) for API reference, architecture, assumptions, and deployment guides.

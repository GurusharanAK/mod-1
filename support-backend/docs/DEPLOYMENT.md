# SupportHub (Module 01) Docker Deployment Guide

This guide details the containerized deployment architecture, setup, startup, health verification, and operational procedures for SupportHub using Docker Compose.

---

## 1. Architecture Overview

The containerized stack consists of **five** interconnected services communicating across an isolated internal bridge network (`dos-network`):

```mermaid
flowchart TD
    Client["Browser / External Client"] -->|Port 80| Frontend["frontend (Nginx Reverse Proxy & React SPA)"]
    Frontend -->|"/api/ & /actuator/health"| Backend["backend (Spring Boot 3.3.4, Java 21)"]
    Backend -->|Port 3306| MySQL["mysql (MySQL 8.0)"]
    Backend -->|Port 6379| Redis["redis (Redis 7 Alpine)"]
    Backend -->|Port 9000| MinIO["minio (MinIO S3 Object Storage)"]
```

### Security Posture:
- **Single Public Ingress:** Only the frontend container binds to the host port (`80:80`). Internal services (`backend`, `mysql`, `redis`, `minio`) are inaccessible from outside the Docker host.
- **Non-Root Execution:** Backend runs under unprivileged system user `appuser:appgroup` (UID/GID 1001). Frontend static assets are served via Nginx (`support-frontend/nginx.conf`).
- **Zero Hardcoded Secrets:** All credentials, database passwords, JWT secrets, Redis passwords, and API keys are injected via environment variables (`.env`).
- **Path-Style Object Storage:** In production (`SPRING_PROFILES_ACTIVE=prod`), the backend activates `S3StorageService` targeting `S3_ENDPOINT` (`http://minio:9000` by default) with path-style access and auto-creates `S3_BUCKET` if missing.

---

## 2. Prerequisites

- **Docker:** Version 20.10+ (or Docker Desktop 4.x+); for Docker Engine 29+ running backend Testcontainers (`MySqlFlywayAndAuditParityTest`), `support-backend/src/test/resources/docker-java.properties` configures `api.version=1.44`.
- **Docker Compose:** Version 2.x+ (`docker compose` or `docker-compose`)
- **System Memory:** Minimum 4GB RAM allocated to Docker engine.
- **Ports:** Port `80` available on host (or override via `FRONTEND_PORT`).

---

## 3. Environment Variable Setup

1. Copy the environment configuration template:
   ```bash
   cp .env.example .env
   ```
2. Customize the values in `.env`:

| Variable | Default Value | Description |
|---|---|---|
| `FRONTEND_PORT` | `80` | Host port mapped to Nginx web entrypoint |
| `APP_PUBLIC_BASE_URL` | `http://localhost` | Public base URL embedded in outbound integration links |
| `MYSQL_ROOT_PASSWORD` | *(Required `:?`)* | Root administrative password for MySQL 8.0 |
| `MYSQL_DATABASE` | `dos_support` | Schema name auto-created on MySQL startup |
| `MYSQL_USER` | *(Required `:?`)* | Application database user |
| `MYSQL_PASSWORD` | *(Required `:?`)* | Application database password |
| `REDIS_PORT` | `6379` | Redis server TCP port |
| `REDIS_PASSWORD` | *(Required `:?`)* | Mandatory Redis `--requirepass` password |
| `S3_ENDPOINT` | `http://minio:9000` | MinIO or AWS S3 endpoint URI |
| `S3_REGION` | `us-east-1` | S3 region identifier for AWS SDK v2 client |
| `S3_BUCKET` | `dos-attachments` | Name of the attachments object storage bucket |
| `S3_ACCESS_KEY` | *(Required `:?`)* | MinIO root user / S3 access key |
| `S3_SECRET_KEY` | *(Required `:?`)* | MinIO root password / S3 secret key |
| `JWT_SECRET` | *(Required `:?`)* | Base64-encoded 256-bit secret for signing HMAC access tokens |
| `COOKIE_SECURE` | `true` (Compose `prod`) | Sets refresh & CSRF cookie `Secure` flag (`false` allowed for local HTTP testing with startup warning) |
| `BOOTSTRAP_ADMIN_ENABLED` | `false` | Set `true` with username/password to seed an initial `ROLE_ADMINISTRATOR` on empty `prod` DB |
| `BOOTSTRAP_ADMIN_USERNAME` | `""` | Initial bootstrap admin username |
| `BOOTSTRAP_ADMIN_PASSWORD` | `""` | Initial bootstrap admin password |
| `CORS_ALLOWED_ORIGINS` | `http://localhost,http://localhost:80` | Comma-separated trusted browser origins (wildcards rejected in `prod`) |
| `ASSIGNMENT_WEBHOOK_SECRET` | *(Required `:?`)* | Shared secret for HMAC-SHA256 assignment webhook validation |
| `ASSIGNMENT_MOCK_ENABLED` | `false` | Enable/disable Assignment mock adapter (live endpoints use `ASSIGNMENT_BASE_URL`, `ASSIGNMENT_API_TOKEN`) |
| `JIRA_MOCK_ENABLED` / `ADO_MOCK_ENABLED` | `false` | Enable/disable Jira & Azure DevOps mock adapters (`JIRA_BASE_URL`, shared service-account `JIRA_USERNAME` + `JIRA_AUTH_TOKEN` for automated notifications/mentions, `JIRA_WEBHOOK_SECRET`, `ADO_*`) |
| `JIRA_TOKEN_ENCRYPTION_KEY` | *(Mandatory in `prod`)* | 32-byte Base64 AES-256-GCM key used by `JiraTokenEncryptionService` to encrypt per-user Jira API tokens in `user_jira_connections` (`openssl rand -base64 32`) |
| `SPRING_MAIL_HOST` / `SPRING_MAIL_PORT` | `""` / `587` | Optional SMTP relay host/port (`SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD`, `MAIL_FROM`) |
| `DOS_AI_PROVIDER` | `CLAUDE` | Default AI triage provider (`CLAUDE` or `GEMINI`) |
| `ANTHROPIC_API_KEY` | `""` | Live Claude API key (**required** in `prod` when `CLAUDE` is active; no local fallback in `prod`) |
| `GEMINI_API_KEY` / `GEMINI_MODEL` | `""` / `gemini-3.5-flash-lite` | Live Gemini API key (**required** in `prod` when `GEMINI` is active) & model slug |

> [!IMPORTANT]
> The `.env` file is explicitly ignored by Git in `.gitignore` to prevent credential leakage.

---

## 4. Build and Startup Commands

### Build Docker Images
Build all multi-stage images from source without starting containers:
```bash
docker compose build
```

### Start Stack in Background
```bash
docker compose up -d
```

### Check Startup Logs
Stream logs across all containers:
```bash
docker compose logs -f
```

View specific service logs:
```bash
docker compose logs -f backend
docker compose logs -f minio
```

---

## 5. Service URLs and Endpoints

| Service | Container URL (Internal) | Host URL (External) |
|---|---|---|
| **Frontend UI** | `http://frontend:80` | `http://localhost/` |
| **Backend REST API** | `http://backend:8080/api/v1` | `http://localhost/api/v1` |
| **Actuator Health** | `http://backend:8080/actuator/health` | `http://localhost/actuator/health` (exact path only via Nginx) |
| **OpenAPI / Swagger** | Disabled in `prod` | Disabled in `prod` (not proxied by Nginx) |
| **MySQL Database** | `mysql:3306` | Internal only |
| **Redis Cache/Queue**| `redis:6379` | Internal only |
| **MinIO API** | `http://minio:9000` | Internal only |

---

## 6. Health Checks & Startup Ordering

Docker Compose enforces strict dependency health conditions across all 5 services:

```yaml
mysql (healthy) \
redis (healthy)  -> backend (healthy) -> frontend (healthy)
minio (healthy) /
```

1. **`mysql`:** Probes `mysqladmin ping` every 10s until database accepts connections.
2. **`redis`:** Probes `redis-cli -a "$REDIS_PASSWORD" ping` every 10s.
3. **`minio`:** Probes MinIO CLI readiness (`mc ready local`).
4. **`backend`:** Starts after `mysql`, `redis`, and `minio` are healthy; `S3StorageService` ensures `S3_BUCKET` exists on startup. Health is checked via `wget -q --spider http://localhost:8080/actuator/health`.
5. **`frontend`:** Starts after `backend` reports healthy, ensuring users never see 502 Bad Gateway during bootstrap.

---

## 7. Data Persistence

Named volumes are defined with persistent volume bindings:
- **`dos_mysql_data`:** Mapped to `/var/lib/mysql`. Retains database tables, users, tickets, and Flyway schema history.
- **`dos_redis_data`:** Mapped to `/data`. Configured with `--appendonly yes` to persist job queues and token denylist across restarts.
- **`dos_minio_data`:** Mapped to `/data`. Retains all uploaded binary attachment files.

### Volume Backup:
```bash
# Backup MySQL database (uses MYSQL_USER / MYSQL_PASSWORD from container env)
docker compose exec mysql sh -c 'mysqldump -u "$MYSQL_USER" -p"$MYSQL_PASSWORD" "$MYSQL_DATABASE"' > backup_db.sql

# Backup MinIO data directory
docker run --rm -v dos_minio_data:/data -v $(pwd):/backup alpine tar czf /backup/minio_backup.tar.gz /data
```

---

## 8. Stop and Restart Commands

### Graceful Stop
```bash
docker compose stop
```

### Stop and Remove Containers (Preserving Data Volumes)
```bash
docker compose down
```

### Full Teardown (Destructive: Deletes Volumes)
> [!CAUTION]
> This will wipe MySQL databases, Redis queues, and MinIO attachments!
```bash
docker compose down -v
```

---

## 9. Troubleshooting & Diagnostics

### 1. Backend Fails to Start (Missing Required `.env` Variables or S3/MinIO Init)
- **Symptom:** `docker compose up` fails interpolation or `dos-backend` fails healthcheck.
- **Cause:** Required `:?` environment variables (`MYSQL_*`, `REDIS_PASSWORD`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `JWT_SECRET`, `ASSIGNMENT_WEBHOOK_SECRET`) are missing, or `S3_ACCESS_KEY`/`S3_SECRET_KEY` mismatch `minio`.
- **Fix:** Inspect `.env` and `docker compose logs backend`. Verify `S3_ACCESS_KEY` and `S3_SECRET_KEY` match `minio` (`MINIO_ROOT_USER`/`MINIO_ROOT_PASSWORD`).

### 2. File Upload Returns 413 Request Entity Too Large
- **Symptom:** Submitting ticket with multiple attachments fails with HTTP 413.
- **Cause:** Upload size exceeds Nginx `client_max_body_size`.
- **Fix:** `support-frontend/nginx.conf` is configured with `client_max_body_size 50M;`. Ensure custom Nginx overrides do not lower this value.

### 3. Frontend Displays 502 Bad Gateway on `/api/`
- **Symptom:** Frontend loads, but API requests fail with 502.
- **Cause:** Backend is still initializing or Flyway migrations are executing.
- **Fix:** Run `docker compose ps` and `docker compose logs backend`. Confirm Spring Boot outputs `Started SupportApplication in ... seconds`.

### 4. Local Development Port Exposure
If direct host access to MySQL, Redis, or MinIO Console is desired during local development, expose ports temporarily in `docker-compose.override.yml`:
```yaml
services:
  mysql:
    ports: ["3306:3306"]
  redis:
    ports: ["6379:6379"]
  minio:
    ports: ["9000:9000", "9001:9001"]
```


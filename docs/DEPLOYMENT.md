# SupportHub (Module 01) Docker Deployment Guide

This guide details the containerized deployment architecture, setup, startup, health verification, and operational procedures for SupportHub using Docker Compose.

---

## 1. Architecture Overview

The containerized stack consists of six interconnected services communicating across an isolated internal bridge network (`dos-network`):

```mermaid
flowchart TD
    Client["Browser / External Client"] -->|Port 80| Frontend["frontend (Nginx Reverse Proxy & React SPA)"]
    Frontend -->|"/api/ & /actuator/"| Backend["backend (Spring Boot 3.3.4, Java 21)"]
    Backend -->|Port 3306| MySQL["mysql (MySQL 8.0)"]
    Backend -->|Port 6379| Redis["redis (Redis 7 Alpine)"]
    Backend -->|Port 9000| MinIO["minio (MinIO S3 Object Storage)"]
    MinIOInit["minio-init (MinIO Client mc)"] -.->|"Bucket Init\n(dos-attachments)"| MinIO
```

### Security Posture:
- **Single Public Ingress:** Only the frontend container binds to the host port (`80:80`). Internal services (`backend`, `mysql`, `redis`, `minio`, `minio-init`) are inaccessible from outside the Docker host.
- **Non-Root Execution:** Backend runs under unprivileged system user `appuser:appgroup` (UID/GID 1001). Frontend static assets are served via hardened Nginx.
- **Zero Hardcoded Secrets:** All credentials, database passwords, JWT secrets, and API keys are injected via environment variables (`.env`).
- **Path-Style Object Storage:** In production (`SPRING_PROFILES_ACTIVE=prod`), the backend automatically activates `S3StorageService` targeting `http://minio:9000` with path-style access.

---

## 2. Prerequisites

- **Docker:** Version 20.10+ (or Docker Desktop 4.x+)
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
| `MYSQL_ROOT_PASSWORD` | `root_password` | Root administrative password for MySQL 8.0 |
| `MYSQL_DATABASE` | `dos_support` | Schema name auto-created on MySQL startup |
| `MYSQL_USER` | `dos_user` | Application database user |
| `MYSQL_PASSWORD` | `dos_password` | Application database password |
| `S3_ENDPOINT` | `http://minio:9000` | Internal MinIO service address for backend |
| `S3_REGION` | `us-east-1` | S3 region identifier for AWS SDK v2 client |
| `S3_BUCKET` | `dos-attachments` | Name of the attachments object storage bucket |
| `S3_ACCESS_KEY` | `minioadmin` | MinIO access key / root user |
| `S3_SECRET_KEY` | `minioadmin` | MinIO secret key / root password |
| `JWT_SECRET` | *(Base64 secret)* | 256-bit secret for signing HMAC access tokens |
| `ASSIGNMENT_WEBHOOK_SECRET` | *(Secret)* | Shared secret for HMAC-SHA256 assignment webhook validation |
| `ANTHROPIC_API_KEY` | `""` | Claude AI API key (falls back to local rule-based triage if unset) |
| `COOKIE_SECURE` | `false` | Sets refresh cookie `Secure` flag (`true` if serving behind HTTPS) |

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
docker compose logs -f minio-init
```

---

## 5. Service URLs and Endpoints

| Service | Container URL (Internal) | Host URL (External) |
|---|---|---|
| **Frontend UI** | `http://frontend:80` | `http://localhost/` |
| **Backend REST API** | `http://backend:8080/api/v1` | `http://localhost/api/v1` |
| **Actuator Health** | `http://backend:8080/actuator/health` | `http://localhost/actuator/health` |
| **OpenAPI / Swagger** | `http://backend:8080/swagger-ui.html` | `http://localhost/swagger-ui.html` |
| **MySQL Database** | `mysql:3306` | Internal only |
| **Redis Cache/Queue**| `redis:6379` | Internal only |
| **MinIO API** | `http://minio:9000` | Internal only |

---

## 6. Health Checks & Startup Ordering

Docker Compose enforces strict dependency health conditions:

```yaml
mysql (healthy) \
redis (healthy)  -> minio-init (completed) -> backend (healthy) -> frontend (healthy)
minio (healthy) /
```

1. **`mysql`:** Probes `mysqladmin ping` every 10s until database accepts connections.
2. **`redis`:** Probes `redis-cli ping` every 10s.
3. **`minio`:** Probes MinIO HTTP health live probe (`/minio/health/live`).
4. **`minio-init`:** Waits for `minio` health, executes `mc alias set` and `mc mb --ignore-existing myminio/dos-attachments`, and exits cleanly (`condition: service_completed_successfully`).
5. **`backend`:** Starts after databases and bucket init complete. Health is checked via `wget -q --spider http://localhost:8080/actuator/health`.
6. **`frontend`:** Starts after `backend` reports healthy, ensuring users never see 502 Bad Gateway during bootstrap.

---

## 7. Data Persistence

Named volumes are defined with persistent volume bindings:
- **`dos_mysql_data`:** Mapped to `/var/lib/mysql`. Retains database tables, users, tickets, and Flyway schema history.
- **`dos_redis_data`:** Mapped to `/data`. Configured with `--appendonly yes` to persist job queues and token denylist across restarts.
- **`dos_minio_data`:** Mapped to `/data`. Retains all uploaded binary attachment files.

### Volume Backup:
```bash
# Backup MySQL database
docker compose exec mysql mysqldump -u dos_user -pdos_password dos_support > backup_db.sql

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

### 1. Backend Fails to Start (`minio-init` dependency)
- **Symptom:** `dos-backend` stays in waiting state.
- **Cause:** `minio-init` has not exited with code 0.
- **Fix:** Inspect `docker compose logs minio-init`. Verify `S3_ACCESS_KEY` and `S3_SECRET_KEY` match `MINIO_ROOT_USER` and `MINIO_ROOT_PASSWORD`.

### 2. File Upload Returns 413 Request Entity Too Large
- **Symptom:** Submitting ticket with multiple attachments fails with HTTP 413.
- **Cause:** Upload size exceeds Nginx `client_max_body_size`.
- **Fix:** `frontend/nginx.conf` is configured with `client_max_body_size 50M;`. Ensure custom Nginx overrides do not lower this value.

### 3. Frontend Displays 502 Bad Gateway on `/api/`
- **Symptom:** Frontend loads, but API requests fail with 502.
- **Cause:** Backend is still initializing or Flyway migrations are executing.
- **Fix:** Run `docker compose ps` and `docker compose logs backend`. Confirm Spring Boot outputs `Started DosSupportApplication in ... seconds`.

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


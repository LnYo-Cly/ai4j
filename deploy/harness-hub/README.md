# AI4J Harness Hub Deployment Guide

`ai4j-harness-hub` is the official standalone pure-center control plane for `ai4j-harness`.
It strictly excludes `ai4j-coding`, `ai4j-cli`, `ai4j-sandbox`, and any local task/worker shell execution runtime.

## 1. Zero-Config Single-File H2 Quickstart (Scenario 2)

Run directly with zero external database setup:

```bash
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar \
  --server.port=8080 \
  --ai4j.harness.hub.data-dir="$HOME/.ai4j/harness-hub"
```

Headless API-only mode (disable built-in Web GUI):

```bash
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar --server.port=8080 --no-ui
```

Serve a locally built `ai4j-desktop/dist` directory:

```bash
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar \
  --server.port=8080 \
  --ai4j.harness.hub.ui.static-dir=/path/to/ai4j-desktop/dist
```

Readiness & discovery probes:

- `GET /actuator/health/readiness`
- `GET /actuator/health/liveness`
- `GET /actuator/prometheus`
- `GET /api/auth/methods`

## 2. Smooth Idempotent H2 -> PostgreSQL 15+ Migration

Migrate all Harness JDBC tables (preserving `tenant_id` ownership and enforcing PostgreSQL `FORCE ROW LEVEL SECURITY` via `set_config('app.tenant_id', ?, true)` per tenant transaction):

```bash
export AI4J_HARNESS_PG_USER=ai4j_hub
export AI4J_HARNESS_PG_PASSWORD="<your-pg-password>"

java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar migrate \
  --from-h2 "$HOME/.ai4j/harness-hub/harness-hub" \
  --to-pg "jdbc:postgresql://pg.internal:5432/ai4j_harness"
```

Add `--dry-run` to validate counts and rollback without committing changes. Re-running `migrate` is idempotent (`ON CONFLICT ... DO UPDATE`).

## 3. Enterprise Team / Public Deployment (Docker Compose)

Provide all credentials via environment variables (never hardcode secrets in compose files):

```bash
export POSTGRES_PASSWORD="<strong-postgres-password>"
export REDIS_PASSWORD="<strong-redis-password>"
export MINIO_ROOT_PASSWORD="<strong-minio-password>"

docker compose -f deploy/harness-hub/docker-compose.yml up -d --build
```

The official multi-stage `Dockerfile` builds `ai4j-desktop/dist` + JDK 21 / Spring Boot 3 (`-Psb3`) with `SPRING_THREADS_VIRTUAL_ENABLED=true` and runs as non-root user `ai4j` (uid `10001`).

### PostgreSQL Non-Superuser `FORCE RLS` Recommendation

In production, connect `ai4j-harness-hub` as a dedicated `NOSUPERUSER NOBYPASSRLS` application role owning its schema so PostgreSQL `ENABLE + FORCE ROW LEVEL SECURITY` is enforced on every transaction.

## 4. Scenario 4 Opt-In Public Read-Only Board

Disabled by default (`GET /api/public/harness/board` returns HTTP `404`). Enable explicitly for a single public tenant:

```bash
AI4J_HARNESS_PUBLIC_BOARD_ENABLED=true
AI4J_HARNESS_PUBLIC_BOARD_TENANT_ID=public-oss
AI4J_HARNESS_PUBLIC_BOARD_TITLE="AI4J Public Roadmap"
AI4J_HARNESS_PUBLIC_BOARD_MAX_ITEMS=100
```

Only sanitized work/task progress summaries (`id`, `workId`, `title`, `status`, `priority`, `updatedAtEpochMs`) are returned; PII, credentials, PeerInbox messages, escalations, and fleet node secrets are never exposed.

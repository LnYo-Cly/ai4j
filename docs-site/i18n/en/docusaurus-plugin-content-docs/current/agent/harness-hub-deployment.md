---
title: ai4j-harness-hub Standalone Control Plane & 4-Scenario Deployment Guide
description: Complete deployment and evolution guide for the official standalone pure-center control plane ai4j-harness-hub across Scenarios 1 to 4, covering zero-config single-file H2, PostgreSQL 15+ FORCE RLS, Docker Compose with JDK 21 Virtual Threads, 13-table H2-to-PostgreSQL migration, same-origin Web GUI (--no-ui), opt-in public read-only board, and Actuator/Prometheus probes.
tags: [concept, harness, hub, postgresql, h2, docker, deployment]
---

# `ai4j-harness-hub` Standalone Control Plane & 4-Scenario Deployment Guide

`ai4j-harness-hub` is the **official standalone pure-center control plane** for `ai4j-harness` (analogous to JupyterHub: zero Hub installation is needed for single-machine usage, and the Hub is introduced only when coordinating across multiple machines or teams).

It reuses the full `ai4j-spring-boot-starter` control plane (REST, SSE, RBAC, Fleet onboarding) while strictly enforcing a **zero local execution boundary**—the Hub never executes Tasks, Workers, or Agents inside its own process. Both `maven-enforcer-plugin` (`enforce-hub-boundaries`) during Maven `validate` and `HarnessHubBoundaryArchitectureTest` permanently ban direct or transitive dependencies on `ai4j-coding`, `ai4j-cli`, `ai4j-sandbox`, `ai4j-plugin-codeact`, and `ai4j-plugin-sandbox-docker`.

:::tip Standalone Hub vs Embedded Starter
- **Standalone out-of-the-box deployment**: Run `ai4j-harness-hub` (executable Fat JAR or official `ai4j/harness-hub` container image).
- **Embedded inside an existing Spring Boot application**: Add `ai4j-spring-boot-starter` to reuse your host `DataSource` and identity stack; see [Harness Center PostgreSQL Multi-Tenant Architecture & Deployment Guide](/docs/agent/harness-center-postgresql-deployment).
:::

---

## 1. Trust-Ladder Evolution Across 4 Scenarios

Start lightweight on a single laptop and evolve smoothly without changing core Harness contracts:

| Scenario | Topology & Audience | `ai4j-harness-hub` Needed? | Default Storage & Auth | Execution Boundary & Code Sync |
| :--- | :--- | :--- | :--- | :--- |
| **Scenario 1: Single Machine** | One developer running concurrent local Agents | **No** (pure Java 8 `ai4j-cli`, zero Spring) | Local `.ai4j/harness/` file ledger | Local machine executes directly |
| **Scenario 2: Personal Multi-Machine** | Primary laptop A hosts Hub + primary execution alongside laptops B/C | **On-demand local launch** (`ai4j-cli hub start` or Studio `LocalHubCard`) | Zero-install single-file **H2** (`MODE=PostgreSQL`) + `auth-local` | Dual process on laptop A (local Hub pure coordinator + local `ai4j-cli` Edge tagged `primary,local`); code syncs via Git |
| **Scenario 3: Enterprise Pure Center** | Company server governing workstations / CI Edge workers | **Standalone server** (Docker Compose / Fat JAR, never attach local Edge) | **PostgreSQL 15/17 `FORCE RLS`** (`NOSUPERUSER NOBYPASSRLS`) + Redis 7 + MinIO/S3 + Sa-Token / OIDC / Directory | Hub only persists ledger, approvals, and leases; approved remote Edge nodes execute all tasks |
| **Scenario 4: Public / Open-Source Collaboration** | Invited core maintainers + public read-only progress visibility | **Standalone server** (same security model as Scenario 3) + opt-in public board | Same as Scenario 3; `GET /api/public/harness/board` disabled by default (`404`), pinned to one tenant when enabled | **Never open unapproved public Edge enrollment**; only approved maintainers connect Edge nodes while visitors view the sanitized read-only board |

---

## 2. Scenario 2: Zero-Install Single-File H2 Quickstart

### 2.1 Managed Local Hub via `ai4j-cli hub` or Studio `LocalHubCard`

On your primary machine, launch and inspect the local Hub via CLI or through `LocalHubCard` in AI4J Studio Desktop (**Harness Control Plane → Center Ops**):

```bash
# Inspect installation and readiness status (supports --json)
ai4j-cli hub status [--data-dir <dir>] [--jar <path>] [--json]

# Start local Hub in the background (default port 8080, data dir ~/.ai4j/harness-hub)
ai4j-cli hub start [--port 8080] [--data-dir <dir>] [--jar <path>] [--no-ui] [--json]

# Gracefully stop the managed local Hub
ai4j-cli hub stop [--data-dir <dir>] [--json]
```

`HarnessHubProcessManager` resolves the executable JAR in order: `--jar` → `AI4J_HARNESS_HUB_JAR` → `-Dai4j.harness.hub.jar` → `ai4j-harness-hub.jar` beside `ai4j-cli.jar` → `~/.ai4j/hub/ai4j-harness-hub.jar` → current working directory. Use `AI4J_HARNESS_HUB_JAVA` to select a specific JDK binary (JDK 21 recommended).

Once running, connect the local primary Edge and peer laptops:

```bash
# Primary laptop A local Edge (co-located dual-process mode)
ai4j-cli serve --fleet-center http://127.0.0.1:8080 --fleet-node-id <local-node-id> --fleet-tags primary,local

# Peer laptop B / C after issuing an invite & approving the node in the console
ai4j-cli serve --fleet-center http://<lan-ip>:8080 --fleet-token <NODE_TOKEN> --fleet-node-id laptop-b --fleet-tags worker
```

### 2.2 Running the Executable Fat JAR Directly

When neither `AI4J_HARNESS_DB_URL` nor `spring.datasource.url` is set, `HarnessHubDataSourceConfiguration` automatically opens a pure-Java single-file H2 database (`jdbc:h2:file:<data-dir>/harness-hub;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=FALSE`):

```bash
# 1. Default single-file H2 + built-in same-origin Web GUI
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar \
  --server.port=8080 \
  --ai4j.harness.hub.data-dir="$HOME/.ai4j/harness-hub"

# 2. Headless API-only mode (disables static Web GUI hosting)
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar --port 8080 --no-ui

# 3. Serve an external compiled ai4j-desktop/dist directory
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar \
  --port 8080 \
  --ui-dir /path/to/ai4j-desktop/dist
```

CLI shorthand flags supported by `HarnessHubCliArgs`:

| Flag | Equivalent Spring Boot Property | Purpose |
| :--- | :--- | :--- |
| `--port <port>` / `--port=<port>` | `--server.port=<port>` | HTTP server port (default `8080`) |
| `--data-dir <dir>` / `--data-dir=<dir>` | `--ai4j.harness.hub.data-dir=<dir>` | Root directory for default H2 file and local blobs (default `~/.ai4j/harness-hub`) |
| `--ui-dir <dir>` / `--ui-dir=<dir>` | `--ai4j.harness.hub.ui.static-dir=<dir>` | External `ai4j-desktop/dist` directory (checked ahead of `classpath:/static/`) |
| `--no-ui` | `--ai4j.harness.hub.ui.enabled=false` | Disables same-origin Web GUI and SPA fallback (API + Actuator only) |

---

## 3. Scenario 3: Enterprise PostgreSQL 15+ `FORCE RLS` & Docker Compose (JDK 21 Virtual Threads)

### 3.1 Java 8 Source Baseline + JDK 21 Virtual-Thread Container Stack

`ai4j-harness-hub` maintains the repository's **Java 8 source baseline** (verified by `animal-sniffer` and compatible with Spring Boot 2.7, 3.4, and 4.2), while the official production image (`deploy/harness-hub/Dockerfile`) uses a 3-stage build:

1. **`ui-builder` (`oven/bun:1-alpine`)**: Builds the same-origin `ai4j-desktop/dist` static bundle;
2. **`java-builder` (`maven:3.9.9-eclipse-temurin-21`)**: Packages `ai4j-harness-hub-*-exec.jar` with `-Psb3` (Spring Boot `3.4.5`);
3. **`runtime` (`eclipse-temurin:21-jre-alpine`)**: Runs as non-root `ai4j` (uid `10001`) with `SPRING_THREADS_VIRTUAL_ENABLED=true` enabled by default and a built-in `HEALTHCHECK` polling `GET /actuator/health/readiness`.

### 3.2 Docker Compose Stack

`deploy/harness-hub/docker-compose.yml` brings up **PostgreSQL 17**, **Redis 7**, **MinIO (S3-compatible BlobStore)**, and **`ai4j-harness-hub`**. All secrets are injected strictly via environment variables:

```bash
export POSTGRES_PASSWORD="replace-with-strong-pg-password"
export REDIS_PASSWORD="replace-with-strong-redis-password"
export MINIO_ROOT_PASSWORD="replace-with-strong-minio-password"

docker compose -f deploy/harness-hub/docker-compose.yml up -d --build
```

:::warning Non-Superuser PostgreSQL Role Required for `FORCE RLS`
PostgreSQL superusers and roles with `BYPASSRLS` bypass Row-Level Security. Production deployments must connect `ai4j-harness-hub` using a dedicated `NOSUPERUSER NOBYPASSRLS` application role owning its schema so `ENABLE + FORCE ROW LEVEL SECURITY` is enforced on every transaction across all 13 tables.
:::

---

## 4. Smooth Idempotent H2 → PostgreSQL 15+ Migration (All 13 Tables)

When graduating from Scenario 2 (single-file H2) to Scenario 3/4 (PostgreSQL `FORCE RLS`), run the built-in `migrate` subcommand backed by `H2ToPostgresMigrator`:

```bash
export AI4J_HARNESS_PG_USER=ai4j_harness_app
export AI4J_HARNESS_PG_PASSWORD="replace-with-app-role-password"

# 1. Dry-run first: validates every table and row count, then rolls back without committing
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar migrate \
  --from-h2 "$HOME/.ai4j/harness-hub/harness-hub" \
  --to-pg "jdbc:postgresql://pg.internal:5432/ai4j_harness?currentSchema=ai4j_harness" \
  --dry-run

# 2. Execute idempotent per-tenant migration (binds app.tenant_id per transaction + ON CONFLICT DO UPDATE)
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar migrate \
  --from-h2 "$HOME/.ai4j/harness-hub/harness-hub" \
  --to-pg "jdbc:postgresql://pg.internal:5432/ai4j_harness?currentSchema=ai4j_harness"
```

Migration guarantees:

- **All 13 Harness JDBC tables migrated**: `ai4j_harness_heads`, `ai4j_harness_events`, `ai4j_harness_entities`, `ai4j_harness_leases`, `ai4j_harness_relations`, `ai4j_harness_blobs`, `ai4j_harness_nodes`, `ai4j_harness_watermarks`, `ai4j_harness_archive_index`, `ai4j_harness_tenant_roles`, `ai4j_harness_peer_inbox`, `ai4j_harness_directory_depts`, and `ai4j_harness_directory_members`.
- **`FORCE RLS` native compatibility**: Executes one atomic transaction per `tenant_id` starting with `SELECT set_config('app.tenant_id', ?, true)`, working seamlessly under a `NOSUPERUSER NOBYPASSRLS` PostgreSQL role.
- **Idempotent & verified**: Every upsert uses `ON CONFLICT (...) DO UPDATE` and prints a structured JSON `H2ToPostgresMigrationReport` to stdout (exit code `0` when verified, `2` on verification mismatch, `1` on error).
- **CLI options**: `--from-h2` (accepts `.mv.db` file path, basename, or `jdbc:h2:` URL), `--to-pg` (falls back to `AI4J_HARNESS_DB_URL`), `--h2-user` (default `sa`), `--h2-password`, `--pg-user` (`AI4J_HARNESS_PG_USER` → `AI4J_HARNESS_DB_USERNAME` → `postgres`), `--pg-password` (`AI4J_HARNESS_PG_PASSWORD` → `AI4J_HARNESS_DB_PASSWORD`), `--dry-run`, `--no-auto-init`, plus property-driven mode `--ai4j.harness.hub.migrate.enabled=true`.

---

## 5. Scenario 4: Opt-In Public Read-Only Board (`GET /api/public/harness/board`)

The public board is **disabled by default** (`ai4j.harness.hub.public-board.enabled=false`), returning HTTP `404` (`PUBLIC_BOARD_DISABLED`, `Cache-Control: no-store`).

Enable it explicitly for a single public tenant:

```bash
AI4J_HARNESS_PUBLIC_BOARD_ENABLED=true
AI4J_HARNESS_PUBLIC_BOARD_TENANT_ID=public-oss
AI4J_HARNESS_PUBLIC_BOARD_TITLE="AI4J Public Roadmap"
AI4J_HARNESS_PUBLIC_BOARD_MAX_ITEMS=100
```

Security & UI behavior:

1. **Single pinned tenant**: `HarnessPublicBoardService` always opens the configured `public-board.tenant-id` on the server side—caller tenant overrides and write operations are never accepted.
2. **Strict allowlist sanitization**: Exposes only `{ enabled, title, tenantId, generatedAtEpochMs, summary, works, tasks }` (`works`: `id, title, status, updatedAtEpochMs`; `tasks`: `id, workId, title, status, priority, updatedAtEpochMs`; `max-items` clamped to `1..1000`). Never leaks `metadata`, PII, credentials, `PeerInbox`, `Escalation`, or `Fleet` node secrets.
3. **Automatic same-origin Web GUI rendering**: When opened in a browser, `AppEntryGate` probes `/api/auth/methods` and `/api/public/harness/board`, mounts `WebHostedHubShell`, and shows `PublicHarnessBoardView` by default; maintainers click **Sign in to Console** (`public-board-sign-in-btn`) to transition to `CenterAuthShell`.

---

## 6. Configuration Reference & Observability Probes

### 6.1 `ai4j.harness.hub.*` Properties & Environment Variables

| Property (`application.yml`) | Environment Variable | Default | Description |
| :--- | :--- | :--- | :--- |
| `server.port` | `AI4J_HARNESS_HUB_PORT` | `8080` | HTTP port |
| `spring.threads.virtual.enabled` | `SPRING_THREADS_VIRTUAL_ENABLED` | `true` | Virtual threads on Boot 3.2+/4.x + JDK 21+ (ignored safely on Boot 2.x) |
| `ai4j.harness.mode` | `AI4J_HARNESS_MODE` | `center` | Control plane mode |
| `ai4j.harness.multi-tenant` | `AI4J_HARNESS_MULTI_TENANT` | `false` | `false` for Scenario 2; set `true` for Scenario 3/4 multi-tenant |
| `ai4j.harness.default-tenant-id` | `AI4J_HARNESS_DEFAULT_TENANT_ID` | `default` | Default tenant ID in single-tenant mode |
| `ai4j.harness.auto-initialize-schema` | `AI4J_HARNESS_AUTO_INITIALIZE_SCHEMA` | `true` | Auto-create schema & verify `FORCE RLS` (set `false` when DBA-managed) |
| `ai4j.harness.hub.data-dir` | `AI4J_HARNESS_HUB_DATA_DIR` | `${user.home}/.ai4j/harness-hub` | Single-file H2 and local blob directory |
| `ai4j.harness.hub.db.url` | `AI4J_HARNESS_DB_URL` | empty (uses H2) | Set `jdbc:postgresql://...` to switch to PostgreSQL |
| `ai4j.harness.hub.db.username` / `password` | `AI4J_HARNESS_DB_USERNAME` / `AI4J_HARNESS_DB_PASSWORD` | empty | Database credentials (`spring.datasource.*` takes precedence if set) |
| `ai4j.harness.hub.db.max-pool-size` / `min-idle` / `connection-timeout-ms` | `AI4J_HARNESS_DB_MAX_POOL_SIZE` / `MIN_IDLE` / `CONNECTION_TIMEOUT_MS` | `16` / `2` / `10000` | HikariCP pool tuning |
| `ai4j.harness.hub.auth.local-enabled` | `AI4J_HARNESS_HUB_LOCAL_AUTH_ENABLED` | `true` | Single-tenant zero-config `auth-local` toggle (inactive when `multi-tenant=true`) |
| `ai4j.harness.hub.auth.static-token` | `AI4J_HARNESS_HUB_LOCAL_TOKEN` | empty | Optional static bearer/login token required by `auth-local` |
| `ai4j.harness.hub.auth.owner-principal-id` / `owner-display-name` | `AI4J_HARNESS_HUB_OWNER_ID` / `AI4J_HARNESS_HUB_OWNER_NAME` | `local-owner` / `Local Owner` | Local single-owner principal identity |
| `ai4j.harness.hub.ui.enabled` | `AI4J_HARNESS_HUB_UI_ENABLED` | `true` | Same-origin Web GUI hosting toggle (`--no-ui` sets `false`) |
| `ai4j.harness.hub.ui.static-dir` | `AI4J_HARNESS_HUB_UI_DIR` | empty | External `ai4j-desktop/dist` directory (falls back to `classpath:/static/`) |
| `ai4j.harness.hub.public-board.enabled` | `AI4J_HARNESS_PUBLIC_BOARD_ENABLED` | `false` | Scenario 4 opt-in public board switch |
| `ai4j.harness.hub.public-board.tenant-id` | `AI4J_HARNESS_PUBLIC_BOARD_TENANT_ID` | `default` | Single tenant pinned to the public board |
| `ai4j.harness.hub.public-board.title` / `max-items` | `AI4J_HARNESS_PUBLIC_BOARD_TITLE` / `AI4J_HARNESS_PUBLIC_BOARD_MAX_ITEMS` | `AI4J Harness Public Board` / `100` | Public board title and item cap (`1..1000`) |

### 6.2 Actuator Health Probes & Prometheus Metrics

`ai4j-harness-hub` exposes only `health` and `prometheus` with `management.endpoint.health.show-details=never`:

- **Liveness**: `GET /actuator/health/liveness`
- **Readiness**: `GET /actuator/health/readiness` (used by Docker `HEALTHCHECK`, Kubernetes probes, and `ai4j-cli hub start`)
- **Prometheus**: `GET /actuator/prometheus`, exporting `ai4j_harness_hub_status` with non-sensitive metadata tags (`storage_mode`, `dialect`, `ui_enabled`, `public_board_enabled`)

---

## 7. Next Steps

1. [Harness Center PostgreSQL Multi-Tenant Architecture & Deployment Guide](/docs/agent/harness-center-postgresql-deployment)
2. [AI4J Studio Distributed Control Plane Operations Guide (Desktop GUI & OpenTUI)](/docs/products/coding-agent/studio-distributed-ops)
3. [`do-anything` (`da`) Cross-Layer E2E Acceptance Suite & CI Gate](/docs/production/da-cross-layer-e2e-acceptance)
4. [Auth Plugin Matrix & Device Invite Approval Enrollment](/docs/extending/plugins/auth-plugins-and-node-enrollment)

---
title: ai4j-harness-hub Standalone Control Plane, M2 Dispatch & 4-Scenario Deployment Guide
description: Complete deployment and operations guide for the official standalone pure-center control plane ai4j-harness-hub across Scenarios 1 to 4, covering GHCR multi-arch OCI images (linux/amd64, linux/arm64), JDK 21 -Psb3 Fat JAR releases, single-file H2, PostgreSQL 15+ FORCE RLS, multi-replica stateless HA (--profile ha) with tenant-isolated Redis SSE fan-out, Kubernetes Helm v3 Chart, Prometheus alerts and Grafana dashboard templates, 13-table H2-to-PostgreSQL migration, agent.json / squad.json identity packages, capability-tag dispatch, independent review dispatch, atomic recovery, and Studio Desktop & OpenTUI control planes.
tags: [concept, harness, hub, postgresql, h2, redis, docker, kubernetes, helm, dispatch, deployment]
---

# `ai4j-harness-hub` Standalone Control Plane, M2 Dispatch & 4-Scenario Deployment Guide

`ai4j-harness-hub` is the **official standalone pure-center control plane** for `ai4j-harness` (analogous to JupyterHub: zero Hub installation is needed for single-machine usage, and the Hub is introduced only when coordinating across multiple machines or teams).

It reuses the full `ai4j-spring-boot-starter` control plane (REST, SSE, RBAC, Fleet onboarding, declarative identity packages, dispatch, review, and recovery) while strictly enforcing a **zero local execution boundary**—the Hub never executes Tasks, Workers, or Agents inside its own process. Both `maven-enforcer-plugin` (`enforce-hub-boundaries`) during Maven `validate` and `HarnessHubBoundaryArchitectureTest` permanently ban direct or transitive dependencies on `ai4j-coding`, `ai4j-cli`, `ai4j-sandbox`, `ai4j-plugin-codeact`, and `ai4j-plugin-sandbox-docker`.

:::tip Standalone Hub vs Embedded Starter
- **Standalone out-of-the-box deployment**: Run `ai4j-harness-hub` (GitHub Release executable Fat JAR, official multi-arch container image `ghcr.io/lnyo-cly/ai4j-harness-hub`, or the official Kubernetes Helm v3 Chart).
- **Embedded inside an existing Spring Boot application**: Add `ai4j-spring-boot-starter` to reuse your host `DataSource` and identity stack; see [Harness Center PostgreSQL Multi-Tenant Architecture & Deployment Guide](/docs/agent/harness-center-postgresql-deployment).
:::

---

## 1. Trust-Ladder Evolution Across 4 Scenarios

Start lightweight on a single laptop and evolve smoothly without changing core Harness contracts:

| Scenario | Topology & Audience | `ai4j-harness-hub` Needed? | Default Storage & Auth | Execution Boundary & Code Sync |
| :--- | :--- | :--- | :--- | :--- |
| **Scenario 1: Single Machine** | One developer running concurrent local Agents | **No** (pure Java 8 `ai4j-cli`, zero Spring) | Local `.ai4j/harness/` file ledger | Local machine executes directly |
| **Scenario 2: Personal Multi-Machine** | Primary laptop A hosts Hub + primary execution alongside laptops B/C | **On-demand local launch** (`ai4j-cli hub start` or Studio `LocalHubCard`) | Zero-install single-file **H2** (`MODE=PostgreSQL`) + `auth-local` | Dual process on laptop A (local Hub pure coordinator + local `ai4j-cli` Edge tagged `primary,local`); code syncs via Git |
| **Scenario 3: Enterprise Pure Center** | Company server governing workstations / CI Edge workers | **Standalone server** (single replica or `--profile ha` multi-replica stateless cluster; never attach local Edge) | **PostgreSQL 15/17 `FORCE RLS`** (`NOSUPERUSER NOBYPASSRLS`) + Redis 7 (SSE fan-out & wake-up) + MinIO/S3 + Sa-Token / OIDC / Directory | Hub only persists ledger, packages, approvals, and leases; approved remote Edge nodes execute all tasks |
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

# Peer laptop B / C after issuing an invite & approving the node in the console (e.g., tagged java,review)
ai4j-cli serve --fleet-center http://<lan-ip>:8080 --fleet-token <NODE_TOKEN> --fleet-node-id laptop-b --fleet-tags java,review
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

## 3. Scenario 3: Enterprise PostgreSQL 15+ `FORCE RLS` & Multi-Replica Stateless HA

### 3.1 Java 8 Source Baseline, GHCR Multi-Arch OCI & Fat JAR Release Pipeline

`ai4j-harness-hub` maintains the repository's **Java 8 source baseline** (verified by `animal-sniffer` and compatible with Spring Boot 2.7, 3.4, and 4.2), while the official production image (`deploy/harness-hub/Dockerfile`) uses a cross-arch-optimized (`FROM --platform=$BUILDPLATFORM`) 3-stage build:

1. **`ui-builder` (`FROM --platform=$BUILDPLATFORM oven/bun:1-alpine`)**: Builds the same-origin `ai4j-desktop/dist` static bundle natively on the host builder architecture;
2. **`java-builder` (`FROM --platform=$BUILDPLATFORM maven:3.9.9-eclipse-temurin-21`)**: Packages `ai4j-harness-hub-*-exec.jar` with `-Psb3` (Spring Boot `3.4.5`);
3. **`runtime` (`FROM eclipse-temurin:21-jre-alpine`)**: Produces native `linux/amd64` and `linux/arm64` runtime images as non-root `ai4j` (uid `10001`) with `SPRING_THREADS_VIRTUAL_ENABLED=true` enabled by default and a built-in `HEALTHCHECK` polling `GET /actuator/health/readiness`.

The official release workflow **`.github/workflows/release-harness-hub.yml`** automates publishing on `hub-v*` tags and supports manual `workflow_dispatch` runs (default `dry_run: true`):

- **Pre-release & PR validation (`validate-deploy-assets`)**: Runs `helm lint --strict`, renders and asserts 3 Helm deployment profiles (HA PG+Redis, full production Ingress/HPA/PDB/ServiceMonitor/S3, and single-replica H2 dev), validates Prometheus/Grafana observability assets, checks `docker compose --profile ha config -q`, and enforces a zero-hardcoded-credential scan across `deploy/harness-hub/**`;
- **Multi-arch GHCR OCI publishing (`build-and-push-oci`)**: Builds and pushes `ghcr.io/lnyo-cly/ai4j-harness-hub:<version>` (`linux/amd64`, `linux/arm64`, plus `:latest` for stable tags);
- **Fat JAR + `SHA256SUMS` GitHub Release (`build-hub-fat-jar` → `publish-github-release`)**: Runs `-Psb3` tests and attaches `ai4j-harness-hub-<version>.jar` + `SHA256SUMS` to the GitHub Release.

```bash
# Pull the official multi-arch OCI container image
docker pull ghcr.io/lnyo-cly/ai4j-harness-hub:latest
```

### 3.2 Single-Replica & Multi-Replica HA Docker Compose (`--profile ha`)

`deploy/harness-hub/docker-compose.yml` orchestrates **PostgreSQL 17**, **Redis 7**, **MinIO (S3-compatible BlobStore)**, and **`ai4j-harness-hub`** (defaulting to `ghcr.io/lnyo-cly/ai4j-harness-hub:latest`, overridable via `AI4J_HARNESS_HUB_IMAGE` or built locally with `--build`). All secrets are injected strictly via environment variables:

```bash
export POSTGRES_PASSWORD="replace-with-strong-pg-password"
export REDIS_PASSWORD="replace-with-strong-redis-password"
export MINIO_ROOT_PASSWORD="replace-with-strong-minio-password"

# Single replica (port 8080)
docker compose -f deploy/harness-hub/docker-compose.yml up -d

# Multi-replica stateless HA (--profile ha launches ai4j-harness-hub:8080 + harness-hub-2:8081)
docker compose -f deploy/harness-hub/docker-compose.yml --profile ha up -d
```

:::warning Non-Superuser PostgreSQL Role Required for `FORCE RLS`
PostgreSQL superusers and roles with `BYPASSRLS` bypass Row-Level Security. Production deployments must connect `ai4j-harness-hub` using a dedicated `NOSUPERUSER NOBYPASSRLS` application role owning its schema so `ENABLE + FORCE ROW LEVEL SECURITY` is enforced on every transaction across all 13 tables.
:::

### 3.3 Multi-Replica Tenant-Isolated Redis SSE Fan-Out & Graceful Degradation

Running multiple stateless `ai4j-harness-hub` replicas behind an L7 load balancer does **not** require sticky SSE sessions. Whenever any replica commits a ledger event or PeerInbox message, `HarnessSseFanoutBridge` (backed by `RedisHarnessSseFanout` in `ai4j-plugin-redis`) broadcasts it across all replicas:

- **Tenant-Isolated Pub/Sub Channels**: Replicas publish zero-credential JSON envelopes `{ replicaId, tenantId, publishedAtEpochMs, events }` to `<ai4j.harness.redis.sse-key-prefix>tenant:<tenantId>:sse` (default `ai4j:harness:sse:tenant:<tenantId>:sse`) and subscribe to `tenant:*:sse`. Incoming frames are validated fail-closed: any payload whose channel tenant does not strictly equal the envelope `tenantId` is rejected and counted in `rejectedCrossTenantCount`.
- **Self-Echo Suppression & Per-Subscriber Deduplication**: Each replica drops echo frames matching its own `replicaId`. `HarnessCenterSseHub` enforces per-subscriber monotonic `seq` ordering for durable ledger events plus a 512-entry `eventId` deduplication ring for synthetic events (e.g., `peer.message_received`, `fleet.node_approved`), preventing duplicate frames or re-broadcast storms.
- **Automatic Outage Degradation & Recovery**:
  - When Redis is disabled (`ai4j.harness.redis.enabled=false` or `sse-fanout-enabled=false`), the Hub operates cleanly in **`LOCAL_ONLY`** mode.
  - When Redis is connected, the Hub operates in **`REDIS_PUBSUB`** mode.
  - During a Redis outage, fan-out publishing never throws to HTTP callers: the Hub transitions to **`REDIS_DEGRADED`**, keeps local SSE delivery uninterrupted, re-attaches subscriptions once Redis responds, and automatically returns to **`REDIS_PUBSUB`**.

Redis SSE fan-out properties (`ai4j.harness.redis.*`):

| Property (`application.yml`) | Environment Variable | Default | Description |
| :--- | :--- | :--- | :--- |
| `ai4j.harness.redis.enabled` | `AI4J_HARNESS_REDIS_ENABLED` | `false` | Enables Redis tenant wake-up and multi-replica SSE fan-out |
| `ai4j.harness.redis.host` / `port` | `AI4J_HARNESS_REDIS_HOST` / `PORT` | `127.0.0.1` / `6379` | Redis host and port |
| `ai4j.harness.redis.password` / `database` / `ssl` | `AI4J_HARNESS_REDIS_PASSWORD` / `DATABASE` / `SSL` | empty / `0` / `false` | Redis authentication, database index, and TLS toggle |
| `ai4j.harness.redis.sse-fanout-enabled` | `AI4J_HARNESS_REDIS_SSE_FANOUT_ENABLED` | `true` | Enables cross-replica tenant-isolated Redis Pub/Sub SSE fan-out |
| `ai4j.harness.redis.sse-key-prefix` | `AI4J_HARNESS_REDIS_SSE_KEY_PREFIX` | `ai4j:harness:sse:` | Pub/Sub channel prefix (`<prefix>tenant:<tenantId>:sse`) |

### 3.4 Production Kubernetes Deployment (Helm v3 Chart)

The repository ships a `helm lint --strict`-verified Helm v3 Chart at `deploy/harness-hub/charts/ai4j-harness-hub/` built around a hardened stateless HA posture:

- **Security & Stateless HA Defaults**: `replicaCount: 2`, `SPRING_THREADS_VIRTUAL_ENABLED: "true"`, non-root pod security (`runAsNonRoot: true`, `runAsUser: 10001`, `runAsGroup: 10001`, `fsGroup: 10001`, `seccompProfile: RuntimeDefault`), `readOnlyRootFilesystem: true`, `allowPrivilegeEscalation: false`, `capabilities.drop: ["ALL"]`, writable `emptyDir` mounts at `/tmp` and `/var/lib/ai4j/harness-hub` (optional PVC via `persistence.enabled=true` for single-replica H2 dev; `hub.blob.localDir` defaults to empty so local blobs automatically follow `hub.dataDir`).
- **Zero Hardcoded Credentials**: Database, Redis, S3, and static local-auth secrets are mounted strictly from a pre-existing Kubernetes Secret referenced via `secrets.existingSecret` (`db-password`, `redis-password`, `blob-access-key`, `blob-secret-key`, `local-auth-token`; mount custom auth plugin environment variables such as OIDC/Sa-Token via `extraEnv` or `extraEnvFrom`).
- **SSE-Safe Ingress & Operational Controls**: Ingress enables `nginx.ingress.kubernetes.io/proxy-buffering: "off"`, `proxy-read-timeout: "3600"`, `proxy-send-timeout: "3600"`, and `proxy-http-version: "1.1"` by default; optional `HorizontalPodAutoscaler` (`autoscaling/v2`), `PodDisruptionBudget` (`policy/v1`), and Prometheus Operator `ServiceMonitor` (`monitoring.coreos.com/v1` with `spec.namespaceSelector.matchNames` for cross-namespace scraping of `/actuator/prometheus`) are toggleable via values.

```bash
# 1. Create the external Kubernetes Secret first (never place plaintext secrets in values.yaml)
kubectl create namespace ai4j-hub
kubectl -n ai4j-hub create secret generic ai4j-harness-hub-secrets \
  --from-literal=db-password="${POSTGRES_PASSWORD}" \
  --from-literal=redis-password="${REDIS_PASSWORD}" \
  --from-literal=blob-access-key="${S3_ACCESS_KEY}" \
  --from-literal=blob-secret-key="${S3_SECRET_KEY}"

# 2. Deploy production HA profile (PG FORCE RLS + Redis 7 SSE + S3 + SSE Ingress + HPA/PDB/ServiceMonitor)
helm upgrade --install ai4j-harness-hub deploy/harness-hub/charts/ai4j-harness-hub \
  --namespace ai4j-hub \
  --set image.tag="2.8.2" \
  --set secrets.existingSecret="ai4j-harness-hub-secrets" \
  --set hub.storage.dbUrl="jdbc:postgresql://pg.internal:5432/ai4j_harness" \
  --set hub.storage.dbUsername="ai4j_hub" \
  --set hub.redis.host="redis.internal" \
  --set hub.blob.type="s3" \
  --set hub.blob.endpoint="https://s3.internal:9000" \
  --set ingress.enabled=true \
  --set ingress.className="nginx" \
  --set ingress.hosts[0].host="hub.example.com" \
  --set ingress.hosts[0].paths[0].path="/" \
  --set ingress.hosts[0].paths[0].pathType="Prefix" \
  --set autoscaling.enabled=true \
  --set podDisruptionBudget.enabled=true \
  --set serviceMonitor.enabled=true

# 3. Single-replica H2 dev/sandbox profile (no external PG or Redis required)
helm upgrade --install ai4j-harness-hub-dev deploy/harness-hub/charts/ai4j-harness-hub \
  --namespace ai4j-hub-dev --create-namespace \
  --set replicaCount=1 \
  --set hub.storage.mode="h2" \
  --set hub.redis.enabled=false \
  --set hub.multiTenant=false \
  --set hub.auth.localEnabled=true \
  --set persistence.enabled=true
```

---

## 4. M2 Declarative Identity Packages (`agent.json` / `squad.json`)

`ai4j-harness-hub` validates, versions, and persists declarative Agent and Squad identity packages directly in the existing `ai4j_harness_entities` table (`AGENT_BLUEPRINT` and `SQUAD_PACKAGE`)—requiring **zero DDL changes** and automatically inheriting PostgreSQL `FORCE RLS` and 13-table H2 → PostgreSQL migration.

### 4.1 `agent.json` (`agent-package/v1`) & `squad.json` (`squad-package/v1`) Schema

```json
// agent.json (schema: agent-package/v1)
{
  "schema": "agent-package/v1",
  "name": "reviewer-pro",
  "displayName": "Independent Reviewer",
  "role": "reviewer",
  "model": "gpt-4.1",
  "systemPrompt": "Review submissions strictly against tests and invariants.",
  "description": "Independent code review agent",
  "scopeKey": "repo/ai4j-sdk",
  "reviewEligible": true,
  "requiredTags": ["java", "review"],
  "capabilities": ["code-review", "verification"],
  "allowedTools": ["read", "grep", "glob"],
  "metadata": {}
}
```

```json
// squad.json (schema: squad-package/v1)
{
  "schema": "squad-package/v1",
  "name": "core-delivery-squad",
  "displayName": "Core Delivery Squad",
  "description": "Leader + Java coder + independent reviewer squad",
  "scopeKey": "repo/ai4j-sdk",
  "leaderAgentId": "lead-architect",
  "memberAgentIds": ["coder-java", "reviewer-pro"],
  "requiredTags": ["java"],
  "defaultLeaderTurnBudget": 4,
  "reviewPolicy": "independent-required",
  "metadata": {}
}
```

Validation & versioning invariants (`IdentityPackageService` & `PackageSecretScanner`):

1. **Zero-Credential Secret Scanning**: `PackageSecretScanner` and `ZeroCredentialGuard` recursively scan all keys and string values, rejecting plaintext model API keys (`sk-*`), Git PATs (`ghp_*`, `github_pat_*`, `glpat-*`), PEM private keys, credential-embedded URLs, and forbidden field names (`apiKey`, `gitToken`, `sshPrivateKey`, etc.) with `zeroCredentialViolation: true` and HTTP `400 ZERO_CREDENTIAL_VIOLATION`.
2. **Naming & Referential Integrity**: Package names must match `^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$`; Squad manifests require `defaultLeaderTurnBudget` in `1..100` and verify that `leaderAgentId` and every entry in `memberAgentIds` refer to active installed Agent packages in the same tenant.
3. **Versioned Activation**: Each install assigns `<name>@v<N>` with a SHA-256 `packageDigest`, atomically deactivates previous active versions, and appends a `package.installed` event.

### 4.2 Identity Package REST API & `ai4j-cli` Commands

| Operation | REST Endpoint (base `/api/harness`) | `ai4j-cli` Command (`harness` / `hub` aliases) |
| :--- | :--- | :--- |
| Validate Agent package | `POST /packages/agents/validate` | `ai4j-cli harness agent validate --source <file-or-dir> [--local] [--json]` |
| Install Agent package | `POST /packages/agents/install` (`Idempotency-Key` required) | `ai4j-cli harness agent install --source <file-or-dir> [--center <url>] [--tenant <id>] [--token <tok>] [--json]` |
| List active Agent packages | `GET /packages/agents[?scope=...]` | `ai4j-cli harness agent list [--scope <scope>] [--json]` |
| Inspect Agent versions | `GET /packages/agents/{name}` | `ai4j-cli harness agent inspect <name> [--json]` |
| Validate Squad package | `POST /packages/squads/validate` | `ai4j-cli harness squad validate --source <file-or-dir> [--local] [--json]` |
| Install Squad package | `POST /packages/squads/install` (`Idempotency-Key` required) | `ai4j-cli harness squad install --source <file-or-dir> [--json]` |
| List active Squad packages | `GET /packages/squads[?scope=...]` | `ai4j-cli harness squad list [--scope <scope>] [--json]` |
| Inspect Squad versions | `GET /packages/squads/{name}` | `ai4j-cli harness squad inspect <name> [--json]` |

---

## 5. M2 Capability-Tag Dispatch, Independent Review & Atomic Recovery

### 5.1 Hub → Edge Capability-Tag Dispatch

- **Live Candidate Preview**: `GET /api/harness/dispatch/candidates` (`scope`, `agentId`, `squadId`, `targetNodeId`, `requiredTags`, `excludedNodeIds`, `staleNodeThresholdMs`) merges required tags from Squad, Agent, and request parameters, evaluates every Fleet node for `ACTIVE` status, heartbeat freshness, tag coverage, and remaining concurrency slots, and returns ranked candidates with explicit `mismatchReasons`.
- **Dispatch Execution**: `POST /api/harness/dispatch` (`Idempotency-Key` required) resolves optional `agentId`/`squadId`, merges `requiredTags` and default `targetModel`, fails fast with HTTP `409 NO_ELIGIBLE_NODE` when `requireEligibleNode=true` and no node matches, or enqueues a `READY` execution, appends `execution.dispatched`, and publishes a tenant wake signal.

```bash
# Preview eligible Edge nodes without creating an execution
ai4j-cli harness dispatch --agent coder-java --tags java,backend --candidates-only --json

# Dispatch a capability-tagged execution to eligible Edge nodes
ai4j-cli harness dispatch --task task-001 --agent coder-java --tags java,backend --require-eligible-node --json
```

### 5.2 Automatic Independent Review Dispatch (`dispatch-review`)

Once a task is submitted (`IN_REVIEW`), `POST /api/harness/tasks/{taskId}/dispatch-review` (or `ai4j-cli harness dispatch-review <taskId>`) creates an independent `executionKind = "REVIEW"` execution:

1. **Digest Binding & Idempotent Reuse**: Binds `(taskId, submissionId, submissionDigest)`. Re-calling `dispatch-review` for the same digest while a `READY`/`RUNNING` review execution exists returns `alreadyDispatched: true` without creating duplicates.
2. **Two-Layer Self-Review Enforcement**:
   - **Dispatch-Time Guard**: Requesting the implementation submitter/agent as `reviewerAgentId`, or targeting the implementation node under `strictNodeIsolation=true`, fails immediately with **HTTP `409 SELF_REVIEW_FORBIDDEN`**.
   - **Claim-Time Lease Guard**: `excludedActors` (submitter + implementation worker/agent) and `excludedNodeIds` (implementation node under `strictNodeIsolation=true` or when another eligible node exists) are persisted on the `REVIEW` execution; `HarnessLeaseCoordinator.claimNextExecution` refuses claims from excluded nodes/actors even if they advertise the `review` tag.
3. **Review-Aware `ai4j-cli` Edge**: When a remote `ai4j-cli` Edge claims an execution with `executionKind = "REVIEW"`, `EdgeReviewExecutionContext` surfaces `reviewSubmissionId`, `reviewSubmissionDigest`, `agentId`, `squadId`, and checkpoint metadata to the Edge runner.

```bash
ai4j-cli harness dispatch-review task-001 \
  --reviewer reviewer-pro \
  --strict-node-isolation \
  --require-eligible-node \
  --json
```

### 5.3 Atomic Disconnected-Node Recovery (`recover-dispatch`) & `409 EPOCH_FENCED`

When an Edge node disconnects, is revoked, or lets a lease expire, operators can atomically recover either one execution or all stale tenant dispatches:

- **Single Execution Recovery**: `POST /api/harness/executions/{executionId}/recover` (`Idempotency-Key` required) with `mode: "REQUEUE" | "REASSIGN" | "MARK_UNKNOWN"`, optional optimistic preconditions (`expectedVersion`, `expectedLeaseId`, `expectedFencingToken`), and `force`.
- **Tenant-Wide Stale Sweep**: `POST /api/harness/dispatch/recover` (`Idempotency-Key` required) scans `RUNNING` executions whose lease expired or whose assigned node exceeded `staleNodeThresholdMs` (default `60000`) or is `REVOKED`/`UNREGISTERED`.
- **Monotonic Fencing Protection**: Recovery atomically releases the displaced lease (`released_at > 0`) while preserving monotonic `fencing_token` history, cancels open waits, appends `dispatch.recovered`, and requeues the execution as `READY`. A replacement Edge claims it with a **strictly incremented** `fencingToken`; if the displaced stale worker later calls `POST /api/harness/edge/outcome` or `POST /api/harness/edge/heartbeat` with its old lease/token, the Hub rejects it with **HTTP `409 EPOCH_FENCED`**.

```bash
# Atomically recover and requeue a single execution
ai4j-cli harness recover-dispatch exec-001 --mode REQUEUE --force --reason "edge disconnected" --json

# Sweep stale executions across the tenant
ai4j-cli harness recover-dispatch --mode REQUEUE --stale-threshold-ms 60000 --json
```

---

## 6. AI4J Studio `Dispatch` & `PeerInbox` Control Plane Panels

After signing in to `CenterOpsPanel` (either via native AI4J Studio Desktop or the same-origin Web GUI hosted by `ai4j-harness-hub`), the sub-tab bar exposes four tabs: **Ledger**, **Fleet**, **Dispatch**, and **Peer Inbox**.

### 6.1 `Dispatch` Tab (`center-subtab-dispatch`)

1. **Declarative Identity Packages**: Lists active Agent and Squad packages (click any item to inspect version counts and active model/leader summary; auto-refreshes on `package.installed` SSE frames). Click **Validate / Install Package** to switch between `agent.json` and `squad.json`, load templates or paste custom manifests, run **Validate** (schema, digest, and Zero-Credential checks), and click **Install Package**.
2. **Capability-Tag Dispatch**: Enter `taskId`, optional Agent/Squad package, comma-separated `requiredTags`, optional target node/model, and summary; click **Preview Candidates** to inspect each node's `Eligible` / `Mismatch` / `Stale` status and free concurrency slots before clicking **Dispatch**.
3. **Independent Review & Recovery**: Lists all `IN_REVIEW` tasks with optional `reviewerAgentId` and **Strict node isolation** toggle for one-click `dispatch-review`, alongside single-execution **Recover** actions and tenant-wide **Recover Stale (Tenant)** with fenced-lease and stale-node summaries.

### 6.2 `PeerInbox` Tab (`center-subtab-peers`)

1. **Compose & Send**: Send tenant-isolated messages (`recipientActorId`, optional `topic`, `correlationId`, and zero-credential `body`) persisted to `ai4j_harness_peer_inbox` with live `peer.message_received` SSE push.
2. **Filter, Inline Reply & Acknowledge**: Filter by recipient, status (`UNREAD`, `ACKNOWLEDGED`, `REPLIED`, `EXPIRED`), `correlationId`, and `includeExpired` with cursor pagination; auto-syncs via SSE on `peer.message_received`. Click **Acknowledge** on `UNREAD` messages or expand inline **Reply** to send correlated responses preserving `replyToMessageId`.

---

## 7. Smooth Idempotent H2 → PostgreSQL 15+ Migration (All 13 Tables)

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

- **All 13 Harness JDBC tables migrated**: `ai4j_harness_heads`, `ai4j_harness_events`, `ai4j_harness_entities` (including M2 `AGENT_BLUEPRINT` and `SQUAD_PACKAGE`), `ai4j_harness_leases`, `ai4j_harness_relations`, `ai4j_harness_blobs`, `ai4j_harness_nodes`, `ai4j_harness_watermarks`, `ai4j_harness_archive_index`, `ai4j_harness_tenant_roles`, `ai4j_harness_peer_inbox`, `ai4j_harness_directory_depts`, and `ai4j_harness_directory_members`.
- **`FORCE RLS` native compatibility**: Executes one atomic transaction per `tenant_id` starting with `SELECT set_config('app.tenant_id', ?, true)`, working seamlessly under a `NOSUPERUSER NOBYPASSRLS` PostgreSQL role.
- **Idempotent & verified**: Every upsert uses `ON CONFLICT (...) DO UPDATE` and prints a structured JSON `H2ToPostgresMigrationReport` to stdout (exit code `0` when verified, `2` on verification mismatch, `1` on error).
- **CLI options**: `--from-h2` (accepts `.mv.db` file path, basename, or `jdbc:h2:` URL), `--to-pg` (falls back to `AI4J_HARNESS_DB_URL`), `--h2-user` (default `sa`), `--h2-password`, `--pg-user` (`AI4J_HARNESS_PG_USER` → `AI4J_HARNESS_DB_USERNAME` → `postgres`), `--pg-password` (`AI4J_HARNESS_PG_PASSWORD` → `AI4J_HARNESS_DB_PASSWORD`), `--dry-run`, `--no-auto-init`, plus property-driven mode `--ai4j.harness.hub.migrate.enabled=true`.

---

## 8. Scenario 4: Opt-In Public Read-Only Board (`GET /api/public/harness/board`)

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

## 9. Configuration Reference & Observability Probes

### 9.1 `ai4j.harness.hub.*` & `ai4j.harness.redis.*` Properties Reference

| Property (`application.yml`) | Environment Variable | Default | Description |
| :--- | :--- | :--- | :--- |
| `server.port` | `AI4J_HARNESS_HUB_PORT` | `8080` | HTTP port |
| `spring.threads.virtual.enabled` | `SPRING_THREADS_VIRTUAL_ENABLED` | `true` | Virtual threads on Boot 3.2+/4.x + JDK 21+ (ignored safely on Boot 2.x) |
| `ai4j.harness.mode` | `AI4J_HARNESS_MODE` | `center` | Control plane mode |
| `ai4j.harness.multi-tenant` | `AI4J_HARNESS_MULTI_TENANT` | `false` | `false` for Scenario 2; set `true` for Scenario 3/4 multi-tenant |
| `ai4j.harness.default-tenant-id` | `AI4J_HARNESS_DEFAULT_TENANT_ID` | `default` | Default tenant ID in single-tenant mode |
| `ai4j.harness.auto-initialize-schema` | `AI4J_HARNESS_AUTO_INITIALIZE_SCHEMA` | `true` | Auto-create schema & verify `FORCE RLS` (set `false` when DBA-managed) |
| `ai4j.harness.redis.enabled` | `AI4J_HARNESS_REDIS_ENABLED` | `false` | Enables Redis tenant wake-up & multi-replica SSE fan-out |
| `ai4j.harness.redis.sse-fanout-enabled` | `AI4J_HARNESS_REDIS_SSE_FANOUT_ENABLED` | `true` | Enables Redis Pub/Sub SSE fan-out when Redis is enabled |
| `ai4j.harness.redis.sse-key-prefix` | `AI4J_HARNESS_REDIS_SSE_KEY_PREFIX` | `ai4j:harness:sse:` | Tenant-isolated SSE Pub/Sub channel prefix |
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

### 9.2 Actuator Health Probes, Prometheus Alerts & Grafana Dashboard

`ai4j-harness-hub` exposes only `health` and `prometheus` with `management.endpoint.health.show-details=never`:

- **Liveness**: `GET /actuator/health/liveness`
- **Readiness**: `GET /actuator/health/readiness` (used by Docker `HEALTHCHECK`, Kubernetes startup/readiness probes, and `ai4j-cli hub start`)
- **Prometheus**: `GET /actuator/prometheus`, exporting non-sensitive runtime gauges and JVM/HTTP/pool metrics:
  - `ai4j_harness_hub_status` with capability metadata tags (`storage_mode`, `dialect`, `ui_enabled`, `public_board_enabled`, `sse_fanout_mode`=`LOCAL_ONLY|REDIS_PUBSUB|REDIS_DEGRADED`)
  - `ai4j_harness_hub_sse_subscribers` (active tenant-isolated SSE subscribers connected to this Hub replica)
  - `ai4j_harness_hub_sse_fanout_degraded` (live scrape-evaluated Redis SSE degradation gauge: `1` = `REDIS_DEGRADED`, `0` = healthy/local)
  - Standard Spring Boot / HikariCP / JVM metrics (with `management.metrics.distribution.percentiles-histogram.http.server.requests=true` enabled so `http_server_requests_seconds_bucket` histograms are exported): `http_server_requests_seconds_*`, `hikaricp_connections_*`, `jvm_memory_used_bytes`, `jvm_gc_pause_seconds_*`, `jvm_threads_live_threads`

Ready-to-deploy observability templates are included under `deploy/harness-hub/observability/`:

- **`deploy/harness-hub/observability/prometheus-alerts.yaml`**: `monitoring.coreos.com/v1` `PrometheusRule` defining 7 operational alerts: `Ai4jHarnessHubDown`, `Ai4jHarnessHubNoReadyReplicas`, `Ai4jHarnessHubRedisSseDegraded` (`ai4j_harness_hub_sse_fanout_degraded == 1`), `Ai4jHarnessHubHighHttp5xxRate`, `Ai4jHarnessHubHighP95Latency` (backed by `http_server_requests_seconds_bucket`, excluding `/actuator.*` and long-lived SSE streams), `Ai4jHarnessHubHikariPoolSaturation`, and `Ai4jHarnessHubHighHeapUsage`.
- **`deploy/harness-hub/observability/grafana-dashboard.json`**: Importable Grafana dashboard tracking active Hub replicas, per-replica `ai4j_harness_hub_sse_subscribers`, live `ai4j_harness_hub_sse_fanout_degraded` & `ai4j_harness_hub_status`, HTTP throughput & P50/P95 latency (with zero-5xx `0%` fallback), HikariCP pool utilization, JVM heap usage, GC pause rate, and live threads.

---

## 10. Next Steps

1. [Harness Center PostgreSQL Multi-Tenant Architecture & Deployment Guide](/docs/agent/harness-center-postgresql-deployment)
2. [AI4J Studio Distributed Control Plane Operations Guide (Desktop GUI & OpenTUI)](/docs/products/coding-agent/studio-distributed-ops) (including Desktop & OpenTUI 6-section dual-pane `5:Dispatch` / `6:Peers` and `/packages` / `/dispatch` / `/dispatch-review` / `/recover` / `/peers` commands)
3. [`do-anything` (`da`) Cross-Layer E2E Acceptance Suite & CI Gate](/docs/production/da-cross-layer-e2e-acceptance) (covering `--mode hub` `03`/`04`, `--mode hub-ha` dual-replica + Redis 7 cross-replica SSE `06`, and `.github/workflows/harness-hub-e2e.yml` / `release-harness-hub.yml`)
4. [Auth Plugin Matrix & Device Invite Approval Enrollment](/docs/extending/plugins/auth-plugins-and-node-enrollment)

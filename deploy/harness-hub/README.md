# AI4J Harness Hub Deployment Guide

`ai4j-harness-hub` is the official standalone pure-center control plane for `ai4j-harness`.
It strictly excludes `ai4j-coding`, `ai4j-cli`, `ai4j-sandbox`, and any local task/worker shell execution runtime.

## 1. Official Release Artifacts (GHCR Multi-Arch OCI & Fat JAR)

Official releases are built and published by `.github/workflows/release-harness-hub.yml` on `hub-v*` tags (and manual `workflow_dispatch` with `dry_run` preview):

- **Multi-Arch OCI Container (`linux/amd64`, `linux/arm64`)**: `ghcr.io/lnyo-cly/ai4j-harness-hub:<version>` (and `:latest` for stable releases)
  - Built from `deploy/harness-hub/Dockerfile` with `FROM --platform=$BUILDPLATFORM` for native host compilation of `ai4j-desktop/dist` (Bun/Vite) and the JDK 21 `-Psb3` Fat JAR, and `eclipse-temurin:21-jre-alpine` target runtime as non-root `ai4j` (uid `10001`) with `SPRING_THREADS_VIRTUAL_ENABLED=true`.
- **Executable Fat JAR + `SHA256SUMS`**: Attached to GitHub Releases for `hub-v*` tags (`ai4j-harness-hub-<version>.jar` + `SHA256SUMS`).

```bash
# Pull the multi-arch container image from GHCR (public, no login required)
docker pull ghcr.io/lnyo-cly/ai4j-harness-hub:0.1.0
# or latest stable
docker pull ghcr.io/lnyo-cly/ai4j-harness-hub:latest

# Or verify a downloaded Fat JAR against SHA256SUMS
sha256sum -c SHA256SUMS
```

## 2. Zero-Config Quickstart (Docker or Single-File H2)

Run directly with zero external database setup:

```bash
# Option A: Docker
docker run -d --name ai4j-hub -p 8080:8080 \
  ghcr.io/lnyo-cly/ai4j-harness-hub:0.1.0

# Option B: Executable Fat JAR (from GitHub Releases hub-v0.1.0)
java -jar ai4j-harness-hub-0.1.0.jar \
  --server.port=8080 \
  --ai4j.harness.hub.data-dir="$HOME/.ai4j/harness-hub"
```

Headless API-only mode (disable built-in Web GUI):

```bash
java -jar ai4j-harness-hub-0.1.0.jar --server.port=8080 --no-ui
```

Serve a locally built `ai4j-desktop/dist` directory:

```bash
java -jar ai4j-harness-hub-0.1.0.jar \
  --server.port=8080 \
  --ai4j.harness.hub.ui.static-dir=/path/to/ai4j-desktop/dist
```

### Day-0 Bootstrap `root`, Enterprise SSO & Auth Plugins

- **Temporary `root` Handover**: On first boot (`AI4J_HARNESS_BOOTSTRAP_ROOT_ENABLED=true`, default), the Hub initializes a temporary `root` administrator (printing a generated initial password to startup logs unless `AI4J_HARNESS_ROOT_PASSWORD` is supplied). Sign in at `http://<host>:8080`, configure corporate SSO or grant `TENANT_ADMIN` to your real administrator account, then click **Retire Temporary Root** in Organization & Access Settings — the server enforces that at least one active non-root `TENANT_ADMIN` exists before permanently deleting `root`.
- **Enterprise OIDC (PKCE) & Beyond / Zero-Trust Trusted Proxy**: Configure via environment variables (`AI4J_HARNESS_OIDC_*` / `AI4J_HARNESS_PROXY_AUTH_*`) or directly inside the Web Console. Both Web Console and AI4J Studio Desktop support system-browser loopback SSO login (`sso_*` one-time handoff codes).
- **Custom Enterprise Auth Plugins**: Mount custom `IdentityProvider` / `DirectoryResolver` / `HarnessAuthorizer` JARs into `/opt/ai4j/plugins` (configurable via `AI4J_HARNESS_PLUGINS_DIR`) and the Hub loads them automatically via Java `ServiceLoader` on startup.

Readiness & discovery probes:

- `GET /actuator/health/readiness`
- `GET /actuator/health/liveness`
- `GET /actuator/prometheus`
- `GET /api/auth/methods`

## 3. Smooth Idempotent H2 -> PostgreSQL 15+ Migration

Migrate all 13 Harness JDBC tables (preserving `tenant_id` ownership and enforcing PostgreSQL `FORCE ROW LEVEL SECURITY` via `set_config('app.tenant_id', ?, true)` per tenant transaction):

```bash
export AI4J_HARNESS_PG_USER=ai4j_hub
export AI4J_HARNESS_PG_PASSWORD="<your-pg-password>"

java -jar ai4j-harness-hub-0.1.0.jar migrate \
  --from-h2 "$HOME/.ai4j/harness-hub/harness-hub" \
  --to-pg "jdbc:postgresql://pg.internal:5432/ai4j_harness"
```

Add `--dry-run` to validate counts and rollback without committing changes. Re-running `migrate` is idempotent (`ON CONFLICT ... DO UPDATE`).

## 4. Enterprise Team / Public Deployment (Clean Host vs. Existing Middleware)

Choose the Compose file that matches your server environment (start from `deploy/harness-hub/.env.example`; never hardcode secrets in compose files):

### 4.1 Clean Host (No Middleware Pre-Installed — Bundled PG 17 + Redis 7 + MinIO)

```bash
cd deploy/harness-hub
cp .env.example .env   # Fill POSTGRES_PASSWORD, REDIS_PASSWORD, MINIO_ROOT_PASSWORD

# Single replica (port 8080)
docker compose up -d

# Multi-replica stateless HA (ai4j-harness-hub:8080 + harness-hub-2:8081)
docker compose --profile ha up -d
```

Append `--build` when building from local source (`deploy/harness-hub/Dockerfile`).

### 4.2 Reuse Existing / Heterogeneous Middleware (`docker-compose.external.yml`)

When your environment already provides some or all middleware — e.g. corporate PostgreSQL/RDS, custom RESP-compatible Redis (Valkey / Dragonfly / Tair / internal proxy), or **RustFS** / Ceph RGW / AWS S3 / Aliyun OSS / Tencent COS — use `docker-compose.external.yml`. By default it launches **only** `ai4j-harness-hub` (with `host.docker.internal` enabled for Linux hosts) and lets you pull in only missing pieces via profiles:

| Profile | Bundled Service Added |
| :--- | :--- |
| *(none)* | Hub only — connects to external PG/RDS, external/custom Redis (or `AI4J_HARNESS_REDIS_ENABLED=false`), and external S3/RustFS or `local` disk blobs |
| `--profile with-pg` | PostgreSQL 17 Alpine |
| `--profile with-redis` | Redis 7 Alpine |
| `--profile with-rustfs` | **RustFS** (`rustfs/rustfs:latest`, S3 API `:9000` + Console `:9001`) |
| `--profile with-minio` | MinIO (`minio/minio:latest`, S3 API `:9000` + Console `:9001`) |
| `--profile ha` | 2nd stateless Hub replica (`:8081`) |

Common combinations:

```bash
cd deploy/harness-hub
cp .env.example .env

# Example A: Reuse existing PostgreSQL + existing/custom Redis + external RustFS/S3 (Hub only)
# Set AI4J_HARNESS_DB_URL/USER/PASSWORD, AI4J_HARNESS_REDIS_ENABLED=true + HOST/PORT/PASSWORD,
# AI4J_HARNESS_BLOB_TYPE=s3 + ENDPOINT=http://rustfs.internal:9000 + ACCESS_KEY/SECRET_KEY
docker compose -f docker-compose.external.yml up -d

# Example B: Reuse existing PostgreSQL, add bundled Redis + RustFS
# Set AI4J_HARNESS_DB_URL=jdbc:postgresql://host.docker.internal:5432/ai4j_harness,
# AI4J_HARNESS_REDIS_ENABLED=true, AI4J_HARNESS_BLOB_TYPE=s3, AI4J_HARNESS_BLOB_ENDPOINT=http://rustfs:9000
docker compose -f docker-compose.external.yml --profile with-redis --profile with-rustfs up -d

# Example C: Reuse existing PostgreSQL only (single replica, no Redis, local disk blobs)
# Set AI4J_HARNESS_DB_URL=..., AI4J_HARNESS_REDIS_ENABLED=false, AI4J_HARNESS_BLOB_TYPE=local
docker compose -f docker-compose.external.yml up -d
```

> **S3 / RustFS & Custom Redis Compatibility**:
> - **Blob storage (`AI4J_HARNESS_BLOB_TYPE=s3`)** uses zero-dependency standard **AWS SigV4** (`HEAD`/`PUT`/`GET`/`DELETE`), so **RustFS**, MinIO, Ceph RGW, Garage, AWS S3, Aliyun OSS, and Tencent COS all work out of the box. Use `AI4J_HARNESS_BLOB_TYPE=local` to store artifacts on the Hub volume with zero external object storage.
> - **Redis (`AI4J_HARNESS_REDIS_ENABLED=true`)** uses standard RESP `PUBLISH`/`PSUBSCRIBE`, compatible with Redis 7+, Valkey, Dragonfly, Tair, and RESP-compatible corporate Redis proxies. For single-replica deployments (or when a custom cache does not expose Pub/Sub), set `AI4J_HARNESS_REDIS_ENABLED=false` to run cleanly in `LOCAL_ONLY` mode; embedded Spring Boot hosts can also replace `RedisClientAdapter`, `HarnessSseFanoutBridge`, or `HarnessBlobStore` via `@Bean` overrides.

### PostgreSQL Non-Superuser `FORCE RLS` Recommendation

In production, connect `ai4j-harness-hub` as a dedicated `NOSUPERUSER NOBYPASSRLS` application role owning its schema so PostgreSQL `ENABLE + FORCE ROW LEVEL SECURITY` is enforced on every transaction.

### Multi-Replica Stateless HA & Redis SSE Fan-Out

Running two or more stateless `ai4j-harness-hub` replicas behind an L7 load balancer does **not** require sticky SSE sessions:

- **Stateless Multi-Replica SSE Tickets**: `POST /api/harness/events/ticket` persists tenant-prefixed single-use tickets in `ai4j_harness_entities` and consumes them atomically via optimistic `entityVersion` CAS so tickets issued on Replica A can be redeemed on Replica B with zero sticky sessions.
- **Instant Cross-Replica L1 Cache Invalidation**: Hot-path RBAC, project membership, and edge node token verification use bounded 2s TTL L1 caches that are evicted immediately on local mutations and within milliseconds across peer replicas whenever `project.*`, `fleet.node_*`, or `auth.*` events arrive over Redis SSE fan-out.
- **Tenant-Isolated Pub/Sub Channels**: Each replica publishes zero-credential event envelopes (`{ replicaId, tenantId, publishedAtEpochMs, events }`) asynchronously off the HTTP write path to `<ai4j.harness.redis.sse-key-prefix>tenant:<tenantId>:sse` (default `ai4j:harness:sse:tenant:<tenantId>:sse`) and subscribes to `tenant:*:sse`. Any malformed or cross-tenant payload whose channel tenant does not strictly equal the envelope `tenantId` is rejected fail-closed.
- **Self-Echo Suppression & Deduplication**: Each replica drops its own `replicaId` echo frames, and `HarnessCenterSseHub` enforces per-subscriber monotonic `seq` ordering (for durable ledger events) plus a bounded `eventId` deduplication ring (for synthetic events such as `peer.message_received`).
- **Automatic Redis Outage Degradation & Recovery**: When Redis is disabled (`AI4J_HARNESS_REDIS_ENABLED=false`), the Hub runs cleanly in `LOCAL_ONLY` mode. When Redis is enabled and temporarily unavailable, publishing never throws to HTTP callers: the Hub transitions to `REDIS_DEGRADED` while keeping local SSE delivery uninterrupted, reconnects the Pub/Sub listener with bounded exponential backoff, and automatically restores `REDIS_PUBSUB` mode when Redis recovers.
- **Prometheus Observability**: Scrape `GET /actuator/prometheus` on each replica for `ai4j_harness_hub_status{...,sse_fanout_mode="REDIS_PUBSUB|REDIS_DEGRADED|LOCAL_ONLY"}`, `ai4j_harness_hub_sse_subscribers`, live `ai4j_harness_hub_sse_fanout_degraded` (`1` = `REDIS_DEGRADED`, `0` = healthy/local), and `http_server_requests_seconds_bucket` histograms.

## 5. Production Kubernetes Deployment (Helm v3 Chart)

The official Helm v3 chart lives at `deploy/harness-hub/charts/ai4j-harness-hub/` and ships with:

- **Stateless HA default**: `replicaCount: 2`, `SPRING_THREADS_VIRTUAL_ENABLED: "true"`, `startupProbe` / `readinessProbe` (`/actuator/health/readiness`) / `livenessProbe` (`/actuator/health/liveness`).
- **Hardened security posture**: `runAsNonRoot: true`, `runAsUser: 10001`, `runAsGroup: 10001`, `fsGroup: 10001`, `seccompProfile: RuntimeDefault`, `allowPrivilegeEscalation: false`, `readOnlyRootFilesystem: true`, `capabilities.drop: ["ALL"]`, writable `emptyDir` mounts at `/tmp` and `/var/lib/ai4j/harness-hub` (optional PVC when `persistence.enabled=true`; `hub.blob.localDir` defaults to empty so local blobs automatically follow `hub.dataDir`).
- **Zero hardcoded credentials**: All passwords/tokens are injected strictly from a pre-existing Kubernetes Secret via `secrets.existingSecret` (`db-password`, `redis-password`, `blob-access-key`, `blob-secret-key`, `local-auth-token`; inject custom auth plugin secrets such as OIDC/Sa-Token via `extraEnv` or `extraEnvFrom`).
- **SSE-safe Ingress defaults**: `nginx.ingress.kubernetes.io/proxy-buffering: "off"`, `proxy-read-timeout: "3600"`, `proxy-send-timeout: "3600"`, `proxy-http-version: "1.1"`.
- **Optional HA & monitoring resources**: `HorizontalPodAutoscaler` (`autoscaling/v2`), `PodDisruptionBudget` (`policy/v1`), and Prometheus Operator `ServiceMonitor` (`monitoring.coreos.com/v1`, with `spec.namespaceSelector.matchNames` for cross-namespace scraping of `/actuator/prometheus`).

### Step 1: Create the External Secret (Never Put Secrets in `values.yaml`)

```bash
kubectl create namespace ai4j-hub

kubectl -n ai4j-hub create secret generic ai4j-harness-hub-secrets \
  --from-literal=db-password="${POSTGRES_PASSWORD}" \
  --from-literal=redis-password="${REDIS_PASSWORD}" \
  --from-literal=blob-access-key="${S3_ACCESS_KEY}" \
  --from-literal=blob-secret-key="${S3_SECRET_KEY}"
```

### Step 2: Install or Upgrade with Helm v3

```bash
# Production HA profile (PostgreSQL FORCE RLS + Redis 7 SSE fan-out + S3 + SSE Ingress + HPA/PDB/ServiceMonitor)
helm upgrade --install ai4j-harness-hub deploy/harness-hub/charts/ai4j-harness-hub \
  --namespace ai4j-hub \
  --set image.tag="0.1.0" \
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

# Single-replica H2 dev/sandbox profile (no external PG or Redis required)
helm upgrade --install ai4j-harness-hub-dev deploy/harness-hub/charts/ai4j-harness-hub \
  --namespace ai4j-hub-dev --create-namespace \
  --set replicaCount=1 \
  --set hub.storage.mode="h2" \
  --set hub.redis.enabled=false \
  --set hub.multiTenant=false \
  --set hub.auth.localEnabled=true \
  --set persistence.enabled=true
```

## 6. Prometheus Alerts & Grafana Dashboard

Ready-to-use observability templates live under `deploy/harness-hub/observability/`:

- **`deploy/harness-hub/observability/prometheus-alerts.yaml`**: `monitoring.coreos.com/v1` `PrometheusRule` covering:
  - `Ai4jHarnessHubDown` (`up == 0`)
  - `Ai4jHarnessHubNoReadyReplicas` (`absent(ai4j_harness_hub_status == 1) or sum(ai4j_harness_hub_status) == 0`)
  - `Ai4jHarnessHubRedisSseDegraded` (`ai4j_harness_hub_sse_fanout_degraded == 1`, live runtime scrape gauge)
  - `Ai4jHarnessHubHighHttp5xxRate`, `Ai4jHarnessHubHighP95Latency` (backed by enabled `http_server_requests_seconds_bucket` histograms, excluding `/actuator.*` and SSE streams)
  - `Ai4jHarnessHubHikariPoolSaturation`, `Ai4jHarnessHubHighHeapUsage`
- **`deploy/harness-hub/observability/grafana-dashboard.json`**: Import directly in Grafana (**Dashboards -> Import**) to monitor active Hub replicas, per-replica `ai4j_harness_hub_sse_subscribers`, live `ai4j_harness_hub_sse_fanout_degraded` & `ai4j_harness_hub_status`, HTTP throughput & P50/P95 latency, HikariCP connection pool, JVM heap, GC pause duration, and live threads.

```bash
kubectl -n ai4j-hub apply -f deploy/harness-hub/observability/prometheus-alerts.yaml
```

## 7. Scenario 4 Opt-In Public Read-Only Board

Disabled by default (`GET /api/public/harness/board` returns HTTP `404`). Enable explicitly for a single public tenant:

```bash
AI4J_HARNESS_PUBLIC_BOARD_ENABLED=true
AI4J_HARNESS_PUBLIC_BOARD_TENANT_ID=public-oss
AI4J_HARNESS_PUBLIC_BOARD_TITLE="AI4J Public Roadmap"
AI4J_HARNESS_PUBLIC_BOARD_MAX_ITEMS=100
```

Only sanitized work/task progress summaries (`id`, `workId`, `title`, `status`, `priority`, `updatedAtEpochMs`) are returned; PII, credentials, PeerInbox messages, escalations, and fleet node secrets are never exposed.

## 8. Disaster Recovery Backup, Isolated Empty-DB Restore Drill & Rollback (`T28`)

`ai4j-harness-hub` ships both programmatic disaster recovery (`HarnessDisasterRecoveryService` + `HarnessBackupManifest`) and env-var-driven operational scripts under `deploy/harness-hub/scripts/` with zero hardcoded credentials.

### 8.1 Create a Versioned PostgreSQL + `HarnessBlobStore` Backup

```bash
export PGHOST=pg.internal
export PGPORT=5432
export PGUSER=ai4j_hub
export PGPASSWORD="<your-pg-password>"
export PGDATABASE=ai4j_harness
export AI4J_HARNESS_BLOB_DIR=/var/lib/ai4j/harness-hub/blobs
export AI4J_BACKUP_DIR=/var/backups/ai4j-harness-hub

bash deploy/harness-hub/scripts/backup-pg-and-blobs.sh
```

Windows PowerShell equivalent:

```powershell
$env:PGHOST = "pg.internal"
$env:PGUSER = "ai4j_hub"
$env:PGPASSWORD = "<your-pg-password>"
$env:PGDATABASE = "ai4j_harness"
$env:AI4J_HARNESS_BLOB_DIR = "D:\ai4j-hub\blobs"
$env:AI4J_BACKUP_DIR = "D:\ai4j-hub-backups"

pwsh -File deploy/harness-hub/scripts/backup-pg-and-blobs.ps1
```

Each bundle writes `harness-ledger.pgdump` (`pg_dump --format=custom`), the `HarnessBlobStore` archive, per-blob `blobs.sha256`, and `backup-manifest.json` (`ai4j-harness-backup/v1`) recording `previousAuthorityEpoch` and SHA-256 digests.

### 8.2 Execute an Isolated Empty-DB Restore Drill

Never restore over a live production database before validating the bundle against an isolated empty PostgreSQL database and empty blob directory:

```bash
export AI4J_BACKUP_BUNDLE_DIR=/var/backups/ai4j-harness-hub/pgbkp_20261213T000000Z
export AI4J_DRILL_PGDATABASE=ai4j_harness_dr_drill
export AI4J_DRILL_BLOB_DIR=/tmp/ai4j-dr-drill-blobs
export AI4J_TENANT_ID=default

bash deploy/harness-hub/scripts/restore-isolated-drill.sh
# Windows: pwsh -File deploy/harness-hub/scripts/restore-isolated-drill.ps1
```

The isolated drill enforces:
1. Target PostgreSQL database and target blob directory are strictly empty before restore.
2. Every restored blob passes SHA-256 verification (`BLOB_INTEGRITY_MISMATCH` fails closed).
3. `restoreAuthorityEpoch` is atomically incremented (`previousAuthorityEpoch + 1`) and all pre-restore active leases (`EXPIRED`) and pre-restore edge nodes (`REVOKED` with `STALE_AUTHORITY_AFTER_RESTORE`) are fenced so stale pre-restore writers are rejected with `EPOCH_FENCED` / `STALE_AUTHORITY_AFTER_RESTORE`.
4. Historical submissions, decisions, and artifacts are verified readable verbatim before re-enrolling post-restore authorized nodes.

### 8.3 Pilot Rollback Procedure

If a Hub upgrade or cutover must be rolled back:
1. Scale down active Hub replicas (`docker compose stop` or `kubectl scale deploy/ai4j-harness-hub --replicas=0`) so no new ledger writes land during switchback.
2. Restore the pre-upgrade backup bundle into an isolated database using `restore-isolated-drill.{sh,ps1}` (or `HarnessDisasterRecoveryService.restoreIntoEmptyTarget`), confirming `restoreAuthorityEpoch` incremented and all blob SHA-256 checks passed.
3. Point Hub datasource/blob configuration at the verified restored target, deploy the prior pinned image tag / Fat JAR (`SHA256SUMS`-verified), and verify `/actuator/health/readiness` returns `UP`.
4. Re-enroll authorized edge nodes against the new `restoreAuthorityEpoch` (stale pre-rollback edge credentials remain fenced and cannot corrupt restored history).


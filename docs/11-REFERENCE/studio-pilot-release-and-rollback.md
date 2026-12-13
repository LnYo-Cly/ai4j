# AI4J Studio Pilot Release Notes, M1–M4 Compatibility Matrix, DR Drill & Rollback Guide

> Audience: Pilot operators, SREs, and maintainers deploying AI4J Studio Desktop (`ai4j-desktop`), `ai4j-cli` / `ai4j-tui`, and `ai4j-harness-hub` across Milestones M1–M4.
> Related references: `deploy/harness-hub/README.md`, `docs/05-TEST-QA/Regression-SSoT.md`, `docs/05-TEST-QA/Cadence-Ledger.md`.

## 1. Pilot Release Summary

The AI4J Studio Pilot release consolidates local-first personal engineering sessions and multi-member Hub governance into one verifiable control plane:

- **M1 — Personal Workbench & Reliable Streaming**: Unified default chat with progressive `harness_*` tool disclosure, coalesced RAF streaming delta buffer (`StreamingDeltaStore`), IME composition guard, smart scroll pinning, session-scoped SSE filtering, resumable task recovery context, and encrypted local `RuntimeSecretVault`.
- **M2 — Team Collaboration, Multi-Center Isolation & Versioned Governance**: Project member invitation/revocation (`JdbcProjectMemberStore`), strict `LOCAL_PERSONAL` vs `REMOTE_CENTER_REQUIRED` authority isolation (`centerIsolation.ts`, zero silent fallback to local ledger when disconnected), `CENTER_PUBLISHED` / `REPO_REF` / `LOCAL_ONLY` artifact scope enforcement (`ArtifactStoreService`), versioned submissions (`v1 -> v2` superseding stale consent), human-only `ContentPinnedConsent`, independent review (`SELF_REVIEW_FORBIDDEN`), and causal `ReadSet` / lease-epoch fencing (`EPOCH_FENCED`).
- **M3 — Cross-Employee Single-Expert A2A, Knowledge Versioning & A2UI/SSE Hardening**: Read-only single-expert A2A service directory (`HarnessA2aDirectoryService`) with SHA-256 frozen sanitized payloads, non-monetary daily/concurrency quotas (monetary fields forbidden), loopback-only inbound A2A binding, versioned RAG knowledge distillation with preview/commit and zero private-chat leak, A2UI 1.0 version-conflict & idempotency enforcement, and strict single-connection tenant/project-scoped SSE (`centerSse.ts`).
- **M4 — Nightly Patrol, Disaster Recovery (`T28`), Three Business Stories (`T29`) & Quantitative Performance Gate (`T30`)**: Headless read-only `DETECT` nightly schedules with deduplicated single pending escalations and cross-channel approval invalidation, full PostgreSQL + `HarnessBlobStore` backup & isolated empty-DB restore drill (`HarnessDisasterRecoveryService`, `deploy/harness-hub/scripts/`), three end-to-end pilot business story suites (`T29`), and production-build quantitative latency/heap/SSE regression verification (`T30`).

## 2. M1–M4 Compatibility Matrix

| Surface / Artifact | Minimum Runtime | Storage / Transport | Backward Compatibility & Guardrails |
|--------------------|-----------------|---------------------|-------------------------------------|
| Core Java Modules (`ai4j`, `ai4j-harness`, `ai4j-a2a`, `ai4j-a2ui`, `ai4j-web`, `ai4j-spring-boot-starter`) | Java 8 (`target 1.8`, verified by `animal-sniffer`) | Boot 2.7 / 3.4 / 4.2 dual-stack (`0` `javax.*`/`jakarta.*` hard refs) | Zero `fastjson`/`fastjson2` transitive dependencies (`maven-enforcer-plugin`) |
| `ai4j-harness-hub` Standalone Control Plane | Java 8 (library) / JDK 21 `-Psb3` Virtual Threads (OCI/Fat JAR) | Single-file H2 (`MODE=PostgreSQL`) or PostgreSQL 15/17 (`NOSUPERUSER NOBYPASSRLS` + `FORCE RLS`); `LocalHarnessBlobStore` or `S3HarnessBlobStore`; optional Redis 7 Pub/Sub SSE fan-out | Pure-center boundary enforced (`HarnessHubBoundaryArchitectureTest` forbids `ai4j-coding`, `ai4j-cli`, `ai4j-sandbox`) |
| `ai4j-desktop` (AI4J Studio Desktop & Same-Origin Web GUI) | Node 22+ / Bun 1.3+ (build), Tauri v2 (native), Chromium/WebKit (Web) | Daemon REST/SSE (`/api/*`) + Center REST/SSE (`/api/harness/*`, single-use `?ticket=`) | Strict `check-code-health.mjs` ratchet; same-origin Hub vs local daemon auto-detection |
| `ai4j-tui` (OpenTUI Workbench) | Bun 1.3+ | Local CLI daemon or remote Center profile (`--attach`/`--profile`/`--tenant`) | Zero-credential profile store; 6-section M2 control plane parity |
| Cross-Layer E2E & Perf Gates | `da 0.3.10+`, headless Chromium/Edge, Node 22+ | Ephemeral loopback HTTP/SQLite/PostgreSQL | Model-free deterministic replay (`da lint` + `da run`); `.da/` and recordings never committed |

## 3. Pre-Release Pilot Verification Checklist

Run all gates cleanly before cutting a pilot release:

1. **Java Hub DR & Three Business Stories (`T28`, `T29`)**:
   ```bash
   mvn -o -pl ai4j-harness-hub -Dsurefire.failIfNoSpecifiedTests=false -Dtest="W17*,*Migrator*,*Hub*" -DskipTests=false test
   ```
2. **Code Health & Desktop Production Build**:
   ```bash
   node scripts/check-code-health.mjs
   cd ai4j-desktop && npm run guard && npm run typecheck && bun test tests/ && npm run test:a2ui && npm run build
   ```
3. **Production-Build Quantitative Performance, Memory & SSE Gate (`T30`)**:
   ```bash
   node scripts/perf/run-t30-studio-perf-regression.mjs --out /tmp/t30-report.json
   ```
   Required quantitative thresholds:
   - 50 consecutive streaming turns: synthetic user typing latency **`P95 <= 100 ms`**.
   - 20 consecutive project/panel switches: post-GC `JSHeapUsedSize` **`<= baseline * 1.25` (+25%)**.
   - 5 SSE disconnect/reconnect cycles + page reload: **`activeSseSubscriptions === 1`**, **`crossProjectLeakedEvents === 0`**, and **draft + reading scroll position restored**.
4. **Three Pilot Stories `da` E2E (`T29`)**:
   ```bash
   da lint scripts/e2e/t29-stories
   da run scripts/e2e/t29-stories --var base=http://127.0.0.1:<port> --output json --record /tmp/t29-evidence --trace-steps
   ```

## 4. `T28` Disaster Recovery Backup & Isolated Empty-DB Restore Drill

All operational scripts are strictly environment-variable driven (zero hardcoded credentials):

### 4.1 Scheduled / Pre-Upgrade Backup
- **Linux / macOS**: `deploy/harness-hub/scripts/backup-pg-and-blobs.sh`
- **Windows PowerShell**: `deploy/harness-hub/scripts/backup-pg-and-blobs.ps1`
- Required env vars: `PGHOST`, `PGUSER`, `PGDATABASE`, `PGPASSWORD` (or `~/.pgpass`), `AI4J_HARNESS_BLOB_DIR`, `AI4J_BACKUP_DIR`.
- Outputs a versioned `pgbkp_<UTC>/` bundle containing `harness-ledger.pgdump` (`pg_dump --format=custom`), `harness-blobs.{tar.gz,zip}`, `blobs.sha256`, and `backup-manifest.json` (`ai4j-harness-backup/v1`) with `previousAuthorityEpoch`.

### 4.2 Isolated Empty-DB Restore Drill
- **Linux / macOS**: `deploy/harness-hub/scripts/restore-isolated-drill.sh`
- **Windows PowerShell**: `deploy/harness-hub/scripts/restore-isolated-drill.ps1`
- Required env vars: `PGHOST`, `PGUSER`, `PGPASSWORD`, `AI4J_BACKUP_BUNDLE_DIR`, `AI4J_DRILL_PGDATABASE` (must be an **empty** database), `AI4J_DRILL_BLOB_DIR` (must be an **empty** directory), `AI4J_TENANT_ID`.
- Verification guarantees:
  1. Fails closed (`TARGET_DATABASE_NOT_EMPTY`) if target DB or blob directory is non-empty.
  2. Fails closed (`BLOB_INTEGRITY_MISMATCH`) if any blob payload fails SHA-256 verification.
  3. Increments `restoreAuthorityEpoch = previousAuthorityEpoch + 1` and fences all pre-restore active leases (`EXPIRED`) and edge nodes (`REVOKED`, `STALE_AUTHORITY_AFTER_RESTORE`).
  4. Confirms historical submissions, decisions, and typed artifacts are readable verbatim while rejecting stale pre-restore lease/node writes (`EPOCH_FENCED` / `STALE_AUTHORITY_AFTER_RESTORE`).

## 5. Pilot Rollback Procedure

Execute in strict order if a pilot deployment exhibits regressions, schema drift, or authority anomalies:

1. **Freeze Inbound Writes**: Scale all `ai4j-harness-hub` replicas to `0` (`docker compose -f deploy/harness-hub/docker-compose.yml stop` or `kubectl -n ai4j-hub scale deployment/ai4j-harness-hub --replicas=0`).
2. **Capture Forensic Snapshot (Optional)**: Run `backup-pg-and-blobs.{sh,ps1}` against the failing environment into a separate forensic directory before switching traffic.
3. **Provision Clean Rollback Target & Run Isolated Drill**: Create a fresh empty PostgreSQL database and empty blob directory, then run `restore-isolated-drill.{sh,ps1}` against the last verified pre-upgrade backup bundle. Confirm exit code `0`, `active_stale_leases=0`, `active_stale_nodes=0`, and incremented `restore_authority_epoch`.
4. **Repoint & Redeploy Pinned Artifact**: Update `AI4J_HARNESS_DB_URL` / `AI4J_HARNESS_BLOB_DIR` (or Helm secret/values) to the verified rollback target, redeploy the previous known-good `ghcr.io/lnyo-cly/ai4j-harness-hub:<prev-tag>` or `SHA256SUMS`-verified Fat JAR, and confirm `GET /actuator/health/readiness` returns `{"status":"UP"}`.
5. **Re-Enroll Authorized Edge Nodes**: Re-enroll active edge nodes against the new `restoreAuthorityEpoch`; stale pre-rollback edge tokens stay permanently fenced and cannot overwrite restored ledger history.
6. **Client Rollback (Desktop/TUI)**: If `ai4j-desktop` exhibits client regressions, revert to the prior signed GitHub Release installer (`studio-v*`); local `RuntimeSecretVault` and `ProjectScopedDraftStore` schemas remain backward-compatible.

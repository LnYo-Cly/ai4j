# AI4J Studio Cross-Layer E2E Suite (`do-anything` / `da`)

Version-controlled, deterministic, model-free cross-layer acceptance suite for **AI4J Studio Desktop Web (`ai4j-desktop/dist`) + Harness Center / `ai4j-harness-hub`** covering real headless Chromium UI interactions (`browser.*`), HTTP/SSE/Actuator contracts (`http.request`), and read-only SQLite/PostgreSQL persistence assertions (`db.query`).

## Directory Structure

```text
e2e/da/
  README.md                                 # This guide
  server/
    center-e2e-server.mjs                   # Lightweight SQLite-backed Harness Center + static dist host (fast PR gate)
    hub-pg-harness.mjs                      # Real ai4j-harness-hub Fat JAR + real PostgreSQL 15/17 FORCE RLS + Redis orchestrator
    resp-pubsub-broker.mjs                  # Zero-dependency RESP2 TCP Pub/Sub broker & probe client for local --mode hub-ha
    knowledge-e2e-server.mjs                # Stateful Knowledge V1/V2/V3 HTTP/SSE + real path-inspect + static dist host
  cases/
    01-center-auth-and-ledger.yaml          # Fast mode: Auth discovery, login, 2-page cursor pagination, Fleet, Mesh toggle, DB count
    02-center-governance-and-db.yaml        # Fast mode: Approval/consent, Escalation, Steer, live SSE push, Fleet approval + DB checks
    03-hub-real-pg-e2e.yaml                 # Hub mode (M1): Real Java ai4j-harness-hub + PG FORCE RLS + Actuator + Public Board + UI/SSE/DB
    04-hub-dispatch-peer-e2e.yaml           # Hub mode: Identity packages, capability dispatch, dispatch-review (409 guard), recover-dispatch (409 EPOCH_FENCED), PeerInbox UI + PG FORCE RLS
    05-knowledge-workbench-e2e.yaml         # Knowledge mode: KnowledgeMountPill, Wiki GFM/wikilinks/compile SSE, Pipeline preview, Auto-Tune read-only guard, one-shot citation, path inspect
    06-hub-cluster-ha-redis-sse-e2e.yaml    # Hub HA mode: Dual-replica stateless Hub (hub-a + hub-b) + PG FORCE RLS + Redis cross-replica SSE fan-out
scripts/run-da-e2e.mjs                      # Cross-platform Node 20+ orchestrator (Windows & Ubuntu Linux CI)
```

## Prerequisites & Preflight

1. Install [`da`](https://github.com/LnYo-Cly/do-anything) (or ensure `da` is on `PATH` / set `AI4J_DA_BIN`).
2. Always check for `da` updates before authoring or running cases:

```bash
da --version
da update --check
# If outdated:
da update
```

3. Ensure Chrome or Chromium is installed (`DA_CHROME` can point to a specific binary when needed).
4. For default fast SQLite mode: **Bun** (`bun:sqlite`) or **Node >= 22.5** (`node:sqlite`).
5. For `--mode hub` real 4-layer PostgreSQL mode: **JDK 21** (`JAVA_HOME` / `AI4J_HARNESS_HUB_JAVA`), packaged `ai4j-harness-hub-*-exec.jar` (auto-built via Maven `-Psb3` if absent), and either local **PostgreSQL 15+** binaries (`AI4J_TEST_PG_BIN` or `PATH` containing `initdb`, `pg_ctl`, `psql`) or an external PostgreSQL server (`AI4J_TEST_PG_URL`, `AI4J_TEST_PG_USER`, `AI4J_TEST_PG_PASSWORD`).

## CLI session API (`--mode cli-session`)

Use this HTTP-only check for daemon session reads and invalid resume handling. From the repository root, with Java, Maven, Node and `da` available, run

```bash
mvn -pl ai4j-cli -am -DskipTests package
node scripts/run-da-e2e.mjs --mode cli-session
```

The runner starts one loopback CLI daemon on an ephemeral port with a temporary home and workspace. It lints and runs only `ai4j-desktop/tests/da/daemon-session-api.yaml`. The seven steps check health, idle state and empty sessions, reject a missing session ID with HTTP 400, then check idle state, sessions and trajectory. Each `--repeat` iteration starts fresh and stops its daemon on exit. This mode requires no Desktop build, browser, model account or database service.

The default SQLite suite still selects only cases 01 and 02. Use `node --test scripts/da-session-selection.test.mjs` to check mode selection without starting services. Use the Studio recovery suite separately for browser interactions and successful recovery.

## Mode 1: Fast Local & PR Gate (`--mode sqlite`, default)

```bash
node scripts/run-da-e2e.mjs
node scripts/run-da-e2e.mjs --skip-build --repeat 2
```

Runs `01-center-auth-and-ledger.yaml` and `02-center-governance-and-db.yaml` against `e2e/da/server/center-e2e-server.mjs` + compiled `ai4j-desktop/dist` in `< 1 min` (wired into `.github/workflows/studio-ci.yml` `desktop-da-e2e`).

## Mode 2: Real `ai4j-harness-hub` + Real PostgreSQL `FORCE RLS` 4-Layer E2E (`--mode hub`)

```bash
# Option A: Local ephemeral PostgreSQL 15+ cluster (auto-initialized & cleanly torn down)
AI4J_TEST_PG_BIN=/usr/lib/postgresql/15/bin \
node scripts/run-da-e2e.mjs --mode hub

# Option B: External PostgreSQL 15/17 server or CI service container (isolated ephemeral schema)
AI4J_TEST_PG_URL=jdbc:postgresql://127.0.0.1:5432/ai4j_harness_e2e \
AI4J_TEST_PG_USER=postgres \
AI4J_TEST_PG_PASSWORD='<from-secret-manager>' \
node scripts/run-da-e2e.mjs --mode hub --skip-build --skip-hub-build
```

What `--mode hub` verifies end-to-end (`03-hub-real-pg-e2e.yaml` + `04-hub-dispatch-peer-e2e.yaml`, wired into `.github/workflows/harness-hub-e2e.yml`):
1. Provisions a dedicated `NOSUPERUSER NOBYPASSRLS` application role (`ai4j_hub_app_*`) and a tenant-scoped read-only `NOSUPERUSER NOBYPASSRLS` verification role (`ai4j_hub_ro_*`) inside an isolated PostgreSQL schema.
2. Launches the real `ai4j-harness-hub` executable Fat JAR (JDK 21 Virtual Threads + Spring Boot 3.4.5 `-Psb3`) hosting the real compiled `ai4j-desktop/dist` same-origin with `public-board.enabled=true` and env-injected static token.
3. Verifies `/actuator/health/readiness` (`UP`) and `/actuator/prometheus` (`ai4j_harness_hub_status` with `storage_mode="postgresql"`, `dialect="POSTGRESQL"`, `sse_fanout_mode="LOCAL_ONLY"`, plus `ai4j_harness_hub_sse_subscribers`).
4. Verifies `/api/auth/methods`, negative invalid-token `401`, static-token login, and sanitized `GET /api/public/harness/board` (no `metadata`, `nodes`, `escalations`, or `peerInbox`).
5. Drives real headless Chromium (`03` M1): `web-hosted-hub-shell` → `public-board-view` → `public-board-sign-in-btn` → `center-auth-shell` token sign-in → `SSE Live Connected` → UI Steer (`steer.injected`) → live external `POST /api/harness/tasks` SSE DOM update without refresh → UI Fleet node approval (`edge-hub-pg-01` → `ACTIVE`), plus Task submission (`IN_REVIEW`) & Kernel Iron Law 2 (`403 AUTH_SELF_REVIEW_DENIED`).
6. Drives real headless Chromium + REST/Edge (`04` M2): **Dispatch** tab validate & install `agent.json` (`reviewer-pro`) and `squad.json` (`core-delivery-squad`) → capability-tag candidate preview & dispatch → **PeerInbox** tab compose, inline Reply, and Acknowledge (`Ack`); Edge capability-tag claim & outcome → `dispatch-review` self-review rejection (`409 SELF_REVIEW_FORBIDDEN`) & independent `REVIEW` execution claim → `recover-dispatch` atomic lease takeover with strictly incremented `fencing_token` & displaced stale worker `409 EPOCH_FENCED` on both `/edge/outcome` and `/edge/heartbeat`.
7. Runs real PostgreSQL `da db.query` assertions across both cases:
   - Negative `FORCE RLS` probes using the table owner role without `app.tenant_id` (`0` visible rows across `entities`, `leases`, and `peer_inbox`);
   - PostgreSQL `pg_class` catalog checks verifying `FORCE RLS` on core tables and `ai4j_harness_peer_inbox`;
   - Committed row checks across `ai4j_harness_entities` (`AGENT_BLUEPRINT`, `SQUAD_PACKAGE`, `REVIEW` `EXECUTION`, `TASK`, `STEER`), `ai4j_harness_leases` (old lease released + strictly incremented `fencing_token`), `ai4j_harness_peer_inbox` (`REPLIED` parent + `ACKNOWLEDGED` reply), `ai4j_harness_events`, and `ai4j_harness_nodes`.
8. Guaranteed cleanup in `finally`: stops the Hub JVM, stops the ephemeral PG cluster (or drops the isolated schema on external PG), and deletes temp dirs with zero zombie processes or `.da/` residue.

## Mode 3: Knowledge Workbench Wave 1 E2E (`--mode knowledge`)

```bash
node scripts/run-da-e2e.mjs --mode knowledge
node scripts/run-da-e2e.mjs --mode knowledge --skip-build
```

Runs `05-knowledge-workbench-e2e.yaml` against `e2e/da/server/knowledge-e2e-server.mjs` + compiled `ai4j-desktop/dist` with zero external API keys or database dependencies (kept isolated from `--mode sqlite`'s `resolveDefaultSqliteCases()` so PR `desktop-da-e2e` stays focused on Center SQLite checks):
1. `POST /knowledge/paths/inspect` real local filesystem classification (Obsidian vault dir containing `.obsidian/`, plain directory, supported `.md` file, missing path, and unsupported `.exe` binary).
2. Chat Composer `KnowledgeMountPill` popover toggle + `TOOL_AUTO` ↔ `PRE_RETRIEVE` switching asserted in both UI (`KB · 1`) and `GET /knowledge/session-mount`.
3. One-shot Citation focus jump (`[S1]` pill → Citation Dock → `Open in Knowledge` → highlighted slice in `Runbook Secondary KB`, then `Back to Chat` → `Knowledge` nav button opens default `Wiki Architecture KB` without hijacking back to the old citation).
4. Knowledge Wiki tab GFM `<table>` + `[[wikilink]]` page navigation + `[S1]` slice jump without Markdown tearing.
5. Lifted Wiki compile SSE stream surviving `Wiki → Source → Slice X-Ray → Wiki` tab navigation with zero silent cancellation (`wikiRevision == 2`, `wikiCompileCancelCount == 0`, `wikiCompileAbortedCount == 0`).
6. Pipeline drawer numeric input editing (`chunkSize = 120`) + debounced `/preview` live slice update.
7. Read-only dataset Auto-Tune drawer displaying its `role="alert"` read-only guard without falling through to Pipeline drawer.

## Mode 4: Dual-Replica Stateless Hub + PostgreSQL `FORCE RLS` + Redis Cross-Replica SSE (`--mode hub-ha`)

```bash
# Option A: Local ephemeral PostgreSQL 15+ cluster + zero-dependency ephemeral RESP2 Pub/Sub broker (with ephemeral AUTH password)
AI4J_TEST_PG_BIN=/usr/lib/postgresql/15/bin \
node scripts/run-da-e2e.mjs --mode hub-ha

# Option B: External PostgreSQL 17 + external Redis 7 (CI service containers in harness-hub-e2e.yml)
AI4J_TEST_PG_URL=jdbc:postgresql://127.0.0.1:5432/ai4j_harness_e2e \
AI4J_TEST_PG_USER=postgres \
AI4J_TEST_PG_PASSWORD='<from-secret-manager>' \
AI4J_TEST_REDIS_HOST=127.0.0.1 \
AI4J_TEST_REDIS_PORT=6379 \
node scripts/run-da-e2e.mjs --mode hub-ha --skip-build --skip-hub-build
```

What `--mode hub-ha` verifies end-to-end (`06-hub-cluster-ha-redis-sse-e2e.yaml`, wired into `.github/workflows/harness-hub-e2e.yml` `hub-ha-redis-sse-e2e`):
1. Provisions one isolated PostgreSQL `FORCE RLS` schema + `NOSUPERUSER NOBYPASSRLS` roles and one shared Redis Pub/Sub backend (`external` Redis 7 or local `ephemeral-resp2` TCP broker with password auth).
2. Boots TWO stateless `ai4j-harness-hub` JVMs (`hub-a` on `${base}`, `hub-b` on `${replica_base}`) wired to the same PG schema + Redis Pub/Sub, waits until both report `/actuator/health/readiness == UP`, `/actuator/prometheus` exposes `sse_fanout_mode="REDIS_PUBSUB"`, and a zero-side-effect empty-events `PUBLISH` probe to `<prefix>tenant:<tenantId>:sse` confirms `>= 2` active Pub/Sub receivers across both replicas.
3. Connects headless Chromium **exclusively** to `hub-b` (`${replica_base}`), verifies `SSE Live Connected` and Prometheus replica isolation (`ai4j_harness_hub_sse_subscribers` == `0.0` on `hub-a`, `1.0` on `hub-b`).
4. Sends ALL mutating writes **exclusively** to `hub-a` (`${base}`) and asserts zero-reload live cross-replica SSE DOM updates on `hub-b` Chromium across:
   - Ledger (`POST /works`, `POST /tasks`, `POST /tasks/{id}/transition`, `POST /executions`, `POST /executions/{id}/steer`);
   - Dispatch (`POST /packages/agents/install` -> live `ha-worker-agent` card on `hub-b` Dispatch tab);
   - PeerInbox (`POST /peers/messages` -> live `peers-sse-sync-badge` and message row on `hub-b` PeerInbox tab).
5. Confirms direct PostgreSQL `FORCE RLS` fail-closed isolation (`0` visible rows for unbound table owner across `entities`, `events`, and `peer_inbox`) plus committed rows in `ai4j_harness_entities`, `ai4j_harness_peer_inbox`, and `ai4j_harness_events`, then cleanly shuts down both Hub JVMs, Redis, and PG in `finally`.

## Running Against an Existing Live Harness Center

```bash
AI4J_DA_CENTER_URL=http://127.0.0.1:8080 \
AI4J_DA_DB_URL=postgresql://readonly_user@127.0.0.1:5432/ai4j_harness \
AI4J_DA_TENANT_ID=tenant-e2e \
AI4J_DA_LOGIN_USER=e2e-operator \
AI4J_DA_LOGIN_PASSWORD='<from-secret-manager>' \
node scripts/run-da-e2e.mjs
```

## Security & Hygiene Conventions

- **Zero hardcoded secrets**: all credentials and PG URLs with passwords are referenced strictly via `${env:...}` in YAML (`AI4J_DA_LOGIN_USER`, `AI4J_DA_LOGIN_PASSWORD`, `AI4J_HUB_LOCAL_TOKEN`, `AI4J_DA_PG_DB_URL`, `AI4J_DA_PG_UNBOUND_URL`) so `da` redacts secret values across stdout, JSON output, recorded traces, failure bundles, and HTML reports.
- **Strict unique locators**: prefer `testid`, `role` + `name`, and `within`; never commit `at:` pixel coordinates or fragile structural CSS paths.
- **Zero artifact leakage**: never commit `.da/`, `evidence/`, or generated `report.html` into Git. CI uploads failure artifacts only when a job fails.

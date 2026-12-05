# AI4J Studio Cross-Layer E2E Suite (`do-anything` / `da`)

Version-controlled, deterministic, model-free cross-layer acceptance suite for **AI4J Studio Desktop Web (`ai4j-desktop/dist`) + Harness Center Control Plane** covering real headless Chromium UI interactions (`browser.*`), HTTP/SSE contracts (`http.request`), and read-only database persistence assertions (`db.query`).

## Directory Structure

```text
e2e/da/
  README.md                                 # This guide
  server/center-e2e-server.mjs              # Lightweight SQLite-backed Harness Center + static dist host
  cases/
    01-center-auth-and-ledger.yaml          # Auth discovery, auth-local & password login, 2-page cursor pagination, Fleet view, CenterMeshCard toggle, DB count
    02-center-governance-and-db.yaml        # Submission approval/consent, Escalation ruling, Steer, live SSE push, Fleet node approval + SQLite/PG db.query checks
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

3. Ensure Chrome or Chromium is installed (`DA_CHROME` can point to a specific binary when needed), and either **Bun** (`bun:sqlite`, also used to build `ai4j-desktop/dist`) or **Node >= 22.5** (`node:sqlite`) is available.

## Quick Local Run (One Command)

```bash
node scripts/run-da-e2e.mjs
```

What `scripts/run-da-e2e.mjs` does automatically:
1. Runs `da --version` and `da update --check`.
2. Reuses `ai4j-desktop/dist` if already built (or runs `bun run build` in `ai4j-desktop/`).
3. Starts `e2e/da/server/center-e2e-server.mjs` bound to an ephemeral port (`127.0.0.1:0`) backed by a temporary SQLite file using the exact `HarnessSqlDialect` schema (`ai4j_harness_entities`, `ai4j_harness_events`, `ai4j_harness_nodes`).
4. Polls `GET /api/auth/methods` until ready (no blind `sleep`).
5. Runs `da lint e2e/da/cases` followed by `da run e2e/da/cases --output json --record <tmp> --bundle-dir <tmp> --trace-steps`.
6. Cleans up the child process and temporary directories in `finally` — leaving **zero** `.da/` or `evidence/` artifacts inside the repository.

Optional flags:
- `--skip-build`: reuse existing `ai4j-desktop/dist` without invoking Bun.
- `--failure-artifact-dir <dir>`: on failure only, renders `da report` HTML and copies failure bundles into `<dir>` (used by `.github/workflows/studio-ci.yml`).
- `--repeat <N>`: in default local mode, runs `N` isolated iterations—each with a freshly seeded temporary SQLite database and ephemeral Center server—to verify zero flakiness without cross-iteration state mutations. When targeting an external `AI4J_DA_CENTER_URL`, `--repeat <N>` is forwarded directly to `da run` (the external database must be idempotent or reset externally).

## Running Against a Live Spring Boot + PostgreSQL Harness Center

Because `da` `db.query` natively supports both `sqlite:<path>` and `postgresql://...` (not H2), and all queries in `e2e/da/cases/*.yaml` use standard ANSI SQL against `ai4j_harness_entities`, `ai4j_harness_events`, and `ai4j_harness_nodes`, the exact same suite can verify a live Spring Boot + PostgreSQL Center deployment without editing any YAML:

```bash
AI4J_DA_CENTER_URL=http://127.0.0.1:8080 \
AI4J_DA_DB_URL=postgresql://readonly_user@127.0.0.1:5432/ai4j_harness \
AI4J_DA_TENANT_ID=tenant-e2e \
AI4J_DA_LOGIN_USER=e2e-operator \
AI4J_DA_LOGIN_PASSWORD='<from-secret-manager>' \
node scripts/run-da-e2e.mjs
```

## Security & Hygiene Conventions

- **Zero hardcoded secrets**: all credentials are referenced strictly via `${env:AI4J_DA_LOGIN_USER}` and `${env:AI4J_DA_LOGIN_PASSWORD}` in YAML so `da` redacts secret values across stdout, JSON output, recorded traces, failure bundles, and HTML reports.
- **Strict unique locators**: prefer `testid`, `role` + `name`, and `within`; never commit `at:` pixel coordinates or fragile structural CSS paths.
- **Zero artifact leakage**: never commit `.da/`, `evidence/`, or generated `report.html` into Git. CI uploads failure artifacts only when `desktop-da-e2e` fails.

# Repository Guidelines

## Project Identity

- **Project**: `ai4j-sdk`
- **Repository type**: Java 8 Maven monorepo with adjacent docs and demo surfaces
- **Primary language**: Java
- **Build tool**: Maven
- **Frontend/docs surfaces**: `docs-site/` and `ai4j-flowgram-webapp-demo/`

## Monorepo Scope

Treat this repository as a 10-module monorepo plus docs/demo surfaces.

| Path | Role |
|------|------|
| `ai4j-extension-api/` | Lightweight public extension contract: manifest, ServiceLoader discovery, explicit enable/expose gates, extension resources |
| `ai4j-plugin-ask-user/` | Official sample plugin package: host-mediated user clarification tool, command, Skill, and Prompt |
| `ai4j/` | Core SDK: provider access, Chat/Responses, RAG, MCP, vector, image, audio, realtime |
| `ai4j-agent/` | Agent runtime, workflow, trace, memory, subagent/team orchestration |
| `ai4j-coding/` | Coding-agent runtime, workspace-aware tools, outer loop, compaction |
| `ai4j-cli/` | CLI, TUI, ACP host, session/runtime integration |
| `ai4j-spring-boot-starter/` | Spring Boot auto-configuration for core SDK |
| `ai4j-flowgram-spring-boot-starter/` | FlowGram integration, task APIs, trace bridge, starter-side runtime support |
| `ai4j-flowgram-demo/` | Demo backend for FlowGram starter integration |
| `ai4j-bom/` | Version alignment BOM |
| `ai4j-desktop/` | AI4J Studio Desktop (React + TypeScript + Tauri v2 shell; see `ai4j-desktop/ARCHITECTURE.md`) |
| `ai4j-tui/` | AI4J Studio OpenTUI terminal workbench (Bun + SolidJS) |
| `docs-site/` | Docusaurus documentation site |
| `ai4j-flowgram-webapp-demo/` | Web demo frontend surface |

## Harness Anything

- Use `ha` (Harness Anything) for all new project-management work.
- `harness/` is the active private HA ledger with its own nested Git repository. `.harness/` is generated projection/cache state. Neither belongs in code PRs; commit ledger changes inside `harness/` separately when they must be retained.
- Before substantive work, treat `ha capabilities --json` and the relevant `ha <domain> --help` output as the command authority. If this workspace is not initialized, run `ha init --repo-id ai4j-sdk --person-id <person-id> --display-name "<display-name>"`; then inspect `ha daemon status`, `ha agenda`, `ha agent list --json`, `ha squad list --json`, and `ha runtime instance list`.
- `ha doctor --json` is the environment preflight; historical `ha status --json` and `ha check --profile target-project --strict --json` are retired. Do not copy retired commands from older task records; use the live capabilities/help output instead.
- HA writes require explicit actor attribution. Agents use `HARNESS_ACTOR=agent:<id>` or an explicit agent actor; humans use `ha --actor human:<id>`. Do not export a human actor for child processes. Configure `HARNESS_GIT_AUTHOR_NAME` and `HARNESS_GIT_AUTHOR_EMAIL` for local ledger commits.
- The normal write path is the daemon-backed CLI. `HARNESS_DAEMON_MODE=direct` is only for bootstrap, recovery, or isolated tests, and must carry `HARNESS_DIRECT_WRITE_REASON=recovery|test`.
- Fable identities are installed from packages containing `agent.json` or `squad.json`: validate with `ha agent validate --source <dir>` or `ha squad validate --source <dir>`, install with `ha agent install --source <dir>` or `ha squad install --source <dir>`, then read back with `ha agent list --json` plus `ha agent inspect <id>` or `ha squad list --json` plus `ha squad inspect <id>`. Dispatch uses a declared identity plus a ready runtime instance; the instance is an execution resource, not the agent or squad identity.
- Complete work through the current HA lifecycle: acquire an Execution lease (`ha task start`), record progress/evidence, submit with `ha task submit` (or the one-shot `ha task settle` chain), let the owner forward to independent review via `ha task adjudicate --forward`, record `ha task review-execution --review-id <rid> --from-file <review.json>`, consent via `ha task review-consent`, and run `ha task complete`. Declared gates are witnessed via `ha task attest --gate <g> --result pass` or `ha task code-doc reconcile --path <p>`. `ha task review` is compatibility lint, not the approval gate.

## Hard Rules

1. Treat repository guidance as monorepo guidance. Do not plan or review work as if this were only `ai4j/` plus one starter.
2. Keep Java modules compatible with Java 8 unless a task explicitly upgrades the baseline.
3. Never hardcode secrets, provider keys, or local machine paths intended only for one developer. Use env vars or local config.
4. All non-trivial work must use the HA flow: a task under `harness/tasks/`, task-local progress/facts/evidence, targeted regression, typed review, and `ha task complete`.
5. When a change adds or alters a fixed regression surface, update both `docs/05-TEST-QA/Regression-SSoT.md` and `docs/05-TEST-QA/Cadence-Ledger.md`.
6. Do not add new planning, progress, review, or walkthrough files under repo root, legacy `docs/plans` / `docs/tasks`, `docs/09-PLANNING/`, or `docs/10-WALKTHROUGH/`. New task work belongs under the private `harness/tasks/` ledger; existing numbered docs remain tracked regression/history surfaces only.
7. Preserve module boundaries. Core behavior belongs in SDK/runtime modules; starters wire configuration; demos and docs must not become the source of truth for production logic.
8. A feature is not considered closed until verification is recorded in the HA task and `ha task complete <id>` succeeds.
9. Source, test, and script filenames MUST use clear domain-descriptive names and MUST NEVER contain temporary plan/wave/work-package/milestone/priority/test-ID tags (`W01–W99`, `Wave1–Wave9`, `w3-`, `M1–M4`, `P0–P3`, `T29`, `T30`, `Phase1–Phase9`, `Sprint1–Sprint9`). This rule is enforced automatically by `node scripts/check-code-health.mjs`.
10. NEVER push directly to `main` (and do not commit or fast-forward task changes directly onto local `main`). All changes MUST live on a dedicated branch or HA task worktree and merge into `main` through a GitHub Pull Request (`ha task push <id>` or `gh pr create`, followed by PR merge into `main`).

## Repository Structure

### Production Code

- `ai4j/src/main/java`
- `ai4j-extension-api/src/main/java`
- `ai4j-plugin-ask-user/src/main/java`
- `ai4j-agent/src/main/java`
- `ai4j-coding/src/main/java`
- `ai4j-cli/src/main/java`
- `ai4j-spring-boot-starter/src/main/java`
- `ai4j-flowgram-spring-boot-starter/src/main/java`
- `ai4j-flowgram-demo/src/main/java`

### Tests

- Java tests live under each module's `src/test/java`
- Test framework is primarily JUnit 4
- Some suites are pure local tests; others touch live-provider or integration behavior

### Existing Documentation

- `docs/05-TEST-QA/Regression-SSoT.md` and `docs/05-TEST-QA/Cadence-Ledger.md` remain tracked regression governance and are updated when a fixed gate changes.
- `docs/11-REFERENCE/harness-anything-standard.md` is the tracked maintainer reference for the active HA boundary.
- Legacy historical docs remain under:
  - `docs/plans/`
  - `docs/tasks/`
  - `docs/archive/`
- `AGENT.md` is an architecture note for the agent module, not the repo-wide harness charter

## Build And Test Commands

### Maven

- Full package: `mvn -DskipTests package`
- Build one module with dependencies: `mvn -pl <module> -am -DskipTests package`
- Test one module: `mvn -pl <module> -DskipTests=false test`
- Test one class: `mvn -pl <module> -Dtest=<ClassName> -DskipTests=false test`

### Common Modules

- Core SDK: `mvn -pl ai4j -DskipTests=false test`
- Extension API: `mvn -pl ai4j-extension-api -DskipTests=false test`
- Ask User plugin: `mvn -pl ai4j-plugin-ask-user -am -DskipTests=false test`
- Agent runtime: `mvn -pl ai4j-agent -DskipTests=false test`
- Coding runtime: `mvn -pl ai4j-coding -DskipTests=false test`
- CLI host: `mvn -pl ai4j-cli -DskipTests=false test`
- Spring Boot starter: `mvn -pl ai4j-spring-boot-starter -DskipTests=false test`
- FlowGram starter: `mvn -pl ai4j-flowgram-spring-boot-starter -DskipTests=false test`

### Frontend And Docs Surfaces

- `ai4j-desktop/`: run `npm run guard && npm run typecheck && bun test tests/ && npm run test:a2ui && npm run build` (plus `da` live-browser E2E when interactive UI flows change)
- `ai4j-tui/`: run `bun run typecheck` and targeted/deterministic `bun test` suites (`@opentui/solid` `testRender`)
- `docs-site/`: prefer `npm run build` when docs-site content or config changes
- `ai4j-flowgram-webapp-demo/`: run the module-local frontend build/test command when this surface changes

## Coding Style And Constraints

- Java: 4-space indentation, PascalCase classes, lowerCamelCase methods/fields, UPPER_SNAKE_CASE constants
- Keep packages under `io.github.lnyocly.ai4j`
- Match surrounding style; do not do mechanical repo-wide reformatting
- Favor targeted edits over wide churn across modules
- Filenames (source, test, and scripts) MUST be domain-descriptive and MUST NEVER include temporary plan/wave/work-package/milestone/priority/test-ID tags (`W01–W99`, `Wave1–Wave9`, `w3-`, `M1–M4`, `P0–P3`, `T29`, `T30`, `Phase1–Phase9`, `Sprint1–Sprint9`), enforced by `scripts/check-code-health.mjs`

### Desktop UI Design Principles (`ai4j-desktop/`)

- **Avoid unnecessary secondary labels and descriptions. Let the layout do the explaining.**

## Testing Notes

- JUnit dependency baseline is `junit:junit:4.13.2`
- Many provider-facing tests need external credentials or live endpoints; keep those secrets out of git
- Prefer the smallest regression command that covers the changed surface, then escalate per Cadence Ledger

## UI & Cross-Layer E2E Acceptance (`do-anything` / `da`)

When adding or changing interactive UI flows in `ai4j-desktop/` (Desktop Web-hosted / `vite preview` / Tauri UI), `ai4j-flowgram-webapp-demo/`, or cross-layer UI + REST/SSE + database journeys, use **`da`** (`https://github.com/LnYo-Cly/do-anything`, with the `do-anything` skill) as the standard real-UI verification and acceptance tool alongside unit/typecheck/build checks. Keep `ai4j-tui/` terminal frame tests on `@opentui/solid` `testRender`.

1. **Check for `da` updates first (mandatory preflight)**: Before authoring or running `da` cases, run `da update --check` to see whether a newer release is available, and upgrade with `da update` when outdated (if `da` is not installed, install from `LnYo-Cly/do-anything` official installer scripts). Verify live capabilities with `da --version` and `da schema` rather than assuming older flags or YAML syntax.
2. **Manage the service under test explicitly**: `da` never starts or stops the target server. Start the preview/backend on an ephemeral local port, wait until ready, run `da`, and tear the process down cleanly afterwards.
3. **Explore → Export → Lint → Replay**:
   - For new or unfamiliar UI flows, explore interactively via `da session` (on Windows, keep `da session start/step/export/stop` within one shell invocation so the session browser is not reaped between commands) and export deterministic, model-free YAML (`da session export`).
   - Always run `da lint <case-or-dir>` before `da run <case-or-dir> --output json --record <evidence-dir> --trace-steps`, and generate `da report <evidence-dir>` when visual inspection of step screenshots / `target_bounds` is needed.
   - Prefer strict unique locators (`testid`, `role` + `name`, `within`) over fragile structural CSS or raw `at:` coordinates, and combine UI + API (`http.request`) + read-only DB (`db.query`) assertions in one case when verifying end-to-end state changes.
   - Use `desktop.*` (requires a `da` build with `--features desktop`) only when native Tauri OS window controls cannot be covered by `browser.*`.
4. **Hygiene & HA evidence recording**:
   - Never hardcode secrets or tokens in YAML or `--var`; pass them via `${env:NAME}` so `da` redacts them across stdout, JSON, bundles, and reports.
   - Keep `.da/` failure bundles, recorded `evidence/` directories, and HTML reports out of git (never commit them into code PRs). Record exact `da --version`, `da update --check`, `da lint`, `da run` pass/step counts, exit codes, and any unverified scope in the HA task `progress.md` and `closeout.md`.

## Branch And Worktree Naming

- `main` is strictly PR-only: never push directly to `main` and never commit/merge unfinished task work onto local `main`. Always work on a dedicated branch or HA-managed task worktree and merge into `main` via a GitHub Pull Request.
- Existing branch convention in this repo is:
  - `feature/<name>`
  - `fix/<name>`
  - `docs/<name>`
- Harness worktrees should mirror repo conventions:
  - `.worktrees/feature/<name>`
  - `.worktrees/fix/<name>`
  - `.worktrees/docs/<name>`
  - `.worktrees/refactor/<name>`
  - `.worktrees/test/<name>`

## Task-Type Reading Matrix

| Task type | Read first |
|-----------|------------|
| Extension API / plugin ecosystem contract changes | `AGENTS.md`, `docs/11-REFERENCE/harness-anything-standard.md`, and `docs/11-REFERENCE/testing-standard.md` |
| Official plugin package changes | `AGENTS.md`, `docs/11-REFERENCE/harness-anything-standard.md`, and `docs/11-REFERENCE/testing-standard.md` |
| Core SDK / provider / MCP / RAG / vector / agentflow connector changes | `AGENTS.md` and `docs/11-REFERENCE/harness-anything-standard.md` |
| Agent runtime / workflow / trace / subagent changes | `AGENTS.md` and `docs/11-REFERENCE/harness-anything-standard.md` |
| Coding runtime / CLI / TUI / ACP changes | `AGENTS.md`, `docs/11-REFERENCE/harness-anything-standard.md`, and `docs/11-REFERENCE/testing-standard.md` |
| AI4J Studio Desktop (`ai4j-desktop/`) / TUI (`ai4j-tui/`) changes | `AGENTS.md`, `ai4j-desktop/ARCHITECTURE.md`, `node scripts/check-code-health.mjs`, and `do-anything` (`da`) skill for live browser UI acceptance |
| Spring Boot / FlowGram starter / demo integration changes | `AGENTS.md`, `docs/11-REFERENCE/harness-anything-standard.md`, and `docs/11-REFERENCE/testing-standard.md` |
| Regression / smoke / verification work | `docs/11-REFERENCE/testing-standard.md` and `docs/05-TEST-QA/Regression-SSoT.md` |
| Planning / task tracking / SSoT maintenance | `docs/11-REFERENCE/harness-anything-standard.md` and `AGENTS.md` |
| Walkthrough closeout | `docs/11-REFERENCE/harness-anything-standard.md` and the HA task `closeout.md` |
| Worktree setup / branch isolation / multi-agent coordination | `docs/11-REFERENCE/harness-anything-standard.md`, `ha capabilities --json`, and `git worktree --help` |

## Harness Files

- **HA config**: `harness/harness.yaml`
- **HA task ledger**: `harness/tasks/<task-id>-<slug>/`
- **HA decisions/facts/context**: `harness/decisions/`, `harness/tasks/*/facts.md`, and `harness/context/`
- **HA local projection/cache**: `.harness/` (rebuildable; never the source of truth)
- **Historical Feature SSoT**: `docs/09-PLANNING/Feature-SSoT.md` remains summary/history only
- **Regression SSoT**: `docs/05-TEST-QA/Regression-SSoT.md`
- **Cadence Ledger**: `docs/05-TEST-QA/Cadence-Ledger.md`
- **Maintainer reference**: `docs/11-REFERENCE/harness-anything-standard.md`

### Governance Rule

- New tasks, facts, decisions, relations, reviews, and closeouts use HA under `harness/`.
- Do not add new `docs/09-PLANNING/TASKS/` or `docs/10-WALKTHROUGH/` records as a substitute for HA.
- Use `ha --help` and `ha capabilities --json` as the authoritative current command/schema reference; upstream README examples are orientation only.
- Do not hard-delete legacy task directories during migration; archive or supersede them only in a dedicated migration decision/task.

## Execution Flow

1. Run `ha capabilities --json`, inspect `ha daemon status` / `ha agenda`, and initialize/register the active HA workspace when needed.
2. Create, pin, and start an HA task before substantive editing: use `ha task create`, `ha task pin <task-id>`, and `ha task start <task-id>`; use the repository-supported `git worktree` flow when isolation is needed.
3. Record scope and meaningful progress with `ha task progress append`; promote durable observations to Facts and architectural choices to Decisions.
4. Implement in the narrowest correct module boundary.
5. Run targeted regression based on `docs/05-TEST-QA/Cadence-Ledger.md` and record command evidence in the HA task.
6. Update the tracked Regression SSoT/Cadence Ledger if a fixed gate or evidence scope changes.
7. Submit the Execution (`ha task submit <id>`), obtain typed independent review and owner consent when required by risk tier, fill `closeout.md` and submit it via `ha doc sync --submit`, publish and merge the branch into `main` via a GitHub Pull Request (`ha task push <id>` / PR merge — never push directly to `main`), then run `ha task complete <id>` — declared gates need their witnesses first (`ha task attest`, `ha task code-doc reconcile`, or recorded CI observations).
8. Commit outer code/docs separately from the private `harness/` ledger; keep `.harness/` untracked and rebuildable.

## Review Focus

When reviewing changes in this repo, prioritize:

1. Cross-module API breakage
2. Java 8 or starter compatibility regressions
3. Runtime / CLI / FlowGram behavioral regressions
4. Missing regression updates or real UI E2E acceptance evidence (`da`) for newly touched surfaces
5. Drift between code changes and docs/reference guidance

## Scope Limits

These bound what you **propose**, never what you look for. Report anything that is actually wrong here — including a rare-looking case, if this project actually produces it. Then keep the fix in scope.

1. This is not a security paper. Verification is welcome; over-defense is not. Unless this project states otherwise, assume a cooperating operator on their own machine; if it has a real adversary, it will say so and that scope wins.
2. Do not add hashes, checksums, or fingerprints unless the hash replaces a materially more expensive operation **and** its result changes what happens next.
3. No defensive scaffolding: no feature flags, migration frameworks, compat layers, or wrappers for cases that do not occur here.
4. No corner-case obsession: exotic encodings, symlink races, RTL text, and millisecond races are out of scope unless the case is reachable through this project's supported use — its documented inputs, its published interface, its real data. Reachable is enough; you do not need a reproduction. Constructible in principle is not enough.
5. Where judgement is needed, judge. Do not replace it with a scoring table, a checklist, or a re-verification loop over something already settled.
6. None of this overrides security, migration, verification, or review that the user, this project's own conventions, or a higher-priority rule asked for. Those were requested; they are the work, not scope creep.

### Calibration

Shapes already seen. Examples, not a checklist — a real finding is not dismissed by resembling one:

| | Shape |
|---|---|
| H | hashing every row of two spreadsheets to answer what comparing cells answers |
| H | writing checksum files that nothing ever reads |
| E | hardening the accounts of an app that has no users and no deployment |
| R | auditing your own patch all night while the feature stays unwritten |
| R | a reviewer that returns a failing verdict on everything |
| O | guards whose justification is the previous guard, not the requirement |

And two that look like the above and are not. **Report these:**

| | Shape |
|---|---|
| ✓ | a digest that lets you skip re-reading a large file you already have |
| ✓ | a rare-looking input this project's own documentation example produces |

Before running any check, answer: what specific failure would this detect, and what would I do differently if it occurred? No answer means do not run it.

Say plainly when something is correct. Do not manufacture findings.

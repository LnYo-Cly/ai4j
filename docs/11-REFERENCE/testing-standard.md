# Testing Standard

> Last updated: 2026-12-31

## Test Frameworks

| Surface | Framework / Tooling | Notes |
|---------|----------------------|-------|
| Java modules | JUnit 4 (`junit:junit:4.13.2`) | Primary baseline across the monorepo |
| Spring Boot starters | JUnit 4 + Spring Boot test support | Used for auto-configuration and controller/integration cases |
| HTTP/provider contracts | OkHttp `MockWebServer`, local fixtures, targeted contract tests | Prefer deterministic tests first |
| Persistence/runtime integration | H2 and local integration fixtures | Used in multiple runtime/starter tests |
| `docs-site/` | `npm run build`, `npm run typecheck` | Build-and-type safety rather than unit tests |
| `ai4j-flowgram-webapp-demo/` | `npm test`, `npm run lint`, `npm run ts-check`, `npm run build` | Add DA for interactive changes |

## Regression Layers

| Layer | When To Use | Contract |
|-------|-------------|----------|
| Local required baseline | every non-trivial task that touches an executable surface | deterministic, no provider credentials, no real external service dependency, safe for local and CI |
| Live provider opt-in | provider/protocol/runtime behavior cannot be proven with local doubles | explicit approval, env-only credentials, sanitized evidence, rate-limit/provider-failure notes |
| Credential release opt-in | signing, publishing, deployment, or hosted demo | explicit operator approval, no committed secrets, command and environment assumptions recorded |

Tasks should close on the smallest local-required gate that covers the changed surface. Escalate to live or credential gates only when the task goal explicitly requires behavior that local tests cannot prove.

## Layered Test Matrix

Start with the smallest test that can reproduce the defect or demonstrate the new behavior. Cover the success path and the relevant failure or boundary condition. Read across a row only as far as the change reaches, then apply the [required gates](../05-TEST-QA/Cadence-Ledger.md#trigger-rules).

| Surface | Unit | Interface / protocol | Integration | UI / frame | End to end |
| --- | --- | --- | --- | --- | --- |
| Desktop | Bun tests for stores, hooks and draft state | REST errors, SSE updates, A2UI payloads | Hydrate saved state and reconnect to the daemon | DA drives production components with controlled data in `fixture-workbench.yaml` | DA drives the CLI-hosted production bundle. Reopen an unsent draft and check the exact text and server trajectory |
| TUI | Bun tests for formatting and state | Check daemon requests and SSE decoding | Attach, disconnect and reconnect to the local daemon or Hub | Use `@opentui/solid` `testRender` for keys, focus and terminal width | For a terminal workflow, drive the real terminal client against the affected service and verify the resulting state. DA can check the shared API separately |
| CLI | JUnit 4 command parsing and session rules | Assert ACP envelopes, HTTP status and body, SSE order and errors | Start an isolated daemon and check session or worker state | Check Java terminal output when rendering changes | Exercise the packaged CLI with `cli.run` or DA HTTP steps against the running daemon. Add a UI journey when a client flow changes |
| SDK | JUnit 4 model and codec tests | Use `MockWebServer` for request shape, streaming and errors | Check local stores, H2 or starter wiring where affected | Test a visible effect in its consuming client | Exercise the changed public API through its consumer. Real provider claims require [approved live tests](#live-provider-test-policy) |

### Focused commands

Run Maven and Node commands from the repository root. Run Bun and npm commands in the named module. These examples give fast feedback during development. Find the applicable gates in the [regression matrix](../05-TEST-QA/Regression-SSoT.md#four-surface-layered-test-matrix).

- **Desktop** — In `ai4j-desktop/`, start draft recovery checks with `bun test tests/pane-manager-and-reload.test.tsx`. The Desktop baseline is `npm run guard && npm run typecheck && bun test tests/ && npm run test:a2ui && npm run build`. Add the [DA recovery case](../05-TEST-QA/Cadence-Ledger.md#studio-session-recovery-rg-039-rg-043) when the interaction changes.
- **TUI** — In `ai4j-tui/`, run `bun run typecheck` and the affected frame suite, for example `bun test src/harnessRuntimes.test.tsx`.
- **CLI** — For command behavior, run `mvn -pl ai4j-cli -am -Dtest=CodeCommandTest -Dsurefire.failIfNoSpecifiedTests=false -DskipTests=false test`. For session reads and rejected resume, follow the DA preflight below and run `node scripts/run-da-e2e.mjs --mode cli-session --repeat 2` without a browser.
- **SDK** — For the stream contract, run `mvn -pl ai4j -am -Dtest=ModelStreamContractTest -Dsurefire.failIfNoSpecifiedTests=false -DskipTests=false test`. Confirm the named suite actually ran in the owning module whenever allowing empty upstream modules.

## Impact-Based Selection

1. Identify the changed behavior, the module that owns it and the affected consumers. For example, a terminal layout fix needs a frame assertion. A shared session response change needs a daemon contract test and checks in each affected client.
2. For routed runs, use [verification-map.yaml](../../verification-map.yaml) and the case `covers` globs. A leaf change stays local. A `contractPaths` match includes direct and transitive consumers. Follow the [coverage rules](../05-TEST-QA/Regression-SSoT.md#da-acceptance-contract) for missing matches and full runs.
3. Run the selected cases against the stack each case requires. Record the scope actually verified. Keep required CI, merge and release checks at their [declared cadence](../05-TEST-QA/Cadence-Ledger.md#four-surface-selection-rule).

For example, after DA preflight, preview the CLI session API selection for a bridge change from the repository root. Expect only `daemon-session-api.yaml` for this selector. Check Desktop recovery separately if the shared flow changed.

```sh
da list ai4j-desktop/tests/da --project ai4j-cli --suite daemon-session --layer api --changed-file ai4j-cli/src/main/java/io/github/lnyocly/ai4j/cli/rpc/TuiBridgeService.java --output json
```

## DA Verification Protocol

Use [do-anything](https://github.com/LnYo-Cly/do-anything) (`da`) for changed interactive Desktop flows (Web-hosted, Vite preview or Tauri), FlowGram web demo interactions and cross-layer UI journeys. Pair DA with the relevant unit, interface, integration and build checks. HTTP-only and CLI cases can run without a browser. Use `browser.*` for web interactions and a desktop-enabled build (`--features desktop`) with `desktop.*` for native controls the browser cannot reach.

1. **Preflight.** Install DA from its official installer if missing. Before writing or running cases, run `da update --check` and use `da update` if outdated. Check `da --version` and `da schema` for available steps.
2. **Prepare the target.** DA expects an existing service. Use the case runner or start only the required services on ephemeral loopback ports with isolated data. Check identity and readiness before opening the UI. Stop owned processes and sessions even on failure.
3. **Explore → Export → Lint → Replay.** For unfamiliar UI, use `da session start`, `da session step`, `da session export` and `da session stop` in one shell invocation on Windows. Export deterministic, model-free YAML. Prefer unique `testid` or `role` plus `name`, scoped with `within`. Avoid structural CSS and reserve `at:` for opaque surfaces without accessible targets.
4. **Assert the result.** For a state change, correlate the same record across the visible UI, `http.request` response and read-only `db.query` where storage is in scope. For SSE, assert the pushed update without reloading. A successful HTTP status alone cannot prove event delivery or durable state.
5. **Replay.** For new and existing cases run `da lint <case-or-dir>` before `da run <case-or-dir> --output json --record <empty-evidence-dir> --trace-steps`. Inspect the failing step in `report.json`. Use `da report <evidence-dir>` to review screenshots and `target_bounds`.
6. **Protect credentials.** Reference secrets only through `${env:NAME}`. Never pass secret values in YAML, `--var` or variable files. Keep `.da/`, failure bundles, recordings and HTML reports out of Git.
7. **Record evidence.** In the HA task's `progress.md` and `closeout.md`, record update result, version, schema check, target and fixtures, sanitized commands, lint outcome, case and step counts (passed, failed, errors, skipped), exit codes, evidence location and unverified scope. Distinguish controlled data, real daemon, remote worker, native shell and live provider results.

## Test Directory Structure

| Path | Purpose |
|------|---------|
| `ai4j/src/test/java` | Core SDK and provider-facing tests |
| `ai4j-extension-api/src/test/java` | Extension manifest, discovery, enable/expose, and registry contract tests |
| `ai4j-plugin-ask-user/src/test/java` | Official sample plugin manifest, ServiceLoader, validator, tool/command envelope, and resource tests |
| `ai4j-agent/src/test/java` | Agent runtime, memory, workflow, trace tests |
| `ai4j-coding/src/test/java` | Coding runtime, tools, shell/apply-patch tests |
| `ai4j-cli/src/test/java` | Java CLI, terminal rendering, ACP, daemon and session tests |
| `ai4j-tui/src/` | OpenTUI client and frame tests alongside the implementation |
| `ai4j-desktop/tests/` | Desktop Bun tests and DA cases under `da/`, including the CLI session API case |
| `e2e/da/` | Center, Hub, Knowledge and routing cases with [runner instructions](../../e2e/da/README.md) |
| `ai4j-spring-boot-starter/src/test/java` | Starter auto-configuration tests |
| `ai4j-flowgram-spring-boot-starter/src/test/java` | FlowGram starter and controller/integration tests |

## Naming Conventions

- Java test classes: `*Test.java`
- Java test methods: describe behavior, not implementation detail
- Frontend/docs commands: use existing package scripts instead of ad-hoc shell commands

## Coverage Expectations

- Public API or protocol changes must add or update tests in the narrowest owning module
- Cross-module behavior changes must verify both the owner module and the first consuming surface
- Starter changes should cover both bean wiring and one realistic integration path
- CLI/TUI behavior changes should prefer targeted unit/integration tests before manual smoke
- Docs-site and web-demo changes must at minimum pass their local build/type gates

## Preferred Regression Entrypoints

### Java Modules

- Full package: `mvn -DskipTests package`
- Extension API: `mvn -pl ai4j-extension-api -DskipTests=false test`
- Ask User plugin: `mvn -pl ai4j-plugin-ask-user -am -DskipTests=false test`
- Core SDK: `mvn -pl ai4j -am -DskipTests=false test`
- Agent runtime: `mvn -pl ai4j-agent -am -DskipTests=false test`
- Coding runtime: `mvn -pl ai4j-coding -am -DskipTests=false test`
- CLI host: `mvn -pl ai4j-cli -am -DskipTests=false test`
- Core starter: `mvn -pl ai4j-spring-boot-starter -am -DskipTests=false test`
- FlowGram starter: `mvn -pl ai4j-flowgram-spring-boot-starter -am -DskipTests=false test`

Use `-am` for clean-checkout local and CI verification so upstream module dependencies are built with the tested module. A narrower command without `-am` is acceptable only when the required upstream artifacts are already known to be current.

### Frontend And Docs

- Docs build: `npm run build` in `docs-site/`
- Docs typecheck: `npm run typecheck` in `docs-site/`
- The docs-site scripts already include the required 8GB Node heap; do not prepend `NODE_OPTIONS=--max-old-space-size=8192` in new task evidence unless testing an environment override.
- Web demo tests: `npm test` in `ai4j-flowgram-webapp-demo/`
- Web demo lint: `npm run lint` in `ai4j-flowgram-webapp-demo/`
- Web demo typecheck: `npm run ts-check` in `ai4j-flowgram-webapp-demo/`
- Web demo build: `npm run build` in `ai4j-flowgram-webapp-demo/`

## Live-Provider Test Policy

- Prefer deterministic local tests for default regression gates
- Tests that need provider credentials or external services must keep secrets outside git and must not provide embedded/default credential values
- Credential-dependent tests must use explicit env vars or an external secret store and skip cleanly when credentials are absent
- Default Maven test runs exclude `io.github.lnyocly.ai4j.test.LiveProviderTest`
- Run live-provider tests only with `-P live-provider-tests`, for example:
  - `mvn -pl ai4j -P live-provider-tests -Dtest=<ProviderTest> -DskipTests=false test`
  - `mvn -pl ai4j-agent -P live-provider-tests -Dtest=<LiveTest> -DskipTests=false test`
  - `mvn -pl ai4j-coding -P live-provider-tests -Dtest=<LiveTest> -DskipTests=false test`
- When live-provider validation is required, record it as `live-provider-opt-in` or `credential-release-opt-in` with higher Evidence Depth in `docs/05-TEST-QA/Regression-SSoT.md`
- Do not silently rely on developer-local credentials; document env var names, provider/model assumptions, command, result, and skip/failure reason in HA task progress and closeout
- Live-provider failures caused by rate limits, quota, provider outage, or missing credentials are not local baseline failures; classify them as opt-in residuals unless the task explicitly made live behavior the release gate

## Regression Control

- Fixed gates are tracked in `docs/05-TEST-QA/Regression-SSoT.md`
- Trigger rules are tracked in `docs/05-TEST-QA/Cadence-Ledger.md`
- New user-facing or integration-facing surfaces must be mapped into both files

## Test Authoring Principles

1. Keep tests deterministic by default; isolate live-provider checks from normal regression.
2. Prefer the narrowest owning module for first-line verification.
3. Use local doubles, fixtures, `MockWebServer`, or in-memory stores before real external dependencies.
4. One failure should explain the broken contract clearly enough for the next agent to continue.
5. When a bug spans modules, add at least one regression at the lowest module that can prevent recurrence.

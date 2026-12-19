# Configurable Code-Health & Module Boundary Guard

`scripts/check-code-health.mjs` is a zero-dependency (Node built-ins only) static guard for
file-size/ratchet ceilings, layering rules, cross-module import boundaries, secret/local-path
hygiene, and domain-only filename hygiene. It reads a declarative `code-health.config.json`
and normalizes Windows/Linux/macOS paths to `/`.

## Usage

```bash
node scripts/check-code-health.mjs                        # Verify using repo-root code-health.config.json (or built-in ai4j-sdk defaults)
node scripts/check-code-health.mjs --config path/to.json  # Verify with an explicit config
node scripts/check-code-health.mjs --json                 # Deterministic JSON report on stdout
node scripts/check-code-health.mjs --update-baseline      # Lower/refresh ratchet baseline (refuses raises without --allow-raise)
node scripts/check-code-health.mjs --allow-raise          # Only with --update-baseline when a raise was explicitly justified
```

- When `--config` is omitted, the script probes `code-health.config.json` at the repository root
  derived from the script location (`scripts/..`), so `cd ai4j-desktop && npm run guard` stays
  path-independent. If no file exists, the built-in ai4j-sdk defaults apply unchanged.
- Exit code is `0` when there are zero violations, `1` otherwise (including config errors).
- `--json` prints only one JSON object on stdout, including when violations or config errors occur.

## Config Reference

| Key | Purpose |
|---|---|
| `version` | Config schema version (`1`). |
| `root` | Directory scanned, relative to the config file (default `.`). |
| `baselinePath` | Ratchet baseline JSON path relative to `root`; `null` disables baseline file loading. |
| `limits` | Line ceilings keyed by suffix without dot (`ts`, `java`, ...); `tsx` falls back to `ts` when omitted. |
| `scanTargets` | Files checked for size, secrets, local paths. Entries support `id`, `extensions`, `includePrefixes`, `includePathSegments`, `excludeSuffixes`. |
| `skipDirs` | Array (skipped at any depth) or `{ "root": [...], "anyDepth": [...] }`. Root entries are skipped only at the repo root. |
| `filenameHygieneTargets` | Path glob patterns (for example `packages/*/src/`, `scripts/`) checked for forbidden filename tags. |
| `filenameHygienePatterns` | Regex source strings for forbidden filename tags (defaults to the ai4j-sdk wave/milestone/priority/test-ID patterns). |
| `layerRules` | Array of `{ id, from, forbidImports, message, hint }`. Files under `from` path patterns may not import matching targets. |
| `moduleBoundaries` | Array of module descriptors (see below). |
| `ratchets` | Array of custom ratchets (see below). |
| `contentRules` | Array of `{ id, targets, pattern, flags, message, hint }` regex bans on first match. |
| `secretPatterns` | Array of `{ id, name, pattern, flags }`; defaults to built-in provider/GitHub/Slack key patterns. Pass `[]` to disable. |
| `localPathPatterns` | Array of `{ id, name, pattern, flags }`; defaults to built-in Windows home / local repo path patterns. Pass `[]` to disable. |
| `importAliases` | TS/JS path aliases as `[{ "prefix": "@/" , "target": "packages/web/src/" }]` or an object map. |
| `javaSourceRoots` | Optional extra Java source roots for resolving `import a.b.C;` into repo paths. Module roots ending in `/java/` are detected automatically. |

### Matching semantics

- `forbidImports` entries are literal prefixes (`@/components/`, `io.github.lnyocly.ai4j.cli.`) or regex literals (`"/doanything/i"`).
- Path fields (`from`, `filenameHygieneTargets`, `internalPaths`, `publicPaths`) are repo-relative prefixes; `*` matches within a path segment and a trailing `/` matches the whole subtree.
- `scanTargets` include fields are ANDed when present; `extensions` matched case-insensitively.

### Module boundaries

```json
{
  "id": "kernel",
  "roots": ["kernel/src/main/java/"],
  "extensions": [".java"],
  "publicPaths": ["kernel/src/main/java/com/example/kernel/api/"],
  "internalPaths": ["kernel/src/main/java/com/example/kernel/internal/"],
  "forbidImports": ["com.example.cli.", "/doanything/i"],
  "privateByDefault": false,
  "hint": "Import only the public contract."
}
```

- Files under `roots` are checked for `forbidImports` (raw specifier or resolved repo path match).
- Files **outside** a module may not resolve into its `internalPaths` unless the resolved path is also covered by `publicPaths`.
- Set `privateByDefault: true` to reject any cross-module import into `roots` that is not under `publicPaths`.
- TS/JS static scanning covers `import ... from`, side-effect `import "..."`, `export ... from`, `require("...")`, and dynamic `import("...")`.
- Java static scanning covers `import` and `import static`; `a.b.C` resolves to `<javaSourceRoot>/a/b/C.java` for every declared Java source root.
- Violations use rule IDs `module-boundary/<module-id>/forbidden-import`, `module-boundary/<module-id>/internal-path`, or `module-boundary/<module-id>/private-module-import` with file, line, target, and hint.

### Ratchets and baseline

- `kind: "per-file-count"` tracks occurrences per file in `baseline[baselineSection]` (`{ "path": count }`).
- `kind: "total-count"` tracks a global count in `baseline[baselineKey]` (numeric).
- Both file-size ratchets (`baseline.files`) and configured ratchets refuse to raise ceilings via `--update-baseline` unless `--allow-raise` is passed. Baseline values may only shrink.
- `messages` accepts `new`, `grow`, `shrink`, and `eliminated` templates with `{file}`, `{count}`, `{allowed}`, and `{delta}` placeholders.

## JSON Report

`--json` emits a stable, parseable document:

```json
{
  "schema": "code-health-report/v1",
  "ok": false,
  "configSource": "config-file",
  "summary": {
    "checkedFiles": 12,
    "checkedSizeFiles": 8,
    "checkedTargets": { "web-ts": 8 },
    "filenameHygienePaths": 12,
    "ratchets": {},
    "limits": { "ts": 600 },
    "baseline": { "path": "code-health-baseline.json", "exists": true, "filesCount": 2 }
  },
  "violations": [
    {
      "ruleId": "module-boundary/billing/internal-path",
      "file": "packages/web/src/modules/orders/service.ts",
      "line": 1,
      "message": "Cross-module import ...",
      "target": "../billing/internal/ledger",
      "hint": "Import billing contracts from ...",
      "severity": "error"
    }
  ],
  "ratchetTips": []
}
```

Violations are sorted by file, line, rule id, target, and message for deterministic CI output.

## Adopting In Another Project

1. Copy `scripts/check-code-health.mjs` and the `scripts/code-health/` directory into your
   repository's `scripts/` folder (Node 18+; zero npm dependencies).
2. Copy `scripts/code-health/config.template.json` to `code-health.config.json` at your repository
   root and adjust paths, limits, aliases, and module boundaries.
3. Run `node scripts/check-code-health.mjs --json` in CI or locally.
4. Optionally create an empty baseline file at `baselinePath`; then use `--update-baseline` only
   when locking in reductions.

## ai4j-sdk Boundaries

The repository root `code-health.config.json` mirrors the built-in defaults and adds:
- `ai4j-harness` (main + test Java) may not import `ai4j-cli`, `ai4j-desktop`, `ai4j.da.*`,
  `harness.da.*`, or `doanything` domain packages.
- `ai4j-extension-api` may not import `ai4j-harness` (the public extension contract stays standalone).
- The existing desktop layering rule (`src/lib`, `src/api`, `src/a2ui` cannot import `@/components` or `@/App`),
  file-size ceilings, `.getStore()` ratchet, `text-[12px]` density ratchet, filename hygiene, and
  secret/local-path hygiene remain enabled.

## Tests

```bash
node --test scripts/code-health/checkCodeHealth.test.mjs
```

Fixtures are created in the OS temp directory and removed after each test; tests never write into
the repository.

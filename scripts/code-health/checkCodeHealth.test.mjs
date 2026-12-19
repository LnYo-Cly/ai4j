import assert from "node:assert/strict"
import { spawnSync } from "node:child_process"
import fs from "node:fs"
import os from "node:os"
import path from "node:path"
import test from "node:test"
import { fileURLToPath } from "node:url"
import { DEFAULT_CONFIG } from "./defaultConfig.mjs"

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const REPO_ROOT = path.resolve(__dirname, "../..")
const SCRIPT = path.join(REPO_ROOT, "scripts/check-code-health.mjs")

function createFixture(t, config, files) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "code-health-fixture-"))
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }))
  const fullConfig = {
    version: 1,
    baselinePath: null,
    skipDirs: { root: [], anyDepth: [".git"] },
    filenameHygieneTargets: [],
    filenameHygienePatterns: [],
    secretPatterns: [],
    localPathPatterns: [],
    ...config,
  }
  fs.writeFileSync(path.join(dir, "code-health.config.json"), JSON.stringify(fullConfig, null, 2), "utf8")
  for (const [rel, content] of Object.entries(files)) {
    const full = path.join(dir, rel)
    fs.mkdirSync(path.dirname(full), { recursive: true })
    fs.writeFileSync(full, content, "utf8")
  }
  return dir
}

function runFixture(dir, args = [], options = {}) {
  const script = options.script || SCRIPT
  const cliArgs = options.config === false ? [] : ["--config", path.join(dir, "code-health.config.json")]
  return spawnSync(process.execPath, [script, ...cliArgs, ...args], {
    cwd: dir,
    encoding: "utf8",
  })
}

function parseJson(proc) {
  assert.doesNotThrow(() => JSON.parse(proc.stdout), `stdout must be valid JSON:\n${proc.stdout}\nstderr:\n${proc.stderr}`)
  return JSON.parse(proc.stdout)
}

const TS_BOUNDARY_CONFIG = {
  limits: { ts: 600 },
  scanTargets: [{ id: "ts-src", extensions: [".ts", ".tsx"], includePrefixes: ["src/"] }],
  layerRules: [
    {
      id: "desktop-layering",
      from: ["src/lib/"],
      forbidImports: ["@/components/", "@/App"],
      message: "Layering violation: pure lib module must not import UI components ({target}).",
      hint: "Invert the dependency or move shared logic into src/lib.",
    },
  ],
  importAliases: [{ prefix: "@/", target: "src/" }],
  moduleBoundaries: [
    {
      id: "billing",
      roots: ["src/modules/billing/"],
      extensions: [".ts", ".tsx", ".js"],
      publicPaths: ["src/modules/billing/public/"],
      internalPaths: ["src/modules/billing/internal/"],
      forbidImports: ["src/modules/legacy/"],
      hint: "Import billing public contracts from src/modules/billing/public only.",
    },
    {
      id: "orders",
      roots: ["src/modules/orders/"],
      extensions: [".ts", ".tsx", ".js"],
    },
  ],
}

const JAVA_BOUNDARY_CONFIG = {
  limits: { java: 800 },
  scanTargets: [{ id: "java-main", extensions: [".java"], includePathSegments: ["/src/main/java/"] }],
  moduleBoundaries: [
    {
      id: "kernel",
      roots: ["kernel/src/main/java/"],
      extensions: [".java"],
      publicPaths: ["kernel/src/main/java/io/github/example/kernel/api/"],
      internalPaths: ["kernel/src/main/java/io/github/example/kernel/internal/"],
      forbidImports: ["io.github.example.cli."],
      hint: "Keep the kernel free of CLI dependencies; import public contracts only.",
    },
    {
      id: "app",
      roots: ["app/src/main/java/"],
      extensions: [".java"],
    },
  ],
}

const JAVA_BASE_FILES = {
  "kernel/src/main/java/io/github/example/kernel/api/Contract.java":
    "package io.github.example.kernel.api;\n\npublic interface Contract {}\n",
  "kernel/src/main/java/io/github/example/kernel/internal/Ledger.java":
    "package io.github.example.kernel.internal;\n\npublic class Ledger {}\n",
}

test("repository code-health.config.json matches the built-in default config", () => {
  const rootConfig = JSON.parse(fs.readFileSync(path.join(REPO_ROOT, "code-health.config.json"), "utf8"))
  assert.deepEqual(rootConfig, DEFAULT_CONFIG)
})

test("TS legal public contract import passes and JSON output is deterministic", (t) => {
  const dir = createFixture(t, TS_BOUNDARY_CONFIG, {
    "src/modules/billing/public/contract.ts": "export function createInvoice() {\n  return 1\n}\n",
    "src/modules/billing/internal/ledger.ts": "export const ledger = []\n",
    "src/modules/orders/service.ts":
      'import { createInvoice } from "../billing/public/contract"\n\nexport const invoice = createInvoice()\n',
  })
  const first = runFixture(dir, ["--json"])
  assert.equal(first.status, 0, first.stderr)
  const report = parseJson(first)
  assert.equal(report.schema, "code-health-report/v1")
  assert.equal(report.ok, true)
  assert.deepEqual(report.violations, [])
  assert.equal(report.summary.checkedTargets["ts-src"], 3)

  const second = runFixture(dir, ["--json"])
  assert.equal(second.status, 0)
  assert.equal(first.stdout, second.stdout, "JSON output must be deterministic across runs")

  const textRun = runFixture(dir)
  assert.equal(textRun.status, 0, textRun.stderr)
  assert.match(textRun.stdout, /\[code-health\] PASS \(0 violations\)\./)
})

test("TS relative import into internalPaths fails with file, line, rule id, target, and hint", (t) => {
  const dir = createFixture(t, TS_BOUNDARY_CONFIG, {
    "src/modules/billing/internal/ledger.ts": "export const ledger = []\n",
    "src/modules/orders/service.ts":
      'import { ledger } from "../billing/internal/ledger"\n\nexport const value = ledger\n',
  })
  const jsonRun = runFixture(dir, ["--json"])
  assert.equal(jsonRun.status, 1, jsonRun.stderr)
  const report = parseJson(jsonRun)
  assert.equal(report.ok, false)
  assert.equal(report.violations.length, 1)
  const violation = report.violations[0]
  assert.equal(violation.ruleId, "module-boundary/billing/internal-path")
  assert.equal(violation.file, "src/modules/orders/service.ts")
  assert.equal(violation.line, 1)
  assert.equal(violation.target, "../billing/internal/ledger")
  assert.match(violation.hint, /public/i)

  const textRun = runFixture(dir)
  assert.equal(textRun.status, 1)
  assert.match(textRun.stderr, /src\/modules\/orders\/service\.ts:1/)
  assert.match(textRun.stderr, /\[module-boundary\/billing\/internal-path\]/)
})

test("CommonJS require() into internalPaths is also rejected", (t) => {
  const dir = createFixture(t, TS_BOUNDARY_CONFIG, {
    "src/modules/billing/internal/ledger.js": "module.exports = { ledger: [] }\n",
    "src/modules/orders/loader.js": 'const ledger = require("../billing/internal/ledger")\nmodule.exports = ledger\n',
  })
  const jsonRun = runFixture(dir, ["--json"])
  assert.equal(jsonRun.status, 1, jsonRun.stderr)
  const report = parseJson(jsonRun)
  assert.equal(report.violations[0].ruleId, "module-boundary/billing/internal-path")
  assert.equal(report.violations[0].file, "src/modules/orders/loader.js")
  assert.equal(report.violations[0].line, 1)
})

test("layerRules reject forbidden TS imports with precise diagnostics", (t) => {
  const dir = createFixture(t, TS_BOUNDARY_CONFIG, {
    "src/lib/ui.ts": 'import { Button } from "@/components/Button"\n\nexport const X = Button\n',
  })
  const jsonRun = runFixture(dir, ["--json"])
  assert.equal(jsonRun.status, 1, jsonRun.stderr)
  const report = parseJson(jsonRun)
  const violation = report.violations.find((entry) => entry.ruleId === "desktop-layering")
  assert.ok(violation, JSON.stringify(report.violations))
  assert.equal(violation.file, "src/lib/ui.ts")
  assert.equal(violation.line, 1)
  assert.equal(violation.target, "@/components/Button")
  assert.match(violation.message, /Layering violation/)
  assert.match(violation.hint, /Invert/)

  const textRun = runFixture(dir)
  assert.equal(textRun.status, 1)
  assert.match(textRun.stderr, /src\/lib\/ui\.ts:1 \[desktop-layering\]/)
})

test("Java public contract import passes while internalPaths import fails", (t) => {
  const legalDir = createFixture(t, JAVA_BOUNDARY_CONFIG, {
    ...JAVA_BASE_FILES,
    "app/src/main/java/io/github/example/app/Service.java":
      "package io.github.example.app;\n\nimport io.github.example.kernel.api.Contract;\n\npublic class Service implements Contract {}\n",
  })
  const legalRun = runFixture(legalDir, ["--json"])
  assert.equal(legalRun.status, 0, legalRun.stderr)
  assert.equal(parseJson(legalRun).ok, true)

  const illegalDir = createFixture(t, JAVA_BOUNDARY_CONFIG, {
    ...JAVA_BASE_FILES,
    "app/src/main/java/io/github/example/app/Service.java":
      "package io.github.example.app;\n\nimport io.github.example.kernel.internal.Ledger;\n\npublic class Service {\n  Ledger ledger;\n}\n",
  })
  const illegalRun = runFixture(illegalDir, ["--json"])
  assert.equal(illegalRun.status, 1, illegalRun.stderr)
  const report = parseJson(illegalRun)
  const violation = report.violations.find(
    (entry) => entry.ruleId === "module-boundary/kernel/internal-path",
  )
  assert.ok(violation, JSON.stringify(report.violations))
  assert.equal(violation.file, "app/src/main/java/io/github/example/app/Service.java")
  assert.equal(violation.line, 3)
  assert.equal(violation.target, "io.github.example.kernel.internal.Ledger")

  const textRun = runFixture(illegalDir)
  assert.equal(textRun.status, 1)
  assert.match(textRun.stderr, /Service\.java:3 \[module-boundary\/kernel\/internal-path\]/)
})

test("Java module forbidImports rejects reverse CLI dependencies", (t) => {
  const dir = createFixture(t, JAVA_BOUNDARY_CONFIG, {
    ...JAVA_BASE_FILES,
    "kernel/src/main/java/io/github/example/kernel/KernelService.java":
      "package io.github.example.kernel;\n\nimport io.github.example.cli.CliThing;\n\npublic class KernelService {\n  CliThing thing;\n}\n",
  })
  const jsonRun = runFixture(dir, ["--json"])
  assert.equal(jsonRun.status, 1, jsonRun.stderr)
  const report = parseJson(jsonRun)
  const violation = report.violations.find(
    (entry) => entry.ruleId === "module-boundary/kernel/forbidden-import",
  )
  assert.ok(violation, JSON.stringify(report.violations))
  assert.equal(violation.file, "kernel/src/main/java/io/github/example/kernel/KernelService.java")
  assert.equal(violation.line, 3)
  assert.equal(violation.target, "io.github.example.cli.CliThing")
})

test("grandfathered file growth ratchet blocks the change and refuses baseline raise", (t) => {
  const legacyLines = Array.from({ length: 11 }, (_, index) => `export const v${index} = ${index}`).join("\n")
  const dir = createFixture(
    t,
    {
      limits: { ts: 10 },
      baselinePath: "baseline.json",
      scanTargets: [{ id: "src-ts", extensions: [".ts"], includePrefixes: ["src/"] }],
    },
    {
      "baseline.json": JSON.stringify({ version: 2, limits: { ts: 10 }, files: { "src/legacy.ts": 10 } }),
      "src/legacy.ts": legacyLines,
    },
  )
  const jsonRun = runFixture(dir, ["--json"])
  assert.equal(jsonRun.status, 1, jsonRun.stderr)
  const report = parseJson(jsonRun)
  const violation = report.violations.find((entry) => entry.ruleId === "file-size-ratchet")
  assert.ok(violation, JSON.stringify(report.violations))
  assert.equal(violation.file, "src/legacy.ts")
  assert.match(violation.message, /grew from 10 -> 11/)

  const baselineBefore = fs.readFileSync(path.join(dir, "baseline.json"), "utf8")
  const updateRun = runFixture(dir, ["--update-baseline"])
  assert.equal(updateRun.status, 1)
  assert.match(updateRun.stderr, /Refusing to raise\/add file-size baseline for src\/legacy\.ts/)
  assert.equal(fs.readFileSync(path.join(dir, "baseline.json"), "utf8"), baselineBefore)
})

test("new unlisted file above limit fails with file-size-new rule id", (t) => {
  const tooLong = Array.from({ length: 12 }, (_, index) => `export const n${index} = ${index}`).join("\n")
  const dir = createFixture(
    t,
    {
      limits: { ts: 10 },
      baselinePath: "baseline.json",
      scanTargets: [{ id: "src-ts", extensions: [".ts"], includePrefixes: ["src/"] }],
    },
    {
      "baseline.json": JSON.stringify({ version: 2, limits: { ts: 10 }, files: {} }),
      "src/newFile.ts": tooLong,
    },
  )
  const jsonRun = runFixture(dir, ["--json"])
  assert.equal(jsonRun.status, 1, jsonRun.stderr)
  const report = parseJson(jsonRun)
  const violation = report.violations.find((entry) => entry.ruleId === "file-size-new")
  assert.ok(violation)
  assert.equal(violation.file, "src/newFile.ts")
  assert.match(violation.message, /has 12 lines \(limit 10\)/)
})

test("configured secret, local path, and filename hygiene patterns report structured findings", (t) => {
  const dir = createFixture(
    t,
    {
      limits: { ts: 600 },
      scanTargets: [{ id: "src-ts", extensions: [".ts"], includePrefixes: ["src/"] }],
      filenameHygieneTargets: ["src/"],
      filenameHygienePatterns: ["(^|[-_.])(?:[wW]\\d{1,2}[a-zA-Z]?)(?=$|[-_.A-Z])"],
      secretPatterns: [{ id: "custom-token", name: "Custom token", pattern: "TOKEN_[A-Z]{8}" }],
      localPathPatterns: [{ id: "home-dir", name: "Home dir", pattern: "/home/[a-z]+/" }],
    },
    {
      "src/W01Feature.ts": 'export const token = "TOKEN_ABCDEFGH"\nexport const dir = "/home/alice/work"\n',
    },
  )
  const jsonRun = runFixture(dir, ["--json"])
  assert.equal(jsonRun.status, 1, jsonRun.stderr)
  const report = parseJson(jsonRun)
  assert.ok(report.violations.some((entry) => entry.ruleId === "filename-hygiene"))
  const secret = report.violations.find((entry) => entry.ruleId === "secret-custom-token")
  assert.ok(secret)
  assert.equal(secret.file, "src/W01Feature.ts")
  assert.equal(secret.line, 1)
  assert.match(secret.message, /Custom token/)
  const localPath = report.violations.find((entry) => entry.ruleId === "local-path-home-dir")
  assert.ok(localPath)
  assert.equal(localPath.line, 2)
  assert.match(localPath.message, /Home dir/)
})

test("auto-detects code-health.config.json at the script repository root and falls back safely", (t) => {
  const dir = createFixture(
    t,
    {
      limits: { ts: 5 },
      scanTargets: [{ id: "src-ts", extensions: [".ts"], includePrefixes: ["src/"] }],
      filenameHygieneTargets: [],
      filenameHygienePatterns: [],
      secretPatterns: [],
      localPathPatterns: [],
      skipDirs: { root: [".git"], anyDepth: [".git"] },
    },
    {
      "src/app.ts": "export const app = 1\n",
    },
  )
  fs.cpSync(path.join(REPO_ROOT, "scripts/code-health"), path.join(dir, "scripts/code-health"), {
    recursive: true,
  })
  fs.copyFileSync(SCRIPT, path.join(dir, "scripts/check-code-health.mjs"))
  const copiedScript = path.join(dir, "scripts/check-code-health.mjs")
  const discovered = runFixture(dir, ["--json"], { config: false, script: copiedScript })
  assert.equal(discovered.status, 0, discovered.stderr)
  const report = parseJson(discovered)
  assert.equal(report.ok, true)
  assert.equal(report.configSource, "config-file")
  assert.equal(report.summary.checkedTargets["src-ts"], 1)

  fs.rmSync(path.join(dir, "code-health.config.json"))
  fs.rmSync(path.join(dir, "src"), { recursive: true, force: true })
  const fallback = runFixture(dir, ["--json"], { config: false, script: copiedScript })
  assert.equal(fallback.status, 0, fallback.stderr)
  const fallbackReport = parseJson(fallback)
  assert.equal(fallbackReport.ok, true)
  assert.equal(fallbackReport.configSource, "builtin-default")
})

test("missing config path fails with parseable JSON error when --json is set", (t) => {
  const dir = createFixture(t, {}, { "src/app.ts": "export const app = 1\n" })
  const proc = spawnSync(
    process.execPath,
    [SCRIPT, "--config", path.join(dir, "missing-config.json"), "--json"],
    { cwd: dir, encoding: "utf8" },
  )
  assert.equal(proc.status, 1)
  const report = parseJson(proc)
  assert.equal(report.ok, false)
  assert.match(report.error.message, /Config file not found/)
})

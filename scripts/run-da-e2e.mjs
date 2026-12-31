#!/usr/bin/env node
/**
 * Cross-platform (Windows & Linux Ubuntu CI) `do-anything` (`da`) cross-layer E2E runner.
 *
 * Modes:
 *   1. Default (`--mode sqlite`):
 *      Zero-dependency SQLite Harness Center E2E server + compiled `ai4j-desktop/dist`
 *      running `01-center-auth-and-ledger.yaml` & `02-center-governance-and-db.yaml` (< 1 min PR gate).
 *   2. Real Hub + PostgreSQL (`--mode hub`):
 *      Starts the real executable `ai4j-harness-hub` Fat JAR (hosting real `ai4j-desktop/dist`)
 *      connected to a real PostgreSQL 15/17 database with non-superuser `NOBYPASSRLS` role
 *      enforcing `FORCE ROW LEVEL SECURITY` (via local `AI4J_TEST_PG_BIN` ephemeral cluster
 *      or external `AI4J_TEST_PG_URL` service container) and runs all non-HA Hub cases
 *      (`03-hub-real-pg-e2e.yaml` & `04-hub-dispatch-peer-e2e.yaml`).
 *   3. Knowledge Workbench (`--mode knowledge`):
 *      Zero-dependency Knowledge E2E server + compiled `ai4j-desktop/dist` running
 *      `05-knowledge-workbench-e2e.yaml` covering KnowledgeMountPill, Wiki GFM/wikilinks/citations,
 *      lifted Wiki compile stream survival, Pipeline debounced preview, read-only Auto-Tune guard,
 *      one-shot Citation focus jump, and real `POST /knowledge/paths/inspect` classification.
 *   4. Dual-Replica Stateless Hub + PostgreSQL + Redis SSE (`--mode hub-ha`):
 *      Starts TWO real `ai4j-harness-hub` Fat JAR replicas (`hub-a` + `hub-b`) sharing the same
 *      real PostgreSQL `FORCE RLS` schema and Redis Pub/Sub (`AI4J_TEST_REDIS_HOST` or local
 *      ephemeral RESP2 Pub/Sub broker), running `06-hub-cluster-ha-redis-sse-e2e.yaml`.
 *   5. Dual-Account Multi-Edge + Bare Git Collaboration Range (`--mode hub-collab`):
 *      Starts `collab-bare-git-harness.mjs` (1 local bare Git origin + 2 isolated Edge clones +
 *      SQLite ledger + compiled `ai4j-desktop/dist`) and runs `07-hub-multi-edge-collab-e2e.yaml`
 *      across all 7 Wave 1-3 collaboration scenarios in one zero-network command.
 *   6. CLI session API (`--mode cli-session`):
 *      Starts a fresh loopback CLI daemon for the HTTP-only invalid resume case.
 *   7. External Center override (`AI4J_DA_CENTER_URL` + `AI4J_DA_DB_URL`):
 *      Targets an already-running Harness Center + SQLite/PostgreSQL database directly.
 *
 * Usage:
 *   node scripts/run-da-e2e.mjs
 *   node scripts/run-da-e2e.mjs --mode cli-session
 *   node scripts/run-da-e2e.mjs --skip-build
 *   node scripts/run-da-e2e.mjs --mode knowledge --skip-build
 *   node scripts/run-da-e2e.mjs --mode hub
 *   node scripts/run-da-e2e.mjs --mode hub-ha
 *   node scripts/run-da-e2e.mjs --mode hub --skip-build --hub-jar ai4j-harness-hub/target/ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar
 *   node scripts/run-da-e2e.mjs --failure-artifact-dir /tmp/da-failure-artifacts
 */

import { spawn, spawnSync } from "node:child_process"
import crypto from "node:crypto"
import fs from "node:fs"
import os from "node:os"
import { createInterface } from "node:readline"
import path from "node:path"
import { fileURLToPath } from "node:url"
import {
  ensureHubFatJar,
  provisionPostgres,
  provisionRedis,
  startRealHubProcess,
} from "../e2e/da/server/hub-pg-harness.mjs"

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const REPO_ROOT = path.resolve(__dirname, "..")
const DESKTOP_DIR = path.join(REPO_ROOT, "ai4j-desktop")
const DIST_INDEX = path.join(DESKTOP_DIR, "dist", "index.html")
const CASES_DIR = path.join(REPO_ROOT, "e2e", "da", "cases")
const HUB_CASE_PATTERN = /^\d+-hub-.*\.ya?ml$/i
const HUB_HA_CASE_PATTERN = /^\d+-hub-.*-ha-.*\.ya?ml$/i
const HUB_COLLAB_CASE_PATTERN = /^\d+-hub-multi-edge-collab-.*\.ya?ml$/i
const KNOWLEDGE_CASE_PATTERN = /^\d+-knowledge-.*\.ya?ml$/i
const SERVER_SCRIPT = path.join(REPO_ROOT, "e2e", "da", "server", "center-e2e-server.mjs")
const KNOWLEDGE_SERVER_SCRIPT = path.join(REPO_ROOT, "e2e", "da", "server", "knowledge-e2e-server.mjs")
const COLLAB_SERVER_SCRIPT = path.join(REPO_ROOT, "e2e", "da", "server", "collab-bare-git-harness.mjs")

function resolveDefaultSqliteCases() {
  if (!fs.existsSync(CASES_DIR)) return [CASES_DIR]
  const files = fs
    .readdirSync(CASES_DIR)
    .filter(
      (name) =>
        /\.ya?ml$/i.test(name) &&
        !HUB_CASE_PATTERN.test(name) &&
        !HUB_COLLAB_CASE_PATTERN.test(name) &&
        !KNOWLEDGE_CASE_PATTERN.test(name),
    )
    .sort()
    .map((name) => path.join(CASES_DIR, name))
  return files.length > 0 ? files : [CASES_DIR]
}

function resolveDefaultHubCases() {
  if (!fs.existsSync(CASES_DIR)) return [CASES_DIR]
  const files = fs
    .readdirSync(CASES_DIR)
    .filter(
      (name) =>
        HUB_CASE_PATTERN.test(name) && !HUB_HA_CASE_PATTERN.test(name) && !HUB_COLLAB_CASE_PATTERN.test(name),
    )
    .sort()
    .map((name) => path.join(CASES_DIR, name))
  return files.length > 0 ? files : [CASES_DIR]
}

function resolveDefaultHubCollabCases() {
  if (!fs.existsSync(CASES_DIR)) return [CASES_DIR]
  const files = fs
    .readdirSync(CASES_DIR)
    .filter((name) => HUB_COLLAB_CASE_PATTERN.test(name))
    .sort()
    .map((name) => path.join(CASES_DIR, name))
  return files.length > 0 ? files : [CASES_DIR]
}

function resolveDefaultHubHaCases() {
  if (!fs.existsSync(CASES_DIR)) return [CASES_DIR]
  const files = fs
    .readdirSync(CASES_DIR)
    .filter((name) => HUB_HA_CASE_PATTERN.test(name))
    .sort()
    .map((name) => path.join(CASES_DIR, name))
  return files.length > 0 ? files : [CASES_DIR]
}

function resolveDefaultKnowledgeCases() {
  if (!fs.existsSync(CASES_DIR)) return [CASES_DIR]
  const files = fs
    .readdirSync(CASES_DIR)
    .filter((name) => KNOWLEDGE_CASE_PATTERN.test(name))
    .sort()
    .map((name) => path.join(CASES_DIR, name))
  return files.length > 0 ? files : [CASES_DIR]
}

export function parseArgs(argv) {
  const opts = {
    mode: "sqlite",
    skipBuild: false,
    skipHubBuild: false,
    hubJar: "",
    failureArtifactDir: "",
    casesPaths: [],
    explicitCases: false,
    repeat: 1,
  }
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (arg === "--mode" && argv[i + 1]) {
      opts.mode = String(argv[++i]).trim().toLowerCase()
    } else if (arg.startsWith("--mode=")) {
      opts.mode = arg.slice("--mode=".length).trim().toLowerCase()
    } else if (arg === "--skip-build") {
      opts.skipBuild = true
    } else if (arg === "--skip-hub-build") {
      opts.skipHubBuild = true
    } else if (arg === "--hub-jar" && argv[i + 1]) {
      opts.hubJar = path.resolve(argv[++i])
    } else if (arg.startsWith("--hub-jar=")) {
      opts.hubJar = path.resolve(arg.slice("--hub-jar=".length))
    } else if (arg === "--failure-artifact-dir" && argv[i + 1]) {
      opts.failureArtifactDir = path.resolve(argv[++i])
    } else if (arg === "--cases" && argv[i + 1]) {
      opts.casesPaths.push(path.resolve(argv[++i]))
      opts.explicitCases = true
    } else if (arg === "--repeat" && argv[i + 1]) {
      opts.repeat = Math.max(1, Number(argv[++i]) || 1)
    }
  }
  if (
    opts.mode !== "cli-session" &&
    opts.mode !== "sqlite" &&
    opts.mode !== "hub" &&
    opts.mode !== "knowledge" &&
    opts.mode !== "hub-ha" &&
    opts.mode !== "hub-collab"
  ) {
    throw new Error(
      `Unsupported --mode '${opts.mode}'. Expected 'sqlite', 'cli-session', 'hub', 'hub-collab', 'knowledge', or 'hub-ha'.`,
    )
  }
  if (opts.mode === "cli-session") {
    if (opts.explicitCases) throw new Error("--mode cli-session runs only daemon-session-api.yaml. Omit --cases.")
    opts.casesPaths = [path.join(DESKTOP_DIR, "tests", "da", "daemon-session-api.yaml")]
  } else if (opts.casesPaths.length === 0) {
    if (opts.mode === "hub-collab") {
      opts.casesPaths = resolveDefaultHubCollabCases()
    } else if (opts.mode === "hub-ha") {
      opts.casesPaths = resolveDefaultHubHaCases()
    } else if (opts.mode === "hub") {
      opts.casesPaths = resolveDefaultHubCases()
    } else if (opts.mode === "knowledge") {
      opts.casesPaths = resolveDefaultKnowledgeCases()
    } else {
      opts.casesPaths = resolveDefaultSqliteCases()
    }
  }
  return opts
}

function resolveExecutable(explicitEnv, candidates) {
  if (explicitEnv && fs.existsSync(explicitEnv)) {
    return explicitEnv
  }
  for (const candidate of candidates) {
    if (!candidate) continue
    if (path.isAbsolute(candidate)) {
      if (fs.existsSync(candidate)) return candidate
    } else {
      const probe = spawnSync(candidate, ["--version"], { encoding: "utf8" })
      if (probe.status === 0) return candidate
    }
  }
  return null
}

function resolveDaBinary() {
  const isWin = process.platform === "win32"
  const home = os.homedir()
  const localAppData = process.env.LOCALAPPDATA || path.join(home, "AppData", "Local")
  const candidates = isWin
    ? [
        path.join(home, ".local", "bin", "da.exe"),
        path.join(localAppData, "Programs", "da", "da.exe"),
        path.join(home, ".cargo", "bin", "da.exe"),
        "da.exe",
        "da",
      ]
    : [
        path.join(home, ".local", "bin", "da"),
        "/usr/local/bin/da",
        path.join(home, ".cargo", "bin", "da"),
        "da",
      ]
  const bin = resolveExecutable(process.env.AI4J_DA_BIN, candidates)
  if (!bin) {
    throw new Error(
      "Could not find `da` CLI binary. Install from https://github.com/LnYo-Cly/do-anything or set AI4J_DA_BIN.",
    )
  }
  return bin
}

function resolveBunBinary() {
  const isWin = process.platform === "win32"
  const home = os.homedir()
  const candidates = isWin
    ? [path.join(home, ".bun", "bin", "bun.exe"), "bun.exe", "bun"]
    : [path.join(home, ".bun", "bin", "bun"), "/usr/local/bin/bun", "bun"]
  return resolveExecutable(process.env.AI4J_BUN_BIN, candidates)
}

function nodeSupportsBuiltinSqlite() {
  const probe = spawnSync(
    process.execPath,
    ["-e", "import('node:sqlite').then(() => process.exit(0)).catch(() => process.exit(1))"],
    { encoding: "utf8" },
  )
  return probe.status === 0
}

function runSyncChecked(bin, args, options = {}) {
  return spawnSync(bin, args, {
    cwd: options.cwd || REPO_ROOT,
    env: options.env || process.env,
    encoding: "utf8",
    maxBuffer: 32 * 1024 * 1024,
    timeout: options.timeoutMs || undefined,
  })
}

function runAsyncChecked(bin, args, options = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(bin, args, {
      cwd: options.cwd || REPO_ROOT,
      env: options.env || process.env,
      stdio: ["ignore", "pipe", "pipe"],
    })
    let stdout = ""
    let stderr = ""
    let settled = false
    let timer = null
    if (options.timeoutMs) {
      timer = setTimeout(() => {
        if (!settled) {
          stopChildProcess(child).catch(() => {})
        }
      }, options.timeoutMs)
      timer.unref()
    }
    child.stdout.setEncoding("utf8")
    child.stdout.on("data", (chunk) => {
      stdout += chunk
    })
    child.stderr.setEncoding("utf8")
    child.stderr.on("data", (chunk) => {
      stderr += chunk
    })
    child.on("error", (err) => {
      if (settled) return
      settled = true
      if (timer) clearTimeout(timer)
      reject(err)
    })
    child.on("close", (code) => {
      if (settled) return
      settled = true
      if (timer) clearTimeout(timer)
      resolve({ status: code, stdout, stderr })
    })
  })
}

function ensureDesktopDist(skipBuild) {
  if (fs.existsSync(DIST_INDEX)) {
    console.log(`[da-e2e] Reusing compiled frontend bundle: ${path.relative(REPO_ROOT, DIST_INDEX)}`)
    return
  }
  if (skipBuild) {
    throw new Error(`--skip-build was set, but ${DIST_INDEX} does not exist.`)
  }
  const bunBin = resolveBunBinary()
  if (!bunBin) {
    throw new Error("`ai4j-desktop/dist/index.html` is missing and `bun` was not found to build it.")
  }
  console.log("[da-e2e] Building ai4j-desktop production bundle...")
  if (!fs.existsSync(path.join(DESKTOP_DIR, "node_modules"))) {
    const installRes = runSyncChecked(bunBin, ["install"], { cwd: DESKTOP_DIR })
    if (installRes.status !== 0) {
      throw new Error(`bun install failed:\n${installRes.stdout}\n${installRes.stderr}`)
    }
  }
  const buildRes = runSyncChecked(bunBin, ["run", "build"], { cwd: DESKTOP_DIR })
  if (buildRes.status !== 0) {
    throw new Error(`bun run build failed:\n${buildRes.stdout}\n${buildRes.stderr}`)
  }
  if (!fs.existsSync(DIST_INDEX)) {
    throw new Error(`Build completed without producing ${DIST_INDEX}`)
  }
}

async function waitForHttpReady(url, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs
  let lastError = ""
  while (Date.now() < deadline) {
    try {
      const res = await fetch(url)
      if (res.ok) {
        return
      }
      lastError = `HTTP ${res.status}`
    } catch (err) {
      lastError = err instanceof Error ? err.message : String(err)
    }
    await new Promise((resolve) => setTimeout(resolve, 150))
  }
  throw new Error(`Timed out waiting for ${url} (${lastError})`)
}

export async function startLocalCenterServer({
  dbPath,
  tenantId,
  loginUser,
  loginPassword,
  serverScript = SERVER_SCRIPT,
  readyTimeoutMs = 15000,
  readyPath = "/api/auth/methods",
}) {
  const bunBin = resolveBunBinary()
  let runtimeBin = null
  if (bunBin) {
    runtimeBin = bunBin
  } else if (nodeSupportsBuiltinSqlite()) {
    runtimeBin = process.execPath
  } else {
    throw new Error(
      "Neither `bun` (bun:sqlite) nor Node >= 22.5 (node:sqlite) is available to run the SQLite Center E2E server.",
    )
  }

  console.log(`[da-e2e] Starting SQLite Harness Center E2E server via ${path.basename(runtimeBin)}...`)
  const child = spawn(runtimeBin, [serverScript], {
    cwd: REPO_ROOT,
    env: {
      ...process.env,
      AI4J_DA_DIST_DIR: path.join(DESKTOP_DIR, "dist"),
      AI4J_DA_DB_PATH: dbPath,
      AI4J_DA_HOST: "127.0.0.1",
      AI4J_DA_PORT: "0",
      AI4J_DA_TENANT_ID: tenantId,
      AI4J_DA_LOGIN_USER: loginUser,
      AI4J_DA_LOGIN_PASSWORD: loginPassword,
    },
    stdio: ["ignore", "pipe", "pipe"],
  })

  try {
    const readyInfo = await new Promise((resolve, reject) => {
      let settled = false
      let stdoutBuf = ""
      let stderrBuf = ""
      const finishResolve = (value) => {
        if (settled) return
        settled = true
        clearTimeout(timer)
        resolve(value)
      }
      const finishReject = (err) => {
        if (settled) return
        settled = true
        clearTimeout(timer)
        reject(err)
      }
      const timer = setTimeout(() => {
        finishReject(new Error(`Timed out waiting for center-e2e-server ready line.\nstderr:\n${stderrBuf}`))
      }, readyTimeoutMs)

      child.on("error", (err) => {
        finishReject(new Error(`Failed to spawn center-e2e-server: ${err.message}`))
      })

      child.stdout.setEncoding("utf8")
      child.stdout.on("data", (chunk) => {
        stdoutBuf += chunk
        const lines = stdoutBuf.split(/\r?\n/)
        stdoutBuf = lines.pop() || ""
        for (const line of lines) {
          const trimmed = line.trim()
          if (!trimmed.startsWith("{")) continue
          try {
            const parsed = JSON.parse(trimmed)
            if (parsed.ready && parsed.url) {
              finishResolve(parsed)
              return
            }
          } catch {
            // ignore non-JSON stdout
          }
        }
      })

      child.stderr.setEncoding("utf8")
      child.stderr.on("data", (chunk) => {
        stderrBuf += chunk
      })

      child.on("exit", (code, signal) => {
        finishReject(
          new Error(`center-e2e-server exited prematurely (code=${code}, signal=${signal}).\nstderr:\n${stderrBuf}`),
        )
      })
    })

    await waitForHttpReady(`${readyInfo.url}${readyPath}`, readyTimeoutMs)
    return { child, ...readyInfo }
  } catch (err) {
    await stopChildProcess(child)
    throw err
  }
}

export async function startLocalKnowledgeServer({
  fixtureDir,
  serverScript = KNOWLEDGE_SERVER_SCRIPT,
  readyTimeoutMs = 15000,
  readyPath = "/health",
} = {}) {
  console.log(`[da-e2e] Starting Knowledge Wave 1 E2E server via ${path.basename(process.execPath)}...`)
  const child = spawn(process.execPath, [serverScript], {
    cwd: REPO_ROOT,
    env: {
      ...process.env,
      AI4J_DA_DIST_DIR: path.join(DESKTOP_DIR, "dist"),
      AI4J_DA_HOST: "127.0.0.1",
      AI4J_DA_PORT: "0",
      ...(fixtureDir ? { AI4J_DA_FIXTURE_DIR: fixtureDir } : {}),
    },
    stdio: ["ignore", "pipe", "pipe"],
  })

  try {
    const readyInfo = await new Promise((resolve, reject) => {
      let settled = false
      let stdoutBuf = ""
      let stderrBuf = ""
      const finishResolve = (value) => {
        if (settled) return
        settled = true
        clearTimeout(timer)
        resolve(value)
      }
      const finishReject = (err) => {
        if (settled) return
        settled = true
        clearTimeout(timer)
        reject(err)
      }
      const timer = setTimeout(() => {
        finishReject(new Error(`Timed out waiting for knowledge-e2e-server ready line.\nstderr:\n${stderrBuf}`))
      }, readyTimeoutMs)

      child.on("error", (err) => {
        finishReject(new Error(`Failed to spawn knowledge-e2e-server: ${err.message}`))
      })

      child.stdout.setEncoding("utf8")
      child.stdout.on("data", (chunk) => {
        stdoutBuf += chunk
        const lines = stdoutBuf.split(/\r?\n/)
        stdoutBuf = lines.pop() || ""
        for (const line of lines) {
          const trimmed = line.trim()
          if (!trimmed.startsWith("{")) continue
          try {
            const parsed = JSON.parse(trimmed)
            if (parsed.ready && parsed.url) {
              finishResolve(parsed)
              return
            }
          } catch {
            // ignore non-JSON stdout
          }
        }
      })

      child.stderr.setEncoding("utf8")
      child.stderr.on("data", (chunk) => {
        stderrBuf += chunk
      })

      child.on("exit", (code, signal) => {
        finishReject(
          new Error(`knowledge-e2e-server exited prematurely (code=${code}, signal=${signal}).\nstderr:\n${stderrBuf}`),
        )
      })
    })

    await waitForHttpReady(`${readyInfo.url}${readyPath}`, readyTimeoutMs)
    return { child, ...readyInfo }
  } catch (err) {
    await stopChildProcess(child)
    throw err
  }
}

export async function startLocalCollabServer({
  rootDir,
  ownerToken,
  teammateToken,
  tenantId,
  serverScript = COLLAB_SERVER_SCRIPT,
  readyTimeoutMs = 20000,
} = {}) {
  console.log(`[da-e2e] Starting Collab Range server (bare Git + 2 edges + SQLite) via ${path.basename(process.execPath)}...`)
  const child = spawn(process.execPath, [serverScript], {
    cwd: REPO_ROOT,
    env: {
      ...process.env,
      AI4J_DA_DIST_DIR: path.join(DESKTOP_DIR, "dist"),
      AI4J_DA_HOST: "127.0.0.1",
      AI4J_DA_PORT: "0",
      AI4J_DA_TENANT_ID: tenantId,
      AI4J_COLLAB_ROOT: rootDir,
      AI4J_COLLAB_OWNER_TOKEN: ownerToken,
      AI4J_COLLAB_TEAMMATE_TOKEN: teammateToken,
    },
    stdio: ["ignore", "pipe", "pipe"],
  })

  try {
    const readyInfo = await new Promise((resolve, reject) => {
      let settled = false
      let stdoutBuf = ""
      let stderrBuf = ""
      const finishResolve = (value) => {
        if (settled) return
        settled = true
        clearTimeout(timer)
        resolve(value)
      }
      const finishReject = (err) => {
        if (settled) return
        settled = true
        clearTimeout(timer)
        reject(err)
      }
      const timer = setTimeout(() => {
        finishReject(new Error(`Timed out waiting for collab-bare-git-harness ready line.\nstderr:\n${stderrBuf}`))
      }, readyTimeoutMs)

      child.on("error", (err) => finishReject(new Error(`Failed to spawn collab-bare-git-harness: ${err.message}`)))
      child.stdout.setEncoding("utf8")
      child.stdout.on("data", (chunk) => {
        stdoutBuf += chunk
        const lines = stdoutBuf.split(/\r?\n/)
        stdoutBuf = lines.pop() || ""
        for (const line of lines) {
          const trimmed = line.trim()
          if (!trimmed.startsWith("{")) continue
          try {
            const parsed = JSON.parse(trimmed)
            if (parsed.ready && parsed.url) {
              finishResolve(parsed)
              return
            }
          } catch {
            // ignore non-JSON stdout
          }
        }
      })
      child.stderr.setEncoding("utf8")
      child.stderr.on("data", (chunk) => {
        stderrBuf += chunk
      })
      child.on("exit", (code, signal) => {
        finishReject(
          new Error(`collab-bare-git-harness exited prematurely (code=${code}, signal=${signal}).\nstderr:\n${stderrBuf}`),
        )
      })
    })

    await waitForHttpReady(`${readyInfo.url}/api/collab/health`, readyTimeoutMs)
    return { child, ...readyInfo }
  } catch (err) {
    await stopChildProcess(child)
    throw err
  }
}

export async function stopChildProcess(child) {
  if (!child || child.exitCode !== null || child.signalCode !== null) {
    return
  }
  await new Promise((resolve) => {
    let settled = false
    const finish = () => {
      if (settled) return
      settled = true
      clearTimeout(forceTimer)
      resolve()
    }
    child.once("exit", finish)
    child.once("close", finish)
    try {
      child.kill("SIGTERM")
    } catch {
      // ignore
    }
    const forceTimer = setTimeout(() => {
      if (child.exitCode === null && child.signalCode === null) {
        if (process.platform === "win32" && child.pid) {
          spawnSync("taskkill", ["/PID", String(child.pid), "/T", "/F"], { stdio: "ignore" })
        } else {
          try {
            child.kill("SIGKILL")
          } catch {
            // ignore
          }
        }
      }
      finish()
    }, 2500)
    forceTimer.unref()
  })
}

function copyDirRecursive(src, dst) {
  if (!fs.existsSync(src)) return
  fs.mkdirSync(dst, { recursive: true })
  for (const entry of fs.readdirSync(src, { withFileTypes: true })) {
    const from = path.join(src, entry.name)
    const to = path.join(dst, entry.name)
    if (entry.isDirectory()) {
      copyDirRecursive(from, to)
    } else {
      fs.copyFileSync(from, to)
    }
  }
}

function summarizeParsedReport(parsedReport, exitCode, wallMs) {
  const cases = Array.isArray(parsedReport?.cases) ? parsedReport.cases : []
  const totalSteps = cases.reduce((sum, c) => sum + (Array.isArray(c.steps) ? c.steps.length : 0), 0)
  const casesPassed = cases.filter((c) => c.passed === true || c.status === "passed").length
  return {
    exitCode,
    wallMs,
    casesTotal: cases.length,
    casesPassed,
    totalSteps,
    cases: cases.map((c) => {
      const failedStep = Array.isArray(c.steps)
        ? c.steps.find((s) => s.status && s.status !== "passed" && s.status !== "skipped")
        : null
      return {
        name: c.name,
        file: c.file || c.case_file,
        passed: c.passed ?? c.status === "passed",
        durationMs: c.duration_ms,
        steps: Array.isArray(c.steps) ? c.steps.length : 0,
        error: c.error || null,
        failedStep: failedStep
          ? {
              index: failedStep.index,
              kind: failedStep.kind || failedStep.step,
              status: failedStep.status,
              error: failedStep.error || null,
              assertions: failedStep.assertions || null,
            }
          : null,
      }
    }),
  }
}

async function runDaSuitePass({
  daBin,
  casesPaths,
  baseUrl,
  dbUrl = "",
  tenantId = "",
  extraVars = {},
  filterArgs = [],
  recordDir,
  bundleDir,
  daEnv,
  runLint,
  forwardRepeat = 1,
  failureArtifactDir = "",
  label = "",
}) {
  const prefix = label ? `[da-e2e] [${label}]` : "[da-e2e]"
  const targetList = Array.isArray(casesPaths) ? casesPaths : [casesPaths]
  const displayTargets = targetList.map((p) => path.relative(REPO_ROOT, p)).join(", ")
  const commonVars = ["--var", `base=${baseUrl}`]
  if (tenantId) {
    commonVars.push("--var", `tenant_id=${tenantId}`)
  }
  if (dbUrl) {
    commonVars.push("--var", `db_url=${dbUrl}`)
  }
  for (const [k, v] of Object.entries(extraVars || {})) {
    if (v !== undefined && v !== null) {
      commonVars.push("--var", `${k}=${String(v)}`)
    }
  }

  if (runLint) {
    console.log(`${prefix} Running da lint on ${displayTargets}...`)
    const lintRes = await runAsyncChecked(daBin, ["lint", ...targetList, ...filterArgs, ...commonVars], { env: daEnv })
    if (lintRes.stdout) process.stdout.write(lintRes.stdout)
    if (lintRes.stderr) process.stderr.write(lintRes.stderr)
    if (lintRes.status !== 0) {
      const lintCode = lintRes.status || 3
      const err = new Error(`da lint failed with exit code ${lintCode}`)
      err.exitCode = lintCode
      throw err
    }
  }

  const runArgs = [
    "run",
    ...targetList,
    ...filterArgs,
    "--output",
    "json",
    "--record",
    recordDir,
    "--bundle-dir",
    bundleDir,
    "--trace-steps",
    ...commonVars,
  ]
  if (forwardRepeat > 1) {
    runArgs.push("--repeat", String(forwardRepeat))
  }

  console.log(`${prefix} Running da cross-layer suite...`)
  const startedAt = Date.now()
  const runRes = await runAsyncChecked(daBin, runArgs, { env: daEnv })
  const wallMs = Date.now() - startedAt
  const exitCode = runRes.status ?? 1

  let parsedReport = null
  if (runRes.stdout && runRes.stdout.trim()) {
    try {
      parsedReport = JSON.parse(runRes.stdout)
    } catch {
      process.stdout.write(runRes.stdout)
    }
  }
  if (runRes.stderr && runRes.stderr.trim()) {
    process.stderr.write(runRes.stderr)
  }

  if (exitCode !== 0 && failureArtifactDir) {
    fs.mkdirSync(failureArtifactDir, { recursive: true })
    const htmlPath = path.join(failureArtifactDir, "report.html")
    if (fs.existsSync(recordDir)) {
      await runAsyncChecked(daBin, ["report", recordDir, "-o", htmlPath], { env: daEnv })
      copyDirRecursive(recordDir, path.join(failureArtifactDir, "evidence"))
    }
    if (fs.existsSync(bundleDir)) {
      copyDirRecursive(bundleDir, path.join(failureArtifactDir, "failures"))
    }
    console.log(`${prefix} Exported failure artifacts & HTML report to ${failureArtifactDir}`)
  }

  return {
    exitCode,
    wallMs,
    parsedReport,
    summary: parsedReport ? summarizeParsedReport(parsedReport, exitCode, wallMs) : null,
  }
}

function printSummary({ mode, daVersion, repeat, exitCode, totalWallMs, iterationSummaries }) {
  if (repeat === 1 && iterationSummaries.length === 1) {
    const only = iterationSummaries[0]
    console.log(
      JSON.stringify(
        {
          mode,
          daVersion,
          repeat: 1,
          exitCode: only.exitCode,
          wallMs: only.wallMs,
          casesTotal: only.casesTotal,
          casesPassed: only.casesPassed,
          totalSteps: only.totalSteps,
          cases: only.cases,
        },
        null,
        2,
      ),
    )
    return
  }
  const iterationsPassed = iterationSummaries.filter((it) => it.exitCode === 0).length
  const casesTotal = iterationSummaries.reduce((sum, it) => sum + it.casesTotal, 0)
  const casesPassed = iterationSummaries.reduce((sum, it) => sum + it.casesPassed, 0)
  const totalSteps = iterationSummaries.reduce((sum, it) => sum + it.totalSteps, 0)
  console.log(
    JSON.stringify(
      {
        mode,
        daVersion,
        repeat,
        iterationsCompleted: iterationSummaries.length,
        iterationsPassed,
        exitCode,
        wallMs: totalWallMs,
        casesTotal,
        casesPassed,
        totalSteps,
        iterations: iterationSummaries,
      },
      null,
      2,
    ),
  )
}

async function runRealHubMode({ opts, daBin, daVersion, tmpRoot }) {
  ensureDesktopDist(opts.skipBuild)
  const hubJar = ensureHubFatJar({
    repoRoot: REPO_ROOT,
    explicitJar: opts.hubJar,
    skipBuild: opts.skipHubBuild,
  })

  const tenantId = process.env.AI4J_DA_TENANT_ID || "tenant-hub-e2e"
  const staticToken =
    process.env.AI4J_HUB_LOCAL_TOKEN || `hub-e2e-tok-${crypto.randomBytes(12).toString("hex")}`
  const distDir = path.join(DESKTOP_DIR, "dist")

  const iterationSummaries = []
  let totalWallMs = 0
  let exitCode = 0

  for (let iter = 1; iter <= opts.repeat; iter++) {
    const iterLabel = opts.repeat > 1 ? `hub iter ${iter}/${opts.repeat}` : "hub"
    const iterRoot = path.join(tmpRoot, `hub-iter-${iter}`)
    const hubDataDir = path.join(iterRoot, "hub-data")
    const iterRecordDir = path.join(iterRoot, "evidence")
    const iterBundleDir = path.join(iterRoot, "bundles")
    const iterFailureDir = opts.failureArtifactDir
      ? opts.repeat > 1
        ? path.join(opts.failureArtifactDir, `iter-${iter}`)
        : opts.failureArtifactDir
      : ""
    fs.mkdirSync(iterRoot, { recursive: true })

    let pgHandle = null
    let hubHandle = null
    try {
      pgHandle = await provisionPostgres({ tmpRoot: iterRoot, tenantId })
      hubHandle = await startRealHubProcess({
        jarPath: hubJar,
        dataDir: hubDataDir,
        distDir,
        tenantId,
        jdbcUrl: pgHandle.jdbcUrl,
        dbUser: pgHandle.appRole,
        dbPassword: pgHandle.appPassword,
        staticToken,
        stopChildProcess,
      })

      console.log(
        `[da-e2e] [${iterLabel}] Real ai4j-harness-hub ready at ${hubHandle.url} (pg=${pgHandle.mode}, schema=${pgHandle.schema})`,
      )

      const daEnv = {
        ...process.env,
        AI4J_HUB_LOCAL_TOKEN: staticToken,
        AI4J_DA_PG_DB_URL: pgHandle.roPgUrl,
        AI4J_DA_PG_UNBOUND_URL: pgHandle.unboundAppPgUrl,
      }

      const pass = await runDaSuitePass({
        daBin,
        casesPaths: opts.casesPaths,
        baseUrl: hubHandle.url,
        tenantId,
        recordDir: iterRecordDir,
        bundleDir: iterBundleDir,
        daEnv,
        runLint: iter === 1,
        forwardRepeat: 1,
        failureArtifactDir: iterFailureDir,
        label: iterLabel,
      })

      totalWallMs += pass.wallMs
      exitCode = pass.exitCode
      if (exitCode !== 0 && iterFailureDir && hubHandle) {
        fs.mkdirSync(iterFailureDir, { recursive: true })
        fs.writeFileSync(path.join(iterFailureDir, "hub-tail.log"), hubHandle.getLogTail(), "utf8")
      }

      iterationSummaries.push({
        iteration: iter,
        ...(pass.summary || {
          exitCode: pass.exitCode,
          wallMs: pass.wallMs,
          casesTotal: 0,
          casesPassed: 0,
          totalSteps: 0,
          cases: [],
        }),
      })
      if (exitCode !== 0) {
        break
      }
    } finally {
      if (hubHandle) {
        await hubHandle.stop()
      }
      if (pgHandle) {
        await pgHandle.cleanup()
      }
    }
  }

  printSummary({
    mode: "hub",
    daVersion,
    repeat: opts.repeat,
    exitCode,
    totalWallMs,
    iterationSummaries,
  })
  return exitCode
}

async function runRealHubHaMode({ opts, daBin, daVersion, tmpRoot }) {
  ensureDesktopDist(opts.skipBuild)
  const hubJar = ensureHubFatJar({
    repoRoot: REPO_ROOT,
    explicitJar: opts.hubJar,
    skipBuild: opts.skipHubBuild,
  })

  const tenantId = process.env.AI4J_DA_TENANT_ID || "tenant-hub-ha-e2e"
  const staticToken =
    process.env.AI4J_HUB_LOCAL_TOKEN || `hub-ha-tok-${crypto.randomBytes(12).toString("hex")}`
  const distDir = path.join(DESKTOP_DIR, "dist")

  const iterationSummaries = []
  let totalWallMs = 0
  let exitCode = 0

  for (let iter = 1; iter <= opts.repeat; iter++) {
    const iterLabel = opts.repeat > 1 ? `hub-ha iter ${iter}/${opts.repeat}` : "hub-ha"
    const iterRoot = path.join(tmpRoot, `hub-ha-iter-${iter}`)
    const iterRecordDir = path.join(iterRoot, "evidence")
    const iterBundleDir = path.join(iterRoot, "bundles")
    const iterFailureDir = opts.failureArtifactDir
      ? opts.repeat > 1
        ? path.join(opts.failureArtifactDir, `iter-${iter}`)
        : opts.failureArtifactDir
      : ""
    fs.mkdirSync(iterRoot, { recursive: true })

    let pgHandle = null
    let redisHandle = null
    let hubA = null
    let hubB = null
    const dumpReplicaLogs = () => {
      if (!iterFailureDir || (!hubA && !hubB)) return
      try {
        fs.mkdirSync(iterFailureDir, { recursive: true })
        if (hubA) fs.writeFileSync(path.join(iterFailureDir, "hub-a-tail.log"), hubA.getLogTail(), "utf8")
        if (hubB) fs.writeFileSync(path.join(iterFailureDir, "hub-b-tail.log"), hubB.getLogTail(), "utf8")
      } catch {
        // best-effort diagnostics dump
      }
    }

    try {
      pgHandle = await provisionPostgres({ tmpRoot: iterRoot, tenantId })
      redisHandle = await provisionRedis({
        keyPrefix: `ai4j:harness:ha-e2e:${crypto.randomBytes(4).toString("hex")}:sse:`,
      })

      hubA = await startRealHubProcess({
        replicaName: "hub-a",
        jarPath: hubJar,
        dataDir: path.join(iterRoot, "hub-a-data"),
        distDir,
        tenantId,
        jdbcUrl: pgHandle.jdbcUrl,
        dbUser: pgHandle.appRole,
        dbPassword: pgHandle.appPassword,
        staticToken,
        redis: redisHandle,
        expectSseFanoutMode: "REDIS_PUBSUB",
        stopChildProcess,
      })

      hubB = await startRealHubProcess({
        replicaName: "hub-b",
        jarPath: hubJar,
        dataDir: path.join(iterRoot, "hub-b-data"),
        distDir,
        tenantId,
        jdbcUrl: pgHandle.jdbcUrl,
        dbUser: pgHandle.appRole,
        dbPassword: pgHandle.appPassword,
        staticToken,
        redis: redisHandle,
        expectSseFanoutMode: "REDIS_PUBSUB",
        stopChildProcess,
      })

      const activeReceivers = await redisHandle.waitForSseReceivers({
        tenantId,
        minReceivers: 2,
        timeoutMs: 15000,
      })
      console.log(
        `[da-e2e] [${iterLabel}] Dual-replica Hub ready: hub-a=${hubA.url}, hub-b=${hubB.url} (pg=${pgHandle.mode}, schema=${pgHandle.schema}, redis=${redisHandle.mode}, receivers=${activeReceivers})`,
      )

      const daEnv = {
        ...process.env,
        AI4J_HUB_LOCAL_TOKEN: staticToken,
        AI4J_DA_PG_DB_URL: pgHandle.roPgUrl,
        AI4J_DA_PG_UNBOUND_URL: pgHandle.unboundAppPgUrl,
      }

      const pass = await runDaSuitePass({
        daBin,
        casesPaths: opts.casesPaths,
        baseUrl: hubA.url,
        extraVars: { replica_base: hubB.url },
        tenantId,
        recordDir: iterRecordDir,
        bundleDir: iterBundleDir,
        daEnv,
        runLint: iter === 1,
        forwardRepeat: 1,
        failureArtifactDir: iterFailureDir,
        label: iterLabel,
      })

      totalWallMs += pass.wallMs
      exitCode = pass.exitCode
      if (exitCode !== 0) {
        dumpReplicaLogs()
      }

      iterationSummaries.push({
        iteration: iter,
        ...(pass.summary || {
          exitCode: pass.exitCode,
          wallMs: pass.wallMs,
          casesTotal: 0,
          casesPassed: 0,
          totalSteps: 0,
          cases: [],
        }),
      })
      if (exitCode !== 0) {
        break
      }
    } catch (err) {
      dumpReplicaLogs()
      throw err
    } finally {
      if (hubB) {
        try { await hubB.stop() } catch { /* best-effort */ }
      }
      if (hubA) {
        try { await hubA.stop() } catch { /* best-effort */ }
      }
      if (redisHandle) {
        try { await redisHandle.cleanup() } catch { /* best-effort */ }
      }
      if (pgHandle) {
        try { await pgHandle.cleanup() } catch { /* best-effort */ }
      }
    }
  }

  printSummary({
    mode: "hub-ha",
    daVersion,
    repeat: opts.repeat,
    exitCode,
    totalWallMs,
    iterationSummaries,
  })
  return exitCode
}

async function runHubCollabMode({ opts, daBin, daVersion, tmpRoot }) {
  ensureDesktopDist(opts.skipBuild)

  const tenantId = process.env.AI4J_DA_TENANT_ID || "tenant-collab-e2e"
  const ownerToken = process.env.AI4J_COLLAB_OWNER_TOKEN || `collab-owner-${crypto.randomBytes(16).toString("hex")}`
  const teammateToken =
    process.env.AI4J_COLLAB_TEAMMATE_TOKEN || `collab-teammate-${crypto.randomBytes(16).toString("hex")}`

  const iterationSummaries = []
  let totalWallMs = 0
  let exitCode = 0

  for (let iter = 1; iter <= opts.repeat; iter++) {
    const iterLabel = opts.repeat > 1 ? `hub-collab iter ${iter}/${opts.repeat}` : "hub-collab"
    const iterRoot = path.join(tmpRoot, `hub-collab-iter-${iter}`)
    const collabRoot = path.join(iterRoot, "collab-root")
    const iterRecordDir = path.join(iterRoot, "evidence")
    const iterBundleDir = path.join(iterRoot, "bundles")
    const iterFailureDir = opts.failureArtifactDir
      ? opts.repeat > 1
        ? path.join(opts.failureArtifactDir, `iter-${iter}`)
        : opts.failureArtifactDir
      : ""
    fs.mkdirSync(iterRoot, { recursive: true })

    let serverHandle = null
    try {
      serverHandle = await startLocalCollabServer({ rootDir: collabRoot, ownerToken, teammateToken, tenantId })
      console.log(
        `[da-e2e] [${iterLabel}] Collab Range ready at ${serverHandle.url} (bare=${serverHandle.bareRepoPath}, db=${serverHandle.dbUrl})`,
      )

      const daEnv = {
        ...process.env,
        AI4J_COLLAB_OWNER_TOKEN: ownerToken,
        AI4J_COLLAB_TEAMMATE_TOKEN: teammateToken,
        AI4J_COLLAB_BARE_REPO: serverHandle.bareRepoPath,
      }

      const pass = await runDaSuitePass({
        daBin,
        casesPaths: opts.casesPaths,
        baseUrl: serverHandle.url,
        dbUrl: serverHandle.dbUrl,
        tenantId,
        recordDir: iterRecordDir,
        bundleDir: iterBundleDir,
        daEnv,
        runLint: iter === 1,
        forwardRepeat: 1,
        failureArtifactDir: iterFailureDir,
        label: iterLabel,
      })

      totalWallMs += pass.wallMs
      exitCode = pass.exitCode
      iterationSummaries.push({
        iteration: iter,
        ...(pass.summary || {
          exitCode: pass.exitCode,
          wallMs: pass.wallMs,
          casesTotal: 0,
          casesPassed: 0,
          totalSteps: 0,
          cases: [],
        }),
      })
      if (exitCode !== 0) {
        break
      }
    } finally {
      if (serverHandle?.child) {
        await stopChildProcess(serverHandle.child)
      }
      try {
        fs.rmSync(collabRoot, { recursive: true, force: true })
      } catch {
        // best-effort worktree/origin cleanup; git holds no lock after the server exits
      }
    }
  }

  printSummary({
    mode: "hub-collab",
    daVersion,
    repeat: opts.repeat,
    exitCode,
    totalWallMs,
    iterationSummaries,
  })
  return exitCode
}

async function runKnowledgeMode({ opts, daBin, daVersion, tmpRoot }) {
  ensureDesktopDist(opts.skipBuild)

  const iterationSummaries = []
  let totalWallMs = 0
  let exitCode = 0

  for (let iter = 1; iter <= opts.repeat; iter++) {
    const iterLabel = opts.repeat > 1 ? `knowledge iter ${iter}/${opts.repeat}` : "knowledge"
    const iterRoot = path.join(tmpRoot, `knowledge-iter-${iter}`)
    const fixtureDir = path.join(iterRoot, "fixtures")
    const iterRecordDir = path.join(iterRoot, "evidence")
    const iterBundleDir = path.join(iterRoot, "bundles")
    const iterFailureDir = opts.failureArtifactDir
      ? opts.repeat > 1
        ? path.join(opts.failureArtifactDir, `iter-${iter}`)
        : opts.failureArtifactDir
      : ""
    fs.mkdirSync(iterRoot, { recursive: true })

    let serverHandle = null
    try {
      serverHandle = await startLocalKnowledgeServer({ fixtureDir })
      console.log(`[da-e2e] [${iterLabel}] Knowledge E2E server ready at ${serverHandle.url}`)

      const fx = serverHandle.fixtures || {}
      const pass = await runDaSuitePass({
        daBin,
        casesPaths: opts.casesPaths,
        baseUrl: serverHandle.url,
        extraVars: {
          vault_path: fx.obsidianVault || "",
          plain_dir_path: fx.plainDir || "",
          valid_md_path: fx.validMd || "",
          missing_path: fx.missingPath || "",
          unsupported_path: fx.unsupportedBin || "",
        },
        recordDir: iterRecordDir,
        bundleDir: iterBundleDir,
        daEnv: { ...process.env },
        runLint: iter === 1,
        forwardRepeat: 1,
        failureArtifactDir: iterFailureDir,
        label: iterLabel,
      })

      totalWallMs += pass.wallMs
      exitCode = pass.exitCode
      iterationSummaries.push({
        iteration: iter,
        ...(pass.summary || {
          exitCode: pass.exitCode,
          wallMs: pass.wallMs,
          casesTotal: 0,
          casesPassed: 0,
          totalSteps: 0,
          cases: [],
        }),
      })
      if (exitCode !== 0) {
        break
      }
    } finally {
      if (serverHandle?.child) {
        await stopChildProcess(serverHandle.child)
      }
    }
  }

  printSummary({
    mode: "knowledge",
    daVersion,
    repeat: opts.repeat,
    exitCode,
    totalWallMs,
    iterationSummaries,
  })
  return exitCode
}

async function runCliSessionMode({ opts, daBin, daVersion, tmpRoot }) {
  const target = path.join(REPO_ROOT, "ai4j-cli", "target")
  const jars = fs.existsSync(target)
    ? fs.readdirSync(target).filter((name) => name.endsWith("-jar-with-dependencies.jar"))
    : []
  if (jars.length !== 1) {
    throw new Error("Expected one CLI fat JAR. Run mvn -pl ai4j-cli -am -DskipTests clean package first.")
  }
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin", "java") : "java"
  const iterationSummaries = []
  for (let iter = 1; iter <= opts.repeat; iter++) {
    const root = path.join(tmpRoot, `iter-${iter}`)
    const home = path.join(root, "home")
    const workspace = path.join(root, "workspace")
    fs.mkdirSync(home, { recursive: true })
    fs.mkdirSync(workspace)
    const child = spawn(java, [
      `-Duser.home=${home}`, "-jar", path.join(target, jars[0]),
      "serve", "--host", "127.0.0.1", "--port", "0", "--no-auth", "--no-daemon-file",
      "--workspace", workspace,
    ], {
      cwd: workspace,
      env: { PATH: process.env.PATH, SystemRoot: process.env.SystemRoot, HOME: home, USERPROFILE: home,
        TMP: root, TEMP: root, TMPDIR: root },
      stdio: ["ignore", "pipe", "inherit"],
    })
    try {
      const baseUrl = await new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error("CLI daemon did not report readiness in 60s")), 60_000)
        child.once("error", reject)
        child.once("close", (code) => {
          clearTimeout(timer)
          reject(new Error(`CLI daemon exited before ready (exit ${code})`))
        })
        createInterface({ input: child.stdout }).on("line", (line) => {
          if (!line.startsWith("{")) return
          try {
            const ready = JSON.parse(line)
            if (ready.type === "ready" && ready.url) {
              clearTimeout(timer)
              resolve(ready.url)
            }
          } catch {
            // Ignore non-JSON startup logs.
          }
        })
      })
      await waitForHttpReady(`${baseUrl}/api/health`)
      const pass = await runDaSuitePass({
        daBin, casesPaths: opts.casesPaths, baseUrl, daEnv: process.env,
        recordDir: path.join(root, "evidence"), bundleDir: path.join(root, "bundles"),
        failureArtifactDir: opts.failureArtifactDir, runLint: iter === 1, label: "cli-session",
      })
      if (pass.exitCode !== 0) {
        console.error(JSON.stringify(pass.summary))
        return pass.exitCode
      }
      if (pass.summary?.casesPassed !== 1 || pass.parsedReport.summary?.steps_skipped !== 0) {
        throw new Error("Expected one passing CLI session case with no skipped steps.")
      }
      iterationSummaries.push({ iteration: iter, ...pass.summary })
    } finally {
      await stopChildProcess(child)
    }
  }
  printSummary({
    mode: opts.mode, daVersion, repeat: opts.repeat, exitCode: 0, iterationSummaries,
    totalWallMs: iterationSummaries.reduce((sum, item) => sum + item.wallMs, 0),
  })
  return 0
}

async function main() {
  const opts = parseArgs(process.argv.slice(2))
  const daBin = resolveDaBinary()

  // 1. Mandatory `da` preflight: version & update check
  const verRes = runSyncChecked(daBin, ["--version"])
  if (verRes.status !== 0) {
    throw new Error(`da --version failed (exit ${verRes.status}): ${verRes.stderr}`)
  }
  const daVersion = (verRes.stdout || "").trim()
  console.log(`[da-e2e] da version: ${daVersion}`)

  const updRes = runSyncChecked(daBin, ["update", "--check"], { timeoutMs: 6000 })
  const updateOutput = ((updRes.stdout || "") + "\n" + (updRes.stderr || "")).trim()
  console.log(
    `[da-e2e] da update --check (exit ${updRes.status ?? "timeout"}): ${updateOutput || "(timed out / offline)"}`,
  )

  const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), "ai4j-da-e2e-"))
  let exitCode = 1

  try {
    if (opts.mode === "cli-session") {
      exitCode = await runCliSessionMode({ opts, daBin, daVersion, tmpRoot })
    } else if (opts.mode === "hub-collab") {
      exitCode = await runHubCollabMode({ opts, daBin, daVersion, tmpRoot })
    } else if (opts.mode === "hub-ha") {
      exitCode = await runRealHubHaMode({ opts, daBin, daVersion, tmpRoot })
    } else if (opts.mode === "hub") {
      exitCode = await runRealHubMode({ opts, daBin, daVersion, tmpRoot })
    } else if (opts.mode === "knowledge") {
      exitCode = await runKnowledgeMode({ opts, daBin, daVersion, tmpRoot })
    } else {
      // Ephemeral credentials injected ONLY through process env for `${env:...}` redaction
      const tenantId = process.env.AI4J_DA_TENANT_ID || "tenant-e2e"
      const loginUser = process.env.AI4J_DA_LOGIN_USER || "e2e-operator"
      const loginPassword =
        process.env.AI4J_DA_LOGIN_PASSWORD || `e2e-pw-${crypto.randomBytes(8).toString("hex")}`
      const daEnv = {
        ...process.env,
        AI4J_DA_LOGIN_USER: loginUser,
        AI4J_DA_LOGIN_PASSWORD: loginPassword,
      }
      const sqliteFilterArgs = []

      const externalBaseUrl = (process.env.AI4J_DA_CENTER_URL || "").trim().replace(/\/+$/, "")
      const externalDbUrl = (process.env.AI4J_DA_DB_URL || "").trim()

      if (externalBaseUrl) {
        if (!externalDbUrl) {
          throw new Error("AI4J_DA_DB_URL must be provided whenever AI4J_DA_CENTER_URL is set.")
        }
        console.log(`[da-e2e] Using external Center target: ${externalBaseUrl}`)
        if (opts.repeat > 1) {
          console.log(
            `[da-e2e] External Center target does not support per-iteration local DB reset; forwarding --repeat ${opts.repeat} directly to da run.`,
          )
        }
        await waitForHttpReady(`${externalBaseUrl}/api/auth/methods`, 15000)

        const pass = await runDaSuitePass({
          daBin,
          casesPaths: opts.casesPaths,
          baseUrl: externalBaseUrl,
          dbUrl: externalDbUrl,
          tenantId,
          filterArgs: sqliteFilterArgs,
          recordDir: path.join(tmpRoot, "evidence"),
          bundleDir: path.join(tmpRoot, "bundles"),
          daEnv,
          runLint: true,
          forwardRepeat: opts.repeat,
          failureArtifactDir: opts.failureArtifactDir,
        })
        exitCode = pass.exitCode
        if (pass.summary) {
          console.log(JSON.stringify({ mode: "external", daVersion, repeat: opts.repeat, ...pass.summary }, null, 2))
        } else {
          console.log(`[da-e2e] da run finished with exitCode=${exitCode} in ${pass.wallMs}ms`)
        }
      } else {
        ensureDesktopDist(opts.skipBuild)

        const iterationSummaries = []
        let totalWallMs = 0
        exitCode = 0

        for (let iter = 1; iter <= opts.repeat; iter++) {
          const iterLabel = opts.repeat > 1 ? `iter ${iter}/${opts.repeat}` : ""
          const iterRoot = path.join(tmpRoot, `iter-${iter}`)
          const iterDbPath = path.join(iterRoot, "center-e2e.sqlite")
          const iterRecordDir = path.join(iterRoot, "evidence")
          const iterBundleDir = path.join(iterRoot, "bundles")
          const iterFailureDir = opts.failureArtifactDir
            ? opts.repeat > 1
              ? path.join(opts.failureArtifactDir, `iter-${iter}`)
              : opts.failureArtifactDir
            : ""

          let serverHandle = null
          try {
            serverHandle = await startLocalCenterServer({
              dbPath: iterDbPath,
              tenantId,
              loginUser,
              loginPassword,
            })
            const prefix = iterLabel ? `[da-e2e] [${iterLabel}]` : "[da-e2e]"
            console.log(`${prefix} Local Center E2E server ready at ${serverHandle.url} (db=${serverHandle.dbUrl})`)

            const pass = await runDaSuitePass({
              daBin,
              casesPaths: opts.casesPaths,
              baseUrl: serverHandle.url,
              dbUrl: serverHandle.dbUrl,
              tenantId,
              filterArgs: sqliteFilterArgs,
              recordDir: iterRecordDir,
              bundleDir: iterBundleDir,
              daEnv,
              runLint: iter === 1,
              forwardRepeat: 1,
              failureArtifactDir: iterFailureDir,
              label: iterLabel,
            })
            totalWallMs += pass.wallMs
            exitCode = pass.exitCode
            iterationSummaries.push({
              iteration: iter,
              ...(pass.summary || {
                exitCode: pass.exitCode,
                wallMs: pass.wallMs,
                casesTotal: 0,
                casesPassed: 0,
                totalSteps: 0,
                cases: [],
              }),
            })
            if (exitCode !== 0) {
              break
            }
          } finally {
            if (serverHandle?.child) {
              await stopChildProcess(serverHandle.child)
            }
          }
        }

        printSummary({
          mode: "sqlite",
          daVersion,
          repeat: opts.repeat,
          exitCode,
          totalWallMs,
          iterationSummaries,
        })
      }
    }
  } finally {
    try {
      fs.rmSync(tmpRoot, { recursive: true, force: true })
    } catch {
      // best-effort temp cleanup
    }
  }

  process.exit(exitCode)
}

const isDirectExecution =
  process.argv[1] && path.resolve(process.argv[1]) === path.resolve(fileURLToPath(import.meta.url))

if (isDirectExecution) {
  main().catch((err) => {
    console.error(`[da-e2e] ERROR: ${err instanceof Error ? err.message : String(err)}`)
    process.exit(typeof err?.exitCode === "number" ? err.exitCode : 1)
  })
}

#!/usr/bin/env node
/**
 * Cross-platform (Windows & Linux Ubuntu CI) `do-anything` (`da`) cross-layer E2E runner.
 *
 * Orchestrates:
 *   1. `da --version` & `da update --check` preflight (records exact version; warns without failing on updates)
 *   2. `da lint e2e/da/cases` static schema/locator/secret validation
 *   3. Builds or reuses `ai4j-desktop/dist`, launches the SQLite-backed Harness Center E2E server on `127.0.0.1:0`
 *      (unless `AI4J_DA_CENTER_URL` and `AI4J_DA_DB_URL` are provided to target a live Spring Boot + PG Center)
 *   4. Waits for `/api/auth/methods` readiness via HTTP polling (zero blind sleep)
 *   5. Runs `da run e2e/da/cases --output json --record <tmp> --bundle-dir <tmp> --trace-steps`
 *      with credentials injected strictly via `${env:...}`
 *   6. Optional failure HTML report & bundle export (`--failure-artifact-dir <dir>`) for CI upload on failure
 *   7. Guaranteed process & temp-directory cleanup in `finally` (zero `.da/` or evidence residue in git)
 *
 * Usage:
 *   node scripts/run-da-e2e.mjs
 *   node scripts/run-da-e2e.mjs --skip-build
 *   node scripts/run-da-e2e.mjs --failure-artifact-dir /tmp/da-failure-artifacts
 */

import { spawn, spawnSync } from "node:child_process"
import crypto from "node:crypto"
import fs from "node:fs"
import os from "node:os"
import path from "node:path"
import { fileURLToPath } from "node:url"

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const REPO_ROOT = path.resolve(__dirname, "..")
const DESKTOP_DIR = path.join(REPO_ROOT, "ai4j-desktop")
const DIST_INDEX = path.join(DESKTOP_DIR, "dist", "index.html")
const CASES_DIR = path.join(REPO_ROOT, "e2e", "da", "cases")
const SERVER_SCRIPT = path.join(REPO_ROOT, "e2e", "da", "server", "center-e2e-server.mjs")

function parseArgs(argv) {
  const opts = {
    skipBuild: false,
    failureArtifactDir: "",
    casesPath: CASES_DIR,
    repeat: 1,
  }
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (arg === "--skip-build") {
      opts.skipBuild = true
    } else if (arg === "--failure-artifact-dir" && argv[i + 1]) {
      opts.failureArtifactDir = path.resolve(argv[++i])
    } else if (arg === "--cases" && argv[i + 1]) {
      opts.casesPath = path.resolve(argv[++i])
    } else if (arg === "--repeat" && argv[i + 1]) {
      opts.repeat = Math.max(1, Number(argv[++i]) || 1)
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
  const probe = spawnSync(process.execPath, ["-e", "import('node:sqlite').then(() => process.exit(0)).catch(() => process.exit(1))"], {
    encoding: "utf8",
  })
  return probe.status === 0
}

function runSyncChecked(bin, args, options = {}) {
  const res = spawnSync(bin, args, {
    cwd: options.cwd || REPO_ROOT,
    env: options.env || process.env,
    encoding: "utf8",
    maxBuffer: 32 * 1024 * 1024,
    timeout: options.timeoutMs || undefined,
  })
  return res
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

async function startLocalCenterServer({ dbPath, tenantId, loginUser, loginPassword }) {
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
  const child = spawn(runtimeBin, [SERVER_SCRIPT], {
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

  const readyInfo = await new Promise((resolve, reject) => {
    let stdoutBuf = ""
    let stderrBuf = ""
    const timer = setTimeout(() => {
      reject(new Error(`Timed out waiting for center-e2e-server ready line.\nstderr:\n${stderrBuf}`))
    }, 15000)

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
            clearTimeout(timer)
            resolve(parsed)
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
      clearTimeout(timer)
      reject(new Error(`center-e2e-server exited prematurely (code=${code}, signal=${signal}).\nstderr:\n${stderrBuf}`))
    })
  })

  await waitForHttpReady(`${readyInfo.url}/api/auth/methods`, 15000)
  return { child, ...readyInfo }
}

async function stopChildProcess(child) {
  if (!child || child.exitCode !== null || child.killed) {
    return
  }
  await new Promise((resolve) => {
    const done = () => resolve()
    child.once("exit", done)
    try {
      child.kill("SIGTERM")
    } catch {
      // ignore
    }
    setTimeout(() => {
      if (child.exitCode === null) {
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
      resolve()
    }, 2500).unref()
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

  // Ephemeral credentials injected ONLY through process env for `${env:...}` redaction
  const tenantId = process.env.AI4J_DA_TENANT_ID || "tenant-e2e"
  const loginUser = process.env.AI4J_DA_LOGIN_USER || "e2e-operator"
  const loginPassword = process.env.AI4J_DA_LOGIN_PASSWORD || `e2e-pw-${crypto.randomBytes(8).toString("hex")}`
  const daEnv = {
    ...process.env,
    AI4J_DA_LOGIN_USER: loginUser,
    AI4J_DA_LOGIN_PASSWORD: loginPassword,
  }

  const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), "ai4j-da-e2e-"))
  const recordDir = path.join(tmpRoot, "evidence")
  const bundleDir = path.join(tmpRoot, "bundles")
  const dbPath = path.join(tmpRoot, "center-e2e.sqlite")

  let serverHandle = null
  let exitCode = 1

  try {
    let baseUrl = (process.env.AI4J_DA_CENTER_URL || "").trim().replace(/\/+$/, "")
    let dbUrl = (process.env.AI4J_DA_DB_URL || "").trim()

    if (baseUrl) {
      if (!dbUrl) {
        throw new Error("AI4J_DA_DB_URL must be provided whenever AI4J_DA_CENTER_URL is set.")
      }
      console.log(`[da-e2e] Using external Center target: ${baseUrl}`)
      await waitForHttpReady(`${baseUrl}/api/auth/methods`, 15000)
    } else {
      ensureDesktopDist(opts.skipBuild)
      serverHandle = await startLocalCenterServer({
        dbPath,
        tenantId,
        loginUser,
        loginPassword,
      })
      baseUrl = serverHandle.url
      dbUrl = serverHandle.dbUrl
      console.log(`[da-e2e] Local Center E2E server ready at ${baseUrl} (db=${dbUrl})`)
    }

    const commonVars = [
      "--var", `base=${baseUrl}`,
      "--var", `db_url=${dbUrl}`,
      "--var", `tenant_id=${tenantId}`,
    ]

    // 2. Lint before run
    console.log(`[da-e2e] Running da lint on ${path.relative(REPO_ROOT, opts.casesPath)}...`)
    const lintRes = runSyncChecked(daBin, ["lint", opts.casesPath, ...commonVars], { env: daEnv })
    if (lintRes.stdout) process.stdout.write(lintRes.stdout)
    if (lintRes.stderr) process.stderr.write(lintRes.stderr)
    if (lintRes.status !== 0) {
      exitCode = lintRes.status || 3
      throw new Error(`da lint failed with exit code ${exitCode}`)
    }

    // 3. Execute cross-layer cases with JSON output + full recorded trace into tmpRoot
    const runArgs = [
      "run",
      opts.casesPath,
      "--output", "json",
      "--record", recordDir,
      "--bundle-dir", bundleDir,
      "--trace-steps",
      ...commonVars,
    ]
    if (opts.repeat > 1) {
      runArgs.push("--repeat", String(opts.repeat))
    }

    console.log(`[da-e2e] Running da cross-layer suite...`)
    const startedAt = Date.now()
    const runRes = runSyncChecked(daBin, runArgs, { env: daEnv })
    const wallMs = Date.now() - startedAt
    exitCode = runRes.status ?? 1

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

    if (parsedReport) {
      const cases = Array.isArray(parsedReport.cases) ? parsedReport.cases : []
      const totalSteps = cases.reduce((sum, c) => sum + (Array.isArray(c.steps) ? c.steps.length : 0), 0)
      const passedCases = cases.filter((c) => c.passed === true || c.status === "passed").length
      console.log(
        JSON.stringify(
          {
            daVersion,
            exitCode,
            wallMs,
            casesTotal: cases.length,
            casesPassed: passedCases,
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
          },
          null,
          2,
        ),
      )
    } else {
      console.log(`[da-e2e] da run finished with exitCode=${exitCode} in ${wallMs}ms`)
    }

    if (exitCode !== 0 && opts.failureArtifactDir) {
      fs.mkdirSync(opts.failureArtifactDir, { recursive: true })
      const htmlPath = path.join(opts.failureArtifactDir, "report.html")
      if (fs.existsSync(recordDir)) {
        runSyncChecked(daBin, ["report", recordDir, "-o", htmlPath], { env: daEnv })
        copyDirRecursive(recordDir, path.join(opts.failureArtifactDir, "evidence"))
      }
      if (fs.existsSync(bundleDir)) {
        copyDirRecursive(bundleDir, path.join(opts.failureArtifactDir, "failures"))
      }
      console.log(`[da-e2e] Exported failure artifacts & HTML report to ${opts.failureArtifactDir}`)
    }
  } finally {
    if (serverHandle?.child) {
      await stopChildProcess(serverHandle.child)
    }
    try {
      fs.rmSync(tmpRoot, { recursive: true, force: true })
    } catch {
      // best-effort temp cleanup
    }
  }

  process.exit(exitCode)
}

main().catch((err) => {
  console.error(`[da-e2e] ERROR: ${err instanceof Error ? err.message : String(err)}`)
  process.exit(1)
})

// Runs the ACP onboarding `da` case against the real CLI daemon hosting the compiled
// ai4j-desktop/dist, with a deterministic fake ACP CLI on PATH and an isolated user home.
//
//   node ai4j-desktop/tests/da/run-acp-onboarding.mjs
//
// Prerequisites: `npm run build` in ai4j-desktop, a packaged ai4j-cli fat jar
// (ai4j-cli/target/ai4j-cli-<version>-jar-with-dependencies.jar), `da`, and Chrome/Chromium.
import { spawn, spawnSync } from "node:child_process"
import { existsSync, mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from "node:fs"
import { tmpdir } from "node:os"
import { dirname, join, resolve, delimiter } from "node:path"
import { fileURLToPath } from "node:url"

const here = dirname(fileURLToPath(import.meta.url))
const desktopRoot = resolve(here, "../..")
const repoRoot = resolve(desktopRoot, "..")
const caseFile = join(here, "acp-onboarding.yaml")
const dist = join(desktopRoot, "dist")
const cliTarget = resolve(repoRoot, "ai4j-cli/target")
const jarName = existsSync(cliTarget) ? readdirSync(cliTarget).find((name) => name.endsWith("-jar-with-dependencies.jar")) : undefined
const jar = join(cliTarget, jarName || "missing-jar-with-dependencies.jar")
const java = process.env.JAVA_HOME
  ? join(process.env.JAVA_HOME, "bin", process.platform === "win32" ? "java.exe" : "java")
  : "java"
const daBin = process.env.AI4J_DA_BIN || "da"
const isWindows = process.platform === "win32"

for (const [label, path] of [["compiled desktop bundle", dist], ["cli fat jar", jar]]) {
  if (!existsSync(path)) {
    console.error(`[acp-onboarding] missing ${label}: ${path}`)
    process.exit(2)
  }
}

const root = mkdtempSync(join(tmpdir(), "ai4j-acp-onboarding-"))
const home = join(root, "home")
const hostHome = join(root, "host-home")
const workspace = join(root, "workspace")
const bin = join(root, "bin")
for (const dir of [home, hostHome, workspace, bin]) mkdirSync(dir, { recursive: true })

const agent = join(here, "fake-acp-agent.mjs")
if (isWindows) {
  writeFileSync(join(bin, "kimi.cmd"), `@echo off\r\n"${process.execPath}" "${agent}" %*\r\n`)
} else {
  writeFileSync(join(bin, "kimi"), `#!/usr/bin/env sh\nexec "${process.execPath}" "${agent}" "$@"\n`, { mode: 0o755 })
}

// Only the fake CLI plus the OS shell directory is visible, so detection is deterministic.
const restrictedPath = isWindows ? [bin, join(process.env.SystemRoot || "C:\\Windows", "System32")].join(delimiter) : [bin, "/usr/bin", "/bin"].join(":")
const relayKey = `sk-e2e-relay-${Date.now().toString(36)}-1111`
const rotatedKey = `sk-e2e-relay-${Date.now().toString(36)}-2222`

let daemon = null
let daemonLog = ""
let exitCode = 1
try {
  daemon = spawn(java, [
    `-Duser.home=${home}`,
    "-jar", jar,
    "serve", "--host", "127.0.0.1", "--port", "0",
    "--workspace", workspace,
    "--no-auth", "--no-daemon-file",
    "--web-dir", dist,
  ], {
    env: { ...process.env, PATH: restrictedPath, HOME: hostHome, USERPROFILE: hostHome },
    stdio: ["ignore", "pipe", "pipe"],
  })
  daemon.stderr.on("data", (chunk) => { daemonLog += String(chunk) })

  const base = await new Promise((resolveUrl, rejectUrl) => {
    let buffer = ""
    const timer = setTimeout(() => rejectUrl(new Error(`daemon did not report readiness in 90s\n${daemonLog}`)), 90_000)
    daemon.stdout.on("data", (chunk) => {
      buffer += String(chunk)
      for (const line of buffer.split(/\r?\n/)) {
        if (!line.trim().startsWith("{")) continue
        try {
          const ready = JSON.parse(line)
          if (ready.url) {
            clearTimeout(timer)
            resolveUrl(String(ready.url))
            return
          }
        } catch {
          // keep reading until a full JSON line arrives
        }
      }
    })
    daemon.on("exit", (code) => {
      clearTimeout(timer)
      rejectUrl(new Error(`daemon exited early (code ${code})\n${daemonLog}`))
    })
  })
  console.log(`[acp-onboarding] daemon ready at ${base}`)

  const daEnv = { ...process.env, AI4J_DA_RELAY_KEY: relayKey, AI4J_DA_RELAY_KEY_ROTATED: rotatedKey }
  const lint = spawnSync(daBin, ["lint", caseFile], { env: daEnv, stdio: "inherit" })
  if (lint.status !== 0) {
    exitCode = lint.status ?? 1
  } else {
    const run = spawnSync(daBin, [
      "run", caseFile,
      "--var", `base=${base}`,
      "--output", "json",
      "--record", process.env.AI4J_DA_RECORD || join(root, "evidence"),
      "--trace-steps",
    ], { env: daEnv, stdio: "inherit" })
    exitCode = run.status ?? 1
  }
} catch (err) {
  console.error(`[acp-onboarding] ${err instanceof Error ? err.message : String(err)}`)
} finally {
  if (daemon && daemon.exitCode === null) {
    const exited = new Promise((done) => daemon.once("exit", done))
    daemon.kill()
    await Promise.race([exited, new Promise((done) => setTimeout(done, 10_000))])
  }
  try {
    rmSync(root, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 })
  } catch (err) {
    console.warn(`[acp-onboarding] could not remove ${root}: ${err instanceof Error ? err.message : String(err)}`)
  }
}
process.exit(exitCode)

/**
 * Real `ai4j-harness-hub` Fat JAR + Real PostgreSQL 15/17 (`FORCE ROW LEVEL SECURITY`)
 * lifecycle harness for `--mode hub` 4-layer `da` cross-layer E2E verification.
 *
 * Supports two PostgreSQL modes transparently:
 *   1. External PostgreSQL (CI `postgres:17` service container or existing PG server):
 *      configured via `AI4J_TEST_PG_URL` (`postgresql://...` or `jdbc:postgresql://...`),
 *      `AI4J_TEST_PG_USER` (default `postgres`), and `AI4J_TEST_PG_PASSWORD`.
 *      Creates an isolated ephemeral schema + `NOSUPERUSER NOBYPASSRLS` app & read-only roles,
 *      and drops the schema cleanly on teardown.
 *   2. Local Ephemeral PostgreSQL cluster (host PostgreSQL 15+ binaries):
 *      discovered via `AI4J_TEST_PG_BIN` or `PATH` (`initdb`, `pg_ctl`, `psql`).
 *      Initializes a disposable temp cluster on `127.0.0.1:<freePort>` and stops it cleanly in `cleanup()`.
 */

import { spawn, spawnSync } from "node:child_process"
import crypto from "node:crypto"
import fs from "node:fs"
import net from "node:net"
import path from "node:path"
import { sendRespCommands, startRespPubSubBroker } from "./resp-pubsub-broker.mjs"

const IS_WIN = process.platform === "win32"

export async function findFreePort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer()
    server.unref()
    server.on("error", reject)
    server.listen(0, "127.0.0.1", () => {
      const addr = server.address()
      const port = typeof addr === "object" && addr ? addr.port : 0
      server.close((err) => {
        if (err) reject(err)
        else resolve(port)
      })
    })
  })
}

function exeName(base) {
  return IS_WIN ? `${base}.exe` : base
}

function hasExecutable(dir, base) {
  if (!dir) return false
  const full = path.join(dir, exeName(base))
  return fs.existsSync(full)
}

export function resolvePgBinDir() {
  const explicit = (process.env.AI4J_TEST_PG_BIN || "").trim()
  if (explicit && hasExecutable(explicit, "psql")) {
    return explicit
  }
  const pathEnv = process.env.PATH || ""
  for (const entry of pathEnv.split(path.delimiter)) {
    const trimmed = entry.trim()
    if (!trimmed) continue
    if (hasExecutable(trimmed, "psql")) {
      return trimmed
    }
  }
  return null
}

function resolvePgTool(pgBinDir, tool) {
  if (pgBinDir && hasExecutable(pgBinDir, tool)) {
    return path.join(pgBinDir, exeName(tool))
  }
  return exeName(tool)
}

function parsePgConnectionUrl(rawUrl) {
  const trimmed = (rawUrl || "").trim()
  const normalized = trimmed.startsWith("jdbc:") ? trimmed.slice("jdbc:".length) : trimmed
  const parsed = new URL(normalized)
  const host = parsed.hostname || "127.0.0.1"
  const port = parsed.port ? Number(parsed.port) : 5432
  const database = (parsed.pathname || "/postgres").replace(/^\/+/, "") || "postgres"
  const userFromUrl = parsed.username ? decodeURIComponent(parsed.username) : ""
  const passwordFromUrl = parsed.password ? decodeURIComponent(parsed.password) : ""
  return { host, port, database, userFromUrl, passwordFromUrl }
}

function runPgCtlChecked(bin, args, logOutPath, label) {
  // On Windows, `pg_ctl start` spawns background `postgres.exe` which inherits open
  // stdout/stderr pipe handles; writing to a regular file fd prevents `spawnSync` hangs.
  const outFd = fs.openSync(logOutPath, "w")
  try {
    const res = spawnSync(bin, args, {
      env: process.env,
      stdio: ["ignore", outFd, outFd],
      timeout: 45000,
    })
    if (res.error) {
      throw new Error(`${label} failed to execute: ${res.error.message}`)
    }
    if (res.status !== 0) {
      const output = fs.existsSync(logOutPath) ? fs.readFileSync(logOutPath, "utf8") : ""
      throw new Error(`${label} exited with code ${res.status}:\n${output}`.trim())
    }
  } finally {
    try {
      fs.closeSync(outFd)
    } catch {
      // ignore
    }
  }
}

function quoteWinCmdArg(arg) {
  const text = String(arg)
  if (text.length === 0) return '""'
  if (!/[\s"&|<>()%^,;=]/.test(text)) return text
  return `"${text.replace(/"/g, '\\"')}"`
}

function runChecked(bin, args, options = {}) {
  const isWinBatch = IS_WIN && /\.(cmd|bat)$/i.test(bin)
  const spawnBin = isWinBatch ? process.env.ComSpec || "cmd.exe" : bin
  const spawnArgs = isWinBatch
    ? ["/d", "/s", "/c", `"${[bin, ...args].map(quoteWinCmdArg).join(" ")}"`]
    : args
  const res = spawnSync(spawnBin, spawnArgs, {
    cwd: options.cwd,
    env: options.env || process.env,
    input: options.input,
    encoding: "utf8",
    maxBuffer: 32 * 1024 * 1024,
    timeout: options.timeoutMs || 60000,
    ...(isWinBatch ? { windowsVerbatimArguments: true } : {}),
  })
  if (res.error) {
    throw new Error(`${options.label || bin} failed to execute: ${res.error.message}`)
  }
  if (res.status !== 0) {
    throw new Error(
      `${options.label || bin} exited with code ${res.status}:\n${res.stdout || ""}\n${res.stderr || ""}`.trim(),
    )
  }
  return res
}

function execPsql({ psqlBin, host, port, database, user, password, sql, label }) {
  const env = { ...process.env }
  if (password !== undefined && password !== null) {
    env.PGPASSWORD = String(password)
  }
  return runChecked(
    psqlBin,
    ["-h", host, "-p", String(port), "-U", user, "-d", database, "-v", "ON_ERROR_STOP=1", "-q", "-X"],
    {
      env,
      input: sql,
      label: label || "psql",
      timeoutMs: 30000,
    },
  )
}

function sqlLiteral(val) {
  return `'${String(val).replace(/'/g, "''")}'`
}

function sqlIdent(val) {
  return `"${String(val).replace(/"/g, '""')}"`
}

function buildBootstrapSql({ schema, appRole, appPassword, roRole, roPassword, tenantId }) {
  return [
    `DO $$ BEGIN`,
    `  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = ${sqlLiteral(appRole)}) THEN`,
    `    CREATE ROLE ${appRole} LOGIN PASSWORD ${sqlLiteral(appPassword)} NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE;`,
    `  ELSE`,
    `    ALTER ROLE ${appRole} LOGIN PASSWORD ${sqlLiteral(appPassword)} NOSUPERUSER NOBYPASSRLS;`,
    `  END IF;`,
    `  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = ${sqlLiteral(roRole)}) THEN`,
    `    CREATE ROLE ${roRole} LOGIN PASSWORD ${sqlLiteral(roPassword)} NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE;`,
    `  ELSE`,
    `    ALTER ROLE ${roRole} LOGIN PASSWORD ${sqlLiteral(roPassword)} NOSUPERUSER NOBYPASSRLS;`,
    `  END IF;`,
    `END $$;`,
    `CREATE SCHEMA ${schema} AUTHORIZATION ${appRole};`,
    `GRANT USAGE, CREATE ON SCHEMA ${schema} TO ${appRole};`,
    `GRANT USAGE ON SCHEMA ${schema} TO ${roRole};`,
    `ALTER ROLE ${appRole} SET search_path = ${schema}, public;`,
    `ALTER ROLE ${appRole} RESET app.tenant_id;`,
    `ALTER ROLE ${roRole} SET search_path = ${schema}, public;`,
    `ALTER ROLE ${roRole} SET app.tenant_id = ${sqlLiteral(tenantId)};`,
    `ALTER DEFAULT PRIVILEGES FOR ROLE ${appRole} IN SCHEMA ${schema} GRANT SELECT ON TABLES TO ${roRole};`,
    ``,
  ].join("\n")
}

export async function provisionPostgres({ tmpRoot, tenantId }) {
  const pgBinDir = resolvePgBinDir()
  const psqlBin = resolvePgTool(pgBinDir, "psql")
  const suffix = crypto.randomBytes(5).toString("hex")
  const schema = `ai4j_hub_e2e_${suffix}`
  const appRole = `ai4j_hub_app_${suffix}`
  const roRole = `ai4j_hub_ro_${suffix}`
  const appPassword = `app_${crypto.randomBytes(12).toString("hex")}`
  const roPassword = `ro_${crypto.randomBytes(12).toString("hex")}`

  const externalUrl = (process.env.AI4J_TEST_PG_URL || "").trim()
  if (externalUrl) {
    const conn = parsePgConnectionUrl(externalUrl)
    const adminUser = (process.env.AI4J_TEST_PG_USER || conn.userFromUrl || "postgres").trim()
    const adminPassword = process.env.AI4J_TEST_PG_PASSWORD ?? conn.passwordFromUrl ?? ""

    console.log(
      `[da-e2e] [hub] Provisioning isolated FORCE RLS schema '${schema}' on external PostgreSQL ${conn.host}:${conn.port}/${conn.database}...`,
    )
    execPsql({
      psqlBin,
      host: conn.host,
      port: conn.port,
      database: conn.database,
      user: adminUser,
      password: adminPassword,
      sql: buildBootstrapSql({ schema, appRole, appPassword, roRole, roPassword, tenantId }),
      label: "psql bootstrap external PG",
    })

    const jdbcUrl = `jdbc:postgresql://${conn.host}:${conn.port}/${conn.database}?currentSchema=${schema}`
    const roPgUrl = `postgresql://${encodeURIComponent(roRole)}:${encodeURIComponent(roPassword)}@${conn.host}:${conn.port}/${conn.database}`
    const unboundAppPgUrl = `postgresql://${encodeURIComponent(appRole)}:${encodeURIComponent(appPassword)}@${conn.host}:${conn.port}/${conn.database}`

    return {
      mode: "external",
      host: conn.host,
      port: conn.port,
      database: conn.database,
      schema,
      appRole,
      appPassword,
      roRole,
      roPassword,
      jdbcUrl,
      roPgUrl,
      unboundAppPgUrl,
      cleanup: async () => {
        try {
          const dropSql = [
            `DROP SCHEMA IF EXISTS ${schema} CASCADE;`,
            `REVOKE ALL PRIVILEGES ON DATABASE ${sqlIdent(conn.database)} FROM ${appRole}, ${roRole};`,
            `DROP ROLE IF EXISTS ${roRole};`,
            `DROP ROLE IF EXISTS ${appRole};`,
            ``,
          ].join("\n")
          execPsql({
            psqlBin,
            host: conn.host,
            port: conn.port,
            database: conn.database,
            user: adminUser,
            password: adminPassword,
            sql: dropSql,
            label: "psql cleanup external PG",
          })
        } catch (err) {
          console.warn(
            `[da-e2e] [hub] Warning: best-effort external PG cleanup failed: ${err instanceof Error ? err.message : String(err)}`,
          )
        }
      },
    }
  }

  if (!pgBinDir || !hasExecutable(pgBinDir, "initdb") || !hasExecutable(pgBinDir, "pg_ctl")) {
    throw new Error(
      "Real PostgreSQL binaries (`initdb`, `pg_ctl`, `psql`) were not found. Set AI4J_TEST_PG_BIN (e.g. PostgreSQL 15+ bin dir) or AI4J_TEST_PG_URL.",
    )
  }

  const initdbBin = resolvePgTool(pgBinDir, "initdb")
  const pgCtlBin = resolvePgTool(pgBinDir, "pg_ctl")
  const pgDataDir = path.join(tmpRoot, "pg-data")
  const pgLogFile = path.join(tmpRoot, "postgres.log")
  const pgPort = await findFreePort()

  console.log(`[da-e2e] [hub] Initializing ephemeral PostgreSQL cluster on 127.0.0.1:${pgPort}...`)
  runChecked(
    initdbBin,
    ["-D", pgDataDir, "-U", "postgres", "-A", "trust", "--encoding=UTF8", "--no-locale", "--no-sync"],
    { label: "initdb", timeoutMs: 90000 },
  )

  const confAppend = [
    "",
    "listen_addresses = '127.0.0.1'",
    `port = ${pgPort}`,
    "fsync = off",
    "synchronous_commit = off",
    "full_page_writes = off",
    "max_connections = 50",
    "",
  ].join("\n")
  fs.appendFileSync(path.join(pgDataDir, "postgresql.auto.conf"), confAppend, "utf8")

  const pgCtlStartLog = path.join(tmpRoot, "pg_ctl-start.log")
  const pgCtlStopLog = path.join(tmpRoot, "pg_ctl-stop.log")
  runPgCtlChecked(pgCtlBin, ["-D", pgDataDir, "-l", pgLogFile, "-w", "-t", "30", "start"], pgCtlStartLog, "pg_ctl start")

  const stopCluster = () => {
    try {
      runPgCtlChecked(pgCtlBin, ["-D", pgDataDir, "-m", "immediate", "-w", "stop"], pgCtlStopLog, "pg_ctl stop")
    } catch {
      // best-effort shutdown
    }
  }

  try {
    execPsql({
      psqlBin,
      host: "127.0.0.1",
      port: pgPort,
      database: "postgres",
      user: "postgres",
      password: "",
      sql: buildBootstrapSql({ schema, appRole, appPassword, roRole, roPassword, tenantId }),
      label: "psql bootstrap ephemeral PG",
    })
  } catch (err) {
    stopCluster()
    throw err
  }

  const jdbcUrl = `jdbc:postgresql://127.0.0.1:${pgPort}/postgres?currentSchema=${schema}`
  const roPgUrl = `postgresql://${encodeURIComponent(roRole)}:${encodeURIComponent(roPassword)}@127.0.0.1:${pgPort}/postgres`
  const unboundAppPgUrl = `postgresql://${encodeURIComponent(appRole)}:${encodeURIComponent(appPassword)}@127.0.0.1:${pgPort}/postgres`

  return {
    mode: "ephemeral",
    host: "127.0.0.1",
    port: pgPort,
    database: "postgres",
    schema,
    appRole,
    appPassword,
    roRole,
    roPassword,
    jdbcUrl,
    roPgUrl,
    unboundAppPgUrl,
    cleanup: async () => {
      stopCluster()
    },
  }
}

export function resolveJavaBinary() {
  const explicit = (process.env.AI4J_HARNESS_HUB_JAVA || "").trim()
  if (explicit && fs.existsSync(explicit)) {
    return explicit
  }
  const javaHome = (process.env.JAVA_HOME || "").trim()
  if (javaHome) {
    const candidate = path.join(javaHome, "bin", exeName("java"))
    if (fs.existsSync(candidate)) {
      return candidate
    }
  }
  return exeName("java")
}

function resolveMavenBinary() {
  const explicit = (process.env.AI4J_MVN_BIN || "").trim()
  if (explicit && fs.existsSync(explicit)) {
    return explicit
  }
  const mavenHome = (process.env.MAVEN_HOME || process.env.M2_HOME || "").trim()
  if (mavenHome) {
    const candidate = path.join(mavenHome, "bin", IS_WIN ? "mvn.cmd" : "mvn")
    if (fs.existsSync(candidate)) {
      return candidate
    }
  }
  return IS_WIN ? "mvn.cmd" : "mvn"
}

export function findHubExecJar(repoRoot, explicitJar = "") {
  const envJar = (explicitJar || process.env.AI4J_HARNESS_HUB_JAR || "").trim()
  if (envJar) {
    const resolved = path.resolve(envJar)
    if (fs.existsSync(resolved)) return resolved
    throw new Error(`Configured ai4j-harness-hub JAR does not exist: ${resolved}`)
  }
  const targetDir = path.join(repoRoot, "ai4j-harness-hub", "target")
  if (fs.existsSync(targetDir)) {
    const entries = fs
      .readdirSync(targetDir)
      .filter((name) => /^ai4j-harness-hub-.*-exec\.jar$/i.test(name))
      .sort()
      .reverse()
    if (entries.length > 0) {
      return path.join(targetDir, entries[0])
    }
  }
  return null
}

function buildMavenEnv() {
  const env = { ...process.env }
  const hubJava = (process.env.AI4J_HARNESS_HUB_JAVA || "").trim()
  if (hubJava && fs.existsSync(hubJava)) {
    const binDir = path.dirname(path.resolve(hubJava))
    if (path.basename(binDir).toLowerCase() === "bin") {
      const jdkHome = path.dirname(binDir)
      env.JAVA_HOME = jdkHome
      const pathKey = Object.keys(env).find((k) => k.toLowerCase() === "path") || "PATH"
      env[pathKey] = `${binDir}${path.delimiter}${env[pathKey] || ""}`
    }
  }
  return env
}

export function ensureHubFatJar({ repoRoot, explicitJar = "", skipBuild = false }) {
  const existing = findHubExecJar(repoRoot, explicitJar)
  if (existing) {
    console.log(`[da-e2e] [hub] Reusing packaged Fat JAR: ${path.relative(repoRoot, existing)}`)
    return existing
  }
  if (skipBuild) {
    throw new Error(
      "--skip-hub-build was set, but no ai4j-harness-hub-*-exec.jar was found in ai4j-harness-hub/target/.",
    )
  }
  const mvnBin = resolveMavenBinary()
  const mvnEnv = buildMavenEnv()
  console.log("[da-e2e] [hub] Packaging ai4j-harness-hub (-Psb3 executable Fat JAR)...")
  runChecked(
    mvnBin,
    [
      "-B",
      "-ntp",
      "-T",
      "1C",
      "-pl",
      "ai4j-harness-hub",
      "-am",
      "-DskipTests",
      "-Droot.publish.skip=false",
      "-Dspotbugs.skip=true",
      "-Danimal.sniffer.skip=true",
      "-Djacoco.skip=true",
      "-Djapicmp.skip=true",
      "install",
    ],
    { cwd: repoRoot, env: mvnEnv, label: "mvn install upstream modules", timeoutMs: 300000 },
  )
  runChecked(
    mvnBin,
    [
      "-B",
      "-ntp",
      "-pl",
      "ai4j-harness-hub",
      "-Psb3",
      "-DskipTests",
      "-Dspotbugs.skip=true",
      "-Djacoco.skip=true",
      "package",
    ],
    { cwd: repoRoot, env: mvnEnv, label: "mvn package ai4j-harness-hub -Psb3", timeoutMs: 180000 },
  )
  const built = findHubExecJar(repoRoot, "")
  if (!built) {
    throw new Error("Maven package succeeded but ai4j-harness-hub-*-exec.jar was not found.")
  }
  return built
}

export async function provisionRedis({ keyPrefix = "ai4j:harness:sse:" } = {}) {
  const externalHost = (process.env.AI4J_TEST_REDIS_HOST || "").trim()
  const externalPort = Number(process.env.AI4J_TEST_REDIS_PORT || 6379)
  const externalPassword = process.env.AI4J_TEST_REDIS_PASSWORD ?? ""
  const rawPrefix = (process.env.AI4J_HARNESS_REDIS_SSE_KEY_PREFIX || keyPrefix).trim() || "ai4j:harness:sse:"
  const effectivePrefix = rawPrefix.endsWith(":") ? rawPrefix : `${rawPrefix}:`

  const makeReceiverWaiter = ({ host, port, password }) => async ({
    tenantId,
    minReceivers = 2,
    timeoutMs = 15000,
  }) => {
    const channel = `${effectivePrefix}tenant:${tenantId}:sse`
    const probePayload = JSON.stringify({
      replicaId: "e2e-readiness-probe",
      tenantId,
      publishedAtEpochMs: 0,
      events: [],
    })
    const deadline = Date.now() + timeoutMs
    let lastCount = 0
    while (Date.now() < deadline) {
      const [delivered] = await sendRespCommands({
        host,
        port,
        password,
        commands: [["PUBLISH", channel, probePayload]],
        timeoutMs: 5000,
      })
      lastCount = Number(delivered) || 0
      if (lastCount >= minReceivers) return lastCount
      await new Promise((resolve) => setTimeout(resolve, 100))
    }
    throw new Error(
      `Timed out waiting for Redis SSE receivers >= ${minReceivers} on ${channel} (observed ${lastCount})`,
    )
  }

  if (externalHost) {
    const [pong] = await sendRespCommands({
      host: externalHost,
      port: externalPort,
      password: externalPassword,
      commands: [["PING"]],
      timeoutMs: 5000,
    })
    if (String(pong || "").toUpperCase() !== "PONG") {
      throw new Error(`External Redis ${externalHost}:${externalPort} returned unexpected PING reply: ${pong}`)
    }
    console.log(
      `[da-e2e] [hub-ha] Connected to external Redis ${externalHost}:${externalPort} (auth=${externalPassword ? "password" : "none"})`,
    )
    return {
      mode: "external",
      host: externalHost,
      port: externalPort,
      password: externalPassword,
      keyPrefix: effectivePrefix,
      waitForSseReceivers: makeReceiverWaiter({ host: externalHost, port: externalPort, password: externalPassword }),
      cleanup: async () => {},
    }
  }

  const ephemeralPassword = `redis_${crypto.randomBytes(12).toString("hex")}`
  const broker = await startRespPubSubBroker({ host: "127.0.0.1", port: 0, password: ephemeralPassword })
  console.log(
    `[da-e2e] [hub-ha] Started ephemeral RESP2 Pub/Sub broker on ${broker.host}:${broker.port} (auth=password)`,
  )
  return {
    mode: "ephemeral-resp2",
    host: broker.host,
    port: broker.port,
    password: broker.password,
    keyPrefix: effectivePrefix,
    waitForSseReceivers: makeReceiverWaiter({ host: broker.host, port: broker.port, password: broker.password }),
    cleanup: async () => broker.close(),
  }
}

export async function startRealHubProcess({
  jarPath,
  dataDir,
  distDir,
  tenantId,
  jdbcUrl,
  dbUser,
  dbPassword,
  staticToken,
  replicaName = "hub",
  redis = null,
  expectSseFanoutMode = "",
  ownerPrincipalId = "hub-e2e-owner",
  ownerDisplayName = "Hub E2E Owner",
  publicBoardTitle = "AI4J Real Hub PG Board",
  readyTimeoutMs = 60000,
  stopChildProcess,
}) {
  const javaBin = resolveJavaBinary()
  const port = await findFreePort()
  const baseUrl = `http://127.0.0.1:${port}`
  fs.mkdirSync(dataDir, { recursive: true })

  const args = [
    "-XX:MaxRAMPercentage=50.0",
    "-jar",
    jarPath,
    "--server.address=127.0.0.1",
    `--server.port=${port}`,
    `--ai4j.harness.default-tenant-id=${tenantId}`,
    "--ai4j.harness.multi-tenant=false",
    "--ai4j.harness.auto-initialize-schema=true",
    `--ai4j.harness.hub.data-dir=${dataDir}`,
    "--ai4j.harness.hub.ui.enabled=true",
    `--ai4j.harness.hub.ui.static-dir=${distDir}`,
    "--ai4j.harness.hub.auth.local-enabled=true",
    `--ai4j.harness.hub.auth.owner-principal-id=${ownerPrincipalId}`,
    `--ai4j.harness.hub.auth.owner-display-name=${ownerDisplayName}`,
    "--ai4j.harness.hub.public-board.enabled=true",
    `--ai4j.harness.hub.public-board.tenant-id=${tenantId}`,
    `--ai4j.harness.hub.public-board.title=${publicBoardTitle}`,
  ]

  const childEnv = {
    ...process.env,
    SPRING_THREADS_VIRTUAL_ENABLED: "true",
    AI4J_HARNESS_DB_URL: jdbcUrl,
    AI4J_HARNESS_DB_USERNAME: dbUser,
    AI4J_HARNESS_DB_PASSWORD: dbPassword,
    AI4J_HARNESS_HUB_LOCAL_TOKEN: staticToken,
  }
  if (redis) {
    childEnv.AI4J_HARNESS_REDIS_ENABLED = "true"
    childEnv.AI4J_HARNESS_REDIS_HOST = String(redis.host)
    childEnv.AI4J_HARNESS_REDIS_PORT = String(redis.port)
    childEnv.AI4J_HARNESS_REDIS_PASSWORD = redis.password ? String(redis.password) : ""
    childEnv.AI4J_HARNESS_REDIS_SSE_FANOUT_ENABLED = "true"
    if (redis.keyPrefix) {
      childEnv.AI4J_HARNESS_REDIS_SSE_KEY_PREFIX = String(redis.keyPrefix)
    }
  }

  console.log(
    `[da-e2e] [${replicaName}] Starting real ai4j-harness-hub on ${baseUrl} (java=${path.basename(javaBin)}${redis ? `, redis=${redis.mode}` : ""})...`,
  )
  const child = spawn(javaBin, args, {
    cwd: dataDir,
    env: childEnv,
    stdio: ["ignore", "pipe", "pipe"],
  })

  let logTail = ""
  const appendLog = (chunk) => {
    logTail += chunk
    if (logTail.length > 16384) {
      logTail = logTail.slice(-16384)
    }
  }
  child.stdout.setEncoding("utf8")
  child.stdout.on("data", appendLog)
  child.stderr.setEncoding("utf8")
  child.stderr.on("data", appendLog)

  const deadline = Date.now() + readyTimeoutMs
  let lastError = "starting"
  try {
    while (Date.now() < deadline) {
      if (child.exitCode !== null || child.signalCode !== null) {
        throw new Error(
          `ai4j-harness-hub (${replicaName}) exited prematurely (code=${child.exitCode}, signal=${child.signalCode}).\nRecent output:\n${logTail}`,
        )
      }
      try {
        const res = await fetch(`${baseUrl}/actuator/health/readiness`)
        if (res.ok) {
          const text = await res.text()
          if (text.includes('"UP"')) {
            if (expectSseFanoutMode) {
              const promRes = await fetch(`${baseUrl}/actuator/prometheus`)
              const promText = promRes.ok ? await promRes.text() : ""
              if (!promText.includes(`sse_fanout_mode="${expectSseFanoutMode}"`)) {
                lastError = `prometheus sse_fanout_mode != ${expectSseFanoutMode}`
                await new Promise((resolve) => setTimeout(resolve, 250))
                continue
              }
            }
            return {
              replicaName,
              child,
              url: baseUrl,
              port,
              getLogTail: () => logTail,
              stop: async () => stopChildProcess(child),
            }
          }
          lastError = `readiness body: ${text}`
        } else {
          lastError = `HTTP ${res.status}`
        }
      } catch (err) {
        lastError = err instanceof Error ? err.message : String(err)
      }
      await new Promise((resolve) => setTimeout(resolve, 250))
    }
    throw new Error(
      `Timed out waiting for ai4j-harness-hub (${replicaName}) readiness at ${baseUrl}/actuator/health/readiness (${lastError}).\nRecent output:\n${logTail}`,
    )
  } catch (err) {
    await stopChildProcess(child)
    throw err
  }
}

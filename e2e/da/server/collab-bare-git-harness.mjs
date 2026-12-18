#!/usr/bin/env node
/**
 * Zero-external-network multi-account collaboration E2E range server for `da`:
 *   1 local bare Git origin + 2 isolated Edge clones (Owner A / Teammate B) + SQLite ledger
 *   + HTTP/SSE host on ephemeral 127.0.0.1:0 with static `ai4j-desktop/dist` and `/collab-e2e-status`.
 *
 * All 7 collaboration scenarios run real git worktree/branch/commit/push/diff/GC on disk and
 * persist durable state into `ai4j_harness_entities`, `ai4j_harness_events`,
 * `ai4j_harness_nodes`, and `ai4j_harness_peer_requests` for `da db.query`.
 */

import { spawnSync } from "node:child_process"
import crypto from "node:crypto"
import fs from "node:fs"
import http from "node:http"
import path from "node:path"
import { fileURLToPath } from "node:url"
import { handleTaskRoute } from "./collab-task-actions.mjs"

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const REPO_ROOT = path.resolve(__dirname, "../../..")
const DIST_DIR = process.env.AI4J_DA_DIST_DIR || path.join(REPO_ROOT, "ai4j-desktop", "dist")
const HOST = process.env.AI4J_DA_HOST || "127.0.0.1"
const PORT = Number(process.env.AI4J_DA_PORT || "0")
const TENANT_ID = process.env.AI4J_DA_TENANT_ID || "tenant-collab-e2e"
const HARNESS_ID = process.env.AI4J_DA_HARNESS_ID || "harness-collab-e2e"
const OWNER_TOKEN = process.env.AI4J_COLLAB_OWNER_TOKEN || crypto.randomBytes(16).toString("hex")
const TEAMMATE_TOKEN = process.env.AI4J_COLLAB_TEAMMATE_TOKEN || crypto.randomBytes(16).toString("hex")
const ROOT_DIR = process.env.AI4J_COLLAB_ROOT || path.join(REPO_ROOT, ".da", `collab-root-${process.pid}`)
const DB_PATH = process.env.AI4J_DA_DB_PATH || path.join(ROOT_DIR, "collab-ledger.sqlite")
const OFF_LINE_THRESHOLD_MS = 15 * 60 * 1000
const DIFF_LINE_LIMIT = 2000
const DIFF_BYTE_LIMIT = 2 * 1024 * 1024
const DIFF_PREVIEW_LINES = 200

const MIME_TYPES = {
  ".html": "text/html; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".mjs": "application/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".ico": "image/x-icon",
  ".woff": "font/woff",
  ".woff2": "font/woff2",
}

function sha256Hex(value) {
  return crypto.createHash("sha256").update(String(value)).digest("hex")
}

async function openSqlite(dbFile) {
  fs.mkdirSync(path.dirname(dbFile), { recursive: true })
  if (typeof Bun !== "undefined") {
    const mod = await import("bun:" + "sqlite")
    return new mod.Database(dbFile)
  }
  const mod = await import("node:" + "sqlite")
  return new mod.DatabaseSync(dbFile)
}

function initSchema(db) {
  db.exec(`
    PRAGMA journal_mode = DELETE;
    PRAGMA synchronous = NORMAL;
    CREATE TABLE IF NOT EXISTS ai4j_harness_entities (
      tenant_id VARCHAR(128) NOT NULL, harness_id VARCHAR(255) NOT NULL,
      entity_type VARCHAR(128) NOT NULL, entity_id VARCHAR(255) NOT NULL,
      entity_version BIGINT NOT NULL, scope_key VARCHAR(255), task_id VARCHAR(255),
      execution_id VARCHAR(255), ref_id VARCHAR(255), status VARCHAR(128),
      updated_at BIGINT NOT NULL, payload_json TEXT NOT NULL,
      PRIMARY KEY (tenant_id, harness_id, entity_type, entity_id)
    );
    CREATE TABLE IF NOT EXISTS ai4j_harness_events (
      tenant_id VARCHAR(128) NOT NULL, harness_id VARCHAR(255) NOT NULL,
      seq BIGINT NOT NULL, event_id VARCHAR(255) NOT NULL, entity_type VARCHAR(128) NOT NULL,
      entity_id VARCHAR(255) NOT NULL, event_type VARCHAR(255) NOT NULL,
      expected_version BIGINT, entity_version BIGINT NOT NULL, writer_epoch BIGINT NOT NULL,
      actor VARCHAR(255), idempotency_key VARCHAR(255), timestamp_epoch_ms BIGINT NOT NULL,
      payload_json TEXT NOT NULL, PRIMARY KEY (tenant_id, harness_id, seq)
    );
    CREATE TABLE IF NOT EXISTS ai4j_harness_nodes (
      tenant_id VARCHAR(128) NOT NULL, harness_id VARCHAR(255) NOT NULL,
      node_id VARCHAR(255) NOT NULL, topology VARCHAR(64), display_name VARCHAR(255),
      status VARCHAR(64) NOT NULL, credential_token_hash VARCHAR(255),
      invite_code_hash VARCHAR(255), invite_expires_at BIGINT, protocol_version VARCHAR(64),
      writer_epoch_at_join BIGINT NOT NULL DEFAULT 0, last_sync_seq BIGINT NOT NULL DEFAULT 0,
      max_concurrent_executions INTEGER NOT NULL DEFAULT 4,
      active_executions INTEGER NOT NULL DEFAULT 0, tags_json TEXT, allowed_agents_json TEXT,
      allowed_scopes_json TEXT, joined_at BIGINT NOT NULL DEFAULT 0,
      last_heartbeat_at BIGINT NOT NULL DEFAULT 0, unregistered_at BIGINT NOT NULL DEFAULT 0,
      unregister_reason VARCHAR(512), node_version BIGINT NOT NULL DEFAULT 1,
      updated_at BIGINT NOT NULL DEFAULT 0, payload_json TEXT NOT NULL,
      PRIMARY KEY (tenant_id, harness_id, node_id)
    );
    CREATE TABLE IF NOT EXISTS ai4j_harness_peer_requests (
      tenant_id VARCHAR(128) NOT NULL, harness_id VARCHAR(255) NOT NULL,
      request_id VARCHAR(255) NOT NULL, from_person_id VARCHAR(255) NOT NULL,
      to_person_id VARCHAR(255) NOT NULL, kind VARCHAR(64) NOT NULL, status VARCHAR(64) NOT NULL,
      promoted_task_id VARCHAR(255), payload_json TEXT NOT NULL, updated_at BIGINT NOT NULL,
      PRIMARY KEY (tenant_id, harness_id, request_id)
    );
  `)
}

function git(args, cwd) {
  const res = spawnSync("git", args, {
    cwd,
    encoding: "utf8",
    env: { ...process.env, GIT_TERMINAL_PROMPT: "0" },
    maxBuffer: 64 * 1024 * 1024,
  })
  if (res.status !== 0) {
    throw new Error(`git ${args.join(" ")} failed in ${cwd}: ${res.stderr || res.stdout}`)
  }
  return (res.stdout || "").trim()
}

function gitStatus(cwd) {
  return spawnSync("git", ["status", "--porcelain"], { cwd, encoding: "utf8" }).stdout || ""
}

function writeFile(filePath, content) {
  fs.mkdirSync(path.dirname(filePath), { recursive: true })
  fs.writeFileSync(filePath, content, "utf8")
}

function provisionEnvironment() {
  const originDir = path.join(ROOT_DIR, "origin.git")
  const edgeADir = path.join(ROOT_DIR, "edges", "edge-a")
  const edgeBDir = path.join(ROOT_DIR, "edges", "edge-b")
  fs.rmSync(ROOT_DIR, { recursive: true, force: true })
  fs.mkdirSync(ROOT_DIR, { recursive: true })

  git(["init", "--bare", "--initial-branch=main", originDir], ROOT_DIR)
  const seedDir = path.join(ROOT_DIR, "seed")
  fs.mkdirSync(seedDir, { recursive: true })
  git(["init", "--initial-branch=main"], seedDir)
  git(["config", "user.name", "Collab Seed"], seedDir)
  git(["config", "user.email", "collab-seed@local.test"], seedDir)
  git(["config", "core.autocrlf", "false"], seedDir)
  writeFile(path.join(seedDir, "README.md"), "# ai4j collab range\n\nShared bare-origin seed commit.\n")
  writeFile(path.join(seedDir, "src", "app.txt"), "seed v1\n")
  git(["add", "."], seedDir)
  git(["commit", "-m", "chore: seed initial main commit"], seedDir)
  git(["remote", "add", "origin", originDir], seedDir)
  git(["push", "origin", "main"], seedDir)

  const edges = {}
  const seedCommit = git(["rev-parse", "HEAD"], seedDir)
  for (const [edgeId, personId] of [["edge-a", "person:owner-a"], ["edge-b", "person:teammate-b"]]) {
    const edgeDir = edgeId === "edge-a" ? edgeADir : edgeBDir
    const repoDir = path.join(edgeDir, "repo")
    fs.mkdirSync(edgeDir, { recursive: true })
    git(["clone", originDir, repoDir], edgeDir)
    git(["config", "user.name", `Edge ${edgeId}`], repoDir)
    git(["config", "user.email", `${edgeId}@collab.local.test`], repoDir)
    git(["config", "core.autocrlf", "false"], repoDir)
    const cacheDir = path.join(edgeDir, "cache")
    fs.mkdirSync(cacheDir, { recursive: true })
    writeFile(path.join(cacheDir, "edge-cache.marker"), `cache-${edgeId}\n`)
    const ceoDir = path.join(edgeDir, "resident-ceo")
    fs.mkdirSync(ceoDir, { recursive: true })
    writeFile(path.join(ceoDir, "state.json"), JSON.stringify({ personId, projectId: "proj-collab", status: "AWAKE" }))
    edges[edgeId] = {
      edgeId,
      personId,
      edgeDir,
      repoDir,
      worktreesDir: path.join(edgeDir, "worktrees"),
      cacheDir,
      ceoDir,
      status: "ACTIVE",
      residentCeoStatus: "AWAKE",
      clockOffsetMs: 0,
      lastHeartbeatAt: Date.now(),
      cacheCleared: false,
      stewardshipEpoch: 1,
    }
    fs.mkdirSync(edges[edgeId].worktreesDir, { recursive: true })
  }
  return { originDir, edgeADir, edgeBDir, seedDir, seedCommit, edges }
}

function createState(env) {
  const state = {
    env,
    bareRepoPath: env.originDir,
    edgeADir: env.edgeADir,
    edgeBDir: env.edgeBDir,
    edges: env.edges,
    tasks: new Map(),
    peerRequests: new Map(),
    executions: new Map(),
    cancelReceipts: new Map(),
    submissions: new Map(),
    consents: new Map(),
    prs: new Map(),
    reviews: [],
    steers: [],
    revokedPersons: new Set(),
    members: new Map([
      ["person:owner-a", { personId: "person:owner-a", role: "OWNER", revoked: false }],
      ["person:teammate-b", { personId: "person:teammate-b", role: "TEAMMATE", revoked: false }],
    ]),
    sseClients: new Set(),
    eventSeq: 0,
  }
  return state
}

function makeDbHelpers(db, state) {
  const now = () => Date.now()
  const upsertEntity = (entityType, entityId, status, payload, opts = {}) => {
    const existing = db
      .prepare(
        "SELECT entity_version FROM ai4j_harness_entities WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?",
      )
      .get(TENANT_ID, HARNESS_ID, entityType, entityId)
    const version = existing ? Number(existing.entity_version) + 1 : 1
    if (existing) {
      db.prepare(
        `UPDATE ai4j_harness_entities SET entity_version = ?, scope_key = ?, task_id = ?, execution_id = ?, ref_id = ?, status = ?, updated_at = ?, payload_json = ?
         WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?`,
      ).run(
        version,
        opts.scopeKey || null,
        opts.taskId || null,
        opts.executionId || null,
        opts.refId || null,
        status,
        now(),
        JSON.stringify(payload),
        TENANT_ID,
        HARNESS_ID,
        entityType,
        entityId,
      )
    } else {
      db.prepare(
        `INSERT INTO ai4j_harness_entities (tenant_id, harness_id, entity_type, entity_id, entity_version, scope_key, task_id, execution_id, ref_id, status, updated_at, payload_json)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      ).run(
        TENANT_ID,
        HARNESS_ID,
        entityType,
        entityId,
        version,
        opts.scopeKey || null,
        opts.taskId || null,
        opts.executionId || null,
        opts.refId || null,
        status,
        now(),
        JSON.stringify(payload),
      )
    }
    return version
  }
  const appendEvent = ({ entityType, entityId, eventType, actor = "system", idempotencyKey = null, payload = {}, writerEpoch = 1 }) => {
    const seq = ++state.eventSeq
    const eventId = `evt_${seq}_${crypto.randomBytes(3).toString("hex")}`
    db.prepare(
      `INSERT INTO ai4j_harness_events (tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, expected_version, entity_version, writer_epoch, actor, idempotency_key, timestamp_epoch_ms, payload_json)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ).run(
      TENANT_ID,
      HARNESS_ID,
      seq,
      eventId,
      entityType,
      entityId,
      eventType,
      null,
      seq,
      writerEpoch,
      actor,
      idempotencyKey,
      now(),
      JSON.stringify(payload),
    )
    broadcastSse(state, { seq, eventType, entityType, entityId, actor, payload })
    return eventId
  }
  const upsertNode = (edge) => {
    const existing = db
      .prepare("SELECT node_version FROM ai4j_harness_nodes WHERE tenant_id = ? AND harness_id = ? AND node_id = ?")
      .get(TENANT_ID, HARNESS_ID, edge.edgeId)
    const version = existing ? Number(existing.node_version) + 1 : 1
    const payload = JSON.stringify({
      edgeId: edge.edgeId,
      personId: edge.personId,
      status: edge.status,
      localRepo: edge.repoDir,
      cacheDir: edge.cacheDir,
      residentCeoStatus: edge.residentCeoStatus,
      cacheCleared: Boolean(edge.cacheCleared),
    })
    if (existing) {
      db.prepare(
        `UPDATE ai4j_harness_nodes SET status = ?, last_heartbeat_at = ?, unregister_reason = ?, node_version = ?, updated_at = ?, payload_json = ? WHERE tenant_id = ? AND harness_id = ? AND node_id = ?`,
      ).run(edge.status, edge.lastHeartbeatAt, edge.revokeReason || null, version, now(), payload, TENANT_ID, HARNESS_ID, edge.edgeId)
    } else {
      db.prepare(
        `INSERT INTO ai4j_harness_nodes (tenant_id, harness_id, node_id, topology, display_name, status, credential_token_hash, protocol_version, joined_at, last_heartbeat_at, node_version, updated_at, payload_json)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      ).run(
        TENANT_ID,
        HARNESS_ID,
        edge.edgeId,
        "LOCAL_CLONE",
        edge.edgeId,
        edge.status,
        sha256Hex(edge.personId),
        "collab-e2e-v1",
        now(),
        edge.lastHeartbeatAt,
        version,
        now(),
        payload,
      )
    }
  }
  const upsertPeerRequest = (req) => {
    const existing = db
      .prepare("SELECT request_id FROM ai4j_harness_peer_requests WHERE tenant_id = ? AND harness_id = ? AND request_id = ?")
      .get(TENANT_ID, HARNESS_ID, req.requestId)
    if (existing) {
      db.prepare(
        "UPDATE ai4j_harness_peer_requests SET status = ?, promoted_task_id = ?, payload_json = ?, updated_at = ? WHERE tenant_id = ? AND harness_id = ? AND request_id = ?",
      ).run(req.status, req.promotedTaskId || null, JSON.stringify(req), now(), TENANT_ID, HARNESS_ID, req.requestId)
    } else {
      db.prepare(
        `INSERT INTO ai4j_harness_peer_requests (tenant_id, harness_id, request_id, from_person_id, to_person_id, kind, status, promoted_task_id, payload_json, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      ).run(TENANT_ID, HARNESS_ID, req.requestId, req.fromPersonId, req.toPersonId, req.kind, req.status, req.promotedTaskId || null, JSON.stringify(req), now())
    }
  }
  return { upsertEntity, appendEvent, upsertNode, upsertPeerRequest }
}

function broadcastSse(state, data) {
  const frame = `event: collab\ndata: ${JSON.stringify(data)}\n\n`
  for (const res of state.sseClients) {
    try {
      res.write(frame)
    } catch {
      state.sseClients.delete(res)
    }
  }
}

function edgeForToken(state, token) {
  if (token === OWNER_TOKEN) return { personId: "person:owner-a", role: "OWNER", edgeId: "edge-a", token: "owner" }
  if (token === TEAMMATE_TOKEN) return { personId: "person:teammate-b", role: "TEAMMATE", edgeId: "edge-b", token: "teammate" }
  return null
}

function assertMemberActive(state, personId) {
  const member = state.members.get(personId)
  if (!member || member.revoked || state.revokedPersons.has(personId)) return false
  return true
}

function worktreePath(state, edge, taskId) {
  return path.join(edge.worktreesDir, taskId)
}

function createWorktreeForTask(state, edge, task) {
  const wt = worktreePath(state, edge, task.taskId)
  if (fs.existsSync(wt)) return wt
  git(["fetch", "origin", "main"], edge.repoDir)
  const branch = task.branch || `task-${task.taskId}`
  git(["worktree", "add", "-b", branch, wt, "origin/main"], edge.repoDir)
  task.branch = branch
  task.worktreeDir = wt
  task.worktreeEdgeId = edge.edgeId
  return wt
}

function ensureLeaseAllowed(state, edge, task) {
  if (!assertMemberActive(state, edge.personId)) {
    return { status: 403, errorCode: "MEMBER_REVOKED", message: "Member was revoked; Edge and Resident CEO are stopped" }
  }
  if (edge.status !== "ACTIVE") {
    return { status: 409, errorCode: "EDGE_STOPPED", message: `Edge ${edge.edgeId} is ${edge.status}` }
  }
  const exec = task.execution
  if (exec && (exec.state === "CANCELLED" || exec.cancelRequested)) {
    return { status: 409, errorCode: "HARNESS_LEASE_FENCED", message: "Execution cancelled; write fence rejects edits" }
  }
  if (exec && exec.leaseOwner && exec.leaseOwner !== edge.edgeId) {
    return { status: 409, errorCode: "HARNESS_LEASE_FENCED", message: "Lease owned by another edge" }
  }
  if (task.stewardshipEpoch && edge.stewardshipEpoch < task.stewardshipEpoch) {
    return { status: 409, errorCode: "EPOCH_FENCED", message: "Local stewardship epoch is stale; wake fenced until recovery" }
  }
  return null
}

function computeDiffSummary(repoDir, worktreeDir, branch) {
  const base = "origin/main"
  git(["fetch", "origin", "main"], repoDir)
  const raw = spawnSync("git", ["diff", "--unified=0", `${base}...${branch}`], {
    cwd: repoDir,
    encoding: "utf8",
    maxBuffer: 64 * 1024 * 1024,
  })
  if (raw.status !== 0) {
    throw new Error(`git diff failed: ${raw.stderr}`)
  }
  const fullDiff = raw.stdout || ""
  const allLines = fullDiff.split(/\r?\n/)
  const totalLines = allLines.length
  const totalBytes = Buffer.byteLength(fullDiff, "utf8")
  const truncated = totalLines > DIFF_LINE_LIMIT || totalBytes > DIFF_BYTE_LIMIT
  const previewLines = truncated ? allLines.slice(0, DIFF_PREVIEW_LINES) : allLines
  const stat = git(["diff", "--shortstat", `${base}...${branch}`], repoDir)
  return {
    branch,
    base,
    totalLines,
    totalBytes,
    truncated,
    previewLineCount: previewLines.length,
    preview: previewLines.join("\n"),
    shortStat: stat,
  }
}

function pushBranchAndOpenPr(state, edge, task, commitMessage) {
  const wt = task.worktreeDir
  git(["add", "."], wt)
  const status = gitStatus(wt)
  if (!status) {
    git(["commit", "--allow-empty", "-m", commitMessage || `feat(${task.taskId}): delivery`], wt)
  } else {
    git(["commit", "-m", commitMessage || `feat(${task.taskId}): delivery`], wt)
  }
  const headCommitSha = git(["rev-parse", "HEAD"], wt)
  git(["push", "-u", "origin", task.branch], wt)
  const remoteSha = git(["ls-remote", "origin", `refs/heads/${task.branch}`], edge.repoDir).split(/\s+/)[0]
  const prId = task.pr?.prId || `pr-${task.taskId}`
  const pr = {
    prId,
    branch: task.branch,
    headCommitSha,
    baseBranch: "main",
    state: "OPEN",
    draft: true,
    prUrl: `https://local-collab.invalid/${state.env.originDir}/pull/${prId}`,
    pushedToBareOrigin: remoteSha === headCommitSha,
    edgeId: edge.edgeId,
  }
  state.prs.set(prId, pr)
  task.pr = pr
  return pr
}

function applyReworkOrCircuitBreaker(state, task, findings) {
  task.reworkRounds = (task.reworkRounds || 0) + 1
  task.reworkHistory = task.reworkHistory || []
  task.reworkHistory.push({ round: task.reworkRounds, findings, branch: task.branch, prId: task.pr?.prId || null, converged: false })
  const nonConvergedRounds = task.reworkHistory.filter((r) => r.converged === false).length
  if (nonConvergedRounds >= 3) {
    task.circuitBreakerTripped = true
    task.status = "ESCALATED_TO_HUMAN"
    task.statusBeforeEscalation = "IN_REWORK"
    return { circuitBreakerTripped: true, status: task.status, reworkRound: task.reworkRounds, reusedBranch: task.branch, reusedPrId: task.pr?.prId || null, findingsInjected: findings || [] }
  }
  task.status = "CHANGES_REQUESTED"
  return { circuitBreakerTripped: false, status: task.status, reworkRound: task.reworkRounds, reusedBranch: task.branch, reusedPrId: task.pr?.prId || null, findingsInjected: findings || [] }
}

function gcWorktrees(state, edge, task) {
  const wt = task.worktreeDir || worktreePath(state, edge, task.taskId)
  const results = []
  if (!fs.existsSync(wt)) {
    return { cleanWorktreeRemoved: false, dirtyWorktreePreserved: false, reason: "no worktree" }
  }
  const dirty = (gitStatus(wt) || "").trim().length > 0
  if (!dirty) {
    git(["worktree", "remove", "--force", wt], edge.repoDir)
    results.push({ path: wt, removed: !fs.existsSync(wt), dirty: false })
    return { cleanWorktreeRemoved: !fs.existsSync(wt), dirtyWorktreePreserved: false, worktrees: results }
  }
  results.push({ path: wt, removed: false, dirty: true })
  return { cleanWorktreeRemoved: false, dirtyWorktreePreserved: fs.existsSync(wt), worktrees: results }
}

function sendJson(res, status, data) {
  const body = JSON.stringify(data)
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", "Content-Length": Buffer.byteLength(body) })
  res.end(body)
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = []
    req.on("data", (c) => chunks.push(c))
    req.on("end", () => {
      const raw = Buffer.concat(chunks).toString("utf8").trim()
      if (!raw) return resolve({})
      try { resolve(JSON.parse(raw)) } catch (err) { reject(err) }
    })
    req.on("error", reject)
  })
}

function serveStatic(res, reqPath) {
  const cleanRel = reqPath === "/" ? "index.html" : reqPath.replace(/^\/+/, "")
  const root = path.resolve(DIST_DIR)
  const safe = path.resolve(root, cleanRel)
  const rel = path.relative(root, safe)
  if (rel.startsWith("..") || path.isAbsolute(rel)) { res.writeHead(403); return res.end("Forbidden") }
  let target = safe
  if (!fs.existsSync(target) || fs.statSync(target).isDirectory()) target = path.join(DIST_DIR, "index.html")
  if (!fs.existsSync(target)) { res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" }); return res.end(`Missing built frontend asset: ${target}`) }
  const buf = fs.readFileSync(target)
  res.writeHead(200, { "Content-Type": MIME_TYPES[path.extname(target).toLowerCase()] || "application/octet-stream", "Content-Length": buf.length })
  res.end(buf)
}

function authenticate(header) {
  const m = /^Bearer\s+(.+)$/i.exec(header || "")
  if (!m) return null
  const tok = m[1].trim()
  if (tok === OWNER_TOKEN) return { personId: "person:owner-a", role: "OWNER", edgeId: "edge-a" }
  if (tok === TEAMMATE_TOKEN) return { personId: "person:teammate-b", role: "TEAMMATE", edgeId: "edge-b" }
  return null
}


function renderStatusHtml(state) {
  const tasks = [...state.tasks.values()]
  const rec = state.recoveryBanner
  const trunc = tasks.find((t) => t.diff && t.diff.truncated)
  const edgeLine = [...Object.values(state.edges)].map((e) => `${e.edgeId}:${e.status}:${e.residentCeoStatus}`).join(" | ")
  const banner = rec
    ? `${rec.errorCode} recovery: stewardshipEpoch=${rec.stewardshipEpoch}, previousEpoch=${rec.previousEpoch}, worktreePreserved=${rec.worktreePreserved}, dirtyFileExists=${rec.dirtyFileExists}, actions=${rec.actions.join(",")}`
    : "no recovery banner"
  const diffLine = trunc
    ? `truncated=${trunc.diff.truncated} totalLines=${trunc.diff.totalLines} previewLines=${trunc.diff.previewLineCount}`
    : "no truncated diff"
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>AI4J Collab Range Status</title></head><body>
<main>
  <h1 data-testid="collab-status-title">AI4J Multi-Edge Collaboration Range</h1>
  <section data-testid="collab-recovery-banner">${banner}</section>
  <section data-testid="collab-diff-truncated">${diffLine}</section>
  <section data-testid="collab-edge-status">${edgeLine}</section>
  <section data-testid="collab-task-count">tasks=${tasks.length}</section>
</main></body></html>`
}

function hasHighConfidenceOverlap(a, b) {
  const norm = (x) => String(x || "").replace(/\\/g, "/").replace(/^\.\//, "").replace(/\/+$/, "")
  return norm(a) === norm(b) || norm(a).startsWith(norm(b) + "/") || norm(b).startsWith(norm(a) + "/")
}

function taskView(task) {
  if (!task) return null
  const copy = { ...task, execution: { ...task.execution } }
  if (copy.diff) { const { preview, ...meta } = copy.diff; copy.diff = meta }
  return copy
}

async function main() {
  const env = provisionEnvironment()
  const db = await openSqlite(DB_PATH)
  initSchema(db)
  const state = createState(env)
  const { upsertEntity, appendEvent, upsertNode, upsertPeerRequest } = makeDbHelpers(db, state)
  let taskCounter = 0
  let reqCounter = 0

  for (const edge of Object.values(env.edges)) upsertNode(edge)

  const handle = async (req, res, pathname, method, auth) => {
    // ---------- public UI status & SSE ----------
    if (method === "GET" && pathname === "/collab-e2e-status") {
      res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" })
      return res.end(renderStatusHtml(state))
    }
    if (method === "GET" && pathname === "/api/collab/events") {
      res.writeHead(200, { "Content-Type": "text/event-stream; charset=utf-8", "Cache-Control": "no-cache", Connection: "keep-alive" })
      res.write(": collab-connected\n\n")
      state.sseClients.add(res)
      req.on("close", () => state.sseClients.delete(res))
      return
    }
    if (method === "GET" && (pathname === "/health" || pathname === "/api/collab/health")) {
      return sendJson(res, 200, { ok: true, status: "UP", tenantId: TENANT_ID })
    }
    // minimal Studio bootstrap stubs so compiled desktop dist can load in Chromium
    if (method === "GET" && pathname === "/api/initialize") return sendJson(res, 200, { workspace: "/collab-workspace", workspaceName: "collab-e2e", configured: true, config: { provider: "openai", model: "collab-mock" }, session: { sessionId: "sess-collab-1", workspace: "/collab-workspace", workspaceName: "collab-e2e", mode: "chat", model: "collab-mock", provider: "openai", busy: false }, interruptedTurn: null })
    if (method === "GET" && pathname === "/api/sessions") return sendJson(res, 200, { sessions: [] })
    if (method === "GET" && pathname === "/api/workspaces") return sendJson(res, 200, { workspaces: [{ workspace: "/collab-workspace", workspaceName: "collab-e2e" }] })
    if (method === "GET" && pathname === "/api/session/trajectory") return sendJson(res, 200, { entries: [], stats: { inputTokens: 0, outputTokens: 0 } })
    if (method === "GET" && pathname === "/api/settings") return sendJson(res, 200, { values: { general: { autoOpenRightbar: false } } })
    if (method === "GET" && pathname === "/api/harness/overview") return sendJson(res, 200, { tasks: [], decisions: [], facts: [], runtimes: [], fleetNodes: [], remoteNodes: [], agentBlueprints: [], squadRuns: [], presets: [], verticalCatalog: [], stats: { awaitingRuling: 0 } })
    if (method === "GET" && pathname === "/api/auth/methods") return sendJson(res, 200, { multiTenant: false, methods: [{ providerId: "auth-local", type: "LOCAL" }] })

    if (pathname.startsWith("/api/collab/")) {
      if (!auth) return sendJson(res, 401, { errorCode: "UNAUTHENTICATED", message: "Missing or invalid bearer token" })
      if (!assertMemberActive(state, auth.personId)) return sendJson(res, 403, { errorCode: "MEMBER_REVOKED", message: "Member revoked" })
      const edge = state.edges[auth.edgeId]
      const body = method === "GET" ? {} : await readJsonBody(req)

      // ---------- tasks ----------
      if (method === "POST" && pathname === "/api/collab/tasks") {
        taskCounter += 1
        const taskId = `task-collab-${String(taskCounter).padStart(3, "0")}`
        const task = {
          taskId, title: body.title || `Task ${taskCounter}`, goal: body.goal || "",
          scopeKey: body.scopeKey || "repo/ai4j-sdk", surfacePaths: body.surfacePaths || [],
          ownerPersonId: auth.personId, status: "OPEN", createdAtEpochMs: Date.now(),
          execution: { executionId: `exec-${taskId}`, state: "PENDING", leaseOwner: null, cancelRequested: false, steers: [] },
        }
        state.tasks.set(taskId, task)
        upsertEntity("TASK", taskId, task.status, taskView(task), { scopeKey: task.scopeKey, taskId })
        appendEvent({ entityType: "TASK", entityId: taskId, eventType: "task.created", actor: auth.personId, payload: { title: task.title } })
        return sendJson(res, 201, { task: taskView(task) })
      }
      if (method === "POST" && pathname === "/api/collab/dispatch/auto") {
        const candidateSurface = body.surface || body.surfacePath || ""
        const activeTasks = [...state.tasks.values()].filter((t) => t.status !== "DONE" && t.taskId !== body.taskId)
        const conflict = activeTasks.find((t) => (t.surfacePaths || []).some((p) => hasHighConfidenceOverlap(p, candidateSurface)))
        if (conflict) {
          appendEvent({ entityType: "DISPATCH", entityId: `dispatch-${Date.now()}`, eventType: "dispatch.surface_overlap_blocked", actor: auth.personId, payload: { candidateSurface, conflictTaskId: conflict.taskId } })
          return sendJson(res, 409, { errorCode: "SURFACE_OVERLAP_BLOCKED", candidateSurface, conflictTaskId: conflict.taskId, conflictSurface: conflict.surfacePaths, autoDispatchBlocked: true })
        }
        return sendJson(res, 200, { autoDispatchAllowed: true, candidateSurface })
      }      const taskMatch = /^\/api\/collab\/tasks\/([^/]+)(?:\/([a-z-]+))?$/.exec(pathname)
      const peerMatch = /^\/api\/collab\/peer-requests\/([^/]+)\/(approve|reject)$/.exec(pathname)

      if (method === "POST" && pathname === "/api/collab/peer-requests") {
        reqCounter += 1
        const requestId = `peer-req-${String(reqCounter).padStart(3, "0")}`
        const pr = {
          requestId, fromPersonId: auth.personId, toPersonId: body.toPersonId || "person:teammate-b",
          kind: body.kind || "delegate", status: "OPEN", title: body.title || "Delegated task",
          goal: body.goal || "", surfacePaths: body.surfacePaths || [], projectId: body.projectId || "proj-collab",
          promotedTaskId: null, createdAtEpochMs: Date.now(),
        }
        state.peerRequests.set(requestId, pr)
        upsertPeerRequest(pr)
        upsertEntity("PEER_REQUEST", requestId, pr.status, pr, { taskId: null })
        appendEvent({ entityType: "PEER_REQUEST", entityId: requestId, eventType: "peer.request.created", actor: auth.personId, payload: { kind: pr.kind, toPersonId: pr.toPersonId } })
        return sendJson(res, 201, { peerRequest: pr })
      }
      if (method === "GET" && pathname === "/api/collab/needs-you") {
        const items = [...state.peerRequests.values()].filter((r) => r.toPersonId === auth.personId && r.status === "OPEN")
        return sendJson(res, 200, { personId: auth.personId, queue: "NEEDS_YOU", items })
      }
      if (peerMatch && method === "POST") {
        const pr = state.peerRequests.get(peerMatch[1])
        if (!pr) return sendJson(res, 404, { errorCode: "PEER_REQUEST_NOT_FOUND" })
        if (pr.toPersonId !== auth.personId) return sendJson(res, 403, { errorCode: "AUTH_PEER_REQUEST_DENIED" })
        if (pr.status !== "OPEN") return sendJson(res, 409, { errorCode: "PEER_REQUEST_ALREADY_SETTLED", status: pr.status })
        if (peerMatch[2] === "reject") {
          pr.status = "REJECTED"; pr.updatedAtEpochMs = Date.now()
          upsertPeerRequest(pr); upsertEntity("PEER_REQUEST", pr.requestId, pr.status, pr)
          appendEvent({ entityType: "PEER_REQUEST", entityId: pr.requestId, eventType: "peer.request.rejected", actor: auth.personId })
          return sendJson(res, 200, { peerRequest: pr })
        }
        // atomic promotion: create task owned by approving teammate
        taskCounter += 1
        const taskId = `task-collab-${String(taskCounter).padStart(3, "0")}`
        const task = {
          taskId, title: pr.title, goal: pr.goal, scopeKey: "repo/ai4j-sdk",
          surfacePaths: pr.surfacePaths, ownerPersonId: auth.personId, delegatedFrom: pr.fromPersonId,
          status: "OPEN", createdAtEpochMs: Date.now(),
          execution: { executionId: `exec-${taskId}`, state: "PENDING", leaseOwner: null, cancelRequested: false, steers: [] },
        }
        state.tasks.set(taskId, task)
        pr.status = "PROMOTED"; pr.promotedTaskId = taskId; pr.updatedAtEpochMs = Date.now()
        upsertPeerRequest(pr); upsertEntity("PEER_REQUEST", pr.requestId, pr.status, pr, { taskId })
        upsertEntity("TASK", taskId, task.status, taskView(task), { scopeKey: task.scopeKey, taskId })
        appendEvent({ entityType: "PEER_REQUEST", entityId: pr.requestId, eventType: "peer.request.promoted", actor: auth.personId, payload: { promotedTaskId: taskId } })
        return sendJson(res, 200, { peerRequest: pr, task: taskView(task) })
      }
      if (taskMatch) return await handleTaskRoute({ req, res, method, taskId: taskMatch[1], action: taskMatch[2] || "", body, auth, edge, state, helpers: { upsertEntity, appendEvent, upsertNode }, git, gitStatus, writeFile, sendJson, createWorktreeForTask, ensureLeaseAllowed, computeDiffSummary, pushBranchAndOpenPr, applyReworkOrCircuitBreaker, gcWorktrees })
      if (method === "GET" && pathname === "/api/collab/tasks") {
        return sendJson(res, 200, { tasks: [...state.tasks.values()].map(taskView) })
      }
      if (method === "GET" && pathname === "/api/collab/edges") {
        return sendJson(res, 200, { edges: [...Object.values(state.edges)] })
      }
      const edgeMatch = /^\/api\/collab\/edges\/([^/]+)\/([a-z-]+)$/.exec(pathname)
      if (edgeMatch) {
        const targetEdge = state.edges[edgeMatch[1]]
        if (!targetEdge) return sendJson(res, 404, { errorCode: "EDGE_NOT_FOUND" })
        if (edgeMatch[2] === "clock-offset" && method === "POST") {
          targetEdge.clockOffsetMs = Number(body.offsetMs || 0)
          return sendJson(res, 200, { edgeId: targetEdge.edgeId, clockOffsetMs: targetEdge.clockOffsetMs })
        }
        if (edgeMatch[2] === "heartbeat" && method === "POST") {
          if (!assertMemberActive(state, targetEdge.personId)) {
            targetEdge.status = "REVOKED"; targetEdge.residentCeoStatus = "STOPPED"; upsertNode(targetEdge)
            return sendJson(res, 403, { errorCode: "MEMBER_REVOKED", edgeId: targetEdge.edgeId, status: targetEdge.status, residentCeoStatus: targetEdge.residentCeoStatus })
          }
          if (targetEdge.fencedEpoch && targetEdge.stewardshipEpoch < targetEdge.fencedEpoch) {
            return sendJson(res, 409, { errorCode: "EPOCH_FENCED", edgeId: targetEdge.edgeId, localEpoch: targetEdge.stewardshipEpoch, requiredEpoch: targetEdge.fencedEpoch })
          }
          const elapsedMs = Date.now() - targetEdge.lastHeartbeatAt + targetEdge.clockOffsetMs
          const offline = elapsedMs >= OFF_LINE_THRESHOLD_MS
          if (!offline) targetEdge.lastHeartbeatAt = Date.now()
          upsertNode(targetEdge)
          return sendJson(res, 200, { edgeId: targetEdge.edgeId, elapsedMs, offline, thresholdMs: OFF_LINE_THRESHOLD_MS, status: targetEdge.status })
        }
      }
      const memberMatch = /^\/api\/collab\/members\/([^/]+)\/revoke$/.exec(pathname)
      if (memberMatch && method === "POST") {
        if (auth.role !== "OWNER") return sendJson(res, 403, { errorCode: "AUTH_OWNER_ONLY" })
        const personId = decodeURIComponent(memberMatch[1])
        const member = state.members.get(personId)
        if (!member) return sendJson(res, 404, { errorCode: "MEMBER_NOT_FOUND" })
        member.revoked = true
        state.revokedPersons.add(personId)
        const affected = []
        for (const e of Object.values(state.edges)) {
          if (e.personId !== personId) continue
          e.status = "REVOKED"; e.residentCeoStatus = "STOPPED"; e.revokeReason = "MEMBER_REVOKED"
          if (fs.existsSync(e.cacheDir)) fs.rmSync(e.cacheDir, { recursive: true, force: true })
          e.cacheCleared = !fs.existsSync(e.cacheDir)
          writeFile(path.join(e.ceoDir, "state.json"), JSON.stringify({ personId, projectId: "proj-collab", status: "STOPPED", reason: "MEMBER_REVOKED" }))
          upsertNode(e)
          affected.push({ edgeId: e.edgeId, status: e.status, residentCeoStatus: e.residentCeoStatus, cacheCleared: e.cacheCleared })
        }
        upsertEntity("MEMBER", personId, "REVOKED", { personId, revoked: true, affected }, {})
        appendEvent({ entityType: "MEMBER", entityId: personId, eventType: "member.revoked", actor: auth.personId, payload: { affected } })
        return sendJson(res, 200, { personId, revoked: true, affectedEdges: affected, residentCeoStopped: affected.every((a) => a.residentCeoStatus === "STOPPED"), cacheCleared: affected.every((a) => a.cacheCleared) })
      }
      const diffMatch = /^\/api\/collab\/diff\/([^/]+)$/.exec(pathname)
      if (diffMatch && method === "GET") {
        const task = state.tasks.get(diffMatch[1])
        if (!task || !task.diff) return sendJson(res, 404, { errorCode: "DIFF_NOT_FOUND" })
        return sendJson(res, 200, { taskId: task.taskId, branch: task.diff.branch, base: task.diff.base, truncated: task.diff.truncated, totalLines: task.diff.totalLines, totalBytes: task.diff.totalBytes, previewLineCount: task.diff.previewLineCount, shortStat: task.diff.shortStat, preview: task.diff.preview })
      }
      const recoveryMatch = /^\/api\/collab\/tasks\/([^/]+)\/recovery$/.exec(pathname)
      if (recoveryMatch && method === "GET") {
        const task = state.tasks.get(recoveryMatch[1])
        if (!task || !task.recovery) return sendJson(res, 404, { errorCode: "RECOVERY_NOT_FOUND" })
        return sendJson(res, 200, task.recovery)
      }
      return sendJson(res, 404, { errorCode: "NOT_FOUND", path: pathname })
    }

    if (method === "GET") return serveStatic(res, pathname)
    return sendJson(res, 404, { errorCode: "NOT_FOUND" })
  }
  const server = http.createServer(async (req, res) => {
    const urlObj = new URL(req.url || "/", `http://${req.headers.host || "127.0.0.1"}`)
    const pathname = urlObj.pathname
    const method = (req.method || "GET").toUpperCase()
    try {
      const auth = authenticate(req.headers.authorization || "")
      await handle(req, res, pathname, method, auth)
    } catch (err) {
      if (!res.headersSent) sendJson(res, 500, { errorCode: "INTERNAL_ERROR", message: err instanceof Error ? err.message : String(err) })
    }
  })
  server.listen(PORT, HOST, () => {
    const addr = server.address()
    const boundPort = typeof addr === "object" && addr ? addr.port : PORT
    const normalizedDbPath = path.resolve(DB_PATH).replace(/\\/g, "/")
    process.stdout.write(JSON.stringify({ ready: true, url: `http://${HOST}:${boundPort}`, port: boundPort, dbPath: normalizedDbPath, dbUrl: `sqlite:${normalizedDbPath}`, bareRepoPath: env.originDir, edgeADir: env.edgeADir, edgeBDir: env.edgeBDir, tenantId: TENANT_ID }) + "\n")
  })
  const shutdown = () => { try { db.close() } catch {} process.exit(0) }
  process.on("SIGINT", shutdown)
  process.on("SIGTERM", shutdown)
}

main().catch((err) => { console.error(err); process.exit(1) })

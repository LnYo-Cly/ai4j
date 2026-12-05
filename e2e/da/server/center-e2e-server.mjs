#!/usr/bin/env node
/**
 * Lightweight SQLite-backed AI4J Harness Center + Studio Web Static Host for `da` E2E.
 *
 * - Serves the compiled `ai4j-desktop/dist` production bundle on an ephemeral `127.0.0.1:0` port
 * - Implements the real Harness Center HTTP + tenant-isolated SSE + EasyTier Mesh contract
 * - Persists Works, Tasks, Executions, Submissions, Reviews, Consents, Escalations, Steers,
 *   Events, and Fleet Nodes into a real SQLite file using the exact `HarnessSqlDialect` schema
 *   (`ai4j_harness_entities`, `ai4j_harness_events`, `ai4j_harness_nodes`) for `da db.query`
 * - Zero external npm dependencies (uses built-in `bun:sqlite` under Bun or `node:sqlite` under Node 22.5+)
 */

import crypto from "node:crypto"
import fs from "node:fs"
import http from "node:http"
import path from "node:path"
import { fileURLToPath } from "node:url"

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const REPO_ROOT = path.resolve(__dirname, "../../..")

const DIST_DIR = process.env.AI4J_DA_DIST_DIR || path.join(REPO_ROOT, "ai4j-desktop", "dist")
const DB_PATH = process.env.AI4J_DA_DB_PATH
const HOST = process.env.AI4J_DA_HOST || "127.0.0.1"
const PORT = Number(process.env.AI4J_DA_PORT || "0")
const TENANT_ID = process.env.AI4J_DA_TENANT_ID || "tenant-e2e"
const HARNESS_ID = process.env.AI4J_DA_HARNESS_ID || "harness-e2e"
const LOGIN_USER = process.env.AI4J_DA_LOGIN_USER || "e2e-operator"
const LOGIN_PASSWORD = process.env.AI4J_DA_LOGIN_PASSWORD || ""
const SEED_TASK_COUNT = Math.max(103, Number(process.env.AI4J_DA_TASK_COUNT || "103"))

if (!DB_PATH) {
  console.error("AI4J_DA_DB_PATH is required")
  process.exit(2)
}

const MIME_TYPES = {
  ".html": "text/html; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".mjs": "application/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".webp": "image/webp",
  ".ico": "image/x-icon",
  ".woff": "font/woff",
  ".woff2": "font/woff2",
  ".ttf": "font/ttf",
}

async function openSqlite(dbPath) {
  fs.mkdirSync(path.dirname(dbPath), { recursive: true })
  if (typeof Bun !== "undefined") {
    const bunSpec = "bun:" + "sqlite"
    const mod = await import(bunSpec)
    return new mod.Database(dbPath)
  }
  const nodeSpec = "node:" + "sqlite"
  const mod = await import(nodeSpec)
  return new mod.DatabaseSync(dbPath)
}

function sha256Hex(value) {
  return crypto.createHash("sha256").update(String(value)).digest("hex")
}

function initSchemaAndSeed(db) {
  // DELETE journal mode guarantees external read-only SQLite connections (`da db.query`)
  // immediately observe every committed transaction without WAL file locking on Windows/Linux.
  db.exec(`
    PRAGMA journal_mode = DELETE;
    PRAGMA synchronous = NORMAL;

    CREATE TABLE IF NOT EXISTS ai4j_harness_entities (
      tenant_id VARCHAR(128) NOT NULL,
      harness_id VARCHAR(255) NOT NULL,
      entity_type VARCHAR(128) NOT NULL,
      entity_id VARCHAR(255) NOT NULL,
      entity_version BIGINT NOT NULL,
      scope_key VARCHAR(255),
      task_id VARCHAR(255),
      execution_id VARCHAR(255),
      ref_id VARCHAR(255),
      status VARCHAR(128),
      updated_at BIGINT NOT NULL,
      payload_json TEXT NOT NULL,
      PRIMARY KEY (tenant_id, harness_id, entity_type, entity_id)
    );

    CREATE TABLE IF NOT EXISTS ai4j_harness_events (
      tenant_id VARCHAR(128) NOT NULL,
      harness_id VARCHAR(255) NOT NULL,
      seq BIGINT NOT NULL,
      event_id VARCHAR(255) NOT NULL,
      entity_type VARCHAR(128) NOT NULL,
      entity_id VARCHAR(255) NOT NULL,
      event_type VARCHAR(255) NOT NULL,
      expected_version BIGINT,
      entity_version BIGINT NOT NULL,
      writer_epoch BIGINT NOT NULL,
      actor VARCHAR(255),
      idempotency_key VARCHAR(255),
      timestamp_epoch_ms BIGINT NOT NULL,
      payload_json TEXT NOT NULL,
      PRIMARY KEY (tenant_id, harness_id, seq)
    );

    CREATE TABLE IF NOT EXISTS ai4j_harness_nodes (
      tenant_id VARCHAR(128) NOT NULL,
      harness_id VARCHAR(255) NOT NULL,
      node_id VARCHAR(255) NOT NULL,
      topology VARCHAR(64),
      display_name VARCHAR(255),
      status VARCHAR(64) NOT NULL,
      credential_token_hash VARCHAR(255),
      invite_code_hash VARCHAR(255),
      invite_expires_at BIGINT,
      protocol_version VARCHAR(64),
      writer_epoch_at_join BIGINT NOT NULL DEFAULT 0,
      last_sync_seq BIGINT NOT NULL DEFAULT 0,
      max_concurrent_executions INTEGER NOT NULL DEFAULT 4,
      active_executions INTEGER NOT NULL DEFAULT 0,
      tags_json TEXT,
      allowed_agents_json TEXT,
      allowed_scopes_json TEXT,
      joined_at BIGINT NOT NULL DEFAULT 0,
      last_heartbeat_at BIGINT NOT NULL DEFAULT 0,
      unregistered_at BIGINT NOT NULL DEFAULT 0,
      unregister_reason VARCHAR(512),
      node_version BIGINT NOT NULL DEFAULT 1,
      updated_at BIGINT NOT NULL DEFAULT 0,
      payload_json TEXT NOT NULL,
      PRIMARY KEY (tenant_id, harness_id, node_id)
    );
  `)

  const existingCount = db
    .prepare("SELECT COUNT(*) AS cnt FROM ai4j_harness_entities WHERE tenant_id = ? AND harness_id = ?")
    .get(TENANT_ID, HARNESS_ID)
  if (existingCount && Number(existingCount.cnt) > 0) {
    return
  }

  const now = Date.now()
  const insertEntity = db.prepare(`
    INSERT INTO ai4j_harness_entities (
      tenant_id, harness_id, entity_type, entity_id, entity_version,
      scope_key, task_id, execution_id, ref_id, status, updated_at, payload_json
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
  `)

  const upsertWork = (work) => {
    insertEntity.run(
      TENANT_ID,
      HARNESS_ID,
      "WORK",
      work.workId,
      work.version || 1,
      work.scopeKey || null,
      null,
      null,
      null,
      work.status,
      now,
      JSON.stringify(work),
    )
  }

  const upsertTask = (task) => {
    insertEntity.run(
      TENANT_ID,
      HARNESS_ID,
      "TASK",
      task.taskId,
      task.version || 1,
      task.scopeKey || null,
      task.taskId,
      task.lastExecutionId || null,
      task.workId || null,
      task.status,
      now,
      JSON.stringify(task),
    )
  }

  db.exec("BEGIN")
  try {
    upsertWork({
      workId: "work-e2e-alpha",
      scopeKey: "repo/ai4j-sdk",
      title: "Release V1.5 Control Plane",
      goal: "Verify Center auth, cursor pagination, SSE streaming, and governance persistence",
      status: "ACTIVE",
      createdAtEpochMs: now,
      updatedAtEpochMs: now,
      version: 1,
    })
    upsertWork({
      workId: "work-e2e-beta",
      scopeKey: "repo/ai4j-sdk",
      title: "Edge Fleet Rollout",
      goal: "Onboard and supervise distributed edge workers",
      status: "ACTIVE",
      createdAtEpochMs: now,
      updatedAtEpochMs: now,
      version: 1,
    })

    upsertTask({
      taskId: "task-e2e-001",
      workId: "work-e2e-alpha",
      scopeKey: "repo/ai4j-sdk",
      title: "Verify Center Auth & Ledger Cut",
      goal: "Approve submission and transition task to DONE",
      status: "IN_REVIEW",
      submissionId: "sub-e2e-001",
      priority: 10,
      createdAtEpochMs: now,
      updatedAtEpochMs: now,
      version: 1,
    })

    upsertTask({
      taskId: "task-e2e-002",
      workId: "work-e2e-alpha",
      scopeKey: "repo/ai4j-sdk",
      title: "Rollout Canary Policy to Edge",
      goal: "Resolve operator escalation and steer live execution",
      status: "BLOCKED",
      blockedReason: "Awaiting operator canary ruling",
      lastExecutionId: "exec-e2e-002",
      priority: 9,
      createdAtEpochMs: now,
      updatedAtEpochMs: now,
      version: 1,
    })

    for (let i = 3; i <= SEED_TASK_COUNT; i++) {
      const id = `task-e2e-${String(i).padStart(3, "0")}`
      const workId = i <= 52 ? "work-e2e-alpha" : "work-e2e-beta"
      upsertTask({
        taskId: id,
        workId,
        scopeKey: "repo/ai4j-sdk",
        title: `Ledger Work Item ${String(i).padStart(3, "0")}`,
        goal: "Cursor pagination verification item",
        status: "ACTIVE",
        priority: 1,
        createdAtEpochMs: now,
        updatedAtEpochMs: now,
        version: 1,
      })
    }

    const exec002 = {
      executionId: "exec-e2e-002",
      taskId: "task-e2e-002",
      scopeKey: "repo/ai4j-sdk",
      status: "RUNNING",
      attempt: 1,
      workerId: "edge-gpu-01",
      leaseId: "lease-e2e-002",
      fencingToken: 3,
      assignedNodeId: "edge-gpu-01",
      createdAtEpochMs: now,
      startedAtEpochMs: now,
      updatedAtEpochMs: now,
      version: 1,
    }
    insertEntity.run(
      TENANT_ID,
      HARNESS_ID,
      "EXECUTION",
      exec002.executionId,
      1,
      exec002.scopeKey,
      exec002.taskId,
      exec002.executionId,
      null,
      exec002.status,
      now,
      JSON.stringify(exec002),
    )

    const sub001 = {
      submissionId: "sub-e2e-001",
      taskId: "task-e2e-001",
      scopeKey: "repo/ai4j-sdk",
      title: "Approve V1.5 Release Cut",
      reason: "All CI gates green; awaiting final review and content-pinned consent.",
      status: "PENDING_REVIEW",
      submissionDigest: "sha256:e2e-sub-001",
      createdAtEpochMs: now,
      updatedAtEpochMs: now,
      version: 1,
    }
    insertEntity.run(
      TENANT_ID,
      HARNESS_ID,
      "SUBMISSION",
      sub001.submissionId,
      1,
      sub001.scopeKey,
      sub001.taskId,
      null,
      null,
      sub001.status,
      now,
      JSON.stringify(sub001),
    )

    const esc001 = {
      escalationId: "esc-e2e-001",
      taskId: "task-e2e-002",
      executionId: "exec-e2e-002",
      scopeKey: "repo/ai4j-sdk",
      question: "Approve canary rollout to edge-gpu-01?",
      reason: "Canary gate requires explicit supervisor confirmation.",
      options: ["Approve Canary", "Hold Rollout"],
      recommend: "Approve Canary",
      status: "OPEN",
      createdAtEpochMs: now,
      updatedAtEpochMs: now,
      version: 1,
    }
    insertEntity.run(
      TENANT_ID,
      HARNESS_ID,
      "ESCALATION",
      esc001.escalationId,
      1,
      esc001.scopeKey,
      esc001.taskId,
      esc001.executionId,
      null,
      esc001.status,
      now,
      JSON.stringify(esc001),
    )

    const insertNode = db.prepare(`
      INSERT INTO ai4j_harness_nodes (
        tenant_id, harness_id, node_id, topology, display_name, status,
        credential_token_hash, invite_code_hash, invite_expires_at, protocol_version,
        writer_epoch_at_join, last_sync_seq, max_concurrent_executions, active_executions,
        tags_json, allowed_agents_json, allowed_scopes_json,
        joined_at, last_heartbeat_at, unregistered_at, unregister_reason,
        node_version, updated_at, payload_json
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    `)

    const nodes = [
      {
        nodeId: "edge-gpu-01",
        topology: "EDGE_WORKER",
        displayName: "edge-gpu-01",
        status: "ACTIVE",
        protocolVersion: "1",
        approvedBy: "owner-e2e",
        approvedAtEpochMs: now,
        writerEpochAtJoin: 2,
        lastSyncSeq: 1,
        maxConcurrentExecutions: 4,
        activeExecutions: 1,
        joinedAtEpochMs: now,
        lastHeartbeatEpochMs: now,
        version: 1,
        tags: ["gpu", "linux"],
        allowedAgents: ["neon-worker"],
        allowedScopeKeys: ["repo/ai4j-sdk"],
      },
      {
        nodeId: "edge-canary-02",
        topology: "EDGE_WORKER",
        displayName: "edge-canary-02",
        status: "PENDING_APPROVAL",
        protocolVersion: "1",
        writerEpochAtJoin: 2,
        lastSyncSeq: 1,
        maxConcurrentExecutions: 2,
        activeExecutions: 0,
        joinedAtEpochMs: now,
        lastHeartbeatEpochMs: now,
        version: 1,
        tags: ["canary"],
        allowedAgents: ["neon-worker"],
        allowedScopeKeys: ["repo/ai4j-sdk"],
      },
    ]

    for (const node of nodes) {
      insertNode.run(
        TENANT_ID,
        HARNESS_ID,
        node.nodeId,
        node.topology,
        node.displayName,
        node.status,
        sha256Hex(`cred:${node.nodeId}`),
        null,
        null,
        node.protocolVersion,
        node.writerEpochAtJoin,
        node.lastSyncSeq,
        node.maxConcurrentExecutions,
        node.activeExecutions,
        JSON.stringify(node.tags),
        JSON.stringify(node.allowedAgents),
        JSON.stringify(node.allowedScopeKeys),
        node.joinedAtEpochMs,
        node.lastHeartbeatEpochMs,
        0,
        null,
        node.version,
        now,
        JSON.stringify(node),
      )
    }

    db.prepare(`
      INSERT INTO ai4j_harness_events (
        tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type,
        expected_version, entity_version, writer_epoch, actor, idempotency_key,
        timestamp_epoch_ms, payload_json
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    `).run(
      TENANT_ID,
      HARNESS_ID,
      1,
      "evt-seed-1",
      "WORK",
      "work-e2e-alpha",
      "work.created",
      0,
      1,
      1,
      "owner-e2e",
      "seed-work-e2e-alpha",
      now,
      JSON.stringify({ workId: "work-e2e-alpha", status: "ACTIVE", title: "Release V1.5 Control Plane" }),
    )

    db.exec("COMMIT")
  } catch (err) {
    db.exec("ROLLBACK")
    throw err
  }
}

function sendJson(res, status, data) {
  const body = JSON.stringify(data)
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
    "Content-Length": Buffer.byteLength(body),
  })
  res.end(body)
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = []
    req.on("data", (chunk) => chunks.push(chunk))
    req.on("end", () => {
      const raw = Buffer.concat(chunks).toString("utf8").trim()
      if (!raw) {
        resolve({})
        return
      }
      try {
        resolve(JSON.parse(raw))
      } catch (err) {
        reject(err)
      }
    })
    req.on("error", reject)
  })
}

function serveStatic(res, reqPath) {
  const cleanRel = reqPath === "/" ? "index.html" : reqPath.replace(/^\/+/, "")
  const resolvedDist = path.resolve(DIST_DIR)
  const safePath = path.resolve(resolvedDist, cleanRel)
  const relPath = path.relative(resolvedDist, safePath)
  if (relPath.startsWith("..") || path.isAbsolute(relPath)) {
    res.writeHead(403)
    res.end("Forbidden")
    return
  }
  let target = safePath
  if (!fs.existsSync(target) || fs.statSync(target).isDirectory()) {
    target = path.join(DIST_DIR, "index.html")
  }
  if (!fs.existsSync(target)) {
    res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" })
    res.end(`Missing built frontend asset: ${target}`)
    return
  }
  const ext = path.extname(target).toLowerCase()
  const mime = MIME_TYPES[ext] || "application/octet-stream"
  const buf = fs.readFileSync(target)
  res.writeHead(200, {
    "Content-Type": mime,
    "Content-Length": buf.length,
  })
  res.end(buf)
}

async function main() {
  const db = await openSqlite(DB_PATH)
  initSchemaAndSeed(db)

  const sessions = new Map()
  const sseSubscribers = new Set()

  let meshState = {
    ok: true,
    state: "STOPPED",
    installed: true,
    enabled: false,
    healthy: false,
    coreBinaryPath: "/usr/local/bin/easytier-core",
    cliBinaryPath: "/usr/local/bin/easytier-cli",
    version: "easytier-core 2.2.4",
    networkName: "ai4j-mesh",
    networkSecretEnvRef: "AI4J_EASYTIER_SECRET",
    secretConfigured: true,
    virtualIpv4: null,
    hostname: "studio-e2e",
    pid: null,
    startedAtEpochMs: null,
    lastCheckedAtEpochMs: Date.now(),
    restartCount: 0,
    configuredPeers: ["tcp://mesh.ai4j.internal:11010"],
    peers: [],
    message: "EasyTier mesh standby (E2E harness)",
    config: {
      networkName: "ai4j-mesh",
      networkSecretEnvRef: "AI4J_EASYTIER_SECRET",
      secretConfigured: true,
      peers: ["tcp://mesh.ai4j.internal:11010"],
      virtualIpv4: null,
      hostname: "studio-e2e",
    },
  }

  function nextEventSeq() {
    const row = db
      .prepare("SELECT COALESCE(MAX(seq), 0) AS max_seq FROM ai4j_harness_events WHERE tenant_id = ? AND harness_id = ?")
      .get(TENANT_ID, HARNESS_ID)
    return Number(row?.max_seq || 0) + 1
  }

  function appendEvent({ entityType, entityId, eventType, entityVersion = 1, actor = "owner-e2e", idempotencyKey = null, payload = {} }) {
    const seq = nextEventSeq()
    const now = Date.now()
    const eventId = `evt_${seq}_${crypto.randomBytes(4).toString("hex")}`
    db.prepare(`
      INSERT INTO ai4j_harness_events (
        tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type,
        expected_version, entity_version, writer_epoch, actor, idempotency_key,
        timestamp_epoch_ms, payload_json
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    `).run(
      TENANT_ID,
      HARNESS_ID,
      seq,
      eventId,
      entityType,
      entityId,
      eventType,
      Math.max(0, entityVersion - 1),
      entityVersion,
      2,
      actor,
      idempotencyKey,
      now,
      JSON.stringify(payload),
    )

    const frame = {
      tenantId: TENANT_ID,
      seq,
      eventId,
      entityType,
      entityId,
      eventType,
      entityVersion,
      writerEpoch: 2,
      actor,
      timestampEpochMs: now,
      payload,
    }
    const serialized = `id: ${seq}\nevent: ${eventType}\ndata: ${JSON.stringify(frame)}\n\n`
    for (const sub of sseSubscribers) {
      if (sub.tenantId !== TENANT_ID) continue
      try {
        sub.res.write(serialized)
      } catch {
        sseSubscribers.delete(sub)
      }
    }
    return frame
  }

  function upsertEntityRow({ entityType, entityId, entityVersion, scopeKey = "repo/ai4j-sdk", taskId = null, executionId = null, refId = null, status, payload }) {
    const now = Date.now()
    db.prepare(`
      INSERT INTO ai4j_harness_entities (
        tenant_id, harness_id, entity_type, entity_id, entity_version,
        scope_key, task_id, execution_id, ref_id, status, updated_at, payload_json
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT(tenant_id, harness_id, entity_type, entity_id)
      DO UPDATE SET
        entity_version = excluded.entity_version,
        scope_key = excluded.scope_key,
        task_id = excluded.task_id,
        execution_id = excluded.execution_id,
        ref_id = excluded.ref_id,
        status = excluded.status,
        updated_at = excluded.updated_at,
        payload_json = excluded.payload_json
    `).run(
      TENANT_ID,
      HARNESS_ID,
      entityType,
      entityId,
      entityVersion,
      scopeKey,
      taskId,
      executionId,
      refId,
      status,
      now,
      JSON.stringify(payload),
    )
  }

  function getEntityRow(entityType, entityId) {
    const row = db
      .prepare("SELECT * FROM ai4j_harness_entities WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?")
      .get(TENANT_ID, HARNESS_ID, entityType, entityId)
    if (!row) return null
    return { row, data: JSON.parse(row.payload_json) }
  }

  function queryCursorPage(entityType, urlObj) {
    const scope = (urlObj.searchParams.get("scope") || "").trim()
    const status = (urlObj.searchParams.get("status") || "").trim().toUpperCase()
    const cursor = (urlObj.searchParams.get("cursor") || "").trim()
    const rawLimit = Number(urlObj.searchParams.get("limit") || "100")
    const limit = Math.max(1, Math.min(200, Number.isFinite(rawLimit) ? rawLimit : 100))

    const where = ["tenant_id = ?", "harness_id = ?", "entity_type = ?"]
    const params = [TENANT_ID, HARNESS_ID, entityType]
    if (scope) {
      where.push("scope_key = ?")
      params.push(scope)
    }
    if (status) {
      where.push("status = ?")
      params.push(status)
    }

    const totalRow = db
      .prepare(`SELECT COUNT(*) AS cnt FROM ai4j_harness_entities WHERE ${where.join(" AND ")}`)
      .get(...params)

    const pageWhere = [...where]
    const pageParams = [...params]
    if (cursor) {
      pageWhere.push("entity_id > ?")
      pageParams.push(cursor)
    }
    pageParams.push(limit + 1)

    const rows = db
      .prepare(`SELECT entity_id, payload_json FROM ai4j_harness_entities WHERE ${pageWhere.join(" AND ")} ORDER BY entity_id ASC LIMIT ?`)
      .all(...pageParams)

    const hasMore = rows.length > limit
    const sliced = hasMore ? rows.slice(0, limit) : rows
    const nextCursor = hasMore && sliced.length > 0 ? sliced[sliced.length - 1].entity_id : null
    return {
      items: sliced.map((r) => JSON.parse(r.payload_json)),
      nextCursor,
      hasMore,
      totalCount: Number(totalRow?.cnt || 0),
    }
  }

  function buildAgenda(actorId, scope) {
    const where = ["tenant_id = ?", "harness_id = ?", "entity_type IN ('SUBMISSION', 'ESCALATION')"]
    const params = [TENANT_ID, HARNESS_ID]
    if (scope) {
      where.push("scope_key = ?")
      params.push(scope)
    }
    const rows = db
      .prepare(`SELECT entity_type, entity_id, status, payload_json FROM ai4j_harness_entities WHERE ${where.join(" AND ")} ORDER BY entity_id ASC`)
      .all(...params)

    const awaitingRuling = []
    const answeredPendingFollowUp = []
    for (const r of rows) {
      const data = JSON.parse(r.payload_json)
      if (r.entity_type === "SUBMISSION" && r.status === "PENDING_REVIEW") {
        awaitingRuling.push({
          itemId: `review:${data.submissionId}`,
          kind: "REVIEW_APPROVAL",
          scopeKey: data.scopeKey,
          taskId: data.taskId,
          submissionId: data.submissionId,
          title: data.title || `Review ${data.submissionId}`,
          reason: data.reason || null,
          status: data.status,
          createdAtEpochMs: data.createdAtEpochMs,
          updatedAtEpochMs: data.updatedAtEpochMs,
        })
      } else if (r.entity_type === "ESCALATION") {
        const item = {
          itemId: data.escalationId,
          kind: "ESCALATION",
          scopeKey: data.scopeKey,
          taskId: data.taskId,
          executionId: data.executionId,
          escalationId: data.escalationId,
          title: data.question,
          question: data.question,
          recommend: data.recommend,
          reason: data.reason,
          options: data.options || [],
          answer: data.answer || null,
          selectedOption: data.selectedOption || null,
          status: data.status,
          createdAtEpochMs: data.createdAtEpochMs,
          updatedAtEpochMs: data.updatedAtEpochMs,
        }
        if (r.status === "OPEN") {
          awaitingRuling.push(item)
        } else if (r.status === "ANSWERED") {
          answeredPendingFollowUp.push(item)
        }
      }
    }
    return {
      actorId: actorId || "owner-e2e",
      scopeKey: scope || null,
      generatedAtEpochMs: Date.now(),
      awaitingRuling,
      answeredPendingFollowUp,
    }
  }

  function extractBearer(req, urlObj) {
    const auth = req.headers.authorization || ""
    if (auth.toLowerCase().startsWith("bearer ")) {
      return auth.slice(7).trim()
    }
    const queryToken = urlObj?.searchParams.get("token")
    return queryToken ? queryToken.trim() : ""
  }

  function requireSession(req, res, urlObj) {
    const token = extractBearer(req, urlObj)
    const session = token ? sessions.get(token) : null
    if (!session) {
      sendJson(res, 401, {
        errorCode: "AUTH_UNAUTHENTICATED",
        message: "Missing or invalid bearer token",
      })
      return null
    }
    return { token, session }
  }

  function issueSession(providerId, tenantId, username) {
    const now = Date.now()
    const accessToken = `tok_e2e_${crypto.randomBytes(16).toString("hex")}`
    const principal = {
      principalId: providerId === "auth-local" ? "owner-e2e" : `user-${username || "operator"}`,
      tenantId: tenantId || TENANT_ID,
      displayName: providerId === "auth-local" ? "E2E Owner" : username || "E2E Operator",
      username: username || "owner-e2e",
      authProvider: providerId,
      roles: ["TENANT_ADMIN", "WORK_OWNER", "REVIEWER"],
      authenticatedAtEpochMs: now,
      expiresAtEpochMs: now + 3600_000,
    }
    const session = {
      principal,
      accessToken,
      tokenType: "Bearer",
      sessionId: `sess_${crypto.randomBytes(6).toString("hex")}`,
      issuedAtEpochMs: now,
      expiresAtEpochMs: now + 3600_000,
    }
    sessions.set(accessToken, session)
    return session
  }

  function authMethodsPayload() {
    return {
      methods: [
        {
          providerId: "auth-local",
          displayName: "Local Single Owner",
          authMode: "LOCAL_SINGLE_OWNER",
          loginSupported: true,
          logoutSupported: true,
          tokenRevocationSupported: true,
          directorySupported: true,
          multiTenantSupported: true,
          loginFields: [],
          metadata: {},
        },
        {
          providerId: "auth-password",
          displayName: "Password / Token",
          authMode: "PASSWORD_TOKEN",
          loginSupported: true,
          logoutSupported: true,
          tokenRevocationSupported: true,
          directorySupported: true,
          multiTenantSupported: true,
          loginFields: ["tenantId", "username", "password"],
          metadata: {},
        },
      ],
      multiTenant: true,
      minEdgeProtocolVersion: 1,
      currentEdgeProtocolVersion: 1,
    }
  }

  function normalizeCenterPath(pathname) {
    if (pathname.startsWith("/api/v1/harness/")) {
      return pathname.slice("/api/v1/harness".length)
    }
    if (pathname.startsWith("/api/harness/")) {
      return pathname.slice("/api/harness".length)
    }
    return null
  }

  const server = http.createServer(async (req, res) => {
    const urlObj = new URL(req.url || "/", `http://${req.headers.host || "127.0.0.1"}`)
    const pathname = urlObj.pathname
    const method = (req.method || "GET").toUpperCase()

    try {
      // ---- Health ----
      if (method === "GET" && (pathname === "/health" || pathname === "/api/health")) {
        return sendJson(res, 200, { ok: true, status: "UP", tenantId: TENANT_ID })
      }

      // ---- Studio Web Bootstrap Routes (for ai4j-desktop/dist initial hydration) ----
      if (method === "GET" && pathname === "/api/initialize") {
        return sendJson(res, 200, {
          workspace: "/e2e-workspace",
          workspaceName: "ai4j-sdk-e2e",
          configured: true,
          config: { provider: "openai", model: "e2e-mock", baseUrl: "" },
          session: {
            sessionId: "sess-e2e-1",
            workspace: "/e2e-workspace",
            workspaceName: "ai4j-sdk-e2e",
            mode: "chat",
            model: "e2e-mock",
            provider: "openai",
            busy: false,
          },
          interruptedTurn: null,
        })
      }
      if (method === "GET" && pathname === "/api/sessions") {
        return sendJson(res, 200, { sessions: [] })
      }
      if (method === "GET" && pathname === "/api/workspaces") {
        return sendJson(res, 200, {
          workspaces: [{ workspace: "/e2e-workspace", workspaceName: "ai4j-sdk-e2e" }],
        })
      }
      if (method === "GET" && pathname === "/api/session/trajectory") {
        return sendJson(res, 200, { entries: [], stats: { inputTokens: 0, outputTokens: 0 } })
      }
      if (method === "GET" && pathname === "/api/settings") {
        return sendJson(res, 200, { values: { general: { autoOpenRightbar: false } } })
      }
      if (method === "GET" && pathname === "/api/plugins") {
        return sendJson(res, 200, { plugins: [], pluginsDir: "" })
      }
      if (method === "GET" && pathname === "/api/plugins/registries") {
        return sendJson(res, 200, { sources: [], catalog: [] })
      }
      if (method === "GET" && pathname === "/api/mcp/gateway") {
        return sendJson(res, 200, { servers: [], tools: [] })
      }
      if (method === "GET" && pathname === "/api/skills") {
        return sendJson(res, 200, { skills: [] })
      }
      if (method === "GET" && pathname === "/api/session/checkpoints") {
        return sendJson(res, 200, { checkpoints: [], canRedo: false })
      }
      if (method === "GET" && pathname === "/api/harness/overview") {
        return sendJson(res, 200, {
          tasks: [],
          decisions: [],
          facts: [],
          runtimes: [],
          fleetNodes: [],
          remoteNodes: [],
          agentBlueprints: [],
          squadRuns: [],
          presets: [],
          verticalCatalog: [],
          stats: { awaitingRuling: 0 },
        })
      }
      if (method === "GET" && pathname === "/api/events") {
        res.writeHead(200, {
          "Content-Type": "text/event-stream; charset=utf-8",
          "Cache-Control": "no-cache",
          Connection: "keep-alive",
        })
        res.write(": daemon-e2e-connected\n\n")
        return
      }

      // ---- EasyTier Mesh Routes ----
      if (method === "GET" && (pathname === "/api/mesh/status" || pathname === "/mesh/status")) {
        return sendJson(res, 200, { ...meshState, lastCheckedAtEpochMs: Date.now() })
      }
      if (method === "POST" && (pathname === "/api/mesh/toggle" || pathname === "/mesh/toggle")) {
        const body = await readJsonBody(req)
        const targetEnabled = Boolean(body.enabled)
        const netName = (body.networkName || meshState.networkName || "ai4j-mesh").trim()
        const secretRef = (body.networkSecretEnvRef || meshState.networkSecretEnvRef || "AI4J_EASYTIER_SECRET").trim()
        const now = Date.now()
        if (targetEnabled) {
          meshState = {
            ...meshState,
            state: "CONNECTED",
            enabled: true,
            healthy: true,
            networkName: netName,
            networkSecretEnvRef: secretRef,
            virtualIpv4: body.virtualIpv4 || "10.144.144.10",
            pid: 42420,
            startedAtEpochMs: now,
            lastCheckedAtEpochMs: now,
            message: "EasyTier mesh connected (E2E harness)",
            peers: [
              {
                peerId: "peer-local",
                hostname: "studio-e2e",
                ipv4: body.virtualIpv4 || "10.144.144.10",
                local: true,
                tunnelProto: "udp",
              },
              {
                peerId: "peer-edge-01",
                hostname: "edge-gpu-01",
                ipv4: "10.144.144.11",
                cost: "p2p",
                latencyMs: 4.2,
                tunnelProto: "udp",
              },
            ],
          }
        } else {
          meshState = {
            ...meshState,
            state: "STOPPED",
            enabled: false,
            healthy: false,
            networkName: netName,
            networkSecretEnvRef: secretRef,
            virtualIpv4: null,
            pid: null,
            startedAtEpochMs: null,
            lastCheckedAtEpochMs: now,
            message: "EasyTier mesh stopped (E2E harness)",
            peers: [],
          }
        }
        return sendJson(res, 200, meshState)
      }

      // ---- Auth Discovery & Login (Root + Center BasePath) ----
      if (method === "GET" && (pathname === "/api/auth/methods" || pathname === "/api/harness/auth/methods" || pathname === "/api/v1/harness/auth/methods")) {
        return sendJson(res, 200, authMethodsPayload())
      }
      if (method === "POST" && (pathname === "/api/auth/login" || pathname === "/api/harness/auth/login" || pathname === "/api/v1/harness/auth/login")) {
        const body = await readJsonBody(req)
        const providerId = String(body.providerId || (body.type === "PASSWORD" ? "auth-password" : "auth-local")).trim()
        if (providerId === "auth-local") {
          return sendJson(res, 200, issueSession("auth-local", body.tenantId || TENANT_ID, "owner-e2e"))
        }
        if (providerId === "auth-password") {
          const user = String(body.username || "").trim()
          const pass = String(body.password || "")
          if (!LOGIN_PASSWORD || user !== LOGIN_USER || pass !== LOGIN_PASSWORD) {
            return sendJson(res, 401, {
              errorCode: "AUTH_UNAUTHENTICATED",
              message: "Invalid username or password",
            })
          }
          return sendJson(res, 200, issueSession("auth-password", body.tenantId || TENANT_ID, user))
        }
        return sendJson(res, 401, {
          errorCode: "AUTH_UNAUTHENTICATED",
          message: `Unknown IdentityProvider: ${providerId}`,
        })
      }

      // ---- Harness Center Control Plane Routes ----
      const subPath = normalizeCenterPath(pathname)
      if (subPath !== null) {
        // SSE Stream (strictly aligned with HarnessCenterController.streamEvents & HarnessCenterSseHub)
        if (method === "GET" && subPath === "/events/stream") {
          const auth = requireSession(req, res, urlObj)
          if (!auth) return
          const lastEventHeader = req.headers["last-event-id"]
          const afterSeqParam = urlObj.searchParams.get("afterSeq")
          const hasAfterSeq =
            (afterSeqParam !== null && afterSeqParam.trim() !== "") ||
            (typeof lastEventHeader === "string" && lastEventHeader.trim() !== "")
          const afterSeq = Math.max(
            0,
            Number(afterSeqParam || "0") || 0,
            Number(lastEventHeader || "0") || 0,
          )
          const rawLimit = Number(urlObj.searchParams.get("limit") || "100")
          const catchUpLimit = Math.max(1, Math.min(200, Number.isFinite(rawLimit) ? rawLimit : 100))

          res.writeHead(200, {
            "Content-Type": "text/event-stream; charset=utf-8",
            "Cache-Control": "no-cache",
            Connection: "keep-alive",
          })

          const backlog = hasAfterSeq
            ? db
                .prepare("SELECT * FROM ai4j_harness_events WHERE tenant_id = ? AND harness_id = ? AND seq > ? ORDER BY seq ASC LIMIT ?")
                .all(TENANT_ID, HARNESS_ID, afterSeq, catchUpLimit)
            : []

          if (backlog.length > 0) {
            for (const ev of backlog) {
              const frame = {
                tenantId: ev.tenant_id,
                seq: Number(ev.seq),
                eventId: ev.event_id,
                entityType: ev.entity_type,
                entityId: ev.entity_id,
                eventType: ev.event_type,
                entityVersion: Number(ev.entity_version),
                writerEpoch: Number(ev.writer_epoch),
                actor: ev.actor,
                timestampEpochMs: Number(ev.timestamp_epoch_ms),
                payload: JSON.parse(ev.payload_json),
              }
              res.write(`id: ${frame.seq}\nevent: ${frame.eventType}\ndata: ${JSON.stringify(frame)}\n\n`)
            }
          } else {
            const hello = {
              tenantId: auth.session.principal.tenantId,
              eventType: "connected",
              timestampEpochMs: Date.now(),
            }
            res.write(`event: connected\ndata: ${JSON.stringify(hello)}\n\n`)
          }

          const sub = { tenantId: auth.session.principal.tenantId, res }
          sseSubscribers.add(sub)
          req.on("close", () => sseSubscribers.delete(sub))
          return
        }

        const auth = requireSession(req, res, urlObj)
        if (!auth) return
        const principal = auth.session.principal
        const idemKey = String(req.headers["idempotency-key"] || "").trim() || null

        if (method === "GET" && subPath === "/auth/me") {
          return sendJson(res, 200, principal)
        }
        if (method === "POST" && subPath === "/auth/logout") {
          sessions.delete(auth.token)
          return sendJson(res, 200, {
            loggedOut: true,
            principalId: principal.principalId,
            tenantId: principal.tenantId,
          })
        }
        if (method === "GET" && subPath === "/auth/directory/departments") {
          return sendJson(res, 200, {
            tenantId: principal.tenantId,
            departments: [
              { departmentId: "dept-platform", tenantId: principal.tenantId, name: "Platform Engineering", path: "/Platform Engineering" },
            ],
          })
        }

        // Cursor-paginated Reads
        if (method === "GET" && subPath === "/works") {
          return sendJson(res, 200, queryCursorPage("WORK", urlObj))
        }
        if (method === "GET" && subPath === "/tasks") {
          return sendJson(res, 200, queryCursorPage("TASK", urlObj))
        }
        if (method === "GET" && subPath === "/executions") {
          return sendJson(res, 200, queryCursorPage("EXECUTION", urlObj))
        }
        if (method === "GET" && subPath === "/agenda") {
          return sendJson(
            res,
            200,
            buildAgenda(urlObj.searchParams.get("actorId") || principal.principalId, urlObj.searchParams.get("scope") || ""),
          )
        }

        // Fleet Nodes
        if (method === "GET" && (subPath === "/nodes" || subPath === "/fleet")) {
          const status = (urlObj.searchParams.get("status") || "").trim().toUpperCase()
          const rows = status
            ? db
                .prepare("SELECT payload_json FROM ai4j_harness_nodes WHERE tenant_id = ? AND harness_id = ? AND status = ? ORDER BY node_id ASC")
                .all(TENANT_ID, HARNESS_ID, status)
            : db
                .prepare("SELECT payload_json FROM ai4j_harness_nodes WHERE tenant_id = ? AND harness_id = ? ORDER BY node_id ASC")
                .all(TENANT_ID, HARNESS_ID)
          return sendJson(res, 200, rows.map((r) => JSON.parse(r.payload_json)))
        }

        if (method === "POST" && subPath === "/nodes/invites") {
          const body = await readJsonBody(req)
          const nodeId = String(body.preboundNodeId || `edge-${crypto.randomBytes(3).toString("hex")}`).trim()
          const inviteCode = `inv_${crypto.randomBytes(12).toString("hex")}`
          const now = Date.now()
          const expiresAtEpochMs = now + (Number(body.ttlMillis) || 1800_000)
          const node = {
            nodeId,
            topology: "EDGE_WORKER",
            displayName: nodeId,
            status: "INVITED",
            protocolVersion: "1",
            writerEpochAtJoin: 2,
            lastSyncSeq: nextEventSeq() - 1,
            maxConcurrentExecutions: 4,
            activeExecutions: 0,
            joinedAtEpochMs: now,
            lastHeartbeatEpochMs: now,
            version: 1,
            tags: ["invited"],
            allowedScopeKeys: ["repo/ai4j-sdk"],
          }
          db.prepare(`
            INSERT OR REPLACE INTO ai4j_harness_nodes (
              tenant_id, harness_id, node_id, topology, display_name, status,
              credential_token_hash, invite_code_hash, invite_expires_at, protocol_version,
              writer_epoch_at_join, last_sync_seq, max_concurrent_executions, active_executions,
              tags_json, allowed_agents_json, allowed_scopes_json,
              joined_at, last_heartbeat_at, unregistered_at, unregister_reason,
              node_version, updated_at, payload_json
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
          `).run(
            TENANT_ID,
            HARNESS_ID,
            node.nodeId,
            node.topology,
            node.displayName,
            node.status,
            null,
            sha256Hex(inviteCode),
            expiresAtEpochMs,
            node.protocolVersion,
            node.writerEpochAtJoin,
            node.lastSyncSeq,
            node.maxConcurrentExecutions,
            0,
            JSON.stringify(node.tags),
            "[]",
            JSON.stringify(node.allowedScopeKeys),
            now,
            now,
            0,
            null,
            1,
            now,
            JSON.stringify(node),
          )
          appendEvent({
            entityType: "FLEET_NODE",
            entityId: nodeId,
            eventType: "fleet.node_enrolled",
            entityVersion: 1,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: { nodeId, status: node.status },
          })
          return sendJson(res, 200, {
            nodeId,
            inviteCode,
            inviteCodeHash: sha256Hex(inviteCode),
            expiresAtEpochMs,
            issuedBy: principal.principalId,
            node,
          })
        }

        const nodeActionMatch = subPath.match(/^\/nodes\/([^/]+)\/(approve|drain|revoke)$/)
        if (method === "POST" && nodeActionMatch) {
          const nodeId = decodeURIComponent(nodeActionMatch[1])
          const action = nodeActionMatch[2]
          const body = await readJsonBody(req)
          const row = db
            .prepare("SELECT * FROM ai4j_harness_nodes WHERE tenant_id = ? AND harness_id = ? AND node_id = ?")
            .get(TENANT_ID, HARNESS_ID, nodeId)
          if (!row) {
            return sendJson(res, 404, { errorCode: "NODE_NOT_FOUND", message: `Node not found: ${nodeId}` })
          }
          const node = JSON.parse(row.payload_json)
          const now = Date.now()
          const nextVer = Number(row.node_version || 1) + 1
          let eventType = "fleet.node_approved"
          let credentialToken = null
          if (action === "approve") {
            node.status = "ACTIVE"
            node.approvedBy = principal.principalId
            node.approvedAtEpochMs = now
            credentialToken = `node_tok_${crypto.randomBytes(12).toString("hex")}`
            eventType = "fleet.node_approved"
          } else if (action === "drain") {
            node.status = "DRAINING"
            node.drainingAtEpochMs = now
            eventType = "fleet.node_draining"
          } else {
            node.status = "REVOKED"
            node.revokedAtEpochMs = now
            node.revokedBy = principal.principalId
            node.unregisterReason = body.reason || null
            eventType = "fleet.node_revoked"
          }
          node.version = nextVer
          db.prepare(`
            UPDATE ai4j_harness_nodes
            SET status = ?, credential_token_hash = COALESCE(?, credential_token_hash),
                unregister_reason = ?, node_version = ?, updated_at = ?, payload_json = ?
            WHERE tenant_id = ? AND harness_id = ? AND node_id = ?
          `).run(
            node.status,
            credentialToken ? sha256Hex(credentialToken) : null,
            body.reason || row.unregister_reason || null,
            nextVer,
            now,
            JSON.stringify(node),
            TENANT_ID,
            HARNESS_ID,
            nodeId,
          )
          appendEvent({
            entityType: "FLEET_NODE",
            entityId: nodeId,
            eventType,
            entityVersion: nextVer,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: { nodeId, status: node.status, approvedBy: node.approvedBy || null },
          })
          if (action === "approve") {
            return sendJson(res, 200, {
              node,
              credentialToken,
              credentialTokenHash: sha256Hex(credentialToken),
              approvedBy: principal.principalId,
              approvedAtEpochMs: now,
            })
          }
          return sendJson(res, 200, { node })
        }

        // Create Work
        if (method === "POST" && subPath === "/works") {
          const body = await readJsonBody(req)
          const workId = String(body.workId || `work-${crypto.randomBytes(4).toString("hex")}`).trim()
          const now = Date.now()
          const work = {
            workId,
            scopeKey: body.scopeKey || "repo/ai4j-sdk",
            title: body.title || workId,
            goal: body.goal || "",
            status: "ACTIVE",
            createdAtEpochMs: now,
            updatedAtEpochMs: now,
            version: 1,
          }
          upsertEntityRow({
            entityType: "WORK",
            entityId: workId,
            entityVersion: 1,
            scopeKey: work.scopeKey,
            status: work.status,
            payload: work,
          })
          appendEvent({
            entityType: "WORK",
            entityId: workId,
            eventType: "work.created",
            entityVersion: 1,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: work,
          })
          return sendJson(res, 200, { work })
        }

        // Create Task
        if (method === "POST" && subPath === "/tasks") {
          const body = await readJsonBody(req)
          const taskId = String(body.taskId || `task-${crypto.randomBytes(4).toString("hex")}`).trim()
          const now = Date.now()
          const task = {
            taskId,
            workId: body.workId || "work-e2e-alpha",
            scopeKey: body.scopeKey || "repo/ai4j-sdk",
            title: body.title || taskId,
            goal: body.goal || "",
            status: "ACTIVE",
            priority: Number(body.priority || 1),
            createdAtEpochMs: now,
            updatedAtEpochMs: now,
            version: 1,
          }
          upsertEntityRow({
            entityType: "TASK",
            entityId: taskId,
            entityVersion: 1,
            scopeKey: task.scopeKey,
            taskId,
            refId: task.workId,
            status: task.status,
            payload: task,
          })
          appendEvent({
            entityType: "TASK",
            entityId: taskId,
            eventType: "task.created",
            entityVersion: 1,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: task,
          })
          return sendJson(res, 200, { task })
        }

        // Transition Task
        const transitionMatch = subPath.match(/^\/tasks\/([^/]+)\/transition$/)
        if (method === "POST" && transitionMatch) {
          const taskId = decodeURIComponent(transitionMatch[1])
          const body = await readJsonBody(req)
          const found = getEntityRow("TASK", taskId)
          if (!found) {
            return sendJson(res, 404, { errorCode: "TASK_NOT_FOUND", message: `Task not found: ${taskId}` })
          }
          const targetStatus = String(body.targetStatus || body.status || "").trim().toUpperCase()
          const nextVer = Number(found.row.entity_version) + 1
          const updated = {
            ...found.data,
            status: targetStatus,
            blockedReason: targetStatus === "BLOCKED" ? body.reason || found.data.blockedReason || null : null,
            updatedAtEpochMs: Date.now(),
            version: nextVer,
          }
          upsertEntityRow({
            entityType: "TASK",
            entityId: taskId,
            entityVersion: nextVer,
            scopeKey: updated.scopeKey,
            taskId,
            executionId: updated.lastExecutionId || null,
            refId: updated.workId || null,
            status: updated.status,
            payload: updated,
          })
          appendEvent({
            entityType: "TASK",
            entityId: taskId,
            eventType: "task.transitioned",
            entityVersion: nextVer,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: { taskId, status: updated.status, workId: updated.workId, title: updated.title, blockedReason: updated.blockedReason || "" },
          })
          return sendJson(res, 200, { task: updated })
        }

        // Review Submission
        const reviewMatch = subPath.match(/^\/submissions\/([^/]+)\/reviews$/)
        if (method === "POST" && reviewMatch) {
          const submissionId = decodeURIComponent(reviewMatch[1])
          const body = await readJsonBody(req)
          const found = getEntityRow("SUBMISSION", submissionId)
          if (!found) {
            return sendJson(res, 404, { errorCode: "SUBMISSION_NOT_FOUND", message: `Submission not found: ${submissionId}` })
          }
          const verdict = String(body.verdict || "APPROVED").trim().toUpperCase()
          const reviewId = `rev_${submissionId}_${crypto.randomBytes(3).toString("hex")}`
          const now = Date.now()
          const review = {
            reviewId,
            submissionId,
            taskId: found.data.taskId,
            verdict,
            findingsSummary: body.findingsSummary || "",
            reviewerId: principal.principalId,
            createdAtEpochMs: now,
          }
          upsertEntityRow({
            entityType: "REVIEW",
            entityId: reviewId,
            entityVersion: 1,
            scopeKey: found.data.scopeKey,
            taskId: found.data.taskId,
            refId: submissionId,
            status: verdict,
            payload: review,
          })
          if (verdict !== "APPROVED") {
            const nextSubVer = Number(found.row.entity_version) + 1
            const nextSub = { ...found.data, status: verdict, updatedAtEpochMs: now, version: nextSubVer }
            upsertEntityRow({
              entityType: "SUBMISSION",
              entityId: submissionId,
              entityVersion: nextSubVer,
              scopeKey: nextSub.scopeKey,
              taskId: nextSub.taskId,
              status: verdict,
              payload: nextSub,
            })
          }
          appendEvent({
            entityType: "REVIEW",
            entityId: reviewId,
            eventType: "review.recorded",
            entityVersion: 1,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: review,
          })
          return sendJson(res, 200, { review })
        }

        // Grant Review Consent
        const consentMatch = subPath.match(/^\/submissions\/([^/]+)\/consents$/)
        if (method === "POST" && consentMatch) {
          const submissionId = decodeURIComponent(consentMatch[1])
          const body = await readJsonBody(req)
          const found = getEntityRow("SUBMISSION", submissionId)
          if (!found) {
            return sendJson(res, 404, { errorCode: "SUBMISSION_NOT_FOUND", message: `Submission not found: ${submissionId}` })
          }
          const consentId = `consent_${submissionId}`
          const approved = body.approved !== false
          const now = Date.now()
          const consent = {
            consentId,
            submissionId,
            taskId: found.data.taskId,
            submissionDigest: body.submissionDigest || found.data.submissionDigest,
            approved,
            actorId: principal.principalId,
            createdAtEpochMs: now,
          }
          upsertEntityRow({
            entityType: "CONSENT",
            entityId: consentId,
            entityVersion: 1,
            scopeKey: found.data.scopeKey,
            taskId: found.data.taskId,
            refId: submissionId,
            status: approved ? "APPROVED" : "REJECTED",
            payload: consent,
          })
          appendEvent({
            entityType: "CONSENT",
            entityId: consentId,
            eventType: "consent.recorded",
            entityVersion: 1,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: consent,
          })
          return sendJson(res, 200, { consent })
        }

        // Complete Task
        const completeMatch = subPath.match(/^\/tasks\/([^/]+)\/complete$/)
        if (method === "POST" && completeMatch) {
          const taskId = decodeURIComponent(completeMatch[1])
          const body = await readJsonBody(req)
          const foundTask = getEntityRow("TASK", taskId)
          if (!foundTask) {
            return sendJson(res, 404, { errorCode: "TASK_NOT_FOUND", message: `Task not found: ${taskId}` })
          }
          const submissionId = String(body.submissionId || foundTask.data.submissionId || "").trim()
          const now = Date.now()
          const nextTaskVer = Number(foundTask.row.entity_version) + 1
          const completedTask = {
            ...foundTask.data,
            status: "DONE",
            submissionId,
            blockedReason: null,
            updatedAtEpochMs: now,
            version: nextTaskVer,
          }
          upsertEntityRow({
            entityType: "TASK",
            entityId: taskId,
            entityVersion: nextTaskVer,
            scopeKey: completedTask.scopeKey,
            taskId,
            refId: completedTask.workId || null,
            status: "DONE",
            payload: completedTask,
          })
          if (submissionId) {
            const foundSub = getEntityRow("SUBMISSION", submissionId)
            if (foundSub) {
              const nextSubVer = Number(foundSub.row.entity_version) + 1
              const completedSub = { ...foundSub.data, status: "APPROVED", updatedAtEpochMs: now, version: nextSubVer }
              upsertEntityRow({
                entityType: "SUBMISSION",
                entityId: submissionId,
                entityVersion: nextSubVer,
                scopeKey: completedSub.scopeKey,
                taskId,
                status: "APPROVED",
                payload: completedSub,
              })
            }
          }
          appendEvent({
            entityType: "TASK",
            entityId: taskId,
            eventType: "task.completed",
            entityVersion: nextTaskVer,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: { taskId, status: "DONE", workId: completedTask.workId, title: completedTask.title, submissionId },
          })
          return sendJson(res, 200, { task: completedTask })
        }

        // Answer Escalation
        const escMatch = subPath.match(/^\/escalations\/([^/]+)\/answer$/)
        if (method === "POST" && escMatch) {
          const escalationId = decodeURIComponent(escMatch[1])
          const body = await readJsonBody(req)
          const found = getEntityRow("ESCALATION", escalationId)
          if (!found) {
            return sendJson(res, 404, { errorCode: "ESCALATION_NOT_FOUND", message: `Escalation not found: ${escalationId}` })
          }
          const now = Date.now()
          const nextVer = Number(found.row.entity_version) + 1
          const answered = {
            ...found.data,
            status: "ANSWERED",
            answer: String(body.answer || "").trim(),
            selectedOption: body.selectedOption || null,
            answeredBy: principal.principalId,
            updatedAtEpochMs: now,
            version: nextVer,
          }
          upsertEntityRow({
            entityType: "ESCALATION",
            entityId: escalationId,
            entityVersion: nextVer,
            scopeKey: answered.scopeKey,
            taskId: answered.taskId,
            executionId: answered.executionId || null,
            status: "ANSWERED",
            payload: answered,
          })
          if (answered.taskId) {
            const taskFound = getEntityRow("TASK", answered.taskId)
            if (taskFound && taskFound.row.status === "BLOCKED") {
              const nextTaskVer = Number(taskFound.row.entity_version) + 1
              const unblocked = {
                ...taskFound.data,
                status: "ACTIVE",
                blockedReason: null,
                updatedAtEpochMs: now,
                version: nextTaskVer,
              }
              upsertEntityRow({
                entityType: "TASK",
                entityId: answered.taskId,
                entityVersion: nextTaskVer,
                scopeKey: unblocked.scopeKey,
                taskId: answered.taskId,
                executionId: unblocked.lastExecutionId || null,
                refId: unblocked.workId || null,
                status: "ACTIVE",
                payload: unblocked,
              })
            }
          }
          appendEvent({
            entityType: "ESCALATION",
            entityId: escalationId,
            eventType: "escalation.answered",
            entityVersion: nextVer,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: answered,
          })
          return sendJson(res, 200, { escalation: answered })
        }

        // Steer Execution (strictly aligned with ExecutionCoordinationService.steer & SteerStatus.PENDING)
        const steerMatch = subPath.match(/^\/executions\/([^/]+)\/steer$/)
        if (method === "POST" && steerMatch) {
          const executionId = decodeURIComponent(steerMatch[1])
          const body = await readJsonBody(req)
          const found = getEntityRow("EXECUTION", executionId)
          if (!found) {
            return sendJson(res, 404, { errorCode: "EXECUTION_NOT_FOUND", message: `Execution not found: ${executionId}` })
          }
          const steerId = `steer_${executionId}_${crypto.randomBytes(3).toString("hex")}`
          const now = Date.now()
          const expectedVersion = Number(body.expectedVersion ?? found.row.entity_version)
          const steer = {
            steerId,
            scopeKey: found.data.scopeKey,
            executionId,
            taskId: body.expectedTaskId || found.data.taskId,
            expectedTaskId: body.expectedTaskId || null,
            expectedVersion,
            instructions: String(body.instructions || "").trim(),
            actorId: principal.principalId,
            status: "PENDING",
            createdAtEpochMs: now,
          }
          upsertEntityRow({
            entityType: "STEER",
            entityId: steerId,
            entityVersion: 1,
            scopeKey: found.data.scopeKey,
            taskId: steer.taskId,
            executionId,
            status: "PENDING",
            payload: steer,
          })
          const nextExecVer = Number(found.row.entity_version) + 1
          const nextExec = {
            ...found.data,
            version: nextExecVer,
            updatedAtEpochMs: now,
          }
          upsertEntityRow({
            entityType: "EXECUTION",
            entityId: executionId,
            entityVersion: nextExecVer,
            scopeKey: nextExec.scopeKey,
            taskId: nextExec.taskId,
            executionId,
            status: nextExec.status,
            payload: nextExec,
          })
          appendEvent({
            entityType: "STEER",
            entityId: steerId,
            eventType: "steer.injected",
            entityVersion: 1,
            actor: principal.principalId,
            idempotencyKey: idemKey,
            payload: {
              executionId,
              taskId: steer.taskId,
              expectedVersion,
              instructions: steer.instructions,
            },
          })
          return sendJson(res, 200, { steer })
        }

        return sendJson(res, 404, { errorCode: "NOT_FOUND", message: `Unknown Center route: ${method} ${pathname}` })
      }

      // ---- Static Compiled AI4J Studio Web Bundle ----
      if (method === "GET" || method === "HEAD") {
        return serveStatic(res, pathname)
      }

      sendJson(res, 404, { errorCode: "NOT_FOUND", message: `No handler for ${method} ${pathname}` })
    } catch (err) {
      sendJson(res, 500, {
        errorCode: "INTERNAL_ERROR",
        message: err instanceof Error ? err.message : String(err),
      })
    }
  })

  const shutdown = () => {
    for (const sub of sseSubscribers) {
      try {
        sub.res.end()
      } catch {
        // ignore
      }
    }
    sseSubscribers.clear()
    server.close(() => {
      try {
        db.close()
      } catch {
        // ignore
      }
      process.exit(0)
    })
    setTimeout(() => process.exit(0), 1500).unref()
  }

  process.on("SIGINT", shutdown)
  process.on("SIGTERM", shutdown)

  server.listen(PORT, HOST, () => {
    const addr = server.address()
    const boundPort = typeof addr === "object" && addr ? addr.port : PORT
    const url = `http://${HOST}:${boundPort}`
    const normalizedDbPath = path.resolve(DB_PATH).replace(/\\/g, "/")
    process.stdout.write(
      JSON.stringify({
        ready: true,
        url,
        port: boundPort,
        dbPath: normalizedDbPath,
        dbUrl: `sqlite:${normalizedDbPath}`,
        tenantId: TENANT_ID,
      }) + "\n",
    )
  })
}

main().catch((err) => {
  console.error(err)
  process.exit(1)
})

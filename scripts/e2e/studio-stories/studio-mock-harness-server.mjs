#!/usr/bin/env node
/**
 * Ephemeral static `ai4j-desktop/dist/` + Studio Stories A/B/C mock Harness Center server
 * for deterministic `da` E2E verification (`scripts/e2e/studio-stories/*.yaml`).
 */

import crypto from "node:crypto"
import fs from "node:fs"
import http from "node:http"
import path from "node:path"
import { fileURLToPath } from "node:url"

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const REPO_ROOT = path.resolve(__dirname, "../../..")
const DIST_DIR = process.env.AI4J_DA_DIST_DIR || path.join(REPO_ROOT, "ai4j-desktop", "dist")
const HOST = process.env.AI4J_T29_HOST || "127.0.0.1"
const PORT = Number(process.env.AI4J_T29_PORT || "0")
const EXPECTED_TOKEN = process.env.AI4J_T29_TOKEN || ""

const MIME = {
  ".html": "text/html; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".mjs": "application/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".ico": "image/x-icon",
  ".woff2": "font/woff2",
}

function sha256(str) {
  return crypto.createHash("sha256").update(String(str), "utf8").digest("hex")
}

const state = {
  now: Date.now(),
  storyA: {
    task: null,
    a2aUsedQuota: 0,
    a2aDailyLimit: 3,
    v1Digest: null,
    v2Digest: null,
    currentVersion: 0,
    v2Approved: false,
    completed: false,
    distilledFact: null,
  },
  storyB: {
    localOnlyArtifactId: "art-b-local-patch",
    sharedArtifactId: "art-b-shared-patch",
    handoffSummary: null,
    currentEpoch: 1,
    sharedPatchSha256: null,
    approved: false,
  },
  storyC: {
    mode: "DETECT",
    escalations: new Map(),
    externalWrites: 0,
    lastMissedReason: null,
  },
  works: [
    { workId: "work-t29-orders", scopeKey: "proj/orders", title: "Orders Pilot Stories", status: "ACTIVE", version: 1, createdAtEpochMs: Date.now(), updatedAtEpochMs: Date.now() },
  ],
  tasks: [
    { taskId: "task-t29-a", workId: "work-t29-orders", scopeKey: "proj/orders", title: "Story A: Order Slow Query", status: "ACTIVE", version: 1, updatedAtEpochMs: Date.now() },
    { taskId: "task-t29-b", workId: "work-t29-orders", scopeKey: "proj/orders", title: "Story B: Next-Day Handoff", status: "ACTIVE", version: 1, updatedAtEpochMs: Date.now() },
    { taskId: "task-t29-c", workId: "work-t29-orders", scopeKey: "proj/orders", title: "Story C: Nightly Patrol", status: "ACTIVE", version: 1, updatedAtEpochMs: Date.now() },
  ],
}

function readBody(req) {
  return new Promise((resolve) => {
    let raw = ""
    req.on("data", (c) => { raw += c })
    req.on("end", () => {
      if (!raw.trim()) return resolve({})
      try { resolve(JSON.parse(raw)) } catch { resolve({}) }
    })
  })
}

function sendJson(res, body, status = 200) {
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8" })
  res.end(JSON.stringify(body))
}

function serveStatic(req, res, pathname) {
  const rel = pathname === "/" ? "index.html" : pathname.replace(/^\/+/, "")
  let filePath = path.resolve(DIST_DIR, rel)
  if (!filePath.startsWith(path.resolve(DIST_DIR)) || !fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) {
    filePath = path.join(DIST_DIR, "index.html")
  }
  if (!fs.existsSync(filePath)) {
    res.writeHead(404)
    res.end("dist/index.html missing")
    return
  }
  const ext = path.extname(filePath).toLowerCase()
  res.writeHead(200, { "Content-Type": MIME[ext] || "application/octet-stream" })
  fs.createReadStream(filePath).pipe(res)
}

function requireBearer(req, res) {
  if (!EXPECTED_TOKEN) return true
  const auth = String(req.headers.authorization || "")
  if (auth === `Bearer ${EXPECTED_TOKEN}`) return true
  sendJson(res, { errorCode: "UNAUTHORIZED", message: "missing or invalid bearer token" }, 401)
  return false
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url || "/", `http://${HOST}`)
  const p = url.pathname

  // Static UI
  if (!p.startsWith("/api/")) {
    return serveStatic(req, res, p)
  }

  // Health & Studio/Center baseline endpoints
  if (p === "/api/health") return sendJson(res, { ok: true, status: "UP" })
  if (p === "/api/mesh/status") return sendJson(res, { state: "STOPPED", enabled: false })
  if (p === "/api/initialize") {
    return sendJson(res, {
      config: { provider: "openai", model: "gpt-5", protocol: "chat", baseUrl: "" },
      session: {
        sessionId: "sess-t29-pilot",
        workspace: "/workspace/orders",
        workspaceName: "orders",
        model: "gpt-5",
        protocol: "chat",
        mode: "standard",
        approvalMode: "safe",
        stats: { inputTokens: 0, outputTokens: 0, totalTokens: 0, contextLimit: 128000 },
        modifiedFiles: [],
        pendingApprovals: [],
        pendingQuestions: [],
        queuedPrompts: [],
      },
    })
  }
  if (p === "/api/sessions") return sendJson(res, { sessions: [{ sessionId: "sess-t29-pilot", title: "Pilot T29", updatedAt: Date.now(), archived: false }] })
  if (p === "/api/workspaces") return sendJson(res, { workspaces: [{ workspace: "/workspace/orders", workspaceName: "orders", sessionId: "sess-t29-pilot" }] })
  if (p === "/api/trajectory") return sendJson(res, { entries: [], stats: { inputTokens: 0, outputTokens: 0, totalTokens: 0, contextLimit: 128000 } })
  if (p === "/api/settings") return sendJson(res, { values: { general: { autoOpenRightbar: false } } })
  if (p === "/api/plugins") return sendJson(res, { plugins: [], commands: [], pluginsDir: "" })
  if (p === "/api/plugins/registries") return sendJson(res, { sources: [], catalog: [] })
  if (p === "/api/mcp/gateway") return sendJson(res, { servers: [] })
  if (p === "/api/skills") return sendJson(res, { skills: [] })
  if (p === "/api/checkpoints") return sendJson(res, { checkpoints: [], canRedo: false })
  if (p === "/api/knowledge/datasets") return sendJson(res, { datasets: [] })
  if (p === "/api/a2ui/surfaces") return sendJson(res, { surfaces: [] })
  if (p === "/api/harness/overview") return sendJson(res, { works: state.works, tasks: state.tasks, executions: [], submissions: [], reviews: [], decisions: [], facts: [], evidence: [], escalations: [], schedules: [], fleetNodes: [] })
  if (p === "/api/event") {
    res.writeHead(200, { "Content-Type": "text/event-stream; charset=utf-8", "Cache-Control": "no-cache", Connection: "keep-alive" })
    res.write(": daemon-ready\n\n")
    req.on("close", () => res.end())
    return
  }

  // Center Auth & Ledger endpoints used by Studio Center Control Plane UI
  const principal = {
    tenantId: "pilot-orders",
    principalId: "owner-pm",
    displayName: "Pilot Owner",
    username: "owner-pm",
    authProvider: "auth-local",
    roles: ["TENANT_ADMIN", "WORK_OWNER", "REVIEWER"],
    authenticatedAtEpochMs: Date.now(),
    expiresAtEpochMs: Date.now() + 3_600_000,
  }

  if (p === "/api/auth/methods" || p === "/api/harness/auth/methods" || p === "/api/v1/harness/auth/methods") {
    return sendJson(res, {
      multiTenant: true,
      defaultTenantId: "pilot-orders",
      minEdgeProtocolVersion: 1,
      currentEdgeProtocolVersion: 1,
      methods: [{
        providerId: "auth-local",
        displayName: "Pilot Local Owner",
        authMode: "LOCAL_SINGLE_OWNER",
        loginSupported: true,
        logoutSupported: true,
        tokenRevocationSupported: true,
        directorySupported: false,
        multiTenantSupported: true,
        loginFields: [],
        metadata: {},
      }],
    })
  }
  if ((p === "/api/auth/login" || p === "/api/harness/auth/login" || p === "/api/v1/harness/auth/login") && req.method === "POST") {
    const now = Date.now()
    return sendJson(res, {
      accessToken: EXPECTED_TOKEN || "t29-session-token",
      tokenType: "Bearer",
      sessionId: "sess-t29-auth",
      issuedAtEpochMs: now,
      expiresAtEpochMs: now + 3_600_000,
      principal,
    })
  }
  const centerSubPath = p.startsWith("/api/v1/harness/")
    ? p.slice("/api/v1/harness".length)
    : p.startsWith("/api/harness/")
      ? p.slice("/api/harness".length)
      : null
  if (centerSubPath === "/auth/me") {
    return sendJson(res, principal)
  }
  if (centerSubPath === "/events/ticket" && req.method === "POST") {
    return sendJson(res, { ticket: "tkt_t29_pilot", expiresInSeconds: 60 })
  }
  if (centerSubPath === "/events/stream") {
    res.writeHead(200, { "Content-Type": "text/event-stream; charset=utf-8", "Cache-Control": "no-cache", Connection: "keep-alive" })
    res.write(`event: connected\ndata: ${JSON.stringify({ tenantId: "pilot-orders", eventType: "connected", timestampEpochMs: Date.now() })}\n\n`)
    const iv = setInterval(() => { if (!res.writableEnded) res.write(": keepalive\n\n") }, 15000)
    req.on("close", () => { clearInterval(iv); res.end() })
    return
  }
  if (centerSubPath === "/works") {
    return sendJson(res, { items: state.works, nextCursor: null, hasMore: false, totalCount: state.works.length })
  }
  if (centerSubPath === "/tasks") {
    return sendJson(res, { items: state.tasks, nextCursor: null, hasMore: false, totalCount: state.tasks.length })
  }
  if (centerSubPath === "/executions") {
    return sendJson(res, { items: [], nextCursor: null, hasMore: false, totalCount: 0 })
  }
  if (centerSubPath === "/agenda") {
    return sendJson(res, {
      actorId: principal.principalId,
      scopeKey: null,
      generatedAtEpochMs: Date.now(),
      awaitingRuling: [],
      answeredPendingFollowUp: [],
    })
  }
  if (centerSubPath === "/nodes" || centerSubPath === "/fleet") {
    return sendJson(res, [])
  }

  // Wave 3-B native HA read/status routes (zero unexpected 404s in Studio Desktop E2E)
  if (centerSubPath === "/projections/tasks") {
    const scopeFilter = url.searchParams.get("scope")
    const filtered = state.tasks
      .filter((t) => !scopeFilter || t.scopeKey === scopeFilter)
      .map((t) => ({
        taskId: t.taskId,
        workId: t.workId,
        scopeKey: t.scopeKey,
        title: t.title,
        goal: t.title,
        status: t.status,
        presetId: "governed-work",
        frozenContractPinned: true,
        activeExecutionId: null,
        activeExecutionStatus: null,
        activeWorkerId: null,
        latestSubmissionId: null,
        latestSubmissionDigest: null,
        reviewApproved: t.status === "DONE",
        consentSatisfied: t.status === "DONE",
        blocked: false,
        blockedSummary: null,
        evidenceCount: 0,
        openEscalationCount: 0,
        pendingGateCount: 0,
        pendingWitnessGates: [],
        capabilities: [],
        version: t.version,
        createdAtEpochMs: state.now,
        updatedAtEpochMs: t.updatedAtEpochMs,
      }))
    return sendJson(res, { ok: true, tasks: filtered, count: filtered.length })
  }
  if (centerSubPath === "/projections/works") {
    const scopeFilter = url.searchParams.get("scope")
    const filtered = state.works
      .filter((w) => !scopeFilter || w.scopeKey === scopeFilter)
      .map((w) => {
        const workTasks = state.tasks.filter((t) => t.workId === w.workId)
        const completed = workTasks.filter((t) => t.status === "DONE").length
        return {
          workId: w.workId,
          scopeKey: w.scopeKey,
          title: w.title,
          goal: w.title,
          status: w.status,
          version: w.version,
          totalTasks: workTasks.length,
          completedTasks: completed,
          runningTasks: workTasks.length - completed,
          blockedTasks: 0,
          failedTasks: 0,
          openEscalations: 0,
          progressRatio: workTasks.length === 0 ? 0 : completed / workTasks.length,
          taskIds: workTasks.map((t) => t.taskId),
          blockerSummaries: [],
          capabilities: [],
          createdAtEpochMs: w.createdAtEpochMs,
          updatedAtEpochMs: w.updatedAtEpochMs,
        }
      })
    return sendJson(res, { ok: true, works: filtered, count: filtered.length })
  }
  if (centerSubPath === "/projections/workers") {
    return sendJson(res, { ok: true, workers: [], count: 0 })
  }
  if (centerSubPath === "/projections/fleet") {
    const now = Date.now()
    return sendJson(res, {
      ok: true,
      fleet: {
        scopeKey: url.searchParams.get("scope") || "proj/orders",
        totalNodes: 0,
        activeNodes: 0,
        pendingApprovalNodes: 0,
        drainingNodes: 0,
        revokedNodes: 0,
        totalRuntimeInstances: 1,
        readyRuntimeInstances: 1,
        busyRuntimeInstances: 0,
        totalCapacitySlots: 2,
        usedCapacitySlots: 0,
        projectedAtEpochMs: now,
        workers: [],
      },
    })
  }
  if (centerSubPath === "/projections/evidence") {
    return sendJson(res, { ok: true, evidence: [], count: 0 })
  }
  if (centerSubPath && centerSubPath.startsWith("/projections/")) {
    return sendJson(res, { ok: true, items: [], count: 0 })
  }
  if (centerSubPath === "/attention") {
    const now = Date.now()
    const openEsc = Array.from(state.storyC.escalations.values()).filter((e) => e.status === "OPEN").length
    return sendJson(res, {
      ok: true,
      summary: {
        scopeKey: url.searchParams.get("scope") || "proj/orders",
        totalNeedsYouCount: openEsc,
        openEscalationCount: openEsc,
        openHumanWaitCount: 0,
        pendingConsentCount: 0,
        pendingReviewCount: 0,
        pendingHandoffCount: 0,
        blockedTaskCount: 0,
        oldestOpenWaitAgeMs: 0,
        answeredEscalationCount: Array.from(state.storyC.escalations.values()).filter((e) => e.status === "ANSWERED").length,
        averageResponseLatencyMs: 0,
        p95ResponseLatencyMs: 0,
        computedAtEpochMs: now,
        topUrgentItems: [],
      },
      needsYou: [],
    })
  }
  if (centerSubPath === "/dossier") {
    const now = Date.now()
    return sendJson(res, {
      ok: true,
      slots: [],
      sources: {
        scopeKey: url.searchParams.get("scope") || "proj/orders",
        sinceWatermark: 0,
        nextWatermark: now,
        totalMatching: 0,
        hasMore: false,
        items: [],
      },
    })
  }
  if (centerSubPath === "/capabilities") {
    return sendJson(res, {
      ok: true,
      taskId: url.searchParams.get("taskId") || state.tasks[0].taskId,
      capabilities: [],
    })
  }
  if (centerSubPath === "/explain") {
    const ref = url.searchParams.get("ref") || state.tasks[0].taskId
    return sendJson(res, {
      ok: true,
      ref,
      explanation: {
        entityRef: ref,
        entityType: "TASK",
        entityId: ref,
        status: "ACTIVE",
        blocked: false,
        summary: "No active blockers.",
        explainedAtEpochMs: Date.now(),
        root: { code: "CLEAR", entityType: "TASK", entityId: ref, status: "ACTIVE", message: "No active blockers.", children: [] },
        blockers: [],
      },
    })
  }
  if (centerSubPath === "/duty/status") {
    const todayDateKey = new Date().toISOString().slice(0, 10)
    return sendJson(res, {
      ok: true,
      globalPaused: false,
      globalPauseReason: null,
      globalPausedBy: null,
      globalPausedAtEpochMs: 0,
      quietNow: false,
      todayDateKey,
      openCircuitsCount: 0,
      policy: {
        globalMaxRunsPerDay: 100,
        globalMaxTokensPerDay: 2_000_000,
        globalMaxCostUsdPerDay: 25.0,
        defaultScheduleMaxRunsPerDay: 24,
        defaultScheduleMaxTokensPerDay: 500_000,
        defaultScheduleMaxCostUsdPerDay: 5.0,
        maxConsecutiveFailures: 3,
        zoneId: "UTC",
        globalPaused: false,
        quietHours: { enabled: false, startHour: 23, endHour: 7, zoneId: "UTC", bypassForCritical: true },
      },
      globalUsageToday: { dateKey: todayDateKey, runs: 0, tokens: 0, costUsd: 0, lastRecordedAtEpochMs: 0 },
      schedules: [],
      needsYouCount: 0,
      needsYouItems: [],
      recentBriefings: [],
    })
  }
  if (centerSubPath === "/storage/status") {
    return sendJson(res, {
      ok: true,
      mode: "sqlite",
      dialect: "SQLITE",
      workspaceId: "ws-t29-orders",
      harnessId: "default",
      sqlite: true,
      databasePath: ".ai4j/workspaces/ws-t29-orders/harness.db",
      exists: true,
      databaseSizeBytes: 65536,
      walSizeBytes: 4096,
      shmExists: true,
      journalMode: "wal",
      autoVacuumMode: 2,
      migratedFromLegacyFile: false,
      migratedOnThisOpen: false,
      maintenanceRunCount: 0,
      lastMaintenanceAtEpochMs: 0,
    })
  }
  if (centerSubPath === "/delegations") {
    return sendJson(res, { ok: true, count: 0, delegations: [] })
  }
  if (centerSubPath === "/docsync/status") {
    return sendJson(res, {
      ok: true,
      enabled: true,
      docsDir: ".ai4j/docsync",
      pausedByGitLock: false,
      report: {
        scopeKey: url.searchParams.get("scope") || "proj/orders",
        gitLocked: false,
        cleanCount: state.tasks.length,
        localModifiedCount: 0,
        centerModifiedCount: 0,
        conflictCount: 0,
        frontmatterViolationCount: 0,
        missingLocalCount: 0,
        entries: [],
      },
    })
  }
  if (centerSubPath === "/docsync/conflicts") {
    return sendJson(res, { ok: true, conflicts: [], count: 0 })
  }
  if (centerSubPath === "/peer/packets") {
    return sendJson(res, { ok: true, packets: [], count: 0 })
  }
  if (centerSubPath === "/audit/certificates") {
    return sendJson(res, { ok: true, certificates: [], count: 0 })
  }
  if (centerSubPath === "/runtime-instances") {
    const now = Date.now()
    const instances = [
      {
        instanceId: "rt-t29-local-sdk",
        scopeKey: url.searchParams.get("scope") || "proj/orders",
        nodeId: "local-owner",
        displayName: "Local SDK Default",
        runtimeKind: "sdk",
        model: "gpt-5",
        status: "READY",
        maxConcurrentExecutions: 2,
        activeExecutions: 0,
        lastHeartbeatEpochMs: now,
        createdAtEpochMs: state.now,
        updatedAtEpochMs: now,
        version: 1,
        tags: ["local", "default"],
        allowedAgents: [],
        metadata: {},
      },
    ]
    return sendJson(res, { ok: true, instances, count: instances.length })
  }

  // ---------------- T29 STORY A: Order Slow Query ----------------
  if (p === "/api/t29/story-a/task" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    const body = await readBody(req)
    state.storyA.task = { taskId: "task-t29-a", title: body.title || "Order slow query", squadRequired: false, status: "ACTIVE" }
    return sendJson(res, state.storyA.task)
  }
  if (p === "/api/t29/story-a/a2a/invoke" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    const body = await readBody(req)
    const digest = `sha256:${sha256(body.payload || "")}`
    if (body.payloadDigest && body.payloadDigest !== digest) {
      return sendJson(res, { errorCode: "PAYLOAD_DIGEST_MISMATCH" }, 409)
    }
    state.storyA.a2aUsedQuota += 1
    return sendJson(res, {
      status: "SUCCEEDED",
      readOnlyVerified: true,
      dbWritesPerformed: 0,
      payloadDigest: digest,
      usedCallsToday: state.storyA.a2aUsedQuota,
      dailyCallLimit: state.storyA.a2aDailyLimit,
      monetaryFieldsPresent: false,
      analysis: "Add CONCURRENTLY covering index on orders(user_id, created_at DESC)",
    })
  }
  if (p === "/api/t29/story-a/submit-v1" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    state.storyA.currentVersion = 1
    state.storyA.v1Digest = `sha256:${sha256("story-a-v1")}`
    return sendJson(res, { submissionId: "sub-a-v1", submissionVersion: 1, submissionDigest: state.storyA.v1Digest })
  }
  if (p === "/api/t29/story-a/review-changes" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    const body = await readBody(req)
    if (body.reviewer === "zhangsan") return sendJson(res, { errorCode: "SELF_REVIEW_FORBIDDEN" }, 403)
    return sendJson(res, { reviewId: "rev-a-1", verdict: "CHANGES_REQUESTED", reviewer: body.reviewer || "wangwu" })
  }
  if (p === "/api/t29/story-a/submit-v2" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    state.storyA.currentVersion = 2
    state.storyA.v2Digest = `sha256:${sha256("story-a-v2")}`
    return sendJson(res, { submissionId: "sub-a-v2", submissionVersion: 2, supersedesSubmissionId: "sub-a-v1", submissionDigest: state.storyA.v2Digest })
  }
  if (p === "/api/t29/story-a/consent" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    const body = await readBody(req)
    if (body.submissionId !== `sub-a-v${state.storyA.currentVersion}`) {
      return sendJson(res, { errorCode: "STALE_SUBMISSION_VERSION", message: "v1 consent invalidated by v2" }, 409)
    }
    return sendJson(res, { consentId: "con-a-v2", submissionId: body.submissionId, approved: true })
  }
  if (p === "/api/t29/story-a/review-approve-v2" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    state.storyA.v2Approved = true
    return sendJson(res, { reviewId: "rev-a-2", submissionId: "sub-a-v2", verdict: "APPROVED", reviewer: "wangwu" })
  }
  if (p === "/api/t29/story-a/complete" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    state.storyA.completed = true
    state.tasks[0].status = "DONE"
    return sendJson(res, { taskId: "task-t29-a", status: "DONE", submissionId: "sub-a-v2" })
  }
  if (p === "/api/t29/story-a/distill-preview" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    return sendJson(res, { dryRun: true, candidateCount: 1, privateChatLeakCount: 0, previewStatement: "Use CONCURRENTLY covering index on orders(user_id, created_at DESC)" })
  }
  if (p === "/api/t29/story-a/distill-commit" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    state.storyA.distilledFact = { factId: "fact-distill-a1", source: "distillation:watermark", statement: "Use CONCURRENTLY covering index on orders(user_id, created_at DESC)", privateChatLeakCount: 0 }
    return sendJson(res, state.storyA.distilledFact)
  }

  // ---------------- T29 STORY B: Next-Day Handoff ----------------
  if (p === "/api/t29/story-b/local-patch" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    return sendJson(res, { artifactId: state.storyB.localOnlyArtifactId, availabilityScope: "LOCAL_ONLY", owner: "zhangsan", epoch: 1 })
  }
  if (p === "/api/t29/story-b/reassign" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    state.storyB.currentEpoch = 2
    state.storyB.handoffSummary = "Zhang San offline; reassigned to Zhao Liu with local-only patch warning"
    return sendJson(res, { handoffId: "ho-b-1", reassignedTo: "zhaoliu", currentEpoch: 2, handoffSummary: state.storyB.handoffSummary, localOnlyWarning: true })
  }
  if (p === "/api/t29/story-b/artifact/local-patch/content" && req.method === "GET") {
    if (!requireBearer(req, res)) return
    return sendJson(res, { errorCode: "ARTIFACT_LOCAL_ONLY", remediationActions: ["upload", "push", "export_patch"] }, 409)
  }
  if (p === "/api/t29/story-b/stale-submit" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    const body = await readBody(req)
    if (Number(body.leaseEpoch || 0) < state.storyB.currentEpoch) {
      return sendJson(res, { errorCode: "EPOCH_FENCED", currentEpoch: state.storyB.currentEpoch, localWorkPreserved: true }, 409)
    }
    return sendJson(res, { accepted: true })
  }
  if (p === "/api/t29/story-b/share-patch" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    const body = await readBody(req)
    state.storyB.sharedPatchSha256 = sha256(body.patchText || "")
    return sendJson(res, { artifactId: state.storyB.sharedArtifactId, availabilityScope: "CENTER_PUBLISHED", sha256: state.storyB.sharedPatchSha256 })
  }
  if (p === "/api/t29/story-b/verify-and-approve" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    state.storyB.approved = true
    state.tasks[1].status = "DONE"
    return sendJson(res, { taskId: "task-t29-b", verifiedBy: "zhaoliu", reviewedBy: "wangwu", verdict: "APPROVED", status: "DONE" })
  }

  // ---------------- T29 STORY C: Nightly Patrol ----------------
  if (p === "/api/t29/story-c/patrol-run" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    const body = await readBody(req)
    const tick = body.tickKey || "2026-12-13T02:00Z"
    const existed = state.storyC.escalations.has(tick)
    if (!existed) {
      state.storyC.escalations.set(tick, { escalationId: "esc-c-1", status: "OPEN", answeredChannel: null })
    }
    return sendJson(res, {
      scheduleMode: state.storyC.mode,
      desktopOnline: false,
      nodeOnline: true,
      deduplicated: existed,
      pendingEscalationCount: Array.from(state.storyC.escalations.values()).filter((e) => e.status === "OPEN").length,
      escalationId: "esc-c-1",
    })
  }
  if (p === "/api/t29/story-c/approve-channel" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    const body = await readBody(req)
    const esc = state.storyC.escalations.get("2026-12-13T02:00Z")
    if (!esc) return sendJson(res, { errorCode: "ESCALATION_NOT_FOUND" }, 404)
    if (esc.status !== "OPEN") {
      return sendJson(res, { errorCode: "ESCALATION_ALREADY_ANSWERED", answeredChannel: esc.answeredChannel }, 409)
    }
    esc.status = "ANSWERED"
    esc.answeredChannel = body.channel || "channel-a"
    return sendJson(res, { escalationId: esc.escalationId, status: esc.status, answeredChannel: esc.answeredChannel })
  }
  if (p === "/api/t29/story-c/next-run" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    state.storyC.mode = "DETECT"
    return sendJson(res, { tickKey: "2026-12-14T02:00Z", scheduleMode: state.storyC.mode, readOnlyEnforced: true })
  }
  if (p === "/api/t29/story-c/offline-run" && req.method === "POST") {
    if (!requireBearer(req, res)) return
    state.storyC.lastMissedReason = "ALL_HOSTS_OFFLINE"
    return sendJson(res, { tickKey: "2026-12-15T02:00Z", status: "MISSED", reason: state.storyC.lastMissedReason, externalWrites: state.storyC.externalWrites })
  }

  return sendJson(res, { ok: true })
})

server.listen(PORT, HOST, () => {
  const addr = server.address()
  const actualPort = typeof addr === "object" && addr ? addr.port : PORT
  console.log(JSON.stringify({ type: "ready", url: `http://${HOST}:${actualPort}`, port: actualPort }))
})

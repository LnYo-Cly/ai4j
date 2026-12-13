import { expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import {
  A2UI_UNKNOWN_COMPONENT_ACTION_CODE,
  A2UI_VERSION_CONFLICT_CODE,
  type A2uiHttpTransport,
  clearAllA2uiSurfaceConflicts,
  postA2uiAction,
  publishA2uiSurfaceConflict,
  registerA2uiSurfaceRefreshHandler,
} from "../src/api/a2uiClient"
import { type EventSourceLike, openCenterSseSubscription } from "../src/api/centerSse"
import { HttpStatusError } from "../src/api/http"
import { A2uiSurfaceRenderer } from "../src/components/a2ui/A2uiSurfaceRenderer"
import { A2uiTurnSurfaces } from "../src/components/a2ui/A2uiTurnSurfaces"
import { extractSanitizedUnknownFields } from "../src/components/a2ui/A2uiUnknownFallbackCard"
import { centerM2En, centerM2Zh } from "../src/i18n/centerDispatchLocales"
import { applyA2uiEnvelope, buildOutboundActionEnvelope, createEmptyA2uiStore } from "../src/lib/a2uiStore"

const TOKENS_CSS_PATH = path.resolve(import.meta.dir, "../src/styles/tokens.css")
const W14_TSX_FILES = [
  path.resolve(import.meta.dir, "../src/components/a2ui/A2uiUnknownFallbackCard.tsx"),
  path.resolve(import.meta.dir, "../src/components/a2ui/A2uiSurfaceRenderer.tsx"),
]

function createMockEventSourceController() {
  const sources: Array<{
    url: string
    closed: boolean
    listeners: Map<string, Array<(ev: { data?: string; lastEventId?: string }) => void>>
    es: EventSourceLike
  }> = []
  let activeCount = 0
  let maxActiveCount = 0

  const factory = (url: string): EventSourceLike => {
    const listeners = new Map<string, Array<(ev: { data?: string; lastEventId?: string }) => void>>()
    activeCount += 1
    maxActiveCount = Math.max(maxActiveCount, activeCount)
    const record = {
      url,
      closed: false,
      listeners,
      es: null as unknown as EventSourceLike,
    }
    const es: EventSourceLike = {
      addEventListener(type, listener) {
        const list = listeners.get(type) ?? []
        list.push(listener)
        listeners.set(type, list)
      },
      onerror: null,
      onopen: null,
      close() {
        if (!record.closed) {
          record.closed = true
          activeCount -= 1
        }
      },
    }
    record.es = es
    sources.push(record)
    return es
  }

  return {
    factory,
    sources,
    getActiveCount: () => activeCount,
    getMaxActiveCount: () => maxActiveCount,
    emit(idx: number, eventType: string, data: Record<string, unknown>, lastEventId?: string) {
      const target = sources[idx]
      for (const fn of target.listeners.get(eventType) ?? []) {
        fn({ data: JSON.stringify(data), lastEventId })
      }
    },
  }
}

test("W14 SSE filters cross-project/cross-tenant events and enforces strict monotonic seq + entityVersion", () => {
  const ctrl = createMockEventSourceController()
  const delivered: Array<{ seq: number; eventType: string; entityVersion?: number }> = []
  const crossDrops: number[] = []
  const staleDrops: string[] = []

  const handle = openCenterSseSubscription(
    {
      fetchFn: async () => new Response(""),
      eventSourceFactory: ctrl.factory,
      setTimeoutFn: () => 1 as unknown as ReturnType<typeof setTimeout>,
      clearTimeoutFn: () => {},
      getAccessToken: () => "",
      getTenantId: () => "tenant-1",
      buildStreamUrl: ({ afterSeq, projectId }) =>
        `http://127.0.0.1:8080/api/harness/events/stream?afterSeq=${afterSeq ?? 0}&projectId=${projectId ?? ""}`,
    },
    {
      projectId: "proj-alpha",
      preferEventSource: true,
      onEvent: (f) => delivered.push({ seq: f.seq, eventType: f.eventType, entityVersion: f.entityVersion }),
      onCrossProjectDrop: (info) => crossDrops.push(info.droppedCount),
      onStaleEventDrop: (info) => staleDrops.push(info.reason),
    },
  )

  ctrl.sources[0].es.onopen?.({})

  // Cross-project event -> MUST be dropped
  ctrl.emit(0, "task.updated", {
    tenantId: "tenant-1", projectId: "proj-beta", seq: 10, entityType: "TASK", entityId: "t1", entityVersion: 5,
    payload: { status: "DONE" },
  })
  // Cross-tenant event -> MUST be dropped
  ctrl.emit(0, "task.updated", {
    tenantId: "tenant-other", projectId: "proj-alpha", seq: 11, entityType: "TASK", entityId: "t1", entityVersion: 5,
    payload: { status: "DONE" },
  })
  // Missing project scope -> MUST be dropped when subscribed to proj-alpha
  ctrl.emit(0, "task.updated", {
    tenantId: "tenant-1", seq: 12, entityType: "TASK", entityId: "t1", entityVersion: 5, payload: {},
  })

  // Matching project event seq 10 v3 -> ACCEPTED
  ctrl.emit(0, "task.updated", {
    tenantId: "tenant-1", projectId: "proj-alpha", seq: 10, entityType: "TASK", entityId: "t1", entityVersion: 3,
    payload: { progress: "step-3" },
  })
  // Replayed / older seq 8 -> DROPPED (seq_regression)
  ctrl.emit(0, "task.updated", {
    tenantId: "tenant-1", scopeKey: "project:proj-alpha", seq: 8, entityType: "TASK", entityId: "t1", entityVersion: 4,
    payload: { progress: "old" },
  })
  // Higher seq 11 but OLDER entityVersion 2 (< 3) -> DROPPED (entity_version_regression)
  ctrl.emit(0, "task.updated", {
    tenantId: "tenant-1", scopeKey: "project:proj-alpha", seq: 11, entityType: "TASK", entityId: "t1", entityVersion: 2,
    payload: { progress: "regressed" },
  })
  // Higher seq 12 and newer entityVersion 4 -> ACCEPTED
  ctrl.emit(0, "task.updated", {
    tenantId: "tenant-1", scopeKey: "project:proj-alpha", seq: 12, entityType: "TASK", entityId: "t1", entityVersion: 4,
    payload: { progress: "step-4" },
  })

  const stats = handle.getStats()
  expect(delivered).toEqual([
    { seq: 10, eventType: "task.updated", entityVersion: 3 },
    { seq: 12, eventType: "task.updated", entityVersion: 4 },
  ])
  expect(stats.droppedCrossProjectCount).toBe(3)
  expect(crossDrops).toEqual([1, 2, 3])
  expect(stats.droppedStaleCount).toBe(2)
  expect(staleDrops).toEqual(["seq_regression", "entity_version_regression"])
  expect(stats.lastSeq).toBe(12)
  expect(stats.activeConnections).toBe(1)

  handle.close()
  expect(handle.getStats().activeConnections).toBe(0)
})

test("W14 SSE reconnect triggers snapshot resync on sequence gap / resync_required / HTTP 410 while keeping active connections <= 1", async () => {
  const ctrl = createMockEventSourceController()
  const scheduled: Array<() => void> = []
  const resyncCalls: Array<{ reason: string; lastSeq: number; incomingSeq?: number }> = []
  const deliveredSeqs: number[] = []

  const handle = openCenterSseSubscription(
    {
      fetchFn: async () => new Response(""),
      eventSourceFactory: ctrl.factory,
      setTimeoutFn: (cb) => {
        scheduled.push(cb)
        return scheduled.length as unknown as ReturnType<typeof setTimeout>
      },
      clearTimeoutFn: () => {},
      getAccessToken: () => "",
      getTenantId: () => "tenant-1",
      buildStreamUrl: ({ afterSeq }) => `http://127.0.0.1:8080/stream?afterSeq=${afterSeq ?? 0}`,
    },
    {
      projectId: "proj-alpha",
      preferEventSource: true,
      onEvent: (f) => deliveredSeqs.push(f.seq),
      onRequireSnapshotResync: async (reason, detail) => {
        resyncCalls.push({ reason, lastSeq: detail.lastSeq, incomingSeq: detail.incomingSeq })
        return { lastSeq: 20, entityVersions: { "TASK:t1": 6 } }
      },
    },
  )

  ctrl.sources[0].es.onopen?.({})
  ctrl.emit(0, "task.updated", {
    tenantId: "tenant-1", projectId: "proj-alpha", seq: 5, entityType: "TASK", entityId: "t1", entityVersion: 2, payload: {},
  })
  expect(handle.getLastSeq()).toBe(5)

  // Disconnect and reconnect
  ctrl.sources[0].es.onerror?.(new Error("drop"))
  expect(ctrl.sources[0].closed).toBe(true)
  expect(ctrl.getActiveCount()).toBe(0)

  scheduled.shift()?.()
  await Promise.resolve()
  expect(ctrl.sources.length).toBe(2)
  expect(ctrl.getActiveCount()).toBe(1)
  expect(ctrl.getMaxActiveCount()).toBe(1)

  ctrl.sources[1].es.onopen?.({})
  // Sequence gap after reconnect: lastSeq=5 -> incomingSeq=12 triggers snapshot resync
  ctrl.emit(1, "task.updated", {
    tenantId: "tenant-1", projectId: "proj-alpha", seq: 12, entityType: "TASK", entityId: "t1", entityVersion: 5, payload: {},
  })
  await Promise.resolve()
  await Promise.resolve()

  expect(resyncCalls[0]).toEqual({ reason: "sequence_gap", lastSeq: 5, incomingSeq: 12 })
  expect(handle.getLastSeq()).toBe(20)

  // Stale event below snapshot watermark (seq 18 <= 20) is ignored
  ctrl.emit(1, "task.updated", {
    tenantId: "tenant-1", projectId: "proj-alpha", seq: 18, entityType: "TASK", entityId: "t1", entityVersion: 5, payload: {},
  })
  expect(deliveredSeqs).toEqual([5, 12])

  // Server explicit resync_required frame WITH projectId
  ctrl.emit(1, "resync_required", {
    tenantId: "tenant-1", projectId: "proj-alpha", seq: 21, payload: { resyncRequired: true },
  })
  await Promise.resolve()
  expect(resyncCalls.length).toBe(2)
  expect(resyncCalls[1].reason).toBe("resync_required")

  // F3 regression 1: Stream-level resync_required WITHOUT projectId must NOT be dropped by project filter!
  ctrl.emit(1, "resync_required", {
    tenantId: "tenant-1", seq: 22, payload: { resyncRequired: true },
  })
  await Promise.resolve()
  expect(resyncCalls.length).toBe(3)
  expect(resyncCalls[2].reason).toBe("resync_required")

  // F3 regression 1b: resync_required with MISMATCHED projectId must STILL be dropped!
  const dropsBefore = handle.getStats().droppedCrossProjectCount
  ctrl.emit(1, "resync_required", {
    tenantId: "tenant-1", projectId: "proj-other", seq: 23, payload: { resyncRequired: true },
  })
  await Promise.resolve()
  expect(resyncCalls.length).toBe(3)
  expect(handle.getStats().droppedCrossProjectCount).toBe(dropsBefore + 1)

  // F3 regression 2: Replayed stale frame (seq <= lastSeq) on reconnect MUST NOT mask subsequent sequence_gap!
  ctrl.sources[1].es.onerror?.(new Error("drop-2"))
  scheduled.shift()?.()
  await Promise.resolve()
  ctrl.sources[2].es.onopen?.({})
  // First frame after reconnect is a stale replay (seq 19 <= lastSeq 20)
  ctrl.emit(2, "task.updated", {
    tenantId: "tenant-1", projectId: "proj-alpha", seq: 19, entityType: "TASK", entityId: "t1", entityVersion: 6, payload: {},
  })
  // Next frame jumps from lastSeq=20 -> 30 (sequence gap must STILL fire!)
  ctrl.emit(2, "task.updated", {
    tenantId: "tenant-1", projectId: "proj-alpha", seq: 30, entityType: "TASK", entityId: "t1", entityVersion: 7, payload: {},
  })
  await Promise.resolve()
  expect(resyncCalls.length).toBe(4)
  expect(resyncCalls[3]).toEqual({ reason: "sequence_gap", lastSeq: 20, incomingSeq: 30 })

  handle.close()

  // Fetch HTTP 410 triggers snapshot resync cleanly
  const fetchResyncReasons: string[] = []
  const fetchHandle = openCenterSseSubscription(
    {
      fetchFn: async () =>
        new Response(JSON.stringify({ errorCode: "CURSOR_EXPIRED", message: "Cursor expired" }), {
          status: 410,
          statusText: "Gone",
        }),
      setTimeoutFn: () => 1 as unknown as ReturnType<typeof setTimeout>,
      clearTimeoutFn: () => {},
      getAccessToken: () => "",
      getTenantId: () => "tenant-1",
      buildStreamUrl: () => "http://127.0.0.1:8080/stream",
    },
    {
      projectId: "proj-alpha",
      afterSeq: 10,
      onEvent: () => {},
      onRequireSnapshotResync: async (reason) => {
        fetchResyncReasons.push(reason)
        return { lastSeq: 42 }
      },
    },
  )

  await new Promise((r) => setTimeout(r, 15))
  expect(fetchResyncReasons).toEqual(["http_410"])
  expect(fetchHandle.getLastSeq()).toBe(42)
  fetchHandle.close()
})

test("W14 postA2uiAction deduplicates concurrent clicks via in-flight lock and handles 409 A2UI_VERSION_CONFLICT honestly", async () => {
  const sentPayloads: Array<Record<string, unknown>> = []
  let resolveFirst!: (val: unknown) => void
  const transport: A2uiHttpTransport = {
    request(_method, _path, body) {
      sentPayloads.push(body as Record<string, unknown>)
      return new Promise((resolve) => {
        resolveFirst = resolve
      }) as Promise<never>
    },
  }

  const store = applyA2uiEnvelope(createEmptyA2uiStore(), {
    version: "1.0",
    createSurface: {
      surfaceId: "s_approve",
      rootId: "root",
      components: [{ id: "root", component: "Button", label: "Approve" }],
    },
  })
  const env = buildOutboundActionEnvelope(store.surfaces.s_approve, "approve", "root")

  const p1 = postA2uiAction(transport, env, { idempotencyKey: "idem-w14-1", expectedVersion: 2 })
  const p2 = postA2uiAction(transport, env, { idempotencyKey: "idem-w14-1", expectedVersion: 2 })
  expect(sentPayloads.length).toBe(1)
  expect(sentPayloads[0].idempotencyKey).toBe("idem-w14-1")
  expect(sentPayloads[0].expectedVersion).toBe(2)

  resolveFirst({ ok: true, handled: true, idempotentReplay: false, autoApproved: false, surfaceVersion: 3 })
  const [r1, r2] = await Promise.all([p1, p2])
  expect(r1.ok).toBe(true)
  expect(r2.ok).toBe(true)
  expect(r1.autoApproved).toBe(false)

  // 409 A2UI_VERSION_CONFLICT returns honest conflict payload (never faking approval)
  const conflictTransport: A2uiHttpTransport = {
    async request() {
      throw new HttpStatusError(
        409,
        "A2UI_VERSION_CONFLICT",
        JSON.stringify({
          ok: false,
          handled: false,
          autoApproved: false,
          errorCode: A2UI_VERSION_CONFLICT_CODE,
          errorMessage: "Surface 's_approve' expected version 2 but current version is 5",
          surfaceId: "s_approve",
          expectedVersion: 2,
          currentVersion: 5,
        }),
      )
    },
  }
  const conflict = await postA2uiAction(conflictTransport, env, { idempotencyKey: "idem-w14-2", expectedVersion: 2 })
  expect(conflict.ok).toBe(false)
  expect(conflict.handled).toBe(false)
  expect(conflict.autoApproved).toBe(false)
  expect(conflict.errorCode).toBe("A2UI_VERSION_CONFLICT")
  expect(conflict.currentVersion).toBe(5)
  expect(A2UI_UNKNOWN_COMPONENT_ACTION_CODE).toBe("A2UI_UNKNOWN_COMPONENT_ACTION")
})

test("W14 unknown A2UI component degrades to Graphite summary card with zero auto-approve buttons and sanitized fields", () => {
  const store = applyA2uiEnvelope(createEmptyA2uiStore(), {
    version: "1.0",
    createSurface: {
      surfaceId: "s_unknown",
      rootId: "root",
      components: [
        {
          id: "root",
          component: "FutureApprovalWidgetV9",
          title: "Deploy Production",
          summary: "Requires explicit confirmation",
          apiKey: "sk-proj-ShouldNeverRenderInSummaryCard123456",
          action: { "@call": { name: "approve" } },
        },
      ],
    },
  })

  const sanitized = extractSanitizedUnknownFields(store.surfaces.s_unknown.components.root, {})
  expect(sanitized.some((f) => f.key === "title" && f.value === "Deploy Production")).toBe(true)
  expect(sanitized.some((f) => f.key === "apiKey")).toBe(false)

  const html = renderToStaticMarkup(
    <A2uiSurfaceRenderer
      surface={store.surfaces.s_unknown}
      versionConflict={{
        expectedVersion: 1,
        currentVersion: 3,
        message: "Surface state changed on the server; refresh before retrying.",
      }}
      onRefreshSurface={() => {}}
      onUpdatePath={() => {}}
      onAction={() => {}}
    />,
  )

  expect(html).toContain('data-testid="w14-a2ui-unknown-fallback"')
  expect(html).toContain('data-auto-approve="false"')
  expect(html).toContain("FutureApprovalWidgetV9")
  expect(html).toContain("Deploy Production")
  expect(html).not.toContain("ShouldNeverRenderInSummaryCard")
  // Extract unknown fallback card block and confirm zero <button> inside it
  const fallbackStart = html.indexOf('data-testid="w14-a2ui-unknown-fallback"')
  expect(fallbackStart).toBeGreaterThan(-1)
  const fallbackSnippet = html.slice(fallbackStart)
  expect(fallbackSnippet).not.toContain("<button")
  expect(html).toContain('data-testid="w14-a2ui-version-conflict"')
  expect(html).toContain('data-testid="w14-a2ui-conflict-refresh"')

  // B1 live wiring check: A2uiTurnSurfaces + conflict bus renders version-conflict banner even without explicit prop
  const unregister = registerA2uiSurfaceRefreshHandler(() => {})
  publishA2uiSurfaceConflict({
    surfaceId: "s_unknown",
    expectedVersion: 1,
    currentVersion: 4,
    message: "Live conflict from bus",
  })
  try {
    const turnHtml = renderToStaticMarkup(
      <A2uiTurnSurfaces
        surfaces={[store.surfaces.s_unknown]}
        onUpdatePath={() => {}}
        onAction={() => {}}
      />,
    )
    expect(turnHtml).toContain('data-testid="w14-a2ui-version-conflict"')
    expect(turnHtml).toContain('data-testid="w14-a2ui-conflict-refresh"')
    expect(turnHtml).toContain("Live conflict from bus")
  } finally {
    clearAllA2uiSurfaceConflicts()
    unregister()
  }
})

test("W14 static guardrails: tokens.css variable verification, zero hardcoded Tailwind hues, and zh/en locale parity (D22 + cjk.md)", () => {
  const tokensCss = fs.readFileSync(TOKENS_CSS_PATH, "utf8")
  const definedVars = new Set<string>()
  for (const match of tokensCss.matchAll(/(--[a-z0-9-]+)\s*:/gi)) {
    definedVars.add(match[1])
  }
  expect(definedVars.size).toBeGreaterThan(20)

  const hardcodedHueRe = /\b(?:bg|text|border|ring)-(?:amber|red|green|blue|emerald|rose|slate|zinc|gray|violet|indigo|purple|yellow|orange|cyan|teal)-\d{2,3}\b/g

  for (const filePath of W14_TSX_FILES) {
    const content = fs.readFileSync(filePath, "utf8")
    const missingVars: string[] = []
    for (const match of content.matchAll(/var\((--[a-z0-9-]+)\)/gi)) {
      if (!definedVars.has(match[1])) missingVars.push(match[1])
    }
    expect(missingVars).toEqual([])
    expect(content.match(hardcodedHueRe)).toBeNull()
  }

  // 1:1 zh/en parity + full-width CJK punctuation + zero %/ETA/pricing per D22
  const zhBlock = (centerM2Zh as Record<string, Record<string, string>>).w14Resilience
  const enBlock = (centerM2En as Record<string, Record<string, string>>).w14Resilience
  expect(Object.keys(zhBlock).sort()).toEqual(Object.keys(enBlock).sort())
  for (const [k, zhVal] of Object.entries(zhBlock)) {
    expect(zhVal.trim().length).toBeGreaterThan(0)
    expect(enBlock[k].trim().length).toBeGreaterThan(0)
    // No mixed ASCII comma/semicolon/colon in Chinese copy (cjk.md)
    expect(zhVal).not.toMatch(/[,;:]/)
    // No fake %, ETA, or pricing (D22)
    expect(zhVal).not.toMatch(/%|ETA|\$|￥/)
    expect(enBlock[k]).not.toMatch(/%|ETA|\$/)
  }
})

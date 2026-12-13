import { describe, expect, test } from "bun:test"
import { type EventSourceLike, openCenterSseSubscription } from "../src/api/centerSse"
import { createSmartScrollPinningController, type ScrollContainerLike } from "../src/hooks/useSmartScrollPinning"
import {
  CENTER_DRAFTS_STORAGE_KEY,
  CenterScopedBodyCache,
  ProjectScopedDraftStore,
  type ProjectScopeTuple,
} from "../src/lib/centerIsolation"
import { shouldIgnoreSessionScopedSseEvent } from "../src/lib/sessionEventGuard"
import { createStreamingDeltaStore } from "../src/lib/streamingDeltaBuffer"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"

function createMemoryStorage() {
  const backing = new Map<string, string>()
  return {
    backing,
    getItem(key: string) {
      return backing.has(key) ? backing.get(key)! : null
    },
    setItem(key: string, value: string) {
      backing.set(key, String(value))
    },
    removeItem(key: string) {
      backing.delete(key)
    },
  }
}

function createMockSseHarness() {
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
    const rec = {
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
        if (!rec.closed) {
          rec.closed = true
          activeCount -= 1
        }
      },
    }
    rec.es = es
    sources.push(rec)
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

describe("W17 T30 quantitative performance, SSE isolation, and restoration invariants", () => {
  test("maintains exactly 1 active SSE subscription across 5 disconnect/reconnect cycles with 0 cross-project leakage", () => {
    const sse = createMockSseHarness()
    const pendingTimers: Array<() => void> = []
    const delivered: Array<{ seq: number; projectId?: string; eventType: string }> = []
    const statuses: string[] = []

    const handle = openCenterSseSubscription(
      {
        fetchFn: async () => new Response(""),
        eventSourceFactory: sse.factory,
        setTimeoutFn: (cb) => {
          pendingTimers.push(cb)
          return pendingTimers.length as unknown as ReturnType<typeof setTimeout>
        },
        clearTimeoutFn: () => {},
        getAccessToken: () => "",
        getTenantId: () => "tenant-pilot",
        buildStreamUrl: ({ afterSeq, projectId }) =>
          `http://127.0.0.1:8080/api/harness/events/stream?afterSeq=${afterSeq ?? 0}&projectId=${projectId ?? ""}`,
      },
      {
        projectId: "proj-orders",
        tenantId: "tenant-pilot",
        preferEventSource: true,
        onEvent: (frame) => delivered.push({ seq: frame.seq, projectId: frame.scopeKey, eventType: frame.eventType }),
        onStatusChange: (status) => statuses.push(status),
      },
    )

    let seq = 1
    for (let cycle = 0; cycle < 5; cycle++) {
      const idx = sse.sources.length - 1
      sse.sources[idx].es.onopen?.({})

      expect(sse.getActiveCount()).toBe(1)
      expect(sse.getMaxActiveCount()).toBe(1)
      expect(handle.getStats().activeConnections).toBe(1)

      // Emit cross-project & cross-tenant events on every reconnect cycle: MUST all be dropped
      sse.emit(idx, "task.updated", {
        tenantId: "tenant-pilot",
        projectId: `proj-foreign-${cycle}`,
        seq: seq + 100,
        entityType: "TASK",
        entityId: `foreign-${cycle}`,
        entityVersion: 1,
        payload: { secret: "must-not-leak" },
      })
      sse.emit(idx, "task.updated", {
        tenantId: "tenant-other",
        projectId: "proj-orders",
        seq: seq + 200,
        entityType: "TASK",
        entityId: `other-tenant-${cycle}`,
        entityVersion: 1,
        payload: {},
      })

      // Emit valid in-scope event
      sse.emit(idx, "task.updated", {
        tenantId: "tenant-pilot",
        projectId: "proj-orders",
        scopeKey: "proj-orders",
        seq,
        entityType: "TASK",
        entityId: "task-orders-1",
        entityVersion: cycle + 1,
        payload: { cycle },
      })
      seq += 1

      // Simulate server disconnect -> reconnect timer fires
      sse.sources[idx].es.onerror?.(new Error(`disconnect-${cycle}`))
      expect(sse.getActiveCount()).toBe(0)
      const reconnectCb = pendingTimers.pop()
      expect(reconnectCb).toBeDefined()
      reconnectCb?.()
    }

    // Final cycle open check: still strictly 1 active connection
    const lastIdx = sse.sources.length - 1
    sse.sources[lastIdx].es.onopen?.({})
    expect(sse.getActiveCount()).toBe(1)
    expect(sse.getMaxActiveCount()).toBe(1)
    expect(handle.getStats().activeConnections).toBe(1)
    expect(handle.getStats().droppedCrossProjectCount).toBe(10)
    expect(delivered.length).toBe(5)
    expect(delivered.map((d) => d.seq)).toEqual([1, 2, 3, 4, 5])
    expect(statuses).toContain("connected")

    // Session-level SSE guard also blocks 100% of foreign session streaming events
    for (const evt of ["assistant.delta", "thinking.delta", "turn.started", "turn.completed", "tool.started"]) {
      expect(shouldIgnoreSessionScopedSseEvent(evt, { sessionId: "sess-foreign" }, "sess-active")).toBe(true)
      expect(shouldIgnoreSessionScopedSseEvent(evt, { sessionId: "sess-active" }, "sess-active")).toBe(false)
    }

    handle.close()
    expect(sse.getActiveCount()).toBe(0)
    expect(handle.getStats().activeConnections).toBe(0)
  })

  test("restores project-scoped drafts across reload and preserves reading scroll position during active streaming", () => {
    const storage = createMemoryStorage()
    const scopeAlpha: ProjectScopeTuple = {
      centerId: "hub-1",
      tenantId: "tenant-pilot",
      projectId: "proj-orders",
      workspacePath: "/work/orders",
    }
    const scopeBeta: ProjectScopeTuple = {
      centerId: "hub-1",
      tenantId: "tenant-pilot",
      projectId: "proj-billing",
      workspacePath: "/work/billing",
    }

    // Pre-reload draft writes
    const storeBeforeReload = new ProjectScopedDraftStore(storage)
    storeBeforeReload.setDraft(scopeAlpha, "Check composite index CONCURRENTLY on orders(user_id, created_at)")
    storeBeforeReload.setDraft(scopeBeta, "Verify billing invoice retry")
    expect(storage.getItem(CENTER_DRAFTS_STORAGE_KEY)).toContain("CONCURRENTLY")

    // Simulated page reload -> hydrate fresh store from persisted storage
    const storeAfterReload = new ProjectScopedDraftStore(storage)
    expect(storeAfterReload.getDraft(scopeAlpha)).toBe(
      "Check composite index CONCURRENTLY on orders(user_id, created_at)",
    )
    expect(storeAfterReload.getDraft(scopeBeta)).toBe("Verify billing invoice retry")

    // Reading scroll position stays pinned where the reader scrolled up during 50 streaming updates
    const viewport: ScrollContainerLike = {
      scrollTop: 1800,
      scrollHeight: 2400,
      clientHeight: 600,
    }
    let nowMs = 1_000
    const scrollCtrl = createSmartScrollPinningController({
      getElement: () => viewport,
      now: () => nowMs,
      scheduleFrame: (cb) => cb(),
    })

    // User scrolls up to reading offset 420
    viewport.scrollTop = 420
    scrollCtrl.handleWheel(-120, nowMs)
    scrollCtrl.handleScroll(nowMs)
    expect(scrollCtrl.isPinned()).toBe(false)

    // 50 streaming turns grow scrollHeight; reader position MUST remain at 420
    for (let i = 0; i < 50; i++) {
      nowMs += 40
      viewport.scrollHeight += 64
      const snapped = scrollCtrl.snapToBottomIfPinned(nowMs)
      expect(snapped).toBe(false)
      expect(viewport.scrollTop).toBe(420)
    }

    // Persist reading offset across simulated reload and restore verbatim
    storage.setItem("ai4j:t30:scrollTop:proj-orders", String(viewport.scrollTop))
    const restoredViewport: ScrollContainerLike = {
      scrollTop: Number(storage.getItem("ai4j:t30:scrollTop:proj-orders") || "0"),
      scrollHeight: viewport.scrollHeight,
      clientHeight: 600,
    }
    expect(restoredViewport.scrollTop).toBe(420)
  })

  test("bounds listener, overlay buffer, and scoped cache growth across 50 streaming turns and 20 project switches", () => {
    let scheduledCb: (() => void) | null = null
    let nextHandle = 1
    const store = createStreamingDeltaStore({
      schedule: (cb) => {
        scheduledCb = cb
        return nextHandle++
      },
      cancel: () => {
        scheduledCb = null
      },
    })

    // 50 consecutive streaming turns with rapid token bursts
    for (let turn = 0; turn < 50; turn++) {
      const turnId = `turn-${turn}-a`
      let notifications = 0
      const unsub = store.subscribeTurn(turnId, () => {
        notifications += 1
      })
      for (let tok = 0; tok < 20; tok++) {
        store.pushDelta(turnId, "text", `token-${turn}-${tok} `)
      }
      // Coalesced into a single scheduled flush!
      scheduledCb?.()
      expect(notifications).toBe(1)
      const drained = store.drainTurn(turnId)
      expect(drained.length).toBe(1)
      expect(drained[0].text).toContain(`token-${turn}-19`)
      unsub()
    }

    const metrics = store.getMetrics()
    expect(metrics.pushedEvents).toBe(1000)
    expect(metrics.flushes).toBe(50)
    expect(metrics.activeOverlayTurns).toBe(0)
    expect(store.hasPendingOrOverlay()).toBe(false)

    // 20 consecutive project/panel switches -> bounded cache & disposed slot owners
    const bodyCache = new CenterScopedBodyCache()
    const slotRegistry = new UiSlotRegistry()
    let prevScope: ProjectScopeTuple | null = null

    for (let sw = 0; sw < 20; sw++) {
      const nextScope: ProjectScopeTuple = {
        centerId: "hub-1",
        tenantId: "tenant-pilot",
        projectId: `proj-${sw}`,
        workspacePath: `/work/proj-${sw}`,
      }
      if (prevScope) {
        bodyCache.purgeScope(prevScope)
        slotRegistry.disposeOwner(`panel:${prevScope.projectId}`)
      }
      store.resetEpoch()
      bodyCache.set(nextScope, "tasks", [
        { taskId: `t-${sw}-1`, scopeKey: nextScope.projectId, title: `Task ${sw}` },
        { taskId: `t-${sw}-2`, scopeKey: nextScope.projectId, title: `Task ${sw} B` },
      ])
      slotRegistry.createScopedApi(`panel:${nextScope.projectId}`).registerList("turn.footer", {
        id: `slot-${sw}`,
        render: () => null,
      })
      expect(bodyCache.sizeForScope(nextScope)).toBe(2)
      prevScope = nextScope
    }

    // After 20 switches, only the final project scope & slot remain live
    expect(bodyCache.sizeForScope({ centerId: "hub-1", tenantId: "tenant-pilot", projectId: "proj-0", workspacePath: "/work/proj-0" })).toBe(0)
    expect(bodyCache.sizeForScope({ centerId: "hub-1", tenantId: "tenant-pilot", projectId: "proj-19", workspacePath: "/work/proj-19" })).toBe(2)
    expect(slotRegistry.getList("turn.footer").length).toBe(1)
    expect(store.getMetrics().activeOverlayTurns).toBe(0)
  })
})

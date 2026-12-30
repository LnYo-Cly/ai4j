import { type CenterApiError, type CenterSseEventFrame, type CenterSseStatus, parseCenterApiError } from "./centerTypes"
import { drainSseBuffer, type ParsedSseMessage } from "./http"

export { drainSseBuffer, type ParsedSseMessage }

export const CENTER_M2_SSE_EVENTS = [
  "execution.dispatched", "review.dispatched", "dispatch.recovered", "peer.message_received", "package.installed",
] as const

export const CENTER_NAMED_SSE_EVENTS = [
  "harness.event", "resync_required", "work.created", "work.updated", "work.task_attached",
  "task.created", "task.updated", "task.transitioned", "task.completed",
  "execution.created", "execution.updated", "execution.claimed",
  "execution.cancelled", "execution.requeued", "execution.reconciled",
  "execution.runtime_report",
  "steer.injected", "steer.applied", "steer.rejected", "steer.cancelled",
  "edge.cancel_requested", "edge.cancel_applied_direct", "edge.control_acked",
  "escalation.created", "escalation.answered", "escalation.followed_up",
  "submission.created", "submission.git_metadata_updated", "review.recorded", "execution_review.recorded", "consent.recorded",
  "fact.created", "fact.invalidated", "decision.created", "decision.resolved",
  "peer.message_received", "peer.message_acked", "peer.message_replied",
  "task.doc_synced", "wait.cancelled",
  "fleet.node_enrolled", "fleet.node_approved", "fleet.node_draining", "fleet.node_revoked",
  "fleet.node_capability_heartbeat",
  ...CENTER_M2_SSE_EVENTS,
]

const UNRESUMABLE_ERROR_CODES = new Set([
  "RESYNC_REQUIRED", "CURSOR_EXPIRED", "UNRESUMABLE_CURSOR", "SEQUENCE_GAP", "HTTP_410",
])

export type CenterSseResyncReason = "http_410" | "resync_required" | "sequence_gap" | "unresumable_cursor"

export interface CenterSseSnapshotWatermark {
  lastSeq?: number
  entityVersions?: Record<string, number>
}

export interface CenterSseResyncDetail {
  lastSeq: number
  incomingSeq?: number
  status?: number
  projectId?: string
}

export interface CenterSseCrossProjectDrop {
  expectedProjectId?: string
  expectedTenantId?: string
  frameProjectId?: string
  frameTenantId?: string
  eventType: string
  seq: number
  droppedCount: number
}

export interface CenterSseStaleDrop {
  reason: "seq_regression" | "entity_version_regression"
  seq: number
  lastSeq: number
  entityKey?: string
  entityVersion?: number
  seenVersion?: number
  droppedCount: number
}

export interface CenterSseSubscriptionStats {
  lastSeq: number
  activeConnections: number
  droppedCrossProjectCount: number
  droppedStaleCount: number
  resyncCount: number
}

export interface EventSourceLike {
  addEventListener(type: string, listener: (ev: { data?: string; lastEventId?: string }) => void): void
  onerror: ((ev: unknown) => void) | null
  onopen: ((ev: unknown) => void) | null
  close(): void
}

export interface CenterSseSubscriptionOptions {
  projectId?: string
  tenantId?: string
  afterSeq?: number
  limit?: number
  preferEventSource?: boolean
  minReconnectMs?: number
  maxReconnectMs?: number
  onEvent: (frame: CenterSseEventFrame) => void
  onStatusChange?: (status: CenterSseStatus) => void
  onError?: (err: Error) => void
  onCrossProjectDrop?: (info: CenterSseCrossProjectDrop) => void
  onStaleEventDrop?: (info: CenterSseStaleDrop) => void
  onRequireSnapshotResync?: (
    reason: CenterSseResyncReason,
    detail: CenterSseResyncDetail,
  ) => Promise<CenterSseSnapshotWatermark | void> | CenterSseSnapshotWatermark | void
}

export interface CenterSseSubscriptionHandle {
  close(): void
  getLastSeq(): number
  getStats(): CenterSseSubscriptionStats
  applySnapshotWatermark(watermark: CenterSseSnapshotWatermark): void
}

export interface CenterSseRuntimeDeps {
  fetchFn: typeof fetch
  eventSourceFactory?: (url: string) => EventSourceLike
  setTimeoutFn: (cb: () => void, ms: number) => ReturnType<typeof setTimeout>
  clearTimeoutFn: (id: ReturnType<typeof setTimeout>) => void
  hasDaemonSession?: () => boolean
  getAccessToken: () => string
  getTenantId: () => string
  buildStreamUrl: (opts: { afterSeq?: number; limit?: number; ticket?: string; projectId?: string }) => string
  requestSseTicket?: () => Promise<string | null>
}

function nonEmptyStr(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined
  const trimmed = value.trim()
  return trimmed.length > 0 ? trimmed : undefined
}

function normalizeProjectToken(raw: string): string {
  const trimmed = raw.trim().toLowerCase()
  return trimmed.startsWith("project:") ? trimmed.slice("project:".length).trim() : trimmed
}

function matchesProjectScope(expected: string, actual: string): boolean {
  const expRaw = expected.trim().toLowerCase()
  const actRaw = actual.trim().toLowerCase()
  if (expRaw === actRaw) return true
  return normalizeProjectToken(expRaw) === normalizeProjectToken(actRaw)
}

function extractFrameProjectId(
  parsed: Record<string, unknown>,
  payload: Record<string, unknown>,
): string | undefined {
  return (
    nonEmptyStr(parsed.projectId) ??
    nonEmptyStr(parsed.scopeKey) ??
    nonEmptyStr(payload.projectId) ??
    nonEmptyStr(payload.scopeKey)
  )
}

function resolveEntityKey(entityType: unknown, entityId: unknown): string {
  const id = nonEmptyStr(entityId)
  if (!id) return ""
  const type = nonEmptyStr(entityType) ?? "entity"
  return `${type}:${id}`
}

function isUnresumableApiError(err: unknown): { unresumable: boolean; status?: number; reason: CenterSseResyncReason } {
  const apiErr = err as Partial<CenterApiError> | undefined
  const status = typeof apiErr?.status === "number" ? apiErr.status : undefined
  const code = typeof apiErr?.errorCode === "string" ? apiErr.errorCode.trim().toUpperCase() : ""
  if (status === 410) return { unresumable: true, status, reason: "http_410" }
  if (code && UNRESUMABLE_ERROR_CODES.has(code)) {
    return {
      unresumable: true,
      status,
      reason: code === "SEQUENCE_GAP" ? "sequence_gap" : code === "RESYNC_REQUIRED" ? "resync_required" : "unresumable_cursor",
    }
  }
  return { unresumable: false, status, reason: "unresumable_cursor" }
}

export function openCenterSseSubscription(
  deps: CenterSseRuntimeDeps,
  options: CenterSseSubscriptionOptions,
): CenterSseSubscriptionHandle {
  let closed = false
  let lastSeq = typeof options.afterSeq === "number" && options.afterSeq > 0 ? options.afterSeq : 0
  let attempt = 0
  let hasConnectedOnce = false
  let awaitingReconnectFirstFrame = false
  let reconnectTimer: ReturnType<typeof setTimeout> | null = null
  let activeAbort: AbortController | null = null
  let activeEventSource: EventSourceLike | null = null
  let activeConnections = 0
  let droppedCrossProjectCount = 0
  let droppedStaleCount = 0
  let resyncCount = 0
  let resyncInFlight = false
  const seenEntityVersions = new Map<string, number>()

  const expectedProjectId = nonEmptyStr(options.projectId)
  const expectedTenantId = nonEmptyStr(options.tenantId)
  const minMs = options.minReconnectMs ?? 600
  const maxMs = options.maxReconnectMs ?? 15_000

  const applySnapshotWatermark = (watermark: CenterSseSnapshotWatermark | null | undefined) => {
    if (!watermark || typeof watermark !== "object") return
    if (typeof watermark.lastSeq === "number" && Number.isFinite(watermark.lastSeq) && watermark.lastSeq > lastSeq) {
      lastSeq = watermark.lastSeq
    }
    if (watermark.entityVersions && typeof watermark.entityVersions === "object") {
      for (const [key, version] of Object.entries(watermark.entityVersions)) {
        if (typeof version !== "number" || !Number.isFinite(version)) continue
        const prev = seenEntityVersions.get(key)
        if (prev === undefined || version > prev) {
          seenEntityVersions.set(key, version)
        }
      }
    }
  }

  const triggerSnapshotResync = async (reason: CenterSseResyncReason, detail: CenterSseResyncDetail) => {
    if (closed || !options.onRequireSnapshotResync || resyncInFlight) return
    resyncInFlight = true
    resyncCount += 1
    try {
      const watermark = await options.onRequireSnapshotResync(reason, detail)
      if (!closed && watermark) applySnapshotWatermark(watermark)
    } catch (err) {
      options.onError?.(err instanceof Error ? err : new Error(String(err)))
    } finally {
      resyncInFlight = false
    }
  }

  const cleanupActiveTransport = () => {
    if (activeAbort) {
      try { activeAbort.abort() } catch { /* ignore */ }
      activeAbort = null
    }
    if (activeEventSource) {
      const prevEs = activeEventSource
      activeEventSource = null
      try { prevEs.close() } catch { /* ignore */ }
    }
    activeConnections = 0
  }

  const emitFrame = (eventName: string, rawData: string, rawId?: string) => {
    if (closed || !rawData) return
    try {
      const rawParsed = JSON.parse(rawData) as Record<string, unknown>
      if (!rawParsed || typeof rawParsed !== "object" || Array.isArray(rawParsed)) return
      const p = rawParsed as Partial<CenterSseEventFrame> & Record<string, unknown>
      const payload =
        p.payload && typeof p.payload === "object" && !Array.isArray(p.payload)
          ? (p.payload as Record<string, unknown>)
          : {}
      const eventType = typeof p.eventType === "string" ? p.eventType : eventName || "harness.event"
      const seqFromId = rawId && /^\d+$/.test(rawId.trim()) ? Number(rawId.trim()) : 0
      const seq = typeof p.seq === "number" && p.seq > 0 ? p.seq : seqFromId

      // 1. Tenant & project scope isolation (zero cross-project bleed)
      const effectiveTenant = expectedTenantId ?? nonEmptyStr(deps.getTenantId())
      const frameTenantId = nonEmptyStr(p.tenantId)
      if (effectiveTenant && frameTenantId && frameTenantId !== effectiveTenant) {
        droppedCrossProjectCount += 1
        options.onCrossProjectDrop?.({
          expectedProjectId,
          expectedTenantId: effectiveTenant,
          frameProjectId: extractFrameProjectId(rawParsed, payload),
          frameTenantId,
          eventType,
          seq,
          droppedCount: droppedCrossProjectCount,
        })
        return
      }

      const isResyncControl =
        eventName === "resync_required" ||
        eventType === "resync_required" ||
        payload.resyncRequired === true ||
        payload.unresumable === true ||
        payload.cursorExpired === true

      const frameProjectId = extractFrameProjectId(rawParsed, payload)
      if (expectedProjectId) {
        const isConnectedControl = eventName === "connected" && eventType === "connected" && !frameProjectId
        const isStreamLevelResync = isResyncControl && !frameProjectId
        if (!isConnectedControl && !isStreamLevelResync && (!frameProjectId || !matchesProjectScope(expectedProjectId, frameProjectId))) {
          droppedCrossProjectCount += 1
          options.onCrossProjectDrop?.({
            expectedProjectId,
            expectedTenantId: effectiveTenant,
            frameProjectId,
            frameTenantId,
            eventType,
            seq,
            droppedCount: droppedCrossProjectCount,
          })
          return
        }
      }

      // 2. Explicit resync / unresumable cursor signal from server
      if (isResyncControl) {
        awaitingReconnectFirstFrame = false
        void triggerSnapshotResync("resync_required", {
          lastSeq,
          incomingSeq: seq > 0 ? seq : undefined,
          projectId: expectedProjectId,
        })
        return
      }

      // 3. Strict monotonic cursorSeq guard BEFORE clearing reconnect gap flag
      if (seq > 0 && seq <= lastSeq) {
        droppedStaleCount += 1
        options.onStaleEventDrop?.({
          reason: "seq_regression",
          seq,
          lastSeq,
          droppedCount: droppedStaleCount,
        })
        return
      }

      // 4. Reconnect sequence gap detection -> trigger authoritative snapshot resync
      if (awaitingReconnectFirstFrame && seq > lastSeq) {
        awaitingReconnectFirstFrame = false
        if (lastSeq > 0 && seq > lastSeq + 1 && options.onRequireSnapshotResync) {
          void triggerSnapshotResync("sequence_gap", {
            lastSeq,
            incomingSeq: seq,
            projectId: expectedProjectId,
          })
        }
      }

      // 5. Strict monotonic per-entity entityVersion guard (UI state never regresses)
      const entityKey = resolveEntityKey(p.entityType, p.entityId)
      const entityVersion = typeof p.entityVersion === "number" ? p.entityVersion : undefined
      if (entityKey && entityVersion !== undefined) {
        const seenVersion = seenEntityVersions.get(entityKey)
        if (seenVersion !== undefined && entityVersion < seenVersion) {
          droppedStaleCount += 1
          options.onStaleEventDrop?.({
            reason: "entity_version_regression",
            seq,
            lastSeq,
            entityKey,
            entityVersion,
            seenVersion,
            droppedCount: droppedStaleCount,
          })
          return
        }
        if (seenVersion === undefined || entityVersion > seenVersion) {
          seenEntityVersions.set(entityKey, entityVersion)
        }
      }

      if (seq > lastSeq) lastSeq = seq

      options.onEvent({
        tenantId: frameTenantId ?? deps.getTenantId(),
        seq,
        eventId: typeof p.eventId === "string" ? p.eventId : rawId || `seq-${seq}`,
        entityType: p.entityType ?? null,
        entityId: p.entityId ?? null,
        eventType,
        entityVersion,
        writerEpoch: typeof p.writerEpoch === "number" ? p.writerEpoch : undefined,
        actor: p.actor ?? null,
        timestampEpochMs: typeof p.timestampEpochMs === "number" ? p.timestampEpochMs : Date.now(),
        payload,
      })
    } catch { /* ignore malformed frame */ }
  }

  const scheduleReconnect = (err?: Error) => {
    if (closed) return
    cleanupActiveTransport()
    if (err) options.onError?.(err)
    options.onStatusChange?.("reconnecting")
    if (reconnectTimer !== null) {
      deps.clearTimeoutFn(reconnectTimer)
      reconnectTimer = null
    }
    const delay = Math.min(maxMs, Math.round(minMs * Math.pow(1.8, Math.min(attempt, 8))))
    attempt += 1
    reconnectTimer = deps.setTimeoutFn(() => {
      reconnectTimer = null
      if (!closed) void connect()
    }, delay)
  }

  const connectViaEventSource = async (): Promise<boolean> => {
    if (!deps.eventSourceFactory) return false
    let ticket: string | undefined
    if ((deps.getAccessToken() || deps.hasDaemonSession?.()) && deps.requestSseTicket) {
      try {
        const issued = await deps.requestSseTicket()
        if (closed) return true
        if (!issued?.trim()) return false
        ticket = issued.trim()
      } catch { return false }
    }
    if (closed) return true
    cleanupActiveTransport()
    const es = deps.eventSourceFactory(
      deps.buildStreamUrl({
        afterSeq: lastSeq > 0 ? lastSeq : options.afterSeq,
        limit: options.limit,
        ticket,
        ...(expectedProjectId ? { projectId: expectedProjectId } : {}),
      }),
    )
    activeEventSource = es
    activeConnections = 1
    const markConnected = () => {
      if (closed || activeEventSource !== es) return
      if (hasConnectedOnce && lastSeq > 0) awaitingReconnectFirstFrame = true
      hasConnectedOnce = true
      attempt = 0
      options.onStatusChange?.("connected")
    }
    es.onopen = markConnected
    es.addEventListener("connected", (ev) => {
      if (closed || activeEventSource !== es) return
      markConnected()
      if (ev.data) emitFrame("connected", ev.data, ev.lastEventId)
    })
    es.addEventListener("message", (ev) => {
      if (closed || activeEventSource !== es) return
      if (ev.data) emitFrame("harness.event", ev.data, ev.lastEventId)
    })
    for (const namedType of CENTER_NAMED_SSE_EVENTS) {
      es.addEventListener(namedType, (ev) => {
        if (closed || activeEventSource !== es) return
        if (ev.data) emitFrame(namedType, ev.data, ev.lastEventId)
      })
    }
    es.onerror = () => {
      if (closed || activeEventSource !== es) return
      cleanupActiveTransport()
      scheduleReconnect(new Error("SSE EventSource connection interrupted"))
    }
    return true
  }

  const connectViaFetch = async () => {
    cleanupActiveTransport()
    const controller = new AbortController()
    activeAbort = controller
    activeConnections = 1
    let ticket: string | undefined
    if (!deps.getAccessToken() && deps.hasDaemonSession?.()) {
      try {
        ticket = (await deps.requestSseTicket?.()) || undefined
        if (!ticket) throw new Error("HUB_AUTH_REQUIRED")
        if (closed) return
      } catch (err) { scheduleReconnect(err instanceof Error ? err : new Error(String(err))); return }
    }
    const url = deps.buildStreamUrl({
      ...(ticket ? { ticket } : {}),
      afterSeq: lastSeq > 0 ? lastSeq : options.afterSeq,
      limit: options.limit,
      ...(expectedProjectId ? { projectId: expectedProjectId } : {}),
    })
    const token = deps.getAccessToken()
    const tenantId = expectedTenantId ?? deps.getTenantId()
    const headers: Record<string, string> = {
      Accept: "text/event-stream",
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(tenantId ? { "X-Ai4j-Tenant-Id": tenantId } : {}),
      ...(expectedProjectId ? { "X-Ai4j-Project-Id": expectedProjectId } : {}),
      ...(lastSeq > 0 ? { "Last-Event-ID": String(lastSeq) } : {}),
    }
    try {
      const res = await deps.fetchFn(url, { method: "GET", headers, signal: controller.signal })
      if (!res.ok) {
        const text = await res.text().catch(() => "")
        let parsed: unknown = text
        try { parsed = text ? JSON.parse(text) : text } catch { /* keep text */ }
        throw parseCenterApiError(res.status, parsed, res.statusText)
      }
      if (hasConnectedOnce && lastSeq > 0) awaitingReconnectFirstFrame = true
      hasConnectedOnce = true
      attempt = 0
      options.onStatusChange?.("connected")
      if (!res.body) {
        scheduleReconnect()
        return
      }
      const reader = res.body.getReader()
      const decoder = new TextDecoder()
      let buffer = ""
      while (!closed && activeAbort === controller) {
        const { done, value } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        const drained = drainSseBuffer(buffer)
        buffer = drained.remainder
        for (const ev of drained.events) emitFrame(ev.event, ev.data, ev.id)
      }
      if (!closed && activeAbort === controller) scheduleReconnect()
    } catch (err) {
      if (closed || controller.signal.aborted || activeAbort !== controller) return
      const unresumable = isUnresumableApiError(err)
      if (unresumable.unresumable) {
        await triggerSnapshotResync(unresumable.reason, {
          lastSeq,
          status: unresumable.status,
          projectId: expectedProjectId,
        })
      }
      scheduleReconnect(err instanceof Error ? err : new Error(String(err)))
    } finally {
      if (activeAbort === controller) {
        activeAbort = null
        activeConnections = 0
      }
    }
  }

  const connect = async () => {
    if (closed) return
    options.onStatusChange?.(attempt === 0 ? "connecting" : "reconnecting")
    if (options.preferEventSource && (await connectViaEventSource())) return
    if (!closed) await connectViaFetch()
  }

  void connect()

  return {
    close: () => {
      closed = true
      if (reconnectTimer !== null) {
        deps.clearTimeoutFn(reconnectTimer)
        reconnectTimer = null
      }
      cleanupActiveTransport()
      options.onStatusChange?.("disconnected")
    },
    getLastSeq: () => lastSeq,
    getStats: () => ({
      lastSeq,
      activeConnections,
      droppedCrossProjectCount,
      droppedStaleCount,
      resyncCount,
    }),
    applySnapshotWatermark,
  }
}

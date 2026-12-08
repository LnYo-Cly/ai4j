/**
 * Tenant-isolated SSE live stream transport and pure frame parser for
 * `HarnessCenterClient` (`GET ${basePath}/events/stream`).
 *
 * Pure API module: MUST NOT import `@/components/*` or `@/App`.
 */

import {
  type CenterSseEventFrame,
  type CenterSseStatus,
  parseCenterApiError,
} from "./centerTypes"

export const CENTER_M2_SSE_EVENTS = [
  "execution.dispatched",
  "review.dispatched",
  "dispatch.recovered",
  "peer.message_received",
  "package.installed",
] as const

export interface EventSourceLike {
  addEventListener(
    type: string,
    listener: (ev: { data?: string; lastEventId?: string }) => void,
  ): void
  onerror: ((ev: unknown) => void) | null
  onopen: ((ev: unknown) => void) | null
  close(): void
}

export interface CenterSseSubscriptionOptions {
  afterSeq?: number
  limit?: number
  preferEventSource?: boolean
  minReconnectMs?: number
  maxReconnectMs?: number
  onEvent: (frame: CenterSseEventFrame) => void
  onStatusChange?: (status: CenterSseStatus) => void
  onError?: (err: Error) => void
}

export interface CenterSseSubscriptionHandle {
  close(): void
  getLastSeq(): number
}

export interface ParsedSseMessage {
  id?: string
  event: string
  data: string
}

export interface CenterSseRuntimeDeps {
  fetchFn: typeof fetch
  eventSourceFactory?: (url: string) => EventSourceLike
  setTimeoutFn: (cb: () => void, ms: number) => ReturnType<typeof setTimeout>
  clearTimeoutFn: (id: ReturnType<typeof setTimeout>) => void
  getAccessToken: () => string
  getTenantId: () => string
  buildStreamUrl: (opts: { afterSeq?: number; limit?: number; ticket?: string }) => string
  requestSseTicket?: () => Promise<string | null>
}

/**
 * Pure incremental SSE frame parser handling LF & CRLF delimiters and multi-line `data:` blocks.
 */
export function drainSseBuffer(raw: string): { events: ParsedSseMessage[]; remainder: string } {
  const normalized = raw.replace(/\r\n/g, "\n")
  const chunks = normalized.split("\n\n")
  const remainder = chunks.pop() ?? ""
  const events: ParsedSseMessage[] = []

  for (const chunk of chunks) {
    if (!chunk.trim()) continue
    let id: string | undefined
    let event = "harness.event"
    const dataLines: string[] = []
    for (const line of chunk.split("\n")) {
      if (!line || line.startsWith(":")) continue
      const colonIdx = line.indexOf(":")
      const field = colonIdx >= 0 ? line.slice(0, colonIdx).trim() : line.trim()
      let value = colonIdx >= 0 ? line.slice(colonIdx + 1) : ""
      if (value.startsWith(" ")) value = value.slice(1)
      if (field === "id") id = value
      else if (field === "event") event = value || "harness.event"
      else if (field === "data") dataLines.push(value)
    }
    if (dataLines.length > 0) {
      events.push({ id, event, data: dataLines.join("\n") })
    }
  }
  return { events, remainder }
}

/**
 * Opens a tenant-isolated SSE subscription with automatic exponential backoff reconnect
 * and monotonic `Last-Event-ID` / `afterSeq` resumption.
 */
export function openCenterSseSubscription(
  deps: CenterSseRuntimeDeps,
  options: CenterSseSubscriptionOptions,
): CenterSseSubscriptionHandle {
  let closed = false
  let lastSeq = typeof options.afterSeq === "number" && options.afterSeq > 0 ? options.afterSeq : 0
  let attempt = 0
  let reconnectTimer: ReturnType<typeof setTimeout> | null = null
  let activeAbort: AbortController | null = null
  let activeEventSource: EventSourceLike | null = null

  const minMs = options.minReconnectMs ?? 600
  const maxMs = options.maxReconnectMs ?? 15_000

  const emitFrame = (eventName: string, rawData: string, rawId?: string) => {
    if (!rawData) return
    try {
      const parsed = JSON.parse(rawData) as Partial<CenterSseEventFrame>
      const seqFromId = rawId && /^\d+$/.test(rawId.trim()) ? Number(rawId.trim()) : 0
      const seq = typeof parsed.seq === "number" && parsed.seq > 0 ? parsed.seq : seqFromId
      if (seq > lastSeq) lastSeq = seq
      const frame: CenterSseEventFrame = {
        tenantId: typeof parsed.tenantId === "string" ? parsed.tenantId : deps.getTenantId(),
        seq,
        eventId: typeof parsed.eventId === "string" ? parsed.eventId : rawId || `seq-${seq}`,
        entityType: parsed.entityType ?? null,
        entityId: parsed.entityId ?? null,
        eventType: typeof parsed.eventType === "string" ? parsed.eventType : eventName || "harness.event",
        entityVersion: typeof parsed.entityVersion === "number" ? parsed.entityVersion : undefined,
        writerEpoch: typeof parsed.writerEpoch === "number" ? parsed.writerEpoch : undefined,
        actor: parsed.actor ?? null,
        timestampEpochMs:
          typeof parsed.timestampEpochMs === "number" ? parsed.timestampEpochMs : Date.now(),
        payload:
          parsed.payload && typeof parsed.payload === "object"
            ? (parsed.payload as Record<string, unknown>)
            : {},
      }
      options.onEvent(frame)
    } catch {
      // Ignore malformed heartbeat/comment frames
    }
  }

  const scheduleReconnect = (err?: Error) => {
    if (closed) return
    if (err) options.onError?.(err)
    options.onStatusChange?.("reconnecting")
    const delay = Math.min(maxMs, Math.round(minMs * Math.pow(1.8, Math.min(attempt, 8))))
    attempt += 1
    reconnectTimer = deps.setTimeoutFn(() => {
      reconnectTimer = null
      if (!closed) void connect()
    }, delay)
  }

  const connectViaEventSource = async (): Promise<boolean> => {
    const factory = deps.eventSourceFactory
    if (!factory) return false
    let ticket: string | undefined
    if (deps.getAccessToken() && deps.requestSseTicket) {
      try {
        const issued = await deps.requestSseTicket()
        if (closed) return true
        if (!issued || !issued.trim()) return false
        ticket = issued.trim()
      } catch {
        // Legacy server without /events/ticket or ticket failure: fall back to header-auth fetch SSE (never ?token=)
        return false
      }
    }
    if (closed) return true
    const url = deps.buildStreamUrl({
      afterSeq: lastSeq > 0 ? lastSeq : options.afterSeq,
      limit: options.limit,
      ticket,
    })
    const es = factory(url)
    activeEventSource = es
    es.onopen = () => {
      attempt = 0
      options.onStatusChange?.("connected")
    }
    es.addEventListener("connected", (ev) => {
      attempt = 0
      options.onStatusChange?.("connected")
      if (ev.data) emitFrame("connected", ev.data, ev.lastEventId)
    })
    es.addEventListener("message", (ev) => {
      if (ev.data) emitFrame("harness.event", ev.data, ev.lastEventId)
    })
    for (const namedType of [
      "harness.event",
      "work.created",
      "work.updated",
      "work.task_attached",
      "task.created",
      "task.updated",
      "task.transitioned",
      "task.completed",
      "execution.created",
      "execution.updated",
      "execution.claimed",
      "execution.cancelled",
      "execution.requeued",
      "execution.reconciled",
      "steer.injected",
      "steer.applied",
      "escalation.created",
      "escalation.answered",
      "submission.created",
      "review.recorded",
      "execution_review.recorded",
      "consent.recorded",
      "fleet.node_enrolled",
      "fleet.node_approved",
      "fleet.node_draining",
      "fleet.node_revoked",
      ...CENTER_M2_SSE_EVENTS,
    ]) {
      es.addEventListener(namedType, (ev) => {
        if (ev.data) emitFrame(namedType, ev.data, ev.lastEventId)
      })
    }
    es.onerror = () => {
      try {
        es.close()
      } catch {
        // ignore
      }
      activeEventSource = null
      scheduleReconnect(new Error("SSE EventSource connection interrupted"))
    }
    return true
  }

  const connectViaFetch = async () => {
    const controller = new AbortController()
    activeAbort = controller
    const url = deps.buildStreamUrl({
      afterSeq: lastSeq > 0 ? lastSeq : options.afterSeq,
      limit: options.limit,
    })
    const headers: Record<string, string> = { Accept: "text/event-stream" }
    const token = deps.getAccessToken()
    const tenantId = deps.getTenantId()
    if (token) headers.Authorization = `Bearer ${token}`
    if (tenantId) headers["X-Ai4j-Tenant-Id"] = tenantId
    if (lastSeq > 0) headers["Last-Event-ID"] = String(lastSeq)

    try {
      const res = await deps.fetchFn(url, { method: "GET", headers, signal: controller.signal })
      if (!res.ok) {
        const text = await res.text().catch(() => "")
        let parsed: unknown = text
        try {
          parsed = text ? JSON.parse(text) : text
        } catch {
          // keep text error
        }
        throw parseCenterApiError(res.status, parsed, res.statusText)
      }
      attempt = 0
      options.onStatusChange?.("connected")
      if (!res.body) {
        scheduleReconnect()
        return
      }
      const reader = res.body.getReader()
      const decoder = new TextDecoder()
      let buffer = ""
      while (!closed) {
        const { done, value } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        const drained = drainSseBuffer(buffer)
        buffer = drained.remainder
        for (const ev of drained.events) {
          emitFrame(ev.event, ev.data, ev.id)
        }
      }
      if (!closed) scheduleReconnect()
    } catch (err) {
      if (closed || controller.signal.aborted) return
      scheduleReconnect(err instanceof Error ? err : new Error(String(err)))
    } finally {
      if (activeAbort === controller) activeAbort = null
    }
  }

  const connect = async () => {
    if (closed) return
    options.onStatusChange?.(attempt === 0 ? "connecting" : "reconnecting")
    if (options.preferEventSource && (await connectViaEventSource())) {
      return
    }
    if (closed) return
    await connectViaFetch()
  }

  void connect()

  return {
    close: () => {
      closed = true
      if (reconnectTimer !== null) {
        deps.clearTimeoutFn(reconnectTimer)
        reconnectTimer = null
      }
      if (activeAbort) {
        activeAbort.abort()
        activeAbort = null
      }
      if (activeEventSource) {
        try {
          activeEventSource.close()
        } catch {
          // ignore
        }
        activeEventSource = null
      }
      options.onStatusChange?.("disconnected")
    },
    getLastSeq: () => lastSeq,
  }
}

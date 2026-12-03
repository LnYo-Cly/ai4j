import {
  appendTimelineDelta,
  deriveTurnTextFromTimeline,
} from "@/lib/trajectoryHydrator"
import type { ChatTurn } from "@/types"

export type StreamingDeltaKind = "text" | "thinking"

export interface StreamingOverlaySegment {
  kind: StreamingDeltaKind
  text: string
}

export interface StreamingTurnOverlay {
  turnId: string
  segments: StreamingOverlaySegment[]
  version: number
}

export interface StreamingScheduler {
  schedule: (cb: () => void) => number
  cancel: (handle: number) => void
}

interface PendingChunk {
  turnId: string
  kind: StreamingDeltaKind
  delta: string
}

export interface StreamingStoreMetrics {
  pushedEvents: number
  flushes: number
  activeOverlayTurns: number
}

export function createDefaultStreamingScheduler(): StreamingScheduler {
  let nextId = 1
  const handles = new Map<number, { kind: "raf" | "timeout"; raw: ReturnType<typeof setTimeout> | number }>()

  return {
    schedule(cb: () => void): number {
      const id = nextId++
      const canUseRaf =
        typeof window !== "undefined" &&
        typeof window.requestAnimationFrame === "function" &&
        (typeof document === "undefined" || !document.hidden)
      if (canUseRaf) {
        const raw = window.requestAnimationFrame(() => {
          handles.delete(id)
          cb()
        })
        handles.set(id, { kind: "raf", raw })
      } else {
        const raw = setTimeout(() => {
          handles.delete(id)
          cb()
        }, 16)
        handles.set(id, { kind: "timeout", raw })
      }
      return id
    },
    cancel(id: number): void {
      const entry = handles.get(id)
      if (!entry) return
      handles.delete(id)
      if (entry.kind === "raf" && typeof window !== "undefined" && typeof window.cancelAnimationFrame === "function") {
        window.cancelAnimationFrame(entry.raw as number)
      } else {
        clearTimeout(entry.raw as ReturnType<typeof setTimeout>)
      }
    },
  }
}

function appendOverlaySegment(
  segments: StreamingOverlaySegment[],
  kind: StreamingDeltaKind,
  delta: string,
): StreamingOverlaySegment[] {
  if (!delta) return segments
  const next = segments.slice()
  const last = next[next.length - 1]
  if (last && last.kind === kind) {
    next[next.length - 1] = { kind, text: last.text + delta }
  } else {
    next.push({ kind, text: delta })
  }
  return next
}

/**
 * Frame-batched SSE delta buffer and external store (`useSyncExternalStore` compatible).
 * Keeps high-frequency `assistant.delta` and `thinking.delta` bursts off the root `App.tsx`
 * state tree while guaranteeing synchronous drain before every structural turn boundary.
 */
export class StreamingDeltaStore {
  private readonly scheduler: StreamingScheduler
  private epoch = 0
  private pending: PendingChunk[] = []
  private scheduledHandle: number | null = null
  private overlays = new Map<string, StreamingTurnOverlay>()
  private turnListeners = new Map<string, Set<() => void>>()
  private anyListeners = new Set<() => void>()
  private pushedEvents = 0
  private flushes = 0

  constructor(scheduler?: StreamingScheduler) {
    this.scheduler = scheduler ?? createDefaultStreamingScheduler()
  }

  getEpoch(): number {
    return this.epoch
  }

  getMetrics(): StreamingStoreMetrics {
    return {
      pushedEvents: this.pushedEvents,
      flushes: this.flushes,
      activeOverlayTurns: this.overlays.size,
    }
  }

  hasPendingOrOverlay(): boolean {
    return this.pending.length > 0 || this.overlays.size > 0
  }

  pushDelta(
    turnId: string,
    kind: StreamingDeltaKind,
    delta: string,
    expectedEpoch?: number,
  ): void {
    if (!turnId || !delta) return
    if (expectedEpoch !== undefined && expectedEpoch !== this.epoch) return

    this.pushedEvents += 1
    const last = this.pending[this.pending.length - 1]
    if (last && last.turnId === turnId && last.kind === kind) {
      last.delta += delta
    } else {
      this.pending.push({ turnId, kind, delta })
    }

    if (this.scheduledHandle === null) {
      const scheduledEpoch = this.epoch
      this.scheduledHandle = this.scheduler.schedule(() => {
        this.scheduledHandle = null
        if (scheduledEpoch !== this.epoch) return
        this.flushPending()
      })
    }
  }

  /**
   * Synchronously flushes queued frame deltas into per-turn overlay snapshots and notifies
   * only listeners subscribed to the modified turns.
   */
  flushPending(): boolean {
    if (this.scheduledHandle !== null) {
      this.scheduler.cancel(this.scheduledHandle)
      this.scheduledHandle = null
    }
    if (this.pending.length === 0) return false

    const batch = this.pending
    this.pending = []
    this.flushes += 1

    const touchedTurns = new Set<string>()
    for (let i = 0; i < batch.length; i++) {
      const chunk = batch[i]
      const prev = this.overlays.get(chunk.turnId)
      const nextSegments = appendOverlaySegment(prev ? prev.segments : [], chunk.kind, chunk.delta)
      this.overlays.set(chunk.turnId, {
        turnId: chunk.turnId,
        segments: nextSegments,
        version: (prev?.version ?? 0) + 1,
      })
      touchedTurns.add(chunk.turnId)
    }

    touchedTurns.forEach((tid) => this.emitTurn(tid))
    this.emitAny()
    return true
  }

  /**
   * Synchronously flushes any queued deltas and drains the accumulated overlay for one turn
   * so callers can fold it atomically into committed `turns` state before boundary events.
   */
  drainTurn(turnId: string): StreamingOverlaySegment[] {
    if (!turnId) return []
    this.flushPending()
    const existing = this.overlays.get(turnId)
    if (!existing) return []
    this.overlays.delete(turnId)
    this.emitTurn(turnId)
    return existing.segments
  }

  /**
   * Synchronously flushes and drains all active turn overlays.
   */
  drainAll(): Map<string, StreamingOverlaySegment[]> {
    this.flushPending()
    const drained = new Map<string, StreamingOverlaySegment[]>()
    if (this.overlays.size === 0) return drained
    const touched: string[] = []
    this.overlays.forEach((overlay, turnId) => {
      drained.set(turnId, overlay.segments)
      touched.push(turnId)
    })
    this.overlays.clear()
    for (let i = 0; i < touched.length; i++) {
      this.emitTurn(touched[i])
    }
    return drained
  }

  /**
   * Discards both queued deltas and committed overlay for a specific turn (e.g. `turn.retry`
   * with `resetPartial: true`) without emitting them into committed state.
   */
  clearTurn(turnId: string): void {
    if (!turnId) return
    if (this.pending.length > 0) {
      this.pending = this.pending.filter((chunk) => chunk.turnId !== turnId)
      if (this.pending.length === 0 && this.scheduledHandle !== null) {
        this.scheduler.cancel(this.scheduledHandle)
        this.scheduledHandle = null
      }
    }
    if (this.overlays.delete(turnId)) {
      this.emitTurn(turnId)
    }
  }

  /**
   * Advances session epoch, cancels any pending animation frame, and discards all buffered
   * and overlaid streaming state so cross-session / post-reset leakage is impossible.
   */
  resetEpoch(): number {
    this.epoch += 1
    if (this.scheduledHandle !== null) {
      this.scheduler.cancel(this.scheduledHandle)
      this.scheduledHandle = null
    }
    this.pending = []
    if (this.overlays.size > 0) {
      const touched = Array.from(this.overlays.keys())
      this.overlays.clear()
      for (let i = 0; i < touched.length; i++) {
        this.emitTurn(touched[i])
      }
    }
    return this.epoch
  }

  getTurnOverlay(turnId: string | null): StreamingTurnOverlay | null {
    if (!turnId) return null
    return this.overlays.get(turnId) ?? null
  }

  subscribeTurn(turnId: string, listener: () => void): () => void {
    let set = this.turnListeners.get(turnId)
    if (!set) {
      set = new Set()
      this.turnListeners.set(turnId, set)
    }
    set.add(listener)
    return () => {
      const current = this.turnListeners.get(turnId)
      if (!current) return
      current.delete(listener)
      if (current.size === 0) {
        this.turnListeners.delete(turnId)
      }
    }
  }

  subscribeAny(listener: () => void): () => void {
    this.anyListeners.add(listener)
    return () => {
      this.anyListeners.delete(listener)
    }
  }

  private emitTurn(turnId: string): void {
    const listeners = this.turnListeners.get(turnId)
    if (!listeners || listeners.size === 0) return
    listeners.forEach((fn) => fn())
  }

  private emitAny(): void {
    if (this.anyListeners.size === 0) return
    this.anyListeners.forEach((fn) => fn())
  }
}

export function createStreamingDeltaStore(scheduler?: StreamingScheduler): StreamingDeltaStore {
  return new StreamingDeltaStore(scheduler)
}

export function applyStreamingSegmentsToTurn(
  turn: ChatTurn,
  segments: StreamingOverlaySegment[],
): ChatTurn {
  if (!segments || segments.length === 0) return turn
  let nextTimeline = turn.timeline
  let nextThinking = turn.thinking || ""
  let touchedText = false

  for (let i = 0; i < segments.length; i++) {
    const seg = segments[i]
    if (!seg.text) continue
    nextTimeline = appendTimelineDelta(nextTimeline, seg.kind, seg.text, turn.id)
    if (seg.kind === "thinking") {
      nextThinking += seg.text
    } else {
      touchedText = true
    }
  }

  if (nextTimeline === turn.timeline || !nextTimeline) return turn
  return {
    ...turn,
    timeline: nextTimeline,
    text: touchedText ? deriveTurnTextFromTimeline(nextTimeline) : turn.text,
    thinking: nextThinking,
  }
}

export function applyDrainedOverlaysToTurns(
  turns: ChatTurn[],
  drained: Map<string, StreamingOverlaySegment[]>,
): ChatTurn[] {
  if (drained.size === 0) return turns
  let changed = false
  const next = turns.map((turn) => {
    const segs = drained.get(turn.id)
    if (!segs || segs.length === 0) return turn
    const updated = applyStreamingSegmentsToTurn(turn, segs)
    if (updated !== turn) changed = true
    return updated
  })
  return changed ? next : turns
}

export function mergeTurnWithStreamingOverlay(
  turn: ChatTurn,
  overlay: StreamingTurnOverlay | null,
): ChatTurn {
  if (!overlay || overlay.segments.length === 0) return turn
  return applyStreamingSegmentsToTurn(turn, overlay.segments)
}

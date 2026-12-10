import { appendTimelineDelta, deriveTurnTextFromTimeline } from "@/lib/trajectoryHydrator"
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
export interface StreamingStoreMetrics {
  pushedEvents: number
  flushes: number
  activeOverlayTurns: number
}

interface PendingChunk {
  turnId: string
  kind: StreamingDeltaKind
  delta: string
}

export function createDefaultStreamingScheduler(): StreamingScheduler {
  let nextId = 1
  const cancels = new Map<number, () => void>()
  return {
    schedule(cb: () => void): number {
      const id = nextId++
      const run = () => {
        cancels.delete(id)
        cb()
      }
      const useRaf =
        typeof window !== "undefined" &&
        typeof window.requestAnimationFrame === "function" &&
        (typeof document === "undefined" || !document.hidden)
      const raw = useRaf ? window.requestAnimationFrame(run) : setTimeout(run, 16)
      cancels.set(id, useRaf ? () => window.cancelAnimationFrame?.(raw as number) : () => clearTimeout(raw))
      return id
    },
    cancel(id: number): void {
      const fn = cancels.get(id)
      if (!fn) return
      cancels.delete(id)
      fn()
    },
  }
}

function appendOverlaySegment(segments: StreamingOverlaySegment[], kind: StreamingDeltaKind, delta: string): StreamingOverlaySegment[] {
  if (!delta) return segments
  const next = segments.slice()
  const last = next[next.length - 1]
  if (last?.kind === kind) next[next.length - 1] = { kind, text: last.text + delta }
  else next.push({ kind, text: delta })
  return next
}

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

  getEpoch(): number { return this.epoch }
  getMetrics(): StreamingStoreMetrics {
    return { pushedEvents: this.pushedEvents, flushes: this.flushes, activeOverlayTurns: this.overlays.size }
  }
  hasPendingOrOverlay(): boolean { return this.pending.length > 0 || this.overlays.size > 0 }
  getTurnOverlay(turnId: string | null): StreamingTurnOverlay | null { return turnId ? (this.overlays.get(turnId) ?? null) : null }

  pushDelta(turnId: string, kind: StreamingDeltaKind, delta: string, expectedEpoch?: number): void {
    if (!turnId || !delta || (expectedEpoch !== undefined && expectedEpoch !== this.epoch)) return
    this.pushedEvents += 1
    const last = this.pending[this.pending.length - 1]
    if (last && last.turnId === turnId && last.kind === kind) last.delta += delta
    else this.pending.push({ turnId, kind, delta })
    if (this.scheduledHandle === null) {
      const scheduledEpoch = this.epoch
      this.scheduledHandle = this.scheduler.schedule(() => {
        this.scheduledHandle = null
        if (scheduledEpoch === this.epoch) this.flushPending()
      })
    }
  }

  flushPending(): boolean {
    this.cancelScheduled()
    if (this.pending.length === 0) return false
    const batch = this.pending
    this.pending = []
    this.flushes += 1
    const touched = new Set<string>()
    for (const chunk of batch) {
      const prev = this.overlays.get(chunk.turnId)
      this.overlays.set(chunk.turnId, {
        turnId: chunk.turnId,
        segments: appendOverlaySegment(prev ? prev.segments : [], chunk.kind, chunk.delta),
        version: (prev?.version ?? 0) + 1,
      })
      touched.add(chunk.turnId)
    }
    this.notifyTurns(touched)
    this.anyListeners.forEach((fn) => fn())
    return true
  }

  drainTurn(turnId: string): StreamingOverlaySegment[] {
    if (!turnId) return []
    this.flushPending()
    const existing = this.overlays.get(turnId)
    if (!existing) return []
    this.overlays.delete(turnId)
    this.notifyTurns([turnId])
    return existing.segments
  }

  drainAll(): Map<string, StreamingOverlaySegment[]> {
    this.flushPending()
    return this.clearOverlays()
  }

  clearTurn(turnId: string): void {
    if (!turnId) return
    if (this.pending.length > 0) {
      this.pending = this.pending.filter((chunk) => chunk.turnId !== turnId)
      if (this.pending.length === 0) this.cancelScheduled()
    }
    if (this.overlays.delete(turnId)) this.notifyTurns([turnId])
  }

  resetEpoch(): number {
    this.epoch += 1
    this.cancelScheduled()
    this.pending = []
    this.clearOverlays()
    return this.epoch
  }

  subscribeTurn(turnId: string, listener: () => void): () => void {
    const set = this.turnListeners.get(turnId) ?? new Set<() => void>()
    set.add(listener)
    this.turnListeners.set(turnId, set)
    return () => {
      set.delete(listener)
      if (set.size === 0) this.turnListeners.delete(turnId)
    }
  }

  subscribeAny(listener: () => void): () => void {
    this.anyListeners.add(listener)
    return () => { this.anyListeners.delete(listener) }
  }

  private cancelScheduled(): void {
    if (this.scheduledHandle === null) return
    this.scheduler.cancel(this.scheduledHandle)
    this.scheduledHandle = null
  }

  private clearOverlays(): Map<string, StreamingOverlaySegment[]> {
    const drained = new Map<string, StreamingOverlaySegment[]>()
    if (this.overlays.size === 0) return drained
    const touched = Array.from(this.overlays.keys())
    this.overlays.forEach((o, id) => drained.set(id, o.segments))
    this.overlays.clear()
    this.notifyTurns(touched)
    return drained
  }

  private notifyTurns(turnIds: Iterable<string>): void {
    for (const tid of turnIds) this.turnListeners.get(tid)?.forEach((fn) => fn())
  }
}

export const createStreamingDeltaStore = (scheduler?: StreamingScheduler): StreamingDeltaStore => new StreamingDeltaStore(scheduler)

export function applyStreamingSegmentsToTurn(turn: ChatTurn, segments: StreamingOverlaySegment[]): ChatTurn {
  if (!segments?.length) return turn
  let nextTimeline = turn.timeline
  let nextThinking = turn.thinking || ""
  let touchedText = false
  for (const seg of segments) {
    if (!seg.text) continue
    nextTimeline = appendTimelineDelta(nextTimeline, seg.kind, seg.text, turn.id)
    if (seg.kind === "thinking") nextThinking += seg.text
    else touchedText = true
  }
  if (nextTimeline === turn.timeline || !nextTimeline) return turn
  return { ...turn, timeline: nextTimeline, text: touchedText ? deriveTurnTextFromTimeline(nextTimeline) : turn.text, thinking: nextThinking }
}

export function applyDrainedOverlaysToTurns(turns: ChatTurn[], drained: Map<string, StreamingOverlaySegment[]>): ChatTurn[] {
  if (drained.size === 0) return turns
  let changed = false
  const next = turns.map((turn) => {
    const segs = drained.get(turn.id)
    const updated = segs?.length ? applyStreamingSegmentsToTurn(turn, segs) : turn
    if (updated !== turn) changed = true
    return updated
  })
  return changed ? next : turns
}

export const mergeTurnWithStreamingOverlay = (turn: ChatTurn, overlay: StreamingTurnOverlay | null): ChatTurn =>
  !overlay?.segments.length ? turn : applyStreamingSegmentsToTurn(turn, overlay.segments)

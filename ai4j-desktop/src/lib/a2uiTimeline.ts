import type { A2uiEnvelope, A2uiLifecycleState, A2uiSurfaceState } from "@/a2ui/types"
import {
  applyDrainedOverlaysToTurns,
  type StreamingOverlaySegment,
} from "@/lib/streamingDeltaBuffer"
import type { ChatTimelineItem, ChatToolCall, ChatTurn } from "@/types"

export interface InlineA2uiSurfaceMeta {
  surfaceId: string
  rawTurnId: string
  assistantTurnId: string
}

export interface StreamingA2uiMeta {
  surfaceId: string
  rawTurnId: string
  assistantTurnId: string
  state: "streaming" | "aborted"
  title?: string
}

export interface ReplayedA2uiSurfaceRecord {
  surfaceId: string
  turnId?: string
  callId?: string
  state?: A2uiLifecycleState
  blocking?: boolean
  envelope: A2uiEnvelope
}

const RAW_A2UI_BLOCK_RE = /<a2ui\b[^>]*>[\s\S]*?<\/a2ui>/gi
const RAW_A2UI_UNCLOSED_TAIL_RE = /<a2ui\b[^>]*>[\s\S]*$/i

export function stripRawA2uiTags(raw: string): string {
  if (!raw || !raw.includes("<a2ui") && !raw.includes("<A2UI")) return raw
  return raw.replace(RAW_A2UI_BLOCK_RE, "").replace(RAW_A2UI_UNCLOSED_TAIL_RE, "").trim()
}

export function extractStreamingA2uiMeta(
  data: Record<string, unknown>,
): StreamingA2uiMeta | null {
  const surfaceId = typeof data.surfaceId === "string" ? data.surfaceId.trim() : ""
  if (!surfaceId) return null
  const rawState = typeof data.state === "string" ? data.state.trim().toLowerCase() : ""
  if (rawState !== "streaming" && rawState !== "aborted") return null
  const rawTurnId = typeof data.turnId === "string" ? data.turnId.trim() : ""
  const assistantTurnId = rawTurnId
    ? rawTurnId.endsWith("-a")
      ? rawTurnId
      : `${rawTurnId}-a`
    : ""
  const title = typeof data.title === "string" && data.title.trim() ? data.title.trim() : undefined
  return { surfaceId, rawTurnId, assistantTurnId, state: rawState, title }
}

/**
 * Extracts target metadata for non-blocking inline `a2ui.surface` SSE payloads.
 * Returns `null` for blocking forms (which belong in ComposerInteractionCards) or updates
 * without a valid surface ID.
 */
export function extractInlineA2uiSurfaceMeta(
  data: Record<string, unknown>,
): InlineA2uiSurfaceMeta | null {
  const envelope = data.envelope as A2uiEnvelope | undefined
  const surfaceId =
    (typeof data.surfaceId === "string" && data.surfaceId.trim()) ||
    envelope?.createSurface?.surfaceId?.trim() ||
    ""
  if (!surfaceId) return null

  const isBlocking = Boolean(data.blocking ?? envelope?.createSurface?.blocking ?? false)
  if (isBlocking) return null

  const rawTurnId = typeof data.turnId === "string" ? data.turnId.trim() : ""
  const assistantTurnId = rawTurnId
    ? rawTurnId.endsWith("-a")
      ? rawTurnId
      : `${rawTurnId}-a`
    : ""
  return { surfaceId, rawTurnId, assistantTurnId }
}

/** Appends a deduplicated inline `a2ui` block at the exact chronological position in a turn timeline. */
export function appendTimelineA2ui(
  timeline: ChatTimelineItem[] | undefined,
  surfaceId: string,
): ChatTimelineItem[] {
  const cleanId = (surfaceId || "").trim()
  if (!cleanId) return timeline ?? []
  const list = timeline ? [...timeline] : []
  if (list.some((item) => item.kind === "a2ui" && item.surfaceId === cleanId)) {
    return list
  }
  list.push({
    id: `a2ui-${cleanId}`,
    kind: "a2ui",
    surfaceId: cleanId,
  })
  return list
}

/**
 * Pure, React-StrictMode-safe reducer that folds drained pre-surface streaming text into the
 * target assistant turn and appends the inline A2UI marker immediately after it.
 */
export function applyInlineA2uiToTurns(
  prev: ChatTurn[],
  drained: Map<string, StreamingOverlaySegment[]>,
  surfaceId: string,
  rawTurnId?: string,
): ChatTurn[] {
  const cleanSurfaceId = (surfaceId || "").trim()
  if (!cleanSurfaceId) {
    return applyDrainedOverlaysToTurns(prev, drained)
  }

  const base = applyDrainedOverlaysToTurns(prev, drained)
  const cleanTurnId = (rawTurnId || "").trim()
  const assistantId = cleanTurnId
    ? cleanTurnId.endsWith("-a")
      ? cleanTurnId
      : `${cleanTurnId}-a`
    : ""

  let targetIdx = -1
  if (assistantId) {
    targetIdx = base.findIndex((t) => t.id === assistantId || t.id === cleanTurnId)
  }
  if (targetIdx < 0) {
    for (let i = base.length - 1; i >= 0; i--) {
      if (base[i].role === "assistant" && base[i].streaming) {
        targetIdx = i
        break
      }
    }
  }
  if (targetIdx < 0) {
    for (let i = base.length - 1; i >= 0; i--) {
      if (base[i].role === "assistant") {
        targetIdx = i
        break
      }
    }
  }
  if (targetIdx < 0) return base

  const target = base[targetIdx]
  let seedTimeline = target.timeline
  if ((!seedTimeline || seedTimeline.length === 0) && target.text) {
    seedTimeline = [{ id: `${target.id}-text-0`, kind: "text", text: target.text }]
  }
  const nextTimeline = appendTimelineA2ui(seedTimeline, cleanSurfaceId)
  if (nextTimeline === target.timeline) return base

  const next = [...base]
  next[targetIdx] = { ...target, timeline: nextTimeline }
  return next
}

/** Removes an aborted inline `a2ui` streaming placeholder marker from its target assistant turn. */
export function removeInlineA2uiFromTurns(
  prev: ChatTurn[],
  drained: Map<string, StreamingOverlaySegment[]>,
  surfaceId: string,
  rawTurnId?: string,
): ChatTurn[] {
  const base = applyDrainedOverlaysToTurns(prev, drained)
  const cleanSurfaceId = (surfaceId || "").trim()
  if (!cleanSurfaceId) return base
  const cleanTurnId = (rawTurnId || "").trim()
  const assistantId = cleanTurnId
    ? cleanTurnId.endsWith("-a")
      ? cleanTurnId
      : `${cleanTurnId}-a`
    : ""

  let changed = false
  const next = base.map((turn) => {
    if (turn.role !== "assistant" || !turn.timeline || turn.timeline.length === 0) return turn
    if (assistantId && turn.id !== assistantId && turn.id !== cleanTurnId) {
      if (!turn.timeline.some((it) => it.kind === "a2ui" && it.surfaceId === cleanSurfaceId)) {
        return turn
      }
    }
    const filtered = turn.timeline.filter(
      (it) => !(it.kind === "a2ui" && it.surfaceId === cleanSurfaceId),
    )
    if (filtered.length === turn.timeline.length) return turn
    changed = true
    return { ...turn, timeline: filtered }
  })
  return changed ? next : base
}

/**
 * Converts Slice-A server-replayed assistant `segments` (`{ type: "text" | "a2ui" }`) into
 * exact-position `ChatTimelineItem[]` entries for `mapResumeTurns`.
 */
export function buildTimelineFromReplayedSegments(
  turnId: string,
  rawSegments: unknown,
  thinking?: string,
  tools?: ChatToolCall[],
): ChatTimelineItem[] | undefined {
  if (!Array.isArray(rawSegments) || rawSegments.length === 0) return undefined
  const hasA2ui = rawSegments.some(
    (s) => s && typeof s === "object" && (s as Record<string, unknown>).type === "a2ui",
  )
  if (!hasA2ui) return undefined

  const timeline: ChatTimelineItem[] = []
  if (thinking && thinking.trim()) {
    timeline.push({ id: `${turnId}-thinking-0`, kind: "thinking", text: thinking.trim() })
  }
  for (const tool of tools || []) {
    timeline.push({ id: tool.id, kind: "tool", tool })
  }
  let textSeq = 0
  for (const raw of rawSegments) {
    if (!raw || typeof raw !== "object") continue
    const seg = raw as Record<string, unknown>
    if (seg.type === "text") {
      const text = typeof seg.text === "string" ? seg.text.trim() : ""
      if (text) {
        timeline.push({ id: `${turnId}-seg-text-${textSeq++}`, kind: "text", text })
      }
    } else if (seg.type === "a2ui") {
      const sid = typeof seg.surfaceId === "string" ? seg.surfaceId.trim() : ""
      const isBlocking = Boolean(seg.blocking)
      if (sid && !isBlocking && !timeline.some((it) => it.kind === "a2ui" && it.surfaceId === sid)) {
        timeline.push({ id: `a2ui-${sid}`, kind: "a2ui", surfaceId: sid })
      }
    }
  }
  return timeline.length > 0 ? timeline : undefined
}

/** Extracts persisted A2UI surface envelopes embedded in `POST /sessions/resume` `turns`. */
export function extractSurfacesFromResumeTurns(rawTurns: unknown): ReplayedA2uiSurfaceRecord[] {
  if (!Array.isArray(rawTurns)) return []
  const out: ReplayedA2uiSurfaceRecord[] = []
  const seen = new Set<string>()
  for (const rawTurn of rawTurns) {
    if (!rawTurn || typeof rawTurn !== "object") continue
    const turn = rawTurn as Record<string, unknown>
    const turnIdRaw = typeof turn.id === "string" ? turn.id.trim() : ""
    const normalizedTurnId = turnIdRaw.startsWith("a-") ? turnIdRaw.slice(2) : turnIdRaw
    const candidates: unknown[] = []
    if (Array.isArray(turn.a2uiSurfaces)) candidates.push(...turn.a2uiSurfaces)
    if (Array.isArray(turn.segments)) {
      for (const seg of turn.segments) {
        if (seg && typeof seg === "object" && (seg as Record<string, unknown>).type === "a2ui") {
          candidates.push(seg)
        }
      }
    }
    for (const raw of candidates) {
      if (!raw || typeof raw !== "object") continue
      const rec = raw as Record<string, unknown>
      const env = rec.envelope as A2uiEnvelope | undefined
      const sid =
        (typeof rec.surfaceId === "string" && rec.surfaceId.trim()) ||
        env?.createSurface?.surfaceId?.trim() ||
        ""
      if (!sid || !env || seen.has(sid)) continue
      seen.add(sid)
      out.push({
        surfaceId: sid,
        turnId: (typeof rec.turnId === "string" && rec.turnId.trim()) || normalizedTurnId || undefined,
        callId: typeof rec.callId === "string" && rec.callId.trim() ? rec.callId.trim() : undefined,
        state: typeof rec.state === "string" ? (rec.state as A2uiLifecycleState) : undefined,
        blocking: typeof rec.blocking === "boolean" ? rec.blocking : undefined,
        envelope: env,
      })
    }
  }
  return out
}

function normalizeAssistantTurnKey(id: string): string {
  const trimmed = (id || "").trim()
  if (trimmed.startsWith("a-")) return trimmed.slice(2)
  if (trimmed.endsWith("-a")) return trimmed.slice(0, -2)
  return trimmed
}

/**
 * Reconciles exact-position replayed `segments` from `mapResumeTurns` onto trajectory-hydrated
 * assistant turns so page refresh & session switches preserve `[text_before, a2ui, text_after]`
 * while retaining rich `context` / `thinking` / `tool` / `turnUsage` metadata.
 */
export function mergeReplayedA2uiSegmentsIntoTurns(
  hydratedTurns: ChatTurn[],
  mappedTurns: ChatTurn[],
): ChatTurn[] {
  const mappedAssistants = mappedTurns.filter(
    (m) => m.role === "assistant" && m.timeline?.some((it) => it.kind === "a2ui"),
  )
  if (mappedAssistants.length === 0) return hydratedTurns

  const byKey = new Map<string, ChatTurn>()
  for (const m of mappedAssistants) {
    byKey.set(normalizeAssistantTurnKey(m.id), m)
  }

  return hydratedTurns.map((h) => {
    if (h.role !== "assistant") return h
    const matched = byKey.get(normalizeAssistantTurnKey(h.id))
    if (!matched || !matched.timeline) return h
    const preservedPrefix = (h.timeline || []).filter(
      (it) => it.kind !== "text" && it.kind !== "a2ui",
    )
    const replayedInline = matched.timeline.filter(
      (it) => it.kind === "text" || it.kind === "a2ui",
    )
    return {
      ...h,
      text: matched.text,
      timeline: [...preservedPrefix, ...replayedInline],
    }
  })
}

/**
 * Partitions a turn's inline A2UI surfaces into:
 * - `byId`: lookup map used by `AssistantTimelineBlocks` to render placed `kind: "a2ui"` items inline
 * - `unplaced`: fallback surfaces (e.g. hydrated after reload) not referenced by `orderedTimeline`
 */
export function partitionTurnA2uiSurfaces(
  orderedTimeline: ChatTimelineItem[],
  surfaces?: A2uiSurfaceState[],
): {
  byId: Record<string, A2uiSurfaceState>
  unplaced: A2uiSurfaceState[]
} {
  const byId: Record<string, A2uiSurfaceState> = {}
  if (!surfaces || surfaces.length === 0) {
    return { byId, unplaced: [] }
  }
  for (const surface of surfaces) {
    byId[surface.surfaceId] = surface
  }
  const placedIds = new Set<string>()
  for (const item of orderedTimeline) {
    if (item.kind === "a2ui") {
      placedIds.add(item.surfaceId)
    }
  }
  const unplaced = surfaces.filter((s) => !placedIds.has(s.surfaceId))
  return { byId, unplaced }
}

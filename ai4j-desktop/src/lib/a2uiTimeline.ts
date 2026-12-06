import type { A2uiEnvelope, A2uiSurfaceState } from "@/a2ui/types"
import {
  applyDrainedOverlaysToTurns,
  type StreamingOverlaySegment,
} from "@/lib/streamingDeltaBuffer"
import type { ChatTimelineItem, ChatTurn } from "@/types"

export interface InlineA2uiSurfaceMeta {
  surfaceId: string
  rawTurnId: string
  assistantTurnId: string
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

import type { A2uiEnvelope, A2uiLifecycleState, A2uiSurfaceState } from "@/a2ui/types"
import { applyDrainedOverlaysToTurns, type StreamingOverlaySegment } from "@/lib/streamingDeltaBuffer"
import type { ChatTimelineItem, ChatToolCall, ChatTurn } from "@/types"

export interface InlineA2uiSurfaceMeta { surfaceId: string; rawTurnId: string; assistantTurnId: string }
export interface StreamingA2uiMeta { surfaceId: string; rawTurnId: string; assistantTurnId: string; state: "streaming" | "aborted"; title?: string }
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
const trimStr = (v: unknown): string => (typeof v === "string" ? v.trim() : "")
const toAssistantId = (rawTurnId: string): string => (!rawTurnId ? "" : rawTurnId.endsWith("-a") ? rawTurnId : `${rawTurnId}-a`)
const normalizeTurnKey = (id: string): string => (id || "").trim().replace(/^a-/, "").replace(/-a$/, "")

export function stripRawA2uiTags(raw: string): string {
  if (!raw || (!raw.includes("<a2ui") && !raw.includes("<A2UI"))) return raw
  return raw.replace(RAW_A2UI_BLOCK_RE, "").replace(RAW_A2UI_UNCLOSED_TAIL_RE, "").trim()
}

export function extractStreamingA2uiMeta(data: Record<string, unknown>): StreamingA2uiMeta | null {
  const surfaceId = trimStr(data.surfaceId)
  const state = trimStr(data.state).toLowerCase()
  if (!surfaceId || (state !== "streaming" && state !== "aborted")) return null
  const rawTurnId = trimStr(data.turnId)
  return { surfaceId, rawTurnId, assistantTurnId: toAssistantId(rawTurnId), state, title: trimStr(data.title) || undefined }
}

export function extractInlineA2uiSurfaceMeta(data: Record<string, unknown>): InlineA2uiSurfaceMeta | null {
  const envelope = data.envelope as A2uiEnvelope | undefined
  const surfaceId = trimStr(data.surfaceId) || envelope?.createSurface?.surfaceId?.trim() || ""
  if (!surfaceId || Boolean(data.blocking ?? envelope?.createSurface?.blocking ?? false)) return null
  const rawTurnId = trimStr(data.turnId)
  return { surfaceId, rawTurnId, assistantTurnId: toAssistantId(rawTurnId) }
}

export function appendTimelineA2ui(timeline: ChatTimelineItem[] | undefined, surfaceId: string): ChatTimelineItem[] {
  const cleanId = (surfaceId || "").trim()
  if (!cleanId) return timeline ?? []
  const list = timeline ? [...timeline] : []
  if (!list.some((item) => item.kind === "a2ui" && item.surfaceId === cleanId)) {
    list.push({ id: `a2ui-${cleanId}`, kind: "a2ui", surfaceId: cleanId })
  }
  return list
}

function findTargetAssistantIndex(turns: ChatTurn[], cleanTurnId: string): number {
  const assistantId = toAssistantId(cleanTurnId)
  if (assistantId) {
    const direct = turns.findIndex((t) => t.id === assistantId || t.id === cleanTurnId)
    if (direct >= 0) return direct
  }
  for (let i = turns.length - 1; i >= 0; i--) if (turns[i].role === "assistant" && turns[i].streaming) return i
  for (let i = turns.length - 1; i >= 0; i--) if (turns[i].role === "assistant") return i
  return -1
}

export function applyInlineA2uiToTurns(
  prev: ChatTurn[],
  drained: Map<string, StreamingOverlaySegment[]>,
  surfaceId: string,
  rawTurnId?: string,
): ChatTurn[] {
  const base = applyDrainedOverlaysToTurns(prev, drained)
  const cleanSurfaceId = (surfaceId || "").trim()
  if (!cleanSurfaceId) return base
  const idx = findTargetAssistantIndex(base, (rawTurnId || "").trim())
  if (idx < 0) return base

  const target = base[idx]
  const seed = !target.timeline?.length && target.text ? [{ id: `${target.id}-text-0`, kind: "text" as const, text: target.text }] : target.timeline
  const nextTimeline = appendTimelineA2ui(seed, cleanSurfaceId)
  if (nextTimeline === target.timeline) return base
  const next = [...base]
  next[idx] = { ...target, timeline: nextTimeline }
  return next
}

export function removeInlineA2uiFromTurns(
  prev: ChatTurn[],
  drained: Map<string, StreamingOverlaySegment[]>,
  surfaceId: string,
  rawTurnId?: string,
): ChatTurn[] {
  const base = applyDrainedOverlaysToTurns(prev, drained)
  const cleanSurfaceId = (surfaceId || "").trim()
  if (!cleanSurfaceId) return base
  let changed = false
  const next = base.map((turn) => {
    if (turn.role !== "assistant" || !turn.timeline?.some((it) => it.kind === "a2ui" && it.surfaceId === cleanSurfaceId)) return turn
    changed = true
    return { ...turn, timeline: turn.timeline.filter((it) => !(it.kind === "a2ui" && it.surfaceId === cleanSurfaceId)) }
  })
  return changed ? next : base
}

export function buildTimelineFromReplayedSegments(
  turnId: string,
  rawSegments: unknown,
  thinking?: string,
  tools?: ChatToolCall[],
): ChatTimelineItem[] | undefined {
  if (!Array.isArray(rawSegments) || !rawSegments.some((s) => s && typeof s === "object" && (s as Record<string, unknown>).type === "a2ui")) {
    return undefined
  }
  const timeline: ChatTimelineItem[] = []
  if (thinking?.trim()) timeline.push({ id: `${turnId}-thinking-0`, kind: "thinking", text: thinking.trim() })
  for (const tool of tools || []) timeline.push({ id: tool.id, kind: "tool", tool })

  let textSeq = 0
  for (const raw of rawSegments) {
    if (!raw || typeof raw !== "object") continue
    const seg = raw as Record<string, unknown>
    if (seg.type === "text") {
      const text = trimStr(seg.text)
      if (text) timeline.push({ id: `${turnId}-seg-text-${textSeq++}`, kind: "text", text })
    } else if (seg.type === "a2ui") {
      const sid = trimStr(seg.surfaceId)
      if (sid && !Boolean(seg.blocking) && !timeline.some((it) => it.kind === "a2ui" && it.surfaceId === sid)) {
        timeline.push({ id: `a2ui-${sid}`, kind: "a2ui", surfaceId: sid })
      }
    }
  }
  return timeline.length > 0 ? timeline : undefined
}

export function extractSurfacesFromResumeTurns(rawTurns: unknown): ReplayedA2uiSurfaceRecord[] {
  if (!Array.isArray(rawTurns)) return []
  const out: ReplayedA2uiSurfaceRecord[] = []
  const seen = new Set<string>()
  for (const rawTurn of rawTurns) {
    if (!rawTurn || typeof rawTurn !== "object") continue
    const turn = rawTurn as Record<string, unknown>
    const normalizedTurnId = trimStr(turn.id).replace(/^a-/, "")
    const candidates: unknown[] = [
      ...(Array.isArray(turn.a2uiSurfaces) ? turn.a2uiSurfaces : []),
      ...(Array.isArray(turn.segments) ? turn.segments.filter((s) => s && typeof s === "object" && (s as Record<string, unknown>).type === "a2ui") : []),
    ]
    for (const raw of candidates) {
      if (!raw || typeof raw !== "object") continue
      const rec = raw as Record<string, unknown>
      const env = rec.envelope as A2uiEnvelope | undefined
      const sid = trimStr(rec.surfaceId) || env?.createSurface?.surfaceId?.trim() || ""
      if (!sid || !env || seen.has(sid)) continue
      seen.add(sid)
      out.push({
        surfaceId: sid,
        turnId: trimStr(rec.turnId) || normalizedTurnId || undefined,
        callId: trimStr(rec.callId) || undefined,
        state: typeof rec.state === "string" ? (rec.state as A2uiLifecycleState) : undefined,
        blocking: typeof rec.blocking === "boolean" ? rec.blocking : undefined,
        envelope: env,
      })
    }
  }
  return out
}

export function mergeReplayedA2uiSegmentsIntoTurns(hydratedTurns: ChatTurn[], mappedTurns: ChatTurn[]): ChatTurn[] {
  const mappedAssistants = mappedTurns.filter((m) => m.role === "assistant" && m.timeline?.some((it) => it.kind === "a2ui"))
  if (!mappedAssistants.length) return hydratedTurns
  const byKey = new Map(mappedAssistants.map((m) => [normalizeTurnKey(m.id), m]))
  return hydratedTurns.map((h) => {
    if (h.role !== "assistant") return h
    const matched = byKey.get(normalizeTurnKey(h.id))
    if (!matched?.timeline) return h
    const preservedPrefix = (h.timeline || []).filter((it) => it.kind !== "text" && it.kind !== "a2ui")
    const replayedInline = matched.timeline.filter((it) => it.kind === "text" || it.kind === "a2ui")
    return { ...h, text: matched.text, timeline: [...preservedPrefix, ...replayedInline] }
  })
}

export function partitionTurnA2uiSurfaces(
  orderedTimeline: ChatTimelineItem[],
  surfaces?: A2uiSurfaceState[],
): { byId: Record<string, A2uiSurfaceState>; unplaced: A2uiSurfaceState[] } {
  const byId: Record<string, A2uiSurfaceState> = {}
  if (!surfaces?.length) return { byId, unplaced: [] }
  for (const surface of surfaces) byId[surface.surfaceId] = surface
  const placedIds = new Set(orderedTimeline.filter((it) => it.kind === "a2ui").map((it) => it.surfaceId))
  return { byId, unplaced: surfaces.filter((s) => !placedIds.has(s.surfaceId)) }
}

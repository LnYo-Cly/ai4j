import { buildTimelineFromReplayedSegments, mergeReplayedA2uiSegmentsIntoTurns } from "@/lib/a2uiTimeline"
import type { ChatTurn } from "@/types"

const SESSION_SCOPED_SSE_EVENTS = new Set([
  "session.status", "session.updated", "session.compacting", "session.compacted",
  "session.steered", "session.rewound", "session.redone", "trajectory.entry",
  "turn.started", "turn.media", "turn.completed", "turn.retry",
  "assistant.delta", "thinking.delta", "tool.started", "tool.updated", "tool.finished",
  "error", "deliverable.presented",
  "approval.requested", "approval.resolved", "question.requested", "question.resolved",
])
const DRAFT_SESSION_BOOTSTRAP_EVENTS = new Set(["session.status", "session.updated", "turn.started"])

export function shouldIgnoreSessionScopedSseEvent(
  event: string, data: Record<string, unknown> | null | undefined, activeSessionId: string | null,
): boolean {
  if (!SESSION_SCOPED_SSE_EVENTS.has(event)) return false
  const rawSid = data && typeof data.sessionId === "string" ? data.sessionId.trim() : ""
  if (!rawSid) return false
  const activeSid = activeSessionId ? activeSessionId.trim() : ""
  return activeSid ? rawSid !== activeSid : !DRAFT_SESSION_BOOTSTRAP_EVENTS.has(event)
}

export function mergeHydratedAndLiveTurns(
  hydrated: ChatTurn[], mapped: ChatTurn[], cleanTextFn: (raw: string) => string,
): ChatTurn[] {
  if (hydrated.length === 0) return mapped
  const out = hydrated.map((turn) => ({ ...turn }))
  const mappedUsers = mapped.filter((m) => m.role === "user")
  let uIdx = 0
  for (const h of out) {
    if (h.role !== "user") continue
    const src = mappedUsers[uIdx++]
    if (src && !cleanTextFn(h.text).trim() && cleanTextFn(src.text).trim()) h.text = src.text
  }

  for (const live of mapped.filter((m) => m.role === "assistant" && m.streaming)) {
    const idx = out.findIndex((t) => t.role === "assistant" && t.id === live.id)
    if (idx >= 0) {
      const existing = out[idx]
      out[idx] = {
        ...existing, text: live.text || existing.text, thinking: live.thinking || existing.thinking,
        tools: live.tools?.length ? live.tools : existing.tools, streaming: true,
      }
      continue
    }
    const mappedIdx = mapped.indexOf(live)
    const liveUser = mappedIdx > 0 ? mapped[mappedIdx - 1] : undefined
    if (liveUser?.role === "user") {
      const liveClean = cleanTextFn(liveUser.text).trim()
      if (!out.some((t) => t.role === "user" && (t.id === liveUser.id || cleanTextFn(t.text).trim() === liveClean))) {
        out.push({ ...liveUser })
      }
    }
    out.push({ ...live, streaming: true })
  }
  return mergeReplayedA2uiSegmentsIntoTurns(out, mapped)
}

export function mapResumeTurns(
  rawTurns: unknown,
  extractCompact: (rec: Record<string, unknown>, fallbackSummary?: string, fallbackId?: string) => ChatTurn["compact"],
): ChatTurn[] {
  const list = Array.isArray(rawTurns) ? (rawTurns as Array<Record<string, unknown>>) : []
  return list.map((item, idx) => {
    const id = String(item.id || `hist-${idx}`)
    const role: ChatTurn["role"] = item.role === "user" ? "user" : item.role === "compact" ? "compact" : "assistant"
    const text = String(item.text ?? item.content ?? "")
    const thinking = item.thinking ? String(item.thinking) : undefined
    const tools = Array.isArray(item.tools) ? (item.tools as ChatTurn["tools"]) : undefined
    const compactRec = item.compact && typeof item.compact === "object" ? (item.compact as Record<string, unknown>) : item
    return {
      id, role, text, thinking,
      compact: role === "compact" ? extractCompact(compactRec, text, id) : undefined,
      tools,
      timeline: role === "assistant" ? buildTimelineFromReplayedSegments(id, item.segments, thinking, tools) : undefined,
      streaming: Boolean(item.streaming),
      error: item.error ? String(item.error) : undefined,
      timestamp: String(item.timestamp || ""),
    }
  })
}

import {
  buildTimelineFromReplayedSegments,
  mergeReplayedA2uiSegmentsIntoTurns,
} from "@/lib/a2uiTimeline"
import type { ChatTurn } from "@/types"

const SESSION_SCOPED_SSE_EVENTS = new Set([
  "session.status",
  "session.updated",
  "session.compacting",
  "session.compacted",
  "session.steered",
  "session.rewound",
  "session.redone",
  "trajectory.entry",
  "turn.started",
  "turn.media",
  "turn.completed",
  "turn.retry",
  "assistant.delta",
  "thinking.delta",
  "tool.started",
  "tool.updated",
  "tool.finished",
  "error",
  "deliverable.presented",
  "approval.requested",
  "approval.resolved",
  "question.requested",
  "question.resolved",
])

const DRAFT_SESSION_BOOTSTRAP_EVENTS = new Set([
  "session.status",
  "session.updated",
  "turn.started",
])

/**
 * Guards foreground SSE handlers against cross-session bleed when multiple sessions
 * execute concurrently in the background.
 */
export function shouldIgnoreSessionScopedSseEvent(
  event: string,
  data: Record<string, unknown> | null | undefined,
  activeSessionId: string | null,
): boolean {
  if (!SESSION_SCOPED_SSE_EVENTS.has(event)) {
    return false
  }
  const rawSid = data && typeof data.sessionId === "string" ? data.sessionId.trim() : ""
  if (!rawSid) {
    return false
  }
  const activeSid = activeSessionId ? activeSessionId.trim() : ""
  if (!activeSid) {
    return !DRAFT_SESSION_BOOTSTRAP_EVENTS.has(event)
  }
  return rawSid !== activeSid
}

/**
 * Reconciles trajectory-hydrated turns with server-returned turns so switching back
 * to a running session keeps both rich trajectory history and live streaming state.
 */
export function mergeHydratedAndLiveTurns(
  hydrated: ChatTurn[],
  mapped: ChatTurn[],
  cleanTextFn: (raw: string) => string,
): ChatTurn[] {
  if (hydrated.length === 0) {
    return mapped
  }
  const out = hydrated.map((turn) => ({ ...turn }))
  const mappedUsers = mapped.filter((m) => m.role === "user")
  let uIdx = 0
  for (const h of out) {
    if (h.role === "user") {
      const src = mappedUsers[uIdx++]
      if (src && !cleanTextFn(h.text).trim() && cleanTextFn(src.text).trim()) {
        h.text = src.text
      }
    }
  }

  const liveTurns = mapped.filter((m) => m.role === "assistant" && m.streaming)
  for (const live of liveTurns) {
    const idx = out.findIndex((t) => t.role === "assistant" && t.id === live.id)
    if (idx >= 0) {
      const existing = out[idx]
      out[idx] = {
        ...existing,
        text: live.text || existing.text,
        thinking: live.thinking || existing.thinking,
        tools: live.tools && live.tools.length > 0 ? live.tools : existing.tools,
        streaming: true,
      }
      continue
    }
    const mappedIdx = mapped.indexOf(live)
    if (mappedIdx > 0 && mapped[mappedIdx - 1]?.role === "user") {
      const liveUser = mapped[mappedIdx - 1]
      const hasUser = out.some(
        (t) =>
          t.role === "user" &&
          (t.id === liveUser.id || cleanTextFn(t.text).trim() === cleanTextFn(liveUser.text).trim()),
      )
      if (!hasUser) {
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
    const role: ChatTurn["role"] =
      item.role === "user" ? "user" : item.role === "compact" ? "compact" : "assistant"
    const thinking = item.thinking ? String(item.thinking) : undefined
    const tools = Array.isArray(item.tools) ? (item.tools as ChatTurn["tools"]) : undefined
    const timeline =
      role === "assistant"
        ? buildTimelineFromReplayedSegments(id, item.segments, thinking, tools)
        : undefined
    return {
      id,
      role,
      text: String(item.text ?? item.content ?? ""),
      thinking,
      compact:
        role === "compact"
          ? extractCompact(
              (item.compact && typeof item.compact === "object"
                ? (item.compact as Record<string, unknown>)
                : item) as Record<string, unknown>,
              String(item.text ?? item.content ?? ""),
              id,
            )
          : undefined,
      tools,
      timeline,
      streaming: Boolean(item.streaming),
      error: item.error ? String(item.error) : undefined,
      timestamp: String(item.timestamp || ""),
    }
  })
}


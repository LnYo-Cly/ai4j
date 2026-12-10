import { mergeTurnWithStreamingOverlay, type StreamingTurnOverlay } from "@/lib/streamingDeltaBuffer"
import type { ChatTimelineItem, ChatTurn } from "@/types"

export type ActiveTurnPhase = "idle" | "waiting" | "thinking" | "executing-tool" | "synthesizing" | "streaming-text"
export interface ActiveTurnPhaseInfo { phase: ActiveTurnPhase; activeTurnId: string | null; runningToolCount: number }

const phaseInfo = (phase: ActiveTurnPhase, activeTurnId: string | null = null, runningToolCount = 0): ActiveTurnPhaseInfo => ({
  phase, activeTurnId, runningToolCount,
})

export function findActiveStreamingAssistantTurn(turns: ChatTurn[]): ChatTurn | null {
  for (let i = turns.length - 1; i >= 0; i -= 1) {
    if (turns[i]?.role === "assistant" && turns[i].streaming) return turns[i]
  }
  return null
}

function resolveEffectiveTimeline(turn: ChatTurn): ChatTimelineItem[] {
  if (turn.timeline?.length) return turn.timeline
  const items: ChatTimelineItem[] = []
  if (turn.thinking) items.push({ id: `${turn.id}-thinking`, kind: "thinking", text: turn.thinking })
  for (const tool of turn.tools || []) items.push({ id: tool.id, kind: "tool", tool })
  for (const media of turn.media || []) items.push({ id: `media-${media.id}`, kind: "media", media })
  if (turn.text) items.push({ id: `${turn.id}-text`, kind: "text", text: turn.text })
  return items
}

export function deriveActiveTurnPhase(
  turns: ChatTurn[], liveOverlay: StreamingTurnOverlay | null, busy: boolean, hasRetry: boolean,
): ActiveTurnPhaseInfo {
  if (!busy || hasRetry) return phaseInfo("idle")

  const activeTurn = findActiveStreamingAssistantTurn(turns)
  if (!activeTurn) {
    const last = turns[turns.length - 1]
    return last?.role === "assistant" && !last.streaming && last.text?.trim() ? phaseInfo("idle") : phaseInfo("waiting")
  }

  const effectiveTurn = mergeTurnWithStreamingOverlay(activeTurn, liveOverlay)
  const timeline = resolveEffectiveTimeline(effectiveTurn)
  const runningToolIds = new Set<string>()
  let hasAwaitingApproval = false

  const inspectTool = (id: string, status: string) => {
    if (status === "running") runningToolIds.add(id)
    else if (status === "awaiting_approval") hasAwaitingApproval = true
  }
  for (const item of timeline) {
    if (item.kind === "tool") inspectTool(item.tool.id, item.tool.status)
  }
  for (const tool of effectiveTurn.tools || []) inspectTool(tool.id, tool.status)

  if (runningToolIds.size > 0) return phaseInfo("executing-tool", activeTurn.id, runningToolIds.size)
  if (hasAwaitingApproval) return phaseInfo("idle", activeTurn.id)

  for (let i = timeline.length - 1; i >= 0; i -= 1) {
    const item = timeline[i]
    if (item.kind === "text" && item.text.trim()) return phaseInfo("streaming-text", activeTurn.id)
    if (item.kind === "thinking" && item.text.trim()) return phaseInfo("thinking", activeTurn.id)
    if (item.kind === "tool") return phaseInfo("synthesizing", activeTurn.id)
    if (item.kind === "media" || item.kind === "steer") return phaseInfo("waiting", activeTurn.id)
  }
  return phaseInfo("waiting", activeTurn.id)
}

export const shouldShowActiveTurnStatusBar = (phase: ActiveTurnPhase): boolean =>
  phase !== "idle" && phase !== "streaming-text"

import {
  mergeTurnWithStreamingOverlay,
  type StreamingTurnOverlay,
} from "@/lib/streamingDeltaBuffer"
import type { ChatTimelineItem, ChatTurn } from "@/types"

export type ActiveTurnPhase =
  | "idle"
  | "waiting"
  | "thinking"
  | "executing-tool"
  | "synthesizing"
  | "streaming-text"

export interface ActiveTurnPhaseInfo {
  phase: ActiveTurnPhase
  activeTurnId: string | null
  runningToolCount: number
}

/**
 * Finds the most recent assistant turn currently marked as streaming.
 */
export function findActiveStreamingAssistantTurn(turns: ChatTurn[]): ChatTurn | null {
  for (let i = turns.length - 1; i >= 0; i -= 1) {
    const turn = turns[i]
    if (turn && turn.role === "assistant" && turn.streaming) {
      return turn
    }
  }
  return null
}

function resolveEffectiveTimeline(turn: ChatTurn): ChatTimelineItem[] {
  if (turn.timeline && turn.timeline.length > 0) {
    return turn.timeline
  }
  const items: ChatTimelineItem[] = []
  if (turn.thinking) {
    items.push({ id: `${turn.id}-thinking`, kind: "thinking", text: turn.thinking })
  }
  for (const tool of turn.tools || []) {
    items.push({ id: tool.id, kind: "tool", tool })
  }
  for (const media of turn.media || []) {
    items.push({ id: `media-${media.id}`, kind: "media", media })
  }
  if (turn.text) {
    items.push({ id: `${turn.id}-text`, kind: "text", text: turn.text })
  }
  return items
}

/**
 * Classifies the live execution phase of the active assistant turn so the chat stream
 * displays accurate exploration/execution status before final text starts and hides it
 * cleanly once the final response text is actively streaming (preventing the status line
 * from being pushed beneath long streamed answers).
 */
export function deriveActiveTurnPhase(
  turns: ChatTurn[],
  liveOverlay: StreamingTurnOverlay | null,
  busy: boolean,
  hasRetry: boolean,
): ActiveTurnPhaseInfo {
  if (!busy || hasRetry) {
    return { phase: "idle", activeTurnId: null, runningToolCount: 0 }
  }

  const activeTurn = findActiveStreamingAssistantTurn(turns)
  if (!activeTurn) {
    const lastTurn = turns[turns.length - 1]
    if (lastTurn && lastTurn.role === "assistant" && !lastTurn.streaming && lastTurn.text?.trim()) {
      return { phase: "idle", activeTurnId: null, runningToolCount: 0 }
    }
    return { phase: "waiting", activeTurnId: null, runningToolCount: 0 }
  }

  const effectiveTurn = mergeTurnWithStreamingOverlay(activeTurn, liveOverlay)
  const timeline = resolveEffectiveTimeline(effectiveTurn)

  const runningToolIds = new Set<string>()
  let hasAwaitingApproval = false
  for (let i = 0; i < timeline.length; i += 1) {
    const item = timeline[i]
    if (item.kind === "tool") {
      if (item.tool.status === "running") runningToolIds.add(item.tool.id)
      else if (item.tool.status === "awaiting_approval") hasAwaitingApproval = true
    }
  }
  for (const tool of effectiveTurn.tools || []) {
    if (tool.status === "running") runningToolIds.add(tool.id)
    else if (tool.status === "awaiting_approval") hasAwaitingApproval = true
  }
  if (runningToolIds.size > 0) {
    return {
      phase: "executing-tool",
      activeTurnId: activeTurn.id,
      runningToolCount: runningToolIds.size,
    }
  }
  if (hasAwaitingApproval) {
    return {
      phase: "idle",
      activeTurnId: activeTurn.id,
      runningToolCount: 0,
    }
  }

  for (let i = timeline.length - 1; i >= 0; i -= 1) {
    const item = timeline[i]
    if (item.kind === "context") continue
    if (item.kind === "text") {
      if (item.text.trim().length > 0) {
        return {
          phase: "streaming-text",
          activeTurnId: activeTurn.id,
          runningToolCount: 0,
        }
      }
      continue
    }
    if (item.kind === "thinking") {
      if (item.text.trim().length > 0) {
        return {
          phase: "thinking",
          activeTurnId: activeTurn.id,
          runningToolCount: 0,
        }
      }
      continue
    }
    if (item.kind === "tool") {
      return {
        phase: "synthesizing",
        activeTurnId: activeTurn.id,
        runningToolCount: 0,
      }
    }
    if (item.kind === "media" || item.kind === "steer") {
      return {
        phase: "waiting",
        activeTurnId: activeTurn.id,
        runningToolCount: 0,
      }
    }
  }

  return {
    phase: "waiting",
    activeTurnId: activeTurn.id,
    runningToolCount: 0,
  }
}

/**
 * Only show the turn-tail exploration/execution status bar when the model is NOT
 * actively streaming final answer text (and not idle/retrying).
 */
export function shouldShowActiveTurnStatusBar(phase: ActiveTurnPhase): boolean {
  return phase !== "idle" && phase !== "streaming-text"
}

import type { ChatTurn, DeliverableItem } from "@/types"

/**
 * Filters deliverables to those belonging to `activeSessionId`.
 * Deliverables carrying an explicit `sessionId` for another session are excluded.
 */
export function filterDeliverablesForSession(
  deliverables: DeliverableItem[],
  activeSessionId: string | null,
): DeliverableItem[] {
  if (!deliverables || deliverables.length === 0) return []
  return deliverables.filter((d) => {
    if (!d.sessionId) return true
    return Boolean(activeSessionId) && d.sessionId === activeSessionId
  })
}

/**
 * Returns only turnless deliverables belonging to the active session that cannot
 * be attached to a specific assistant turn. Deliverables carrying a `turnId` that
 * does not exist in `turns` belong to another session or a rewound turn and must
 * NOT leak onto the bottom of a fresh conversation.
 */
export function selectUnattachedDeliverables(
  deliverables: DeliverableItem[],
  turns: ChatTurn[],
  activeSessionId: string | null,
): DeliverableItem[] {
  const scoped = filterDeliverablesForSession(deliverables, activeSessionId)
  if (scoped.length === 0) return []
  const hasCompletedAssistantTurn = turns.some((t) => t.role === "assistant" && !t.streaming)
  if (!hasCompletedAssistantTurn) return []
  return scoped.filter((d) => !d.turnId || !d.turnId.trim())
}

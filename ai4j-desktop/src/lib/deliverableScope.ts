import type { ChatTurn, DeliverableItem } from "@/types"

export function filterDeliverablesForSession(deliverables: DeliverableItem[], activeSessionId: string | null): DeliverableItem[] {
  if (!deliverables?.length) return []
  return deliverables.filter((d) => !d.sessionId || (Boolean(activeSessionId) && d.sessionId === activeSessionId))
}

export function selectUnattachedDeliverables(
  deliverables: DeliverableItem[], turns: ChatTurn[], activeSessionId: string | null,
): DeliverableItem[] {
  const scoped = filterDeliverablesForSession(deliverables, activeSessionId)
  if (!scoped.length || !turns.some((t) => t.role === "assistant" && !t.streaming)) return []
  return scoped.filter((d) => !d.turnId?.trim())
}

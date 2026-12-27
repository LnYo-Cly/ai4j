import type { InterruptedTurnInfo } from "@/types"

export function interruptionForSession(sessionId?: string | null, marker?: InterruptedTurnInfo | null) {
  return sessionId && marker?.sessionId === sessionId ? marker : null
}

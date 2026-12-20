/**
 * Cross-surface focus bus for the `da session` live panel.
 *
 * Chat cards (A2UI `open_da_session` actions) live far away from the right dock, so the request is
 * published here instead of threading a callback through every chat component. The shell chrome
 * opens the dock on request and the panel consumes the pending id when it mounts.
 */
export const DA_SESSION_PANEL_TARGET = "da-session"

export type DaSessionFocusListener = (sessionId: string) => void

let pendingSessionId: string | null = null
const listeners = new Set<DaSessionFocusListener>()

/** Requests the right dock to open the live-session panel focused on `sessionId`. */
export function requestDaSessionFocus(sessionId: string): void {
  const id = (sessionId || "").trim()
  if (!id) return
  pendingSessionId = id
  for (const listener of Array.from(listeners)) {
    try {
      listener(id)
    } catch {
      // isolate subscriber failures so one bad listener never blocks the others
    }
  }
}

export function subscribeDaSessionFocus(listener: DaSessionFocusListener): () => void {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

/** Returns and clears the last requested session id (consumed once by the panel on mount). */
export function takePendingDaSessionFocus(): string | null {
  const id = pendingSessionId
  pendingSessionId = null
  return id
}
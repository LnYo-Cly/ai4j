import { useCallback, useSyncExternalStore } from "react"
import type { StreamingDeltaStore, StreamingTurnOverlay } from "@/lib/streamingDeltaBuffer"

const NOOP = () => {}

export function useStreamingTurnOverlay(store: StreamingDeltaStore, turnId: string | null): StreamingTurnOverlay | null {
  const subscribe = useCallback((cb: () => void) => (turnId ? store.subscribeTurn(turnId, cb) : NOOP), [store, turnId])
  const getSnapshot = useCallback(() => (turnId ? store.getTurnOverlay(turnId) : null), [store, turnId])
  return useSyncExternalStore(subscribe, getSnapshot, getSnapshot)
}

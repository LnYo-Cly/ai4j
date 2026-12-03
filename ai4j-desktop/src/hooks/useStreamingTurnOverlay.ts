import { useCallback, useSyncExternalStore } from "react"
import type {
  StreamingDeltaStore,
  StreamingTurnOverlay,
} from "@/lib/streamingDeltaBuffer"

const NOOP_UNSUBSCRIBE = () => {}

/**
 * Subscribes a single turn component to frame-batched streaming deltas via React 19's
 * `useSyncExternalStore`. When `turnId` is `null` (any non-streaming historical turn),
 * subscription is a no-op so historical turns incur zero re-renders during streaming.
 */
export function useStreamingTurnOverlay(
  store: StreamingDeltaStore,
  turnId: string | null,
): StreamingTurnOverlay | null {
  const subscribe = useCallback(
    (onStoreChange: () => void) => {
      if (!turnId) return NOOP_UNSUBSCRIBE
      return store.subscribeTurn(turnId, onStoreChange)
    },
    [store, turnId],
  )

  const getSnapshot = useCallback(
    () => (turnId ? store.getTurnOverlay(turnId) : null),
    [store, turnId],
  )

  return useSyncExternalStore(subscribe, getSnapshot, getSnapshot)
}

import { useEffect, useState } from "react"

/**
 * Isolated 1-second elapsed timer for leaf status indicators so streaming
 * or compaction ticks never re-render the root App tree.
 * When a positive `overrideSec` is supplied (e.g., deterministic tests or SSR),
 * it is returned directly without scheduling a timer.
 */
export function useLiveElapsedSec(active: boolean, overrideSec?: number): number {
  const hasExplicit = typeof overrideSec === "number" && overrideSec > 0
  const [elapsed, setElapsed] = useState(0)

  useEffect(() => {
    if (!active || hasExplicit) {
      setElapsed(0)
      return
    }
    const startedAt = Date.now()
    const id = window.setInterval(() => {
      setElapsed(Math.max(0, Math.floor((Date.now() - startedAt) / 1000)))
    }, 1000)
    return () => window.clearInterval(id)
  }, [active, hasExplicit])

  if (hasExplicit) return Math.max(0, Math.floor(overrideSec))
  return active ? elapsed : 0
}

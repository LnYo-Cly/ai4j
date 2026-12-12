import { useMemo, useRef } from "react"
import { createImeCompositionGuard, type ImeCompositionGuard, type ImeGuardOptions } from "@/lib/imeGuard"

export interface UseImeGuardResult extends ImeCompositionGuard {
  compositionProps: { onCompositionStart: () => void, onCompositionUpdate: () => void, onCompositionEnd: () => void }
}

export function useImeGuard(options?: ImeGuardOptions): UseImeGuardResult {
  const guardRef = useRef<ImeCompositionGuard | null>(null)
  if (!guardRef.current) guardRef.current = createImeCompositionGuard(options)
  const g = guardRef.current
  return useMemo(() => ({
    get isComposing() { return g.isComposing },
    get lastCompositionEndAt() { return g.lastCompositionEndAt },
    onCompositionStart: g.onCompositionStart,
    onCompositionUpdate: g.onCompositionUpdate,
    onCompositionEnd: g.onCompositionEnd,
    reset: g.reset,
    isWithinPostCompositionGuard: g.isWithinPostCompositionGuard,
    shouldIgnoreKeyDown: g.shouldIgnoreKeyDown,
    compositionProps: {
      onCompositionStart: () => g.onCompositionStart(),
      onCompositionUpdate: () => g.onCompositionUpdate(),
      onCompositionEnd: () => g.onCompositionEnd(),
    },
  }), [g])
}

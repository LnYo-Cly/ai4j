import { useMemo, useRef } from "react"
import {
  createImeCompositionGuard,
  type ImeCompositionGuard,
  type ImeGuardOptions,
} from "@/lib/imeGuard"

export interface UseImeGuardResult extends ImeCompositionGuard {
  compositionProps: {
    onCompositionStart: () => void
    onCompositionEnd: () => void
  }
}

/**
 * Stable per-input IME composition + WebKit post-composition cooldown guard.
 */
export function useImeGuard(options?: ImeGuardOptions): UseImeGuardResult {
  const guardRef = useRef<ImeCompositionGuard | null>(null)
  if (!guardRef.current) {
    guardRef.current = createImeCompositionGuard(options)
  }
  const guard = guardRef.current
  const compositionProps = useMemo(
    () => ({
      onCompositionStart: () => guard.onCompositionStart(),
      onCompositionEnd: () => guard.onCompositionEnd(),
    }),
    [guard],
  )

  return useMemo(
    () => ({
      get isComposing() {
        return guard.isComposing
      },
      get lastCompositionEndAt() {
        return guard.lastCompositionEndAt
      },
      onCompositionStart: guard.onCompositionStart,
      onCompositionEnd: guard.onCompositionEnd,
      reset: guard.reset,
      isWithinPostCompositionGuard: guard.isWithinPostCompositionGuard,
      shouldIgnoreKeyDown: guard.shouldIgnoreKeyDown,
      compositionProps,
    }),
    [guard, compositionProps],
  )
}

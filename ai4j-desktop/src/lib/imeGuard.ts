/**
 * Shared IME composition & WebKit post-composition Enter guard.
 *
 * Pure stateless / factory helpers under `src/lib/` (no React or component imports).
 * Prevents premature form submission when CJK/IME users press Enter to commit a
 * candidate, including the macOS WKWebView / Linux WebKitGTK quirk where
 * `compositionend` fires immediately before the trailing `keydown(Enter)` with
 * `isComposing === false` and `keyCode === 13` (within the same event tick / ~0-50ms).
 * Keeping the window tight (80ms) avoids swallowing real Enter presses right after
 * Space/number candidate commits.
 */

export const WEBKIT_POST_COMPOSITION_GUARD_MS = 80

export interface ImeKeyboardLikeEvent {
  key?: string
  keyCode?: number
  which?: number
  isComposing?: boolean
  nativeEvent?: {
    isComposing?: boolean
    keyCode?: number
    which?: number
  }
}

export interface ImeCompositionState {
  isComposing: boolean
  lastCompositionEndAt: number
}

export interface ImeGuardOptions {
  postCompositionMs?: number
  now?: () => number
}

export interface ImeCompositionGuard {
  readonly isComposing: boolean
  readonly lastCompositionEndAt: number
  onCompositionStart: () => void
  onCompositionEnd: (nowMs?: number) => void
  reset: () => void
  isWithinPostCompositionGuard: (nowMs?: number) => boolean
  shouldIgnoreKeyDown: (event: ImeKeyboardLikeEvent, nowMs?: number) => boolean
}

export function isEnterKeyboardEvent(event: ImeKeyboardLikeEvent): boolean {
  return (
    event.key === "Enter" ||
    event.keyCode === 13 ||
    event.nativeEvent?.keyCode === 13 ||
    event.which === 13 ||
    event.nativeEvent?.which === 13
  )
}

/**
 * Returns true if the keyboard event belongs to an active IME composition
 * (standard `isComposing`, legacy `keyCode === 229`, W3C `key === "Process"`)
 * OR is a trailing Enter keydown arriving within the WebKit post-composition
 * cooldown window after `compositionend`.
 */
export function isImeComposingEvent(
  event: ImeKeyboardLikeEvent,
  state?: Partial<ImeCompositionState>,
  options?: { postCompositionMs?: number; nowMs?: number },
): boolean {
  if (
    Boolean(state?.isComposing) ||
    Boolean(event.isComposing) ||
    Boolean(event.nativeEvent?.isComposing) ||
    event.keyCode === 229 ||
    event.nativeEvent?.keyCode === 229 ||
    event.which === 229 ||
    event.nativeEvent?.which === 229 ||
    event.key === "Process"
  ) {
    return true
  }

  const lastEndAt = state?.lastCompositionEndAt ?? 0
  if (lastEndAt > 0 && isEnterKeyboardEvent(event)) {
    const cooldownMs = options?.postCompositionMs ?? WEBKIT_POST_COMPOSITION_GUARD_MS
    const nowMs = options?.nowMs ?? Date.now()
    const elapsed = nowMs - lastEndAt
    if (elapsed >= 0 && elapsed < cooldownMs) {
      return true
    }
  }

  return false
}

export function createImeCompositionGuard(options?: ImeGuardOptions): ImeCompositionGuard {
  const postCompositionMs = options?.postCompositionMs ?? WEBKIT_POST_COMPOSITION_GUARD_MS
  const getNow = options?.now ?? (() => Date.now())

  let composing = false
  let lastEndAt = 0

  return {
    get isComposing() {
      return composing
    },
    get lastCompositionEndAt() {
      return lastEndAt
    },
    onCompositionStart() {
      composing = true
    },
    onCompositionEnd(nowMs?: number) {
      composing = false
      lastEndAt = nowMs ?? getNow()
    },
    reset() {
      composing = false
      lastEndAt = 0
    },
    isWithinPostCompositionGuard(nowMs?: number) {
      if (lastEndAt <= 0) return false
      const elapsed = (nowMs ?? getNow()) - lastEndAt
      return elapsed >= 0 && elapsed < postCompositionMs
    },
    shouldIgnoreKeyDown(event: ImeKeyboardLikeEvent, nowMs?: number) {
      const ts = nowMs ?? getNow()
      const ignored = isImeComposingEvent(
        event,
        { isComposing: composing, lastCompositionEndAt: lastEndAt },
        { postCompositionMs, nowMs: ts },
      )
      if (!ignored && !composing && event.key && event.key !== "Enter") {
        // Any non-Enter key after composition ended clears stale cooldown
        lastEndAt = 0
      }
      return ignored
    },
  }
}

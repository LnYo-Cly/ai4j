export const WEBKIT_POST_COMPOSITION_GUARD_MS = 80

export interface ImeKeyboardLikeEvent {
  key?: string
  keyCode?: number
  which?: number
  isComposing?: boolean
  nativeEvent?: { isComposing?: boolean; keyCode?: number; which?: number }
}

export interface ImeCompositionState { isComposing: boolean; lastCompositionEndAt: number }
export interface ImeGuardOptions { postCompositionMs?: number; now?: () => number }
export interface ImeCompositionGuard {
  readonly isComposing: boolean
  readonly lastCompositionEndAt: number
  onCompositionStart: () => void
  onCompositionUpdate: () => void
  onCompositionEnd: (nowMs?: number) => void
  reset: () => void
  isWithinPostCompositionGuard: (nowMs?: number) => boolean
  shouldIgnoreKeyDown: (event: ImeKeyboardLikeEvent, nowMs?: number) => boolean
}

const hasKeyCode = (e: ImeKeyboardLikeEvent, code: number): boolean =>
  e.keyCode === code || e.nativeEvent?.keyCode === code || e.which === code || e.nativeEvent?.which === code

export const isEnterKeyboardEvent = (event: ImeKeyboardLikeEvent): boolean =>
  event.key === "Enter" || hasKeyCode(event, 13)

export function isImeComposingEvent(
  event: ImeKeyboardLikeEvent,
  state?: Partial<ImeCompositionState>,
  options?: { postCompositionMs?: number; nowMs?: number },
): boolean {
  if (
    state?.isComposing ||
    event.isComposing ||
    event.nativeEvent?.isComposing ||
    hasKeyCode(event, 229) ||
    event.key === "Process" ||
    (state?.isComposing && event.key === "Unidentified")
  ) {
    return true
  }
  const lastEndAt = state?.lastCompositionEndAt ?? 0
  if (lastEndAt > 0 && isEnterKeyboardEvent(event)) {
    const elapsed = (options?.nowMs ?? Date.now()) - lastEndAt
    return elapsed >= 0 && elapsed < (options?.postCompositionMs ?? WEBKIT_POST_COMPOSITION_GUARD_MS)
  }
  return false
}

export function createImeCompositionGuard(options?: ImeGuardOptions): ImeCompositionGuard {
  const postCompositionMs = options?.postCompositionMs ?? WEBKIT_POST_COMPOSITION_GUARD_MS
  const getNow = options?.now ?? (() => Date.now())
  let composing = false
  let lastEndAt = 0

  return {
    get isComposing() { return composing },
    get lastCompositionEndAt() { return lastEndAt },
    onCompositionStart() { composing = true },
    onCompositionUpdate() { composing = true },
    onCompositionEnd(nowMs?: number) {
      composing = false
      lastEndAt = nowMs ?? getNow()
    },
    reset() {
      composing = false
      lastEndAt = 0
    },
    isWithinPostCompositionGuard(nowMs?: number) {
      const elapsed = lastEndAt > 0 ? (nowMs ?? getNow()) - lastEndAt : -1
      return elapsed >= 0 && elapsed < postCompositionMs
    },
    shouldIgnoreKeyDown(event: ImeKeyboardLikeEvent, nowMs?: number) {
      const ignored = isImeComposingEvent(
        event,
        { isComposing: composing, lastCompositionEndAt: lastEndAt },
        { postCompositionMs, nowMs: nowMs ?? getNow() },
      )
      if (!ignored && !composing && event.key && event.key !== "Enter") lastEndAt = 0
      return ignored
    },
  }
}

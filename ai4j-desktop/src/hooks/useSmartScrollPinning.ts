import type React from "react"
import { useCallback, useEffect, useRef, useState } from "react"

export const DEFAULT_REATTACH_BOTTOM_PX = 24
export const DEFAULT_DETACH_BOTTOM_PX = 80
export const DEFAULT_USER_SCROLL_COOLDOWN_MS = 150
export const DEFAULT_SMOOTH_PIN_TIMEOUT_MS = 600

export interface ScrollContainerLike {
  scrollTop: number
  scrollHeight: number
  clientHeight: number
  scrollTo?: (options: ScrollToOptions) => void
}

export interface SmartScrollControllerOptions {
  getElement: () => ScrollContainerLike | null
  isPinnedRef?: { current: boolean }
  reattachThresholdPx?: number
  detachThresholdPx?: number
  userScrollCooldownMs?: number
  now?: () => number
  scheduleFrame?: (cb: () => void) => void
  onPinnedChange?: (pinned: boolean) => void
}

export interface SmartScrollController {
  isPinned: () => boolean
  isUserScrollLocked: (nowMs?: number) => boolean
  snapToBottomIfPinned: (nowMs?: number) => boolean
  pinToBottom: (opts?: { smooth?: boolean }) => void
  detachByUserIntent: (nowMs?: number) => void
  handleWheel: (deltaY: number, nowMs?: number) => void
  handleTouchStart: (clientY: number | null) => void
  handleTouchMove: (clientY: number | undefined, nowMs?: number) => void
  handleTouchEnd: () => void
  handleScroll: (nowMs?: number) => void
}

const defaultScheduleFrame = (cb: () => void) =>
  typeof window !== "undefined" && typeof window.requestAnimationFrame === "function"
    ? void window.requestAnimationFrame(() => cb())
    : queueMicrotask(cb)

/** Pure scroll-pinning controller with upward-only 150ms cooldown lock, smooth-pin tracking, and rAF isolation. */
export function createSmartScrollPinningController(options: SmartScrollControllerOptions): SmartScrollController {
  const reattachPx = options.reattachThresholdPx ?? DEFAULT_REATTACH_BOTTOM_PX
  const detachPx = options.detachThresholdPx ?? DEFAULT_DETACH_BOTTOM_PX
  const cooldownMs = options.userScrollCooldownMs ?? DEFAULT_USER_SCROLL_COOLDOWN_MS
  const getNow = options.now ?? (() => Date.now())
  const scheduleFrame = options.scheduleFrame ?? defaultScheduleFrame
  const pinnedRef = options.isPinnedRef ?? { current: true }

  let prevScrollTop: number | null = null
  let touchStartY: number | null = null
  let programmaticScroll = false
  let userScrollLockUntil = 0
  let smoothPinUntil = 0

  const setPinned = (next: boolean) => {
    if (pinnedRef.current === next) return
    pinnedRef.current = next
    options.onPinnedChange?.(next)
  }
  const isUserScrollLocked = (nowMs?: number) => (nowMs ?? getNow()) < userScrollLockUntil
  const cancelSmoothAndLock = (ts: number, el?: ScrollContainerLike | null) => {
    smoothPinUntil = 0
    userScrollLockUntil = ts + cooldownMs
    if (el) prevScrollTop = el.scrollTop
  }
  const applyScroll = (el: ScrollContainerLike, smooth?: boolean) => {
    programmaticScroll = true
    if (smooth && typeof el.scrollTo === "function") {
      el.scrollTo({ top: el.scrollHeight, behavior: "smooth" })
      smoothPinUntil =
        el.scrollHeight - el.scrollTop - el.clientHeight > reattachPx ? getNow() + DEFAULT_SMOOTH_PIN_TIMEOUT_MS : 0
    } else {
      smoothPinUntil = 0
      el.scrollTop = el.scrollHeight
    }
    prevScrollTop = el.scrollTop
    scheduleFrame(() => { programmaticScroll = false })
  }
  const snapToBottomIfPinned = (nowMs?: number): boolean => {
    if (!pinnedRef.current || isUserScrollLocked(nowMs)) return false
    const el = options.getElement()
    if (!el) return false
    applyScroll(el)
    return true
  }
  const pinToBottom = (opts?: { smooth?: boolean }) => {
    userScrollLockUntil = 0
    setPinned(true)
    const el = options.getElement()
    if (el) applyScroll(el, opts?.smooth)
  }
  const detachByUserIntent = (nowMs?: number) => {
    const el = options.getElement()
    cancelSmoothAndLock(nowMs ?? getNow(), el)
    if (!el || el.scrollHeight - el.scrollTop - el.clientHeight > 4) setPinned(false)
  }
  const handleWheel = (deltaY: number, nowMs?: number) => {
    if (deltaY >= 0) return
    const el = options.getElement()
    cancelSmoothAndLock(nowMs ?? getNow(), el)
    if (!el || el.scrollHeight - el.clientHeight > 8) setPinned(false)
  }
  const handleTouchStart = (clientY: number | null) => { touchStartY = clientY }
  const handleTouchMove = (clientY: number | undefined, nowMs?: number) => {
    if (touchStartY !== null && clientY !== undefined && clientY - touchStartY > 4) detachByUserIntent(nowMs)
  }
  const handleTouchEnd = () => { touchStartY = null }
  const handleScroll = (nowMs?: number) => {
    const el = options.getElement()
    if (!el) return
    const distFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight
    const prevTop = prevScrollTop
    prevScrollTop = el.scrollTop
    if (programmaticScroll) {
      if (distFromBottom <= reattachPx) smoothPinUntil = 0
      return
    }
    const ts = nowMs ?? getNow()
    const movedUp = prevTop !== null && el.scrollTop < prevTop - 2
    const movedDown = prevTop !== null && el.scrollTop > prevTop
    if (ts < smoothPinUntil) {
      if (movedUp) { cancelSmoothAndLock(ts); setPinned(false); return }
      if (distFromBottom <= reattachPx) smoothPinUntil = 0
      setPinned(true)
      return
    }
    smoothPinUntil = 0
    if (movedUp && distFromBottom > reattachPx) {
      userScrollLockUntil = ts + cooldownMs
      setPinned(false)
    } else if (distFromBottom <= reattachPx && (movedDown || ts >= userScrollLockUntil)) {
      if (movedDown) userScrollLockUntil = 0
      setPinned(true)
    } else if (distFromBottom > detachPx) setPinned(false)
  }

  return {
    isPinned: () => pinnedRef.current, isUserScrollLocked, snapToBottomIfPinned, pinToBottom,
    detachByUserIntent, handleWheel, handleTouchStart, handleTouchMove, handleTouchEnd, handleScroll,
  }
}

export interface UseSmartScrollPinningOptions
  extends Pick<SmartScrollControllerOptions, "reattachThresholdPx" | "detachThresholdPx" | "userScrollCooldownMs" | "onPinnedChange"> {
  scrollRef?: React.RefObject<HTMLDivElement | null>
  contentRef?: React.RefObject<HTMLDivElement | null>
  isPinnedRef?: React.MutableRefObject<boolean>
}

export function useSmartScrollPinning(options: UseSmartScrollPinningOptions = {}) {
  const internalScrollRef = useRef<HTMLDivElement | null>(null)
  const internalContentRef = useRef<HTMLDivElement | null>(null)
  const internalPinnedRef = useRef(true)
  const scrollRef = options.scrollRef ?? internalScrollRef
  const contentRef = options.contentRef ?? internalContentRef
  const isPinnedRef = options.isPinnedRef ?? internalPinnedRef
  const onPinnedChangeRef = useRef(options.onPinnedChange)
  onPinnedChangeRef.current = options.onPinnedChange
  const [isPinned, setIsPinned] = useState(() => isPinnedRef.current)
  const controllerRef = useRef<SmartScrollController | null>(null)
  if (!controllerRef.current) {
    controllerRef.current = createSmartScrollPinningController({
      getElement: () => scrollRef.current, isPinnedRef,
      reattachThresholdPx: options.reattachThresholdPx, detachThresholdPx: options.detachThresholdPx,
      userScrollCooldownMs: options.userScrollCooldownMs,
      onPinnedChange: (next) => { setIsPinned(next); onPinnedChangeRef.current?.(next) },
    })
  }
  useEffect(() => {
    const contentEl = contentRef.current
    if (!contentEl || typeof ResizeObserver === "undefined") return
    const observer = new ResizeObserver(() => controllerRef.current?.snapToBottomIfPinned())
    observer.observe(contentEl)
    return () => observer.disconnect()
  }, [contentRef])

  const snapToBottomIfPinned = useCallback(() => controllerRef.current?.snapToBottomIfPinned() ?? false, [])
  const pinToBottom = useCallback((opts?: { smooth?: boolean }) => controllerRef.current?.pinToBottom(opts), [])
  const detachByUserIntent = useCallback(() => controllerRef.current?.detachByUserIntent(), [])
  const onWheel = useCallback((e: React.WheelEvent<HTMLElement>) => controllerRef.current?.handleWheel(e.deltaY), [])
  const onTouchStart = useCallback((e: React.TouchEvent<HTMLElement>) => controllerRef.current?.handleTouchStart(e.touches[0]?.clientY ?? null), [])
  const onTouchMove = useCallback((e: React.TouchEvent<HTMLElement>) => controllerRef.current?.handleTouchMove(e.touches[0]?.clientY), [])
  const onTouchEnd = useCallback(() => controllerRef.current?.handleTouchEnd(), [])
  const onScroll = useCallback(() => controllerRef.current?.handleScroll(), [])

  return {
    scrollRef, contentRef, isPinned, isPinnedRef, snapToBottomIfPinned, pinToBottom, detachByUserIntent,
    scrollHandlers: { onWheel, onTouchStart, onTouchMove, onTouchEnd, onScroll },
  }
}

import type React from "react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useLatestRef } from "@/hooks/hookUtils"

export const DEFAULT_REATTACH_BOTTOM_PX = 24
export const DEFAULT_DETACH_BOTTOM_PX = 80
export const DEFAULT_USER_SCROLL_COOLDOWN_MS = 150
export const DEFAULT_SMOOTH_PIN_TIMEOUT_MS = 600

export interface ScrollContainerLike {
  scrollTop: number, scrollHeight: number, clientHeight: number, scrollTo?: (options: ScrollToOptions) => void
}
export interface SmartScrollControllerOptions {
  getElement: () => ScrollContainerLike | null, isPinnedRef?: { current: boolean }
  reattachThresholdPx?: number, detachThresholdPx?: number, userScrollCooldownMs?: number
  now?: () => number, scheduleFrame?: (cb: () => void) => void, onPinnedChange?: (pinned: boolean) => void
}
export interface SmartScrollController {
  isPinned: () => boolean, isUserScrollLocked: (nowMs?: number) => boolean
  snapToBottomIfPinned: (nowMs?: number) => boolean, pinToBottom: (opts?: { smooth?: boolean }) => void
  detachByUserIntent: (nowMs?: number) => void, handleWheel: (deltaY: number, nowMs?: number) => void
  handleTouchStart: (clientY: number | null) => void, handleTouchMove: (clientY: number | undefined, nowMs?: number) => void
  handleTouchEnd: () => void, handleScroll: (nowMs?: number) => void
}

const distToBottom = (el: ScrollContainerLike) => el.scrollHeight - el.scrollTop - el.clientHeight
const defaultScheduleFrame = (cb: () => void) =>
  typeof window !== "undefined" && typeof window.requestAnimationFrame === "function" ? void window.requestAnimationFrame(() => cb()) : queueMicrotask(cb)

export function createSmartScrollPinningController(options: SmartScrollControllerOptions): SmartScrollController {
  const reattachPx = options.reattachThresholdPx ?? DEFAULT_REATTACH_BOTTOM_PX
  const detachPx = options.detachThresholdPx ?? DEFAULT_DETACH_BOTTOM_PX
  const cooldownMs = options.userScrollCooldownMs ?? DEFAULT_USER_SCROLL_COOLDOWN_MS
  const getNow = options.now ?? Date.now
  const scheduleFrame = options.scheduleFrame ?? defaultScheduleFrame
  const pinnedRef = options.isPinnedRef ?? { current: true }
  let [prevScrollTop, touchStartY] = [null as number | null, null as number | null]
  let [programmaticScroll, userScrollLockUntil, smoothPinUntil] = [false, 0, 0]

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
      smoothPinUntil = distToBottom(el) > reattachPx ? getNow() + DEFAULT_SMOOTH_PIN_TIMEOUT_MS : 0
    } else {
      smoothPinUntil = 0
      el.scrollTop = el.scrollHeight
    }
    prevScrollTop = el.scrollTop
    scheduleFrame(() => { programmaticScroll = false })
  }
  const detachByUserIntent = (nowMs?: number) => {
    const el = options.getElement()
    cancelSmoothAndLock(nowMs ?? getNow(), el)
    if (!el || distToBottom(el) > 4) setPinned(false)
  }

  return {
    isPinned: () => pinnedRef.current, isUserScrollLocked, detachByUserIntent,
    snapToBottomIfPinned: (nowMs?: number) => {
      const el = !pinnedRef.current || isUserScrollLocked(nowMs) ? null : options.getElement()
      if (!el) return false
      applyScroll(el)
      return true
    },
    pinToBottom: (opts?: { smooth?: boolean }) => {
      userScrollLockUntil = 0
      setPinned(true)
      const el = options.getElement()
      if (el) applyScroll(el, opts?.smooth)
    },
    handleWheel: (deltaY: number, nowMs?: number) => {
      if (deltaY >= 0) return
      const el = options.getElement()
      cancelSmoothAndLock(nowMs ?? getNow(), el)
      if (!el || el.scrollHeight - el.clientHeight > 8) setPinned(false)
    },
    handleTouchStart: (clientY: number | null) => { touchStartY = clientY },
    handleTouchMove: (clientY: number | undefined, nowMs?: number) => { if (touchStartY !== null && clientY !== undefined && clientY - touchStartY > 4) detachByUserIntent(nowMs) },
    handleTouchEnd: () => { touchStartY = null },
    handleScroll: (nowMs?: number) => {
      const el = options.getElement()
      if (!el) return
      const [dist, prevTop] = [distToBottom(el), prevScrollTop]
      prevScrollTop = el.scrollTop
      if (programmaticScroll) return void (dist <= reattachPx && (smoothPinUntil = 0))
      const ts = nowMs ?? getNow()
      const [movedUp, movedDown] = [prevTop !== null && el.scrollTop < prevTop - 2, prevTop !== null && el.scrollTop > prevTop]
      if (ts < smoothPinUntil) {
        if (movedUp) {
          cancelSmoothAndLock(ts)
          return setPinned(false)
        }
        if (dist <= reattachPx) smoothPinUntil = 0
        return setPinned(true)
      }
      smoothPinUntil = 0
      if (movedUp && dist > reattachPx) {
        userScrollLockUntil = ts + cooldownMs
        setPinned(false)
      } else if (dist <= reattachPx && (movedDown || ts >= userScrollLockUntil)) {
        if (movedDown) userScrollLockUntil = 0
        setPinned(true)
      } else if (dist > detachPx) setPinned(false)
    },
  }
}

export interface UseSmartScrollPinningOptions
  extends Pick<SmartScrollControllerOptions, "reattachThresholdPx" | "detachThresholdPx" | "userScrollCooldownMs" | "onPinnedChange"> {
  scrollRef?: React.RefObject<HTMLDivElement | null>, contentRef?: React.RefObject<HTMLDivElement | null>, isPinnedRef?: React.MutableRefObject<boolean>
}

export function useSmartScrollPinning(options: UseSmartScrollPinningOptions = {}) {
  const internalScrollRef = useRef<HTMLDivElement | null>(null)
  const internalContentRef = useRef<HTMLDivElement | null>(null)
  const internalPinnedRef = useRef(true)
  const [scrollRef, contentRef, isPinnedRef] = [options.scrollRef ?? internalScrollRef, options.contentRef ?? internalContentRef, options.isPinnedRef ?? internalPinnedRef]
  const onPinnedChangeRef = useLatestRef(options.onPinnedChange)
  const [isPinned, setIsPinned] = useState(() => isPinnedRef.current)
  const controllerRef = useRef<SmartScrollController | null>(null)
  controllerRef.current ??= createSmartScrollPinningController({
    getElement: () => scrollRef.current, isPinnedRef,
    reattachThresholdPx: options.reattachThresholdPx, detachThresholdPx: options.detachThresholdPx,
    userScrollCooldownMs: options.userScrollCooldownMs,
    onPinnedChange: (next) => {
      setIsPinned(next)
      onPinnedChangeRef.current?.(next)
    },
  })
  useEffect(() => {
    const contentEl = contentRef.current
    if (!contentEl || typeof ResizeObserver === "undefined") return
    const observer = new ResizeObserver(() => controllerRef.current?.snapToBottomIfPinned())
    observer.observe(contentEl)
    return () => observer.disconnect()
  }, [contentRef])
  const api = useMemo(() => ({
    snapToBottomIfPinned: () => controllerRef.current?.snapToBottomIfPinned() ?? false,
    pinToBottom: (opts?: { smooth?: boolean }) => controllerRef.current?.pinToBottom(opts),
    detachByUserIntent: () => controllerRef.current?.detachByUserIntent(),
    scrollHandlers: {
      onWheel: (e: React.WheelEvent<HTMLElement>) => controllerRef.current?.handleWheel(e.deltaY),
      onTouchStart: (e: React.TouchEvent<HTMLElement>) => controllerRef.current?.handleTouchStart(e.touches[0]?.clientY ?? null),
      onTouchMove: (e: React.TouchEvent<HTMLElement>) => controllerRef.current?.handleTouchMove(e.touches[0]?.clientY),
      onTouchEnd: () => controllerRef.current?.handleTouchEnd(),
      onScroll: () => controllerRef.current?.handleScroll(),
    },
  }), [])
  return { scrollRef, contentRef, isPinned, isPinnedRef, ...api }
}

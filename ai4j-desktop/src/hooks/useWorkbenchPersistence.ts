import { useCallback, useEffect, useLayoutEffect, useRef, useState, type MutableRefObject, type RefObject } from "react"
import type { InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { clearTimerRef, useLatestRef } from "@/hooks/hookUtils"
import {
  buildWorkbenchScopeKey,
  getDefaultWorkbenchPersistenceStore,
  type WorkbenchPersistenceStore,
} from "@/lib/workbenchPersistence"

const DRAFT_DEBOUNCE_MS = 45
const SCROLL_DEBOUNCE_MS = 45
const BOTTOM_PIN_TOLERANCE_PX = 24
const MAX_RESTORE_FRAMES = 40

export interface UseWorkbenchPersistenceParams {
  workspacePath: string | null
  sessionId: string | null
  appBooting: boolean
  composerInput: string
  composerRef: MutableRefObject<InlineTokenComposerHandle | null>
  setComposerText: (nextText: string, caretPos?: "start" | "end" | "none") => void
  chatScrollRef: RefObject<HTMLDivElement | null>
  isNearBottomRef: MutableRefObject<boolean>
  setShowScrollDown: (show: boolean) => void
  turnsCount: number
  store?: WorkbenchPersistenceStore
}

interface PendingDraftWrite {
  workspacePath: string | null
  sessionId: string | null
  text: string
}

interface PendingScrollWrite {
  workspacePath: string | null
  sessionId: string | null
  scrollTop: number
  pinnedAtBottom: boolean
  scrollHeight: number
}

export function useWorkbenchPersistence(p: UseWorkbenchPersistenceParams) {
  const store = p.store ?? getDefaultWorkbenchPersistenceStore()
  const latest = useLatestRef(p)
  const scopeReady = !p.appBooting || Boolean(p.workspacePath || p.sessionId)
  const scopeKey = scopeReady ? buildWorkbenchScopeKey(p.workspacePath, p.sessionId) : null

  const hydratedDraftScopeRef = useRef<string | null>(null)
  const pendingHydrationTextRef = useRef<string | null>(null)
  const draftTimerRef = useRef<number | null>(null)
  const pendingDraftRef = useRef<PendingDraftWrite | null>(null)

  const scrollTimerRef = useRef<number | null>(null)
  const pendingScrollWriteRef = useRef<PendingScrollWrite | null>(null)
  const pendingScrollRestoreRef = useRef<{ scopeKey: string; targetTop: number; settledFrames: number; lastAppliedTop: number | null } | null>(null)
  const restoreRafRef = useRef<number | null>(null)
  const [streamMountSeq, setStreamMountSeq] = useState(0)

  const flushPendingDraft = useCallback(() => {
    clearTimerRef(draftTimerRef)
    const pending = pendingDraftRef.current
    if (!pending) return
    pendingDraftRef.current = null
    store.setDraft(pending.workspacePath, pending.sessionId, pending.text)
  }, [store])

  const flushPendingScroll = useCallback(() => {
    clearTimerRef(scrollTimerRef)
    const pending = pendingScrollWriteRef.current
    if (!pending) return
    pendingScrollWriteRef.current = null
    store.setScrollState(pending.workspacePath, pending.sessionId, {
      scrollTop: pending.scrollTop,
      pinnedAtBottom: pending.pinnedAtBottom,
      scrollHeight: pending.scrollHeight,
    })
  }, [store])

  const clearPersistedDraft = useCallback(() => {
    clearTimerRef(draftTimerRef)
    pendingDraftRef.current = null
    const cur = latest.current
    if (!cur.appBooting || Boolean(cur.workspacePath || cur.sessionId)) {
      store.clearDraft(cur.workspacePath, cur.sessionId)
    }
  }, [latest, store])

  // Flush debounced writes on hard reload / pagehide / unmount
  useEffect(() => {
    if (typeof window === "undefined") return
    const flushAll = () => {
      flushPendingDraft()
      flushPendingScroll()
    }
    window.addEventListener("beforeunload", flushAll)
    window.addEventListener("pagehide", flushAll)
    return () => {
      window.removeEventListener("beforeunload", flushAll)
      window.removeEventListener("pagehide", flushAll)
      flushAll()
    }
  }, [flushPendingDraft, flushPendingScroll])

  // Arm scroll restoration in layout phase BEFORE the scroll-apply layout effect runs on the same commit
  useLayoutEffect(() => {
    if (!scopeKey) {
      pendingScrollRestoreRef.current = null
      return
    }
    const cur = latest.current
    const savedScroll = store.getScrollState(cur.workspacePath, cur.sessionId)
    if (savedScroll && !savedScroll.pinnedAtBottom && savedScroll.scrollTop > 0) {
      cur.isNearBottomRef.current = false
      cur.setShowScrollDown(true)
      pendingScrollRestoreRef.current = { scopeKey, targetTop: savedScroll.scrollTop, settledFrames: 0, lastAppliedTop: null }
    } else {
      pendingScrollRestoreRef.current = null
    }
  }, [scopeKey, latest, store])

  // Hydrate draft when (workspacePath, sessionId) becomes ready or switches
  useEffect(() => {
    if (!scopeKey) return
    // Flush any pending writes belonging to the previous scope before switching
    flushPendingDraft()
    flushPendingScroll()

    const cur = latest.current
    const savedDraft = store.getDraft(cur.workspacePath, cur.sessionId)
    hydratedDraftScopeRef.current = scopeKey
    const currentEditorText = cur.composerRef.current?.getSnapshot().inlineText ?? cur.composerInput
    if (savedDraft !== cur.composerInput) {
      pendingHydrationTextRef.current = savedDraft
      cur.setComposerText(savedDraft, "none")
    } else {
      pendingHydrationTextRef.current = null
      if (savedDraft !== currentEditorText) cur.setComposerText(savedDraft, "none")
    }
  }, [scopeKey, flushPendingDraft, flushPendingScroll, latest, store])

  // Debounced draft persistence whenever composer input changes within an already-hydrated scope
  useEffect(() => {
    if (!scopeKey || hydratedDraftScopeRef.current !== scopeKey) return
    if (pendingHydrationTextRef.current !== null) {
      if (p.composerInput === pendingHydrationTextRef.current) {
        pendingHydrationTextRef.current = null
      }
      return
    }
    const cur = latest.current
    if (p.composerInput === store.getDraft(cur.workspacePath, cur.sessionId)) return
    pendingDraftRef.current = {
      workspacePath: cur.workspacePath,
      sessionId: cur.sessionId,
      text: p.composerInput,
    }
    clearTimerRef(draftTimerRef)
    draftTimerRef.current = window.setTimeout(() => {
      draftTimerRef.current = null
      flushPendingDraft()
    }, DRAFT_DEBOUNCE_MS)
  }, [p.composerInput, scopeKey, flushPendingDraft, latest, store])

  // Apply persisted scrollTop once turns render and scroll container has scrollable overflow
  useLayoutEffect(() => {
    if (!scopeKey || p.turnsCount <= 0) return
    const pending = pendingScrollRestoreRef.current
    if (!pending || pending.scopeKey !== scopeKey) return

    let cancelled = false
    let attempts = 0
    if (restoreRafRef.current !== null) {
      window.cancelAnimationFrame(restoreRafRef.current)
      restoreRafRef.current = null
    }

    const tryRestore = () => {
      if (cancelled) return
      const curPending = pendingScrollRestoreRef.current
      if (!curPending || curPending.scopeKey !== scopeKey) return
      const el = latest.current.chatScrollRef.current
      if (el && el.scrollHeight > el.clientHeight + 4) {
        const maxTop = Math.max(0, el.scrollHeight - el.clientHeight)
        const target = Math.min(curPending.targetTop, maxTop)
        // If restore already applied `target` and an explicit jump/scroll moved away from it, yield immediately
        if (curPending.settledFrames > 0 && curPending.lastAppliedTop !== null && target === curPending.lastAppliedTop && Math.abs(el.scrollTop - curPending.lastAppliedTop) > 4) {
          pendingScrollRestoreRef.current = null
          restoreRafRef.current = null
          return
        }
        latest.current.isNearBottomRef.current = false
        latest.current.setShowScrollDown(el.scrollHeight - target - el.clientHeight > BOTTOM_PIN_TOLERANCE_PX)
        el.scrollTop = target
        curPending.lastAppliedTop = target
        el.dispatchEvent(new Event("scroll"))
        // Confirm for 2 animation frames in case lazy layout/fonts expand scrollHeight
        if (curPending.settledFrames < 2) {
          curPending.settledFrames += 1
          restoreRafRef.current = window.requestAnimationFrame(tryRestore)
          return
        }
        pendingScrollRestoreRef.current = null
        restoreRafRef.current = null
        return
      }
      attempts += 1
      if (attempts < MAX_RESTORE_FRAMES) {
        restoreRafRef.current = window.requestAnimationFrame(tryRestore)
      } else {
        pendingScrollRestoreRef.current = null
        restoreRafRef.current = null
      }
    }

    tryRestore()
    return () => {
      cancelled = true
      if (restoreRafRef.current !== null) {
        window.cancelAnimationFrame(restoreRafRef.current)
        restoreRafRef.current = null
      }
    }
  }, [scopeKey, p.turnsCount, streamMountSeq, latest])

  const handleChatScrollPersist = useCallback((el: { scrollTop: number; scrollHeight: number; clientHeight: number }) => {
    if (!scopeKey) return
    if (pendingScrollRestoreRef.current?.scopeKey === scopeKey) return
    if (el.scrollHeight <= el.clientHeight + 8) return
    const cur = latest.current
    const distToBottom = Math.max(0, el.scrollHeight - el.scrollTop - el.clientHeight)
    pendingScrollWriteRef.current = {
      workspacePath: cur.workspacePath,
      sessionId: cur.sessionId,
      scrollTop: Math.max(0, Math.round(el.scrollTop)),
      pinnedAtBottom: distToBottom <= BOTTOM_PIN_TOLERANCE_PX,
      scrollHeight: Math.max(0, Math.round(el.scrollHeight)),
    }
    clearTimerRef(scrollTimerRef)
    scrollTimerRef.current = window.setTimeout(() => {
      scrollTimerRef.current = null
      flushPendingScroll()
    }, SCROLL_DEBOUNCE_MS)
  }, [flushPendingScroll, latest, scopeKey])

  const notifyChatStreamMounted = useCallback(() => {
    setStreamMountSeq((n) => n + 1)
  }, [])

  return {
    scopeKey,
    clearPersistedDraft,
    flushPendingDraft,
    flushPendingScroll,
    handleChatScrollPersist,
    notifyChatStreamMounted,
  }
}

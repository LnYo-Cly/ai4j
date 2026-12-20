import { useCallback, useEffect, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { extractSelectedTextInContainer } from "@/lib/selectionText"
import { useResizablePane } from "@/components/ui/resize-handle"
import { getCollapsedSidebarWidth, hasOverlayWindowControls } from "@/components/WindowControls"
import { clearTimerRef, makeId, useLatestRef, useMediaQuery, useWindowListener } from "@/hooks/hookUtils"
import { useAppearance } from "@/hooks/useAppearance"
import { useAppZoom } from "@/hooks/useAppZoom"
import {
  captureSidePanelTriggerElement,
  computeFourColumnMetrics,
  computeShellLayoutMetrics,
  MIN_CENTER_INLINE_WIDTH,
  restoreSidePanelTriggerElement,
  type CapturedSidePanelTrigger,
} from "@/lib/sidePanelHistory"
import { buildGuiModeChangePatch } from "@/lib/themeEngine"
import type { NavPage, QuotedSnippet, RightDockTab, SettingsSnapshot } from "@/types"

type SetState<T> = Dispatch<SetStateAction<T>>
export interface UseShellChromeParams {
  client: DesktopDaemonClient, t: TFunction, connected: boolean, busy: boolean, sidebarOpen: boolean
  rightDockOpen?: boolean, overviewOpen?: boolean, onToggleOverview?: () => void, onCloseOverview?: () => void
  onRestoreTriggerFocus?: () => void
  settings: SettingsSnapshot | null, setSettings: SetState<SettingsSnapshot | null>
  commandPaletteOpen: boolean, setCommandPaletteOpen: SetState<boolean>
  shortcutsModalOpen: boolean, setShortcutsModalOpen: SetState<boolean>, hasBlockingModalOpen: boolean
  setNavPage: SetState<NavPage>, setRightDockOpen: SetState<boolean>, setRightDockTab: SetState<RightDockTab>
  setSideQuestionQuote: SetState<QuotedSnippet | null>, setSideQuestionFocusSignal: SetState<number>
  chatScrollRef: MutableRefObject<HTMLDivElement | null>, composerRef: MutableRefObject<InlineTokenComposerHandle | null>
  handleNewSessionRef: MutableRefObject<() => void>, flushAllStreamingToTurns: () => void, showToast: (msg: string) => void
}

/**
 * Owns `rightDockOpen` and synchronously captures `document.activeElement`
 * BEFORE React renders/commits `inert` on underlying surfaces, then restores
 * focus exactly once (with mounted trigger fallback) after closing.
 */
export function useRightDockFocusState(initialOpen = false) {
  const [rightDockOpen, setRawRightDockOpen] = useState(initialOpen)
  const openRef = useRef(rightDockOpen)
  openRef.current = rightDockOpen
  const triggerRef = useRef<CapturedSidePanelTrigger | null>(null)
  const restorePendingRef = useRef(false)

  const setRightDockOpen = useCallback<SetState<boolean>>((next) => {
    const prev = openRef.current
    const resolved = typeof next === "function" ? next(prev) : next
    if (!prev && resolved) {
      triggerRef.current = captureSidePanelTriggerElement()
      restorePendingRef.current = true
    }
    openRef.current = resolved
    setRawRightDockOpen(resolved)
  }, [])

  const restoreTriggerFocus = useCallback(() => {
    if (openRef.current || !restorePendingRef.current) return
    restorePendingRef.current = false
    const captured = triggerRef.current
    triggerRef.current = null
    if (typeof window !== "undefined" && typeof window.requestAnimationFrame === "function") {
      window.requestAnimationFrame(() => {
        restoreSidePanelTriggerElement(captured)
      })
    } else {
      restoreSidePanelTriggerElement(captured)
    }
  }, [])

  return { rightDockOpen, setRightDockOpen, restoreTriggerFocus }
}

function patchGuiSettings(setSettings: SetState<SettingsSnapshot | null>, guiPatch: Record<string, unknown>, theme?: string) {
  setSettings((cur) => {
    if (!cur) return cur
    const curApp = (cur.values.appearance ?? {}) as Record<string, unknown>
    const curGui = (curApp.gui && typeof curApp.gui === "object" ? curApp.gui : {}) as Record<string, unknown>
    return { ...cur, values: { ...cur.values, ...(theme ? { general: { ...(cur.values.general ?? {}), theme } } : {}), appearance: { ...curApp, gui: { ...curGui, ...guiPatch } } } }
  })
}
const takeSelectedChatText = (el: HTMLDivElement | null) => {
  const selected = extractSelectedTextInContainer(el)
  if (selected) try { window.getSelection()?.removeAllRanges() } catch { /* ignore */ }
  return selected
}

export function useShellChrome(p: UseShellChromeParams) {
  const latest = useLatestRef(p)
  const { client, connected, sidebarOpen, settings, setSettings, showToast } = p
  const { appearance, resolvedMode: theme, setLocalGuiMode, setLocalGuiZoom } = useAppearance(settings)
  const [viewportWidth, setViewportWidth] = useState(() => (typeof window === "undefined" ? 1440 : window.innerWidth))
  const [mobileDrawerOpen, setMobileDrawerOpen] = useState(false)
  const [sidePanelWide, setSidePanelWide] = useState(false)
  const isMobileViewport = useMediaQuery("(max-width: 639px)", (m) => { if (!m) setMobileDrawerOpen(false) })
  const lastEscAtRef = useRef(0)
  const zoomPersistTimerRef = useRef<number | null>(null)
  useWindowListener("resize", () => setViewportWidth(window.innerWidth))

  const maxLeftSidebarWidth = Math.max(240, Math.min(420, viewportWidth - 460))
  const leftSidebarPane = useResizablePane("ai4j:pane:left-sidebar", 252, 200, maxLeftSidebarWidth)
  const minRightDockWidth = Math.min(hasOverlayWindowControls() ? 380 : 300, viewportWidth)
  const sidebarRenderedWidth = isMobileViewport ? 0 : (sidebarOpen ? leftSidebarPane.size : getCollapsedSidebarWidth())
  const inlineAvailableMax = viewportWidth - sidebarRenderedWidth - MIN_CENTER_INLINE_WIDTH
  const maxRightDockWidth = isMobileViewport
    ? Math.max(minRightDockWidth, viewportWidth)
    : inlineAvailableMax >= minRightDockWidth
      ? Math.max(minRightDockWidth, Math.min(1120, inlineAvailableMax))
      : Math.max(minRightDockWidth, Math.min(1120, viewportWidth - 48))
  const rightDockPane = useResizablePane("ai4j:pane:right-dock", 420, minRightDockWidth, maxRightDockWidth)
  const effectiveRightDockWidth = isMobileViewport ? Math.min(420, viewportWidth) : Math.max(minRightDockWidth, Math.min(rightDockPane.size, maxRightDockWidth))
  const layoutMetrics = computeShellLayoutMetrics({
    viewportWidth,
    sidebarOpen,
    sidebarWidth: leftSidebarPane.size,
    collapsedSidebarWidth: getCollapsedSidebarWidth(),
    rightDockOpen: Boolean(p.rightDockOpen),
    rightDockWidth: effectiveRightDockWidth,
    minRightDockWidth,
    maxRightDockWidth,
    isMobileViewport,
    wide: sidePanelWide,
  })
  const sidePanelWideRef = useRef(sidePanelWide)
  sidePanelWideRef.current = sidePanelWide
  const fourColumn = computeFourColumnMetrics({
    viewportWidth,
    sidebarWidth: sidebarRenderedWidth,
    rightDockWidth: effectiveRightDockWidth,
    isMobile: isMobileViewport,
  })
  const prevRightDockOpenRef = useRef(Boolean(p.rightDockOpen))
  useEffect(() => {
    if (sidePanelWide && !layoutMetrics.canExpandWide) setSidePanelWide(false)
  }, [sidePanelWide, layoutMetrics.canExpandWide])
  useEffect(() => {
    const isOpen = Boolean(p.rightDockOpen)
    const wasOpen = prevRightDockOpenRef.current
    prevRightDockOpenRef.current = isOpen
    if (wasOpen && !isOpen) latest.current.onRestoreTriggerFocus?.()
  }, [p.rightDockOpen])

  const handleUpdateSettingsSection = useCallback(async (namespace: string, patch: Record<string, unknown>) => {
    if (connected) setSettings(await client.updateSettings(namespace, patch))
  }, [client, connected, setSettings])
  const handleRefreshSettings = useCallback(async () => {
    if (connected) try { setSettings(await client.getSettings()) } catch { /* ignore */ }
  }, [client, connected, setSettings])
  const handleToggleTheme = useCallback(() => {
    const next = theme === "light" ? "dark" : "light"
    const guiPatch = buildGuiModeChangePatch(appearance, next, next === "dark")
    setLocalGuiMode(next)
    patchGuiSettings(setSettings, guiPatch, next)
    if (connected) void client.updateSettings("appearance", { gui: guiPatch }).then(setSettings).catch(() => {})
  }, [appearance, client, connected, setLocalGuiMode, setSettings, theme])
  const handleZoomChange = useCallback((nextZoom: number) => {
    setLocalGuiZoom(nextZoom)
    patchGuiSettings(setSettings, { zoom: nextZoom })
    if (!connected) return
    clearTimerRef(zoomPersistTimerRef)
    zoomPersistTimerRef.current = window.setTimeout(() => {
      zoomPersistTimerRef.current = null
      void client.updateSettings("appearance", { gui: { zoom: nextZoom } }).then(setSettings).catch(() => {})
    }, 250)
  }, [client, connected, setLocalGuiZoom, setSettings])
  useAppZoom({ zoom: appearance.gui.zoom, onZoomChange: handleZoomChange, onToast: showToast })

  useWindowListener("keydown", (e) => {
    const cur = latest.current
    const [mod, key] = [e.metaKey || e.ctrlKey, e.key.toLowerCase()]
    const run = (fn: () => void) => {
      e.preventDefault()
      fn()
    }
    if (mod && e.altKey && !e.shiftKey && (e.code === "KeyO" || key === "o")) {
      if (cur.onToggleOverview) return run(() => cur.onToggleOverview?.())
    }
    if (mod && !e.altKey) {
      if (key === "k" || e.key === "/") return run(() => {
        cur.setShortcutsModalOpen(key === "k" ? false : (v) => !v)
        cur.setCommandPaletteOpen(key === "k" ? (v) => !v : false)
      })
      if (e.key === "," || (e.shiftKey && key === "n")) return run(() => {
        cur.setCommandPaletteOpen(false)
        cur.setShortcutsModalOpen(false)
        if (e.key === ",") cur.setNavPage("settings")
        else cur.handleNewSessionRef.current()
      })
      if (!e.shiftKey && key === "b") return run(() => cur.setRightDockOpen((prev) => {
        if (!prev) cur.setNavPage("workbench")
        return !prev
      }))
      if (!e.shiftKey && (key === "l" || key === "e")) {
        const selected = takeSelectedChatText(cur.chatScrollRef.current)
        if (key === "l") return selected ? run(() => {
          cur.composerRef.current?.insertQuoteToken({ id: makeId("q"), text: selected })
          window.requestAnimationFrame(() => cur.composerRef.current?.focus())
        }) : undefined
        return run(() => {
          if (selected) cur.setSideQuestionQuote({ id: makeId("sq-q"), text: selected })
          cur.setNavPage("workbench")
          cur.setRightDockOpen(true)
          cur.setRightDockTab("side-question")
          cur.setSideQuestionFocusSignal((n) => n + 1)
        })
      }
    }
    if (e.key === "?" && !mod && !e.altKey && !cur.commandPaletteOpen && !cur.hasBlockingModalOpen) {
      const el = e.target as HTMLElement | null
      if (!el || (!["INPUT", "TEXTAREA", "SELECT"].includes(el.tagName) && !el.isContentEditable)) return run(() => cur.setShortcutsModalOpen((v) => !v))
    }
    if (e.key === "Escape") {
      if (e.defaultPrevented) return
      if (cur.commandPaletteOpen || cur.shortcutsModalOpen) return run(() => (cur.commandPaletteOpen ? cur.setCommandPaletteOpen(false) : cur.setShortcutsModalOpen(false)))
      if (cur.hasBlockingModalOpen) return
      if (cur.rightDockOpen) {
        if (sidePanelWideRef.current) return run(() => setSidePanelWide(false))
        return run(() => cur.setRightDockOpen(false))
      }
      if (cur.overviewOpen && cur.onCloseOverview) return run(() => cur.onCloseOverview?.())
      if (!cur.busy) return
      const now = Date.now()
      if (now - lastEscAtRef.current < 1200) {
        lastEscAtRef.current = 0
        cur.flushAllStreamingToTurns()
        void cur.client.abort()
        cur.showToast(cur.t("appWave3.abortedGen"))
      } else {
        lastEscAtRef.current = now
        cur.showToast(cur.t("appWave3.pressEscAgain"))
      }
    }
  })

  return {
    theme, viewportWidth, isMobileViewport, mobileDrawerOpen, setMobileDrawerOpen, maxLeftSidebarWidth,
    leftSidebarPane, maxRightDockWidth, rightDockPane, effectiveRightDockWidth, sidePanelWide,
    setSidePanelWide, isRightDockOverlay: layoutMetrics.isRightDockOverlay, centerNetWidth: layoutMetrics.centerNetWidth,
    isCompactCenter: layoutMetrics.isCompactCenter, canExpandSidePanelWide: layoutMetrics.canExpandWide,
    widePanelWidth: layoutMetrics.widePanelWidth, isSidePanelModal: layoutMetrics.isSidePanelModal,
    canCoexistOverview: fourColumn.canCoexist, fourColumnChatWidth: fourColumn.chatWidth,
    handleUpdateSettingsSection, handleRefreshSettings, handleToggleTheme,
  }
}

import { useCallback, useEffect, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { extractSelectedTextInContainer } from "@/components/ai/SelectionQuoteToolbar"
import { useResizablePane } from "@/components/ui/resize-handle"
import { getCollapsedSidebarWidth, hasOverlayWindowControls } from "@/components/WindowControls"
import { useAppearance } from "@/hooks/useAppearance"
import { useAppZoom } from "@/hooks/useAppZoom"
import { buildGuiModeChangePatch } from "@/lib/themeEngine"
import type { NavPage, QuotedSnippet, RightDockTab, SettingsSnapshot } from "@/types"

export interface UseShellChromeParams {
  client: DesktopDaemonClient
  t: TFunction
  connected: boolean
  busy: boolean
  sidebarOpen: boolean
  settings: SettingsSnapshot | null
  setSettings: Dispatch<SetStateAction<SettingsSnapshot | null>>
  commandPaletteOpen: boolean
  setCommandPaletteOpen: Dispatch<SetStateAction<boolean>>
  shortcutsModalOpen: boolean
  setShortcutsModalOpen: Dispatch<SetStateAction<boolean>>
  hasBlockingModalOpen: boolean
  setNavPage: Dispatch<SetStateAction<NavPage>>
  setRightDockOpen: Dispatch<SetStateAction<boolean>>
  setRightDockTab: Dispatch<SetStateAction<RightDockTab>>
  setSideQuestionQuote: Dispatch<SetStateAction<QuotedSnippet | null>>
  setSideQuestionFocusSignal: Dispatch<SetStateAction<number>>
  chatScrollRef: MutableRefObject<HTMLDivElement | null>
  composerRef: MutableRefObject<InlineTokenComposerHandle | null>
  handleNewSessionRef: MutableRefObject<() => void>
  flushAllStreamingToTurns: () => void
  showToast: (msg: string) => void
}

export function useShellChrome(p: UseShellChromeParams) {
  const {
    client, t, connected, busy, sidebarOpen, settings, setSettings,
    commandPaletteOpen, setCommandPaletteOpen, shortcutsModalOpen, setShortcutsModalOpen,
    hasBlockingModalOpen, setNavPage, setRightDockOpen, setRightDockTab,
    setSideQuestionQuote, setSideQuestionFocusSignal, chatScrollRef, composerRef,
    handleNewSessionRef, flushAllStreamingToTurns, showToast,
  } = p

  const { appearance, resolvedMode: theme, setLocalGuiMode, setLocalGuiZoom } = useAppearance(settings)
  const [viewportWidth, setViewportWidth] = useState(() => (typeof window === "undefined" ? 1440 : window.innerWidth))
  const [isMobileViewport, setIsMobileViewport] = useState(() =>
    typeof window !== "undefined" && typeof window.matchMedia === "function"
      ? window.matchMedia("(max-width: 639px)").matches
      : false,
  )
  const [mobileDrawerOpen, setMobileDrawerOpen] = useState(false)
  const [sidePanelWide, setSidePanelWide] = useState(false)
  const lastEscAtRef = useRef(0)
  const zoomPersistTimerRef = useRef<number | null>(null)

  useEffect(() => {
    if (typeof window === "undefined") return
    const onResize = () => setViewportWidth(window.innerWidth)
    window.addEventListener("resize", onResize)
    let mql: MediaQueryList | null = null
    const onMediaChange = (e: MediaQueryListEvent) => {
      setIsMobileViewport(e.matches)
      if (!e.matches) setMobileDrawerOpen(false)
    }
    if (typeof window.matchMedia === "function") {
      mql = window.matchMedia("(max-width: 639px)")
      setIsMobileViewport(mql.matches)
      mql.addEventListener("change", onMediaChange)
    }
    return () => {
      window.removeEventListener("resize", onResize)
      mql?.removeEventListener("change", onMediaChange)
    }
  }, [])

  const maxLeftSidebarWidth = Math.max(240, Math.min(420, viewportWidth - 460))
  const leftSidebarPane = useResizablePane("ai4j:pane:left-sidebar", 252, 200, maxLeftSidebarWidth)
  const minRightDockWidth = Math.min(hasOverlayWindowControls() ? 380 : 300, viewportWidth)
  const maxRightDockWidth = isMobileViewport
    ? Math.max(minRightDockWidth, viewportWidth)
    : Math.max(
        minRightDockWidth,
        Math.min(1120, viewportWidth - (sidebarOpen ? leftSidebarPane.size : getCollapsedSidebarWidth()) - 320),
      )
  const rightDockPane = useResizablePane("ai4j:pane:right-dock", 420, minRightDockWidth, maxRightDockWidth)
  const effectiveRightDockWidth = isMobileViewport
    ? Math.min(420, viewportWidth)
    : Math.max(minRightDockWidth, Math.min(rightDockPane.size, maxRightDockWidth))

  const handleUpdateSettingsSection = useCallback(
    async (namespace: string, patch: Record<string, unknown>) => {
      if (!connected) return
      setSettings(await client.updateSettings(namespace, patch))
    },
    [client, connected, setSettings],
  )

  const handleRefreshSettings = useCallback(async () => {
    if (!connected) return
    try {
      setSettings(await client.getSettings())
    } catch {
      // keep existing settings snapshot
    }
  }, [client, connected, setSettings])

  const handleToggleTheme = useCallback(() => {
    const next = theme === "light" ? "dark" : "light"
    const guiPatch = buildGuiModeChangePatch(appearance, next, next === "dark")
    setLocalGuiMode(next)
    setSettings((cur) => {
      if (!cur) return cur
      const curApp = (cur.values.appearance ?? {}) as Record<string, unknown>
      const curGui = (curApp.gui && typeof curApp.gui === "object" ? curApp.gui : {}) as Record<string, unknown>
      return {
        ...cur,
        values: {
          ...cur.values,
          general: { ...(cur.values.general ?? {}), theme: next },
          appearance: { ...curApp, gui: { ...curGui, ...guiPatch } },
        },
      }
    })
    if (connected) void client.updateSettings("appearance", { gui: guiPatch }).then(setSettings).catch(() => {})
  }, [appearance, client, connected, setLocalGuiMode, setSettings, theme])

  const handleZoomChange = useCallback(
    (nextZoom: number) => {
      setLocalGuiZoom(nextZoom)
      setSettings((cur) => {
        if (!cur) return cur
        const curApp = (cur.values.appearance ?? {}) as Record<string, unknown>
        const curGui = (curApp.gui && typeof curApp.gui === "object" ? curApp.gui : {}) as Record<string, unknown>
        return {
          ...cur,
          values: { ...cur.values, appearance: { ...curApp, gui: { ...curGui, zoom: nextZoom } } },
        }
      })
      if (!connected) return
      if (zoomPersistTimerRef.current !== null) window.clearTimeout(zoomPersistTimerRef.current)
      zoomPersistTimerRef.current = window.setTimeout(() => {
        zoomPersistTimerRef.current = null
        void client.updateSettings("appearance", { gui: { zoom: nextZoom } }).then(setSettings).catch(() => {})
      }, 250)
    },
    [client, connected, setLocalGuiZoom, setSettings],
  )
  useAppZoom({ zoom: appearance.gui.zoom, onZoomChange: handleZoomChange, onToast: showToast })

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const mod = e.metaKey || e.ctrlKey
      const keyLower = e.key.toLowerCase()
      if (mod && !e.altKey && keyLower === "k") {
        e.preventDefault()
        setShortcutsModalOpen(false)
        setCommandPaletteOpen((v) => !v)
        return
      }
      if (mod && !e.altKey && e.key === ",") {
        e.preventDefault()
        setCommandPaletteOpen(false)
        setShortcutsModalOpen(false)
        setNavPage("settings")
        return
      }
      if (mod && !e.altKey && e.key === "/") {
        e.preventDefault()
        setCommandPaletteOpen(false)
        setShortcutsModalOpen((v) => !v)
        return
      }
      if (mod && e.shiftKey && !e.altKey && keyLower === "n") {
        e.preventDefault()
        setCommandPaletteOpen(false)
        setShortcutsModalOpen(false)
        handleNewSessionRef.current()
        return
      }
      if (mod && !e.shiftKey && !e.altKey && keyLower === "b") {
        e.preventDefault()
        setRightDockOpen((prev) => {
          const next = !prev
          if (next) setNavPage("workbench")
          return next
        })
        return
      }
      if (mod && !e.shiftKey && !e.altKey && keyLower === "l") {
        const selected = extractSelectedTextInContainer(chatScrollRef.current)
        if (selected) {
          e.preventDefault()
          try { window.getSelection()?.removeAllRanges() } catch { /* ignore */ }
          composerRef.current?.insertQuoteToken({ id: `q-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`, text: selected })
          window.requestAnimationFrame(() => composerRef.current?.focus())
          return
        }
      }
      if (mod && !e.shiftKey && !e.altKey && keyLower === "e") {
        e.preventDefault()
        const selected = extractSelectedTextInContainer(chatScrollRef.current)
        if (selected) {
          try { window.getSelection()?.removeAllRanges() } catch { /* ignore */ }
          setSideQuestionQuote({ id: `sq-q-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`, text: selected })
        }
        setNavPage("workbench")
        setRightDockOpen(true)
        setRightDockTab("side-question")
        setSideQuestionFocusSignal((n) => n + 1)
        return
      }
      if (e.key === "?" && !mod && !e.altKey && !commandPaletteOpen && !hasBlockingModalOpen) {
        const target = e.target as HTMLElement | null
        const inEditable = target && (target.tagName === "INPUT" || target.tagName === "TEXTAREA" || target.tagName === "SELECT" || target.isContentEditable)
        if (!inEditable) {
          e.preventDefault()
          setShortcutsModalOpen((v) => !v)
          return
        }
      }
      if (e.key === "Escape") {
        if (commandPaletteOpen) {
          e.preventDefault()
          setCommandPaletteOpen(false)
          return
        }
        if (shortcutsModalOpen) {
          e.preventDefault()
          setShortcutsModalOpen(false)
          return
        }
        if (!busy) return
        const now = Date.now()
        if (now - lastEscAtRef.current < 1200) {
          lastEscAtRef.current = 0
          flushAllStreamingToTurns()
          void client.abort()
          showToast(t("appWave3.abortedGen"))
        } else {
          lastEscAtRef.current = now
          showToast(t("appWave3.pressEscAgain"))
        }
      }
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [
    busy, chatScrollRef, client, commandPaletteOpen, composerRef, flushAllStreamingToTurns,
    handleNewSessionRef, hasBlockingModalOpen, setCommandPaletteOpen, setNavPage,
    setRightDockOpen, setRightDockTab, setShortcutsModalOpen, setSideQuestionFocusSignal,
    setSideQuestionQuote, shortcutsModalOpen, showToast, t,
  ])

  return {
    theme,
    viewportWidth,
    isMobileViewport,
    mobileDrawerOpen,
    setMobileDrawerOpen,
    maxLeftSidebarWidth,
    leftSidebarPane,
    maxRightDockWidth,
    rightDockPane,
    effectiveRightDockWidth,
    sidePanelWide,
    setSidePanelWide,
    handleUpdateSettingsSection,
    handleRefreshSettings,
    handleToggleTheme,
  }
}

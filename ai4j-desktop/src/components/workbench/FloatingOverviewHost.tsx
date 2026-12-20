import type React from "react"
import { useCallback, useEffect, useRef, useState, type CSSProperties, type Dispatch, type SetStateAction } from "react"
import { canInlineOverviewPanel, computeFourColumnMetrics, OVERVIEW_INLINE_RESERVE_PX } from "@/lib/sidePanelHistory"
import { cn } from "@/lib/utils"
import type { NavPage } from "@/types"

export type OverviewLayoutMode = "closed" | "column" | "inline" | "overlay"

export interface FloatingOverviewHostProps {
  open: boolean
  inline: boolean
  /** `column` squeezes chat instead of floating over it; `float` keeps the legacy overlay/inline card. */
  layout?: "float" | "column"
  onClose: () => void
  children: React.ReactNode | ((mode: "inline" | "overlay") => React.ReactNode)
}

const EXIT_UNMOUNT_MS = 220
const COLUMN_EXIT_UNMOUNT_MS = 160

export function buildOverviewStageStyle(inlineActive: boolean): CSSProperties {
  return { "--ai4j-overview-inset": inlineActive ? `${OVERVIEW_INLINE_RESERVE_PX}px` : "0px" } as CSSProperties
}

export function resolveOverviewInlineMode(params: {
  isChatStage: boolean
  workbenchTab: string
  centerNetWidth: number
  isMobile: boolean
  rightDockOpen: boolean
  hasSplitPane: boolean
}): boolean {
  if (!params.isChatStage || params.workbenchTab !== "chat") return false
  return canInlineOverviewPanel(params.centerNetWidth, {
    isMobile: params.isMobile,
    hasRightDock: params.rightDockOpen,
    hasSplitPane: params.hasSplitPane,
  })
}

/**
 * Resolves how the Overview panel is laid out.
 * - `column`: wide desktop with enough budget for nav | chat | Overview | side panel.
 * - `inline`: floats beside the centered chat column (no side panel).
 * - `overlay`: narrow desktop / split pane; dismisses on outside click.
 */
export function resolveOverviewLayoutMode(params: {
  isChatStage: boolean
  workbenchTab: string
  centerNetWidth: number
  viewportWidth: number
  sidebarWidth: number
  rightDockWidth: number
  isMobile: boolean
  rightDockOpen: boolean
  hasSplitPane: boolean
  open: boolean
}): OverviewLayoutMode {
  if (!params.open || !params.isChatStage || params.workbenchTab !== "chat" || params.isMobile) return "closed"
  if (params.rightDockOpen) {
    const four = computeFourColumnMetrics({
      viewportWidth: params.viewportWidth,
      sidebarWidth: params.sidebarWidth,
      rightDockWidth: params.rightDockWidth,
      isMobile: params.isMobile,
      hasSplitPane: params.hasSplitPane,
    })
    if (four.canCoexist) return "column"
    return "closed"
  }
  return resolveOverviewInlineMode(params) ? "inline" : "overlay"
}

export function useOverviewPanelControls<T extends { overview: boolean }>(params: {
  overviewOpen: boolean
  setModals: Dispatch<SetStateAction<T>>
  setNavPage: (page: NavPage) => void
  rightDockOpen: boolean
  setRightDockOpen: Dispatch<SetStateAction<boolean>>
  /** When true, Overview and the side panel may stay open together (wide 4-column budget). */
  canCoexist?: boolean
}) {
  const { overviewOpen, setModals, setNavPage, rightDockOpen, setRightDockOpen, canCoexist = true } = params
  const overviewOpenRef = useRef(overviewOpen)
  overviewOpenRef.current = overviewOpen

  const setOverviewOpen = useCallback((open: boolean) => {
    if (open) {
      setNavPage("workbench")
      if (!canCoexist) setRightDockOpen(false)
    }
    setModals((prev) => (prev.overview === open ? prev : { ...prev, overview: open }))
  }, [canCoexist, setModals, setNavPage, setRightDockOpen])

  const toggleOverview = useCallback(() => {
    setOverviewOpen(!overviewOpenRef.current)
  }, [setOverviewOpen])

  const closeOverview = useCallback(() => {
    setModals((prev) => (prev.overview ? { ...prev, overview: false } : prev))
  }, [setModals])

  useEffect(() => {
    if (rightDockOpen && !canCoexist) {
      setModals((prev) => (prev.overview ? { ...prev, overview: false } : prev))
    }
  }, [canCoexist, rightDockOpen, setModals])

  return { setOverviewOpen, toggleOverview, closeOverview }
}

/**
 * Non-modal floating host for SessionOverviewCard inside the desktop workbench canvas.
 * - Keeps DOM mounted through exit fade so closing plays the fast micro-slide fade-out
 *   before the centered chat column finishes re-centering.
 * - In wide inline mode, stays persistent while scrolling/clicking/typing in chat.
 * - In narrow overlay mode, closes on outside click so overlays never trap narrow viewports.
 */
export function FloatingOverviewHost({ open, inline, layout = "float", onClose, children }: FloatingOverviewHostProps) {
  const [mounted, setMounted] = useState(open)
  const [shown, setShown] = useState(open)
  const latchedInlineRef = useRef(inline)
  if (open) latchedInlineRef.current = inline
  const effectiveInline = open ? inline : latchedInlineRef.current
  const effectiveMode: "inline" | "overlay" = effectiveInline ? "inline" : "overlay"
  const isColumn = layout === "column"
  const panelRef = useRef<HTMLDivElement | null>(null)
  const onCloseRef = useRef(onClose)
  onCloseRef.current = onClose

  useEffect(() => {
    if (open) {
      setMounted(true)
      if (typeof window === "undefined" || typeof window.requestAnimationFrame !== "function") {
        setShown(true)
        return
      }
      let raf2 = 0
      const raf1 = window.requestAnimationFrame(() => {
        raf2 = window.requestAnimationFrame(() => setShown(true))
      })
      return () => {
        window.cancelAnimationFrame(raf1)
        if (raf2) window.cancelAnimationFrame(raf2)
      }
    }
    setShown(false)
    if (!mounted) return
    if (typeof window === "undefined") {
      setMounted(false)
      return
    }
    const timer = window.setTimeout(() => setMounted(false), isColumn ? COLUMN_EXIT_UNMOUNT_MS : EXIT_UNMOUNT_MS)
    return () => window.clearTimeout(timer)
  }, [open, mounted, isColumn])

  useEffect(() => {
    if (!open || inline || isColumn || typeof document === "undefined") return
    const handlePointerDown = (e: PointerEvent) => {
      const target = e.target as HTMLElement | null
      if (!target) return
      if (panelRef.current?.contains(target)) return
      if (target.closest?.('[data-testid="header-overview-btn"]')) return
      if (target.closest?.("[data-radix-popper-content-wrapper]")) return
      onCloseRef.current()
    }
    document.addEventListener("pointerdown", handlePointerDown)
    return () => document.removeEventListener("pointerdown", handlePointerDown)
  }, [open, inline, isColumn])

  if (!mounted) return null

  if (isColumn) {
    return (
      <div
        data-testid="floating-overview-host"
        data-layout-mode="column"
        className="flex h-full min-h-0 w-[264px] shrink-0 flex-col border-l border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]"
      >
        <div
          ref={panelRef}
          data-testid="floating-overview-panel"
          data-state={shown ? "open" : "closed"}
          data-layout-mode="column"
          aria-hidden={!open || undefined}
          inert={!open || undefined}
          className={cn(
            "ai4j-overview-column-motion flex min-h-0 flex-1 flex-col",
            open ? "pointer-events-auto" : "pointer-events-none",
          )}
        >
          {typeof children === "function" ? children("inline") : children}
        </div>
      </div>
    )
  }

  return (
    <div
      data-testid="floating-overview-host"
      data-layout-mode={effectiveMode}
      className="pointer-events-none absolute inset-y-0 right-0 z-20 flex items-start justify-end pt-3 pr-4 pb-3"
    >
      <div
        ref={panelRef}
        data-testid="floating-overview-panel"
        data-state={shown ? "open" : "closed"}
        data-layout-mode={effectiveMode}
        aria-hidden={!open || undefined}
        inert={!open || undefined}
        className={cn(
          "ai4j-overview-card-motion flex max-h-full min-h-0 flex-col",
          open ? "pointer-events-auto" : "pointer-events-none",
        )}
      >
        {typeof children === "function" ? children(effectiveMode) : children}
      </div>
    </div>
  )
}

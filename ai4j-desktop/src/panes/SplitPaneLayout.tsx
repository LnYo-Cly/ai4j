import React, { useCallback, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import { DEFAULT_SPLIT_RATIO, MAX_SPLIT_RATIO, MIN_SPLIT_RATIO, type PaneDescriptor } from "./paneTypes"

export interface SplitPaneLayoutProps {
  primaryNode: React.ReactNode
  secondaryPane: PaneDescriptor | null
  secondaryHeader?: React.ReactNode
  secondaryNode: React.ReactNode
  splitRatio: number
  compact?: boolean
  onSplitRatioChange: (ratio: number) => void
  onResetSplitRatio: () => void
}

export const SplitPaneLayout = React.memo(function SplitPaneLayout({
  primaryNode,
  secondaryPane,
  secondaryHeader,
  secondaryNode,
  splitRatio,
  compact = false,
  onSplitRatioChange,
  onResetSplitRatio,
}: SplitPaneLayoutProps) {
  const { t } = useTranslation()
  const containerRef = useRef<HTMLDivElement | null>(null)
  const [dragging, setDragging] = useState(false)

  const handlePointerDown = useCallback((e: React.PointerEvent<HTMLDivElement>) => {
    const container = containerRef.current
    if (!container) return
    e.preventDefault()
    const rect = container.getBoundingClientRect()
    if (rect.width <= 0) return
    setDragging(true)

    const onMove = (ev: PointerEvent) => {
      const next = (ev.clientX - rect.left) / rect.width
      onSplitRatioChange(Math.max(MIN_SPLIT_RATIO, Math.min(MAX_SPLIT_RATIO, next)))
    }
    const onUp = () => {
      setDragging(false)
      window.removeEventListener("pointermove", onMove)
      window.removeEventListener("pointerup", onUp)
      window.removeEventListener("pointercancel", onUp)
    }
    window.addEventListener("pointermove", onMove)
    window.addEventListener("pointerup", onUp)
    window.addEventListener("pointercancel", onUp)
  }, [onSplitRatioChange])

  const handleSeparatorKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
    if (e.key === "ArrowLeft") {
      e.preventDefault()
      onSplitRatioChange(Math.max(MIN_SPLIT_RATIO, splitRatio - 0.04))
    } else if (e.key === "ArrowRight") {
      e.preventDefault()
      onSplitRatioChange(Math.min(MAX_SPLIT_RATIO, splitRatio + 0.04))
    } else if (e.key === "Home") {
      e.preventDefault()
      onResetSplitRatio()
    }
  }

  const showSplit = Boolean(secondaryPane && secondaryNode && !compact)
  const primaryPct = `${Math.round(splitRatio * 1000) / 10}%`

  return (
    <div ref={containerRef} data-testid="split-pane-layout" data-split-active={showSplit ? "true" : "false"} className={cn("flex min-h-0 flex-1 overflow-hidden", dragging && "select-none")}>
      <div
        data-testid="split-pane-primary"
        style={showSplit ? { width: primaryPct, flexBasis: primaryPct } : undefined}
        className={cn("flex min-h-0 min-w-0 flex-col overflow-hidden", showSplit ? "shrink-0" : "flex-1")}
      >
        {primaryNode}
      </div>

      {showSplit && secondaryPane && (
        <>
          <div
            role="separator"
            tabIndex={0}
            aria-orientation="vertical"
            aria-label={t("panes.resizeSplit")}
            aria-valuemin={Math.round(MIN_SPLIT_RATIO * 100)}
            aria-valuemax={Math.round(MAX_SPLIT_RATIO * 100)}
            aria-valuenow={Math.round((splitRatio || DEFAULT_SPLIT_RATIO) * 100)}
            onPointerDown={handlePointerDown}
            onDoubleClick={onResetSplitRatio}
            onKeyDown={handleSeparatorKeyDown}
            data-testid="split-pane-divider"
            className={cn(
              "group relative z-10 w-1.5 shrink-0 cursor-col-resize bg-transparent transition-colors focus-visible:outline-none focus-visible:ring-1 focus-visible:ring-[var(--ai4j-accent)]",
              dragging && "bg-[var(--ai4j-accent)]/25",
            )}
          >
            <div className={cn("mx-auto h-full w-px transition-colors", dragging ? "bg-[var(--ai4j-accent)]" : "bg-[var(--ai4j-border-subtle)] group-hover:bg-[var(--ai4j-border-strong)]")} />
          </div>

          <section
            data-testid="split-pane-secondary"
            data-pane-id={secondaryPane.id}
            data-pane-kind={secondaryPane.kind}
            className="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]"
          >
            {secondaryHeader}
            <div className="flex min-h-0 flex-1 flex-col overflow-hidden">{secondaryNode}</div>
          </section>
        </>
      )}
    </div>
  )
})

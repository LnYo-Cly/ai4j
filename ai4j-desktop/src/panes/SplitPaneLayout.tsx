import { Maximize2, X } from "lucide-react"
import React, { useCallback, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import { DEFAULT_SPLIT_RATIO, MAX_SPLIT_RATIO, MIN_SPLIT_RATIO, type PaneDescriptor } from "./paneTypes"

export interface SplitPaneLayoutProps {
  primaryNode: React.ReactNode
  secondaryPane: PaneDescriptor | null
  secondaryNode: React.ReactNode
  secondaryIcon?: React.ReactNode
  splitRatio: number
  compact?: boolean
  onSplitRatioChange: (ratio: number) => void
  onResetSplitRatio: () => void
  onExpandSecondary: () => void
  onCloseSecondary: () => void
}

export const SplitPaneLayout = React.memo(function SplitPaneLayout({
  primaryNode,
  secondaryPane,
  secondaryNode,
  secondaryIcon,
  splitRatio,
  compact = false,
  onSplitRatioChange,
  onResetSplitRatio,
  onExpandSecondary,
  onCloseSecondary,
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
            <div className="flex h-9 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 px-3">
              <div className="flex min-w-0 items-center gap-1.5 text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                {secondaryIcon}
                <span className="truncate">{secondaryPane.title}</span>
              </div>
              <div className="flex shrink-0 items-center gap-1">
                <button
                  type="button"
                  data-testid="split-pane-expand-btn"
                  title={t("panes.expandFull")}
                  aria-label={t("panes.expandFull")}
                  onClick={onExpandSecondary}
                  className="inline-flex h-6 w-6 cursor-pointer items-center justify-center rounded-md text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
                >
                  <Maximize2 className="h-3.5 w-3.5" />
                </button>
                {secondaryPane.closable && (
                  <button
                    type="button"
                    data-testid="split-pane-close-btn"
                    title={t("panes.closePane")}
                    aria-label={t("panes.closePane")}
                    onClick={onCloseSecondary}
                    className="inline-flex h-6 w-6 cursor-pointer items-center justify-center rounded-md text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
                  >
                    <X className="h-3.5 w-3.5" />
                  </button>
                )}
              </div>
            </div>
            <div className="flex min-h-0 flex-1 flex-col overflow-hidden">{secondaryNode}</div>
          </section>
        </>
      )}
    </div>
  )
})

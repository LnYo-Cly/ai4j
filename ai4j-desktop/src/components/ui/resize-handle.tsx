import { useCallback, useEffect, useRef, useState } from "react"
import { cn } from "@/lib/utils"

/**
 * Persists a resizable split-pane dimension in localStorage with safe clamping and reset.
 */
export function useResizablePane(
  storageKey: string,
  defaultSize: number,
  minSize: number,
  maxSize: number,
) {
  const clamp = useCallback(
    (v: number) => {
      const hi = Math.max(minSize, maxSize)
      return Math.round(Math.max(minSize, Math.min(hi, v)))
    },
    [minSize, maxSize],
  )

  const [size, setSizeState] = useState<number>(() => {
    if (typeof window === "undefined") return defaultSize
    try {
      const raw = window.localStorage.getItem(storageKey)
      if (raw !== null) {
        const parsed = Number(raw)
        if (Number.isFinite(parsed) && parsed > 0) {
          return Math.round(Math.max(minSize, Math.min(Math.max(minSize, maxSize), parsed)))
        }
      }
    } catch {
      // ignore storage errors
    }
    return defaultSize
  })

  const [dragging, setDragging] = useState(false)

  const setSize = useCallback(
    (next: number | ((prev: number) => number)) => {
      setSizeState((prev) => {
        const resolved = typeof next === "function" ? next(prev) : next
        const clamped = clamp(resolved)
        try {
          window.localStorage.setItem(storageKey, String(clamped))
        } catch {
          // ignore storage errors
        }
        return clamped
      })
    },
    [clamp, storageKey],
  )

  const resetSize = useCallback(() => {
    setSize(defaultSize)
  }, [defaultSize, setSize])

  // Re-clamp smoothly if viewport shrinks maxSize below current size
  useEffect(() => {
    setSizeState((prev) => {
      const hi = Math.max(minSize, maxSize)
      return prev > hi ? Math.round(hi) : prev < minSize ? Math.round(minSize) : prev
    })
  }, [minSize, maxSize])

  return {
    size: clamp(size),
    setSize,
    resetSize,
    dragging,
    setDragging,
  }
}

export interface ResizeHandleProps {
  /** Which edge of the pane this sash sits on (or standalone divider direction). */
  direction?: "horizontal" | "vertical"
  /**
   * "grow-right": dragging right increases size (e.g. left sidebar right edge)
   * "grow-left": dragging left increases size (e.g. right dock / inspector left edge)
   * "grow-down": dragging down increases height
   * "grow-up": dragging up increases height
   */
  edge?: "grow-right" | "grow-left" | "grow-down" | "grow-up"
  currentSize: number
  minSize: number
  maxSize: number
  onResize: (nextSize: number) => void
  onReset?: () => void
  onDraggingChange?: (dragging: boolean) => void
  title?: string
  className?: string
  /** If true, renders as an overlay handle (`absolute inset-y-0`) instead of a flex item. */
  overlay?: "left" | "right" | "top" | "bottom"
}

/**
 * IDE-grade Sash / Split-Pane Resize Handle:
 * - Uses Pointer Events + setPointerCapture so dragging over iframes/webviews never drops events
 * - Locks body cursor & user-select during active drag
 * - Supports keyboard Left/Right/Up/Down arrows + Home (reset) for accessibility
 * - Double-click resets pane to its default width/height
 */
export function ResizeHandle({
  direction = "horizontal",
  edge = "grow-right",
  currentSize,
  minSize,
  maxSize,
  onResize,
  onReset,
  onDraggingChange,
  title = "拖拽调整宽度（双击恢复默认）",
  className,
  overlay,
}: ResizeHandleProps) {
  const [active, setActive] = useState(false)
  const dragRef = useRef<{
    pointerId: number
    startPos: number
    startSize: number
  } | null>(null)

  const isHorizontal = direction === "horizontal"

  const finishDrag = useCallback(
    (target?: HTMLElement | null) => {
      if (dragRef.current && target) {
        try {
          if (target.hasPointerCapture(dragRef.current.pointerId)) {
            target.releasePointerCapture(dragRef.current.pointerId)
          }
        } catch {
          // ignore
        }
      }
      dragRef.current = null
      setActive(false)
      onDraggingChange?.(false)
      if (typeof document !== "undefined") {
        document.body.style.userSelect = ""
        document.body.style.cursor = ""
      }
    },
    [onDraggingChange],
  )

  useEffect(() => {
    return () => {
      if (dragRef.current && typeof document !== "undefined") {
        document.body.style.userSelect = ""
        document.body.style.cursor = ""
      }
    }
  }, [])

  const handlePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return
    e.preventDefault()
    e.stopPropagation()
    const el = e.currentTarget
    try {
      el.setPointerCapture(e.pointerId)
    } catch {
      // ignore
    }
    dragRef.current = {
      pointerId: e.pointerId,
      startPos: isHorizontal ? e.clientX : e.clientY,
      startSize: currentSize,
    }
    setActive(true)
    onDraggingChange?.(true)
    if (typeof document !== "undefined") {
      document.body.style.userSelect = "none"
      document.body.style.cursor = isHorizontal ? "col-resize" : "row-resize"
    }
  }

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    const drag = dragRef.current
    if (!drag) return
    const pos = isHorizontal ? e.clientX : e.clientY
    const rawDelta = pos - drag.startPos
    const signedDelta =
      edge === "grow-left" || edge === "grow-up" ? -rawDelta : rawDelta
    const hi = Math.max(minSize, maxSize)
    const next = Math.round(Math.max(minSize, Math.min(hi, drag.startSize + signedDelta)))
    onResize(next)
  }

  const handlePointerUp = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!dragRef.current) return
    finishDrag(e.currentTarget)
  }

  const handleKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
    const step = e.shiftKey ? 32 : 12
    const hi = Math.max(minSize, maxSize)
    if (isHorizontal && (e.key === "ArrowLeft" || e.key === "ArrowRight")) {
      e.preventDefault()
      const dir = e.key === "ArrowRight" ? 1 : -1
      const signed = edge === "grow-left" ? -dir : dir
      onResize(Math.round(Math.max(minSize, Math.min(hi, currentSize + signed * step))))
    } else if (!isHorizontal && (e.key === "ArrowUp" || e.key === "ArrowDown")) {
      e.preventDefault()
      const dir = e.key === "ArrowDown" ? 1 : -1
      const signed = edge === "grow-up" ? -dir : dir
      onResize(Math.round(Math.max(minSize, Math.min(hi, currentSize + signed * step))))
    } else if (e.key === "Home" && onReset) {
      e.preventDefault()
      onReset()
    }
  }

  const overlayClass =
    overlay === "left"
      ? "absolute inset-y-0 -left-[3px] z-20 w-[7px]"
      : overlay === "right"
        ? "absolute inset-y-0 -right-[3px] z-20 w-[7px]"
        : overlay === "top"
          ? "absolute inset-x-0 -top-[3px] z-20 h-[7px]"
          : overlay === "bottom"
            ? "absolute inset-x-0 -bottom-[3px] z-20 h-[7px]"
            : isHorizontal
              ? "relative z-20 -mx-[3px] w-[7px] shrink-0 self-stretch"
              : "relative z-20 -my-[3px] h-[7px] shrink-0 self-stretch"

  return (
    <div
      role="separator"
      tabIndex={0}
      aria-orientation={isHorizontal ? "vertical" : "horizontal"}
      aria-valuenow={Math.round(currentSize)}
      aria-valuemin={Math.round(minSize)}
      aria-valuemax={Math.round(Math.max(minSize, maxSize))}
      title={title}
      onPointerDown={handlePointerDown}
      onPointerMove={handlePointerMove}
      onPointerUp={handlePointerUp}
      onPointerCancel={handlePointerUp}
      onDoubleClick={(e) => {
        e.preventDefault()
        onReset?.()
      }}
      onKeyDown={handleKeyDown}
      className={cn(
        "group select-none outline-none touch-none",
        isHorizontal ? "cursor-col-resize" : "cursor-row-resize",
        overlayClass,
        className,
      )}
    >
      {/* Visual 2px sash rail: transparent at rest, crisp accent on hover / active drag */}
      <div
        className={cn(
          "pointer-events-none transition-colors duration-150",
          isHorizontal
            ? "mx-auto h-full w-[2px]"
            : "my-auto h-[2px] w-full",
          active
            ? "bg-blue-500/85 dark:bg-blue-400/85"
            : "bg-transparent group-hover:bg-blue-500/50 group-focus-visible:bg-blue-500/70 dark:group-hover:bg-blue-400/50",
        )}
      />
    </div>
  )
}

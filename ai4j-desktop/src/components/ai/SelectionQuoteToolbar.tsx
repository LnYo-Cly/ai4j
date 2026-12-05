import { MessageSquareQuote, X } from "lucide-react"
import { useCallback, useEffect, useState, type RefObject } from "react"
import { createPortal } from "react-dom"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import type { QuotedSnippet } from "@/types"

const IS_MAC = typeof navigator !== "undefined" && /Mac|iPhone|iPad|iPod/i.test(navigator.platform || "")
export const QUOTE_SHORTCUT_LABEL = IS_MAC ? "⌘L" : "Ctrl+L"
export const SIDE_QUESTION_SHORTCUT_LABEL = IS_MAC ? "⌘E" : "Ctrl+E"

interface SelectionAnchor {
  text: string
  top: number
  left: number
}

interface SelectionQuoteToolbarProps {
  containerRef: RefObject<HTMLElement | null>
  onQuote: (text: string) => void
  onSideQuestion: (text: string) => void
  formatSelection?: (rawText: string) => string
}

export function splitLeadingQuotedBlocks(rawText: string): { quotes: string[]; body: string } {
  const normalized = rawText.replace(/\r\n/g, "\n")
  const lines = normalized.split("\n")
  const quotes: string[] = []
  let i = 0
  while (i < lines.length) {
    while (i < lines.length && lines[i].trim() === "") i++
    if (i >= lines.length || !lines[i].startsWith(">")) break
    const blockLines: string[] = []
    while (i < lines.length && lines[i].startsWith(">")) {
      blockLines.push(lines[i].replace(/^>\s?/, ""))
      i++
    }
    const joined = blockLines.join("\n").trim()
    if (joined) quotes.push(joined)
  }
  const body = lines.slice(i).join("\n").trim()
  return { quotes, body }
}

export function QuotedTurnCard({
  quote,
  compact = false,
}: {
  quote: string
  compact?: boolean
}) {
  const { t } = useTranslation()
  const [expanded, setExpanded] = useState(false)
  return (
    <button
      type="button"
      onClick={() => setExpanded((v) => !v)}
      title={expanded ? t("composer.collapseQuote") : t("composer.expandQuote")}
      className={cn(
        "rounded-xl border border-blue-200/80 bg-blue-50/80 px-3 py-1.5 text-left leading-relaxed text-blue-700 transition-colors hover:bg-blue-100/70 dark:border-blue-900/70 dark:bg-blue-500/12 dark:text-blue-300 cursor-pointer",
        compact ? "max-w-[88%] text-[12px]" : "max-w-[82%] text-[12.5px]",
      )}
    >
      <div className={cn("whitespace-pre-wrap break-words [overflow-wrap:anywhere]", !expanded && "line-clamp-2")}>
        <span className="mr-1 font-serif font-bold text-blue-500 dark:text-blue-400">“</span>
        {quote}
      </div>
    </button>
  )
}

function isEditableElement(node: Node | null): boolean {
  const el = node instanceof HTMLElement ? node : node?.parentElement
  if (!el) return false
  return Boolean(el.closest("input, textarea, select, [contenteditable='true'], [data-no-quote-toolbar]"))
}

export function extractSelectedTextInContainer(container: HTMLElement | null): string | null {
  if (!container) return null
  const sel = window.getSelection()
  if (!sel || sel.isCollapsed || sel.rangeCount === 0) return null
  const text = sel.toString().trim()
  if (!text) return null
  const range = sel.getRangeAt(0)
  const ancestor = range.commonAncestorContainer
  if (!container.contains(ancestor)) return null
  if (isEditableElement(range.startContainer) || isEditableElement(range.endContainer)) return null
  return text
}

export function SelectionQuoteToolbar({
  containerRef,
  onQuote,
  onSideQuestion,
  formatSelection,
}: SelectionQuoteToolbarProps) {
  const { t } = useTranslation()
  const [anchor, setAnchor] = useState<SelectionAnchor | null>(null)

  const syncSelection = useCallback(() => {
    const container = containerRef.current
    const text = extractSelectedTextInContainer(container)
    if (!text) {
      setAnchor(null)
      return
    }
    const sel = window.getSelection()
    if (!sel || sel.rangeCount === 0) {
      setAnchor(null)
      return
    }
    const range = sel.getRangeAt(0)
    const rects = range.getClientRects()
    const rect = rects.length > 0 ? rects[rects.length - 1] : range.getBoundingClientRect()
    if (!rect || (rect.width === 0 && rect.height === 0)) {
      setAnchor(null)
      return
    }

    const toolbarW = 264
    const toolbarH = 38
    const vw = window.innerWidth
    const vh = window.innerHeight
    const rawLeft = rect.right - toolbarW + 12
    const clampedLeft = Math.max(12, Math.min(vw - toolbarW - 12, rawLeft))
    const preferBelow = rect.bottom + 8 + toolbarH <= vh - 12
    const clampedTop = preferBelow
      ? Math.max(12, rect.bottom + 8)
      : Math.max(12, rect.top - toolbarH - 8)

    setAnchor({
      text,
      top: clampedTop,
      left: clampedLeft,
    })
  }, [containerRef])

  useEffect(() => {
    let rafId = 0
    const scheduleSync = () => {
      if (rafId) window.cancelAnimationFrame(rafId)
      rafId = window.requestAnimationFrame(() => {
        rafId = 0
        syncSelection()
      })
    }
    const clearToolbar = () => setAnchor(null)

    document.addEventListener("mouseup", scheduleSync)
    document.addEventListener("keyup", scheduleSync)
    document.addEventListener("selectionchange", scheduleSync)
    window.addEventListener("resize", clearToolbar)
    const container = containerRef.current
    container?.addEventListener("scroll", clearToolbar, { passive: true })

    return () => {
      if (rafId) window.cancelAnimationFrame(rafId)
      document.removeEventListener("mouseup", scheduleSync)
      document.removeEventListener("keyup", scheduleSync)
      document.removeEventListener("selectionchange", scheduleSync)
      window.removeEventListener("resize", clearToolbar)
      container?.removeEventListener("scroll", clearToolbar)
    }
  }, [containerRef, syncSelection])

  if (!anchor || typeof document === "undefined") return null

  const clearSelection = () => {
    try {
      window.getSelection()?.removeAllRanges()
    } catch {
      // ignore
    }
    setAnchor(null)
  }

  return createPortal(
    <div
      role="toolbar"
      aria-label="选中文本快捷操作"
      data-no-quote-toolbar="true"
      style={{ top: anchor.top, left: anchor.left }}
      onMouseDown={(e) => e.preventDefault()}
      className="fixed z-[var(--ai4j-z-floating-toolbar,95)] inline-flex items-center overflow-hidden rounded-xl border border-zinc-200/95 bg-white/98 p-0.5 text-[12px] shadow-[0_10px_28px_rgba(15,23,42,0.14)] backdrop-blur-md dark:border-zinc-700/90 dark:bg-[#18181C]/98 dark:shadow-[0_10px_28px_rgba(0,0,0,0.5)]"
    >
      <button
        type="button"
        onClick={() => {
          const text = formatSelection ? formatSelection(anchor.text) : anchor.text
          clearSelection()
          onQuote(text)
        }}
        className="inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-zinc-700 transition-colors hover:bg-zinc-100 hover:text-zinc-950 dark:text-zinc-200 dark:hover:bg-zinc-800 dark:hover:text-white cursor-pointer"
      >
        <span className="font-medium">{t("composer.quoteAction")}</span>
        <kbd className="font-sans text-[11px] text-zinc-400 dark:text-zinc-500">
          {QUOTE_SHORTCUT_LABEL}
        </kbd>
      </button>
      <span className="h-4 w-px bg-zinc-200/90 dark:bg-zinc-700/80" />
      <button
        type="button"
        onClick={() => {
          const text = formatSelection ? formatSelection(anchor.text) : anchor.text
          clearSelection()
          onSideQuestion(text)
        }}
        className="inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-zinc-700 transition-colors hover:bg-zinc-100 hover:text-zinc-950 dark:text-zinc-200 dark:hover:bg-zinc-800 dark:hover:text-white cursor-pointer"
      >
        <span className="font-medium">{t("composer.sideQuestionAction")}</span>
        <kbd className="font-sans text-[11px] text-zinc-400 dark:text-zinc-500">
          {SIDE_QUESTION_SHORTCUT_LABEL}
        </kbd>
      </button>
    </div>,
    document.body,
  )
}

interface QuoteChipListProps {
  quotes: QuotedSnippet[]
  onRemove: (id: string) => void
  onSendToSideQuestion?: (quote: QuotedSnippet) => void
  compact?: boolean
}

export function QuoteChipList({
  quotes,
  onRemove,
  onSendToSideQuestion,
  compact = false,
}: QuoteChipListProps) {
  const [hoveredId, setHoveredId] = useState<string | null>(null)

  if (quotes.length === 0) return null

  return (
    <div className={cn("flex flex-wrap items-center gap-1.5", compact ? "mb-1.5" : "mb-2")}>
      {quotes.map((q) => {
        const singleLine = q.text.replace(/\s+/g, " ").trim()
        const preview = singleLine.length > 42 ? `${singleLine.slice(0, 42)}…` : singleLine
        const isHovered = hoveredId === q.id
        return (
          <div
            key={q.id}
            className="relative max-w-full"
            onMouseEnter={() => setHoveredId(q.id)}
            onMouseLeave={() => setHoveredId((cur) => (cur === q.id ? null : cur))}
          >
            {/* Hover Full-Text Preview Card (Antigravity Quote Chip Preview Parity) */}
            {isHovered && (
              <div
                role="tooltip"
                className="pointer-events-none absolute bottom-full left-0 z-50 mb-2 w-[360px] max-w-[min(420px,calc(100vw-48px))] rounded-2xl border border-zinc-200/90 bg-white/98 p-3.5 text-[12.5px] leading-relaxed text-zinc-700 shadow-[0_14px_38px_rgba(15,23,42,0.14)] backdrop-blur-md dark:border-zinc-700/90 dark:bg-[#18181C]/98 dark:text-zinc-200 dark:shadow-[0_14px_38px_rgba(0,0,0,0.5)]"
              >
                <div className="max-h-[220px] overflow-y-auto whitespace-pre-wrap break-words">
                  {q.text}
                </div>
              </div>
            )}

            <div className="group/qchip inline-flex max-w-full items-center gap-1.5 rounded-lg border border-blue-200/80 bg-blue-50/85 px-2.5 py-1 text-[12px] text-blue-700 transition-colors hover:border-blue-300 hover:bg-blue-100/75 dark:border-blue-900/70 dark:bg-blue-500/16 dark:text-blue-300 dark:hover:bg-blue-500/16">
              <span className="shrink-0 font-serif text-[14px] leading-none font-bold text-blue-500 dark:text-blue-400">
                “
              </span>
              <span className="min-w-0 max-w-[280px] truncate font-medium">{preview}</span>
              {onSendToSideQuestion && (
                <button
                  type="button"
                  onClick={() => onSendToSideQuestion(q)}
                  title="转为旁白提问 (Ctrl+E)"
                  className="shrink-0 rounded p-0.5 text-blue-400 opacity-70 transition-all hover:bg-blue-200/60 hover:text-blue-700 hover:opacity-100 dark:hover:bg-blue-900/70 dark:hover:text-blue-200 cursor-pointer"
                >
                  <MessageSquareQuote className="h-3 w-3" />
                </button>
              )}
              <button
                type="button"
                onClick={() => onRemove(q.id)}
                title="移除引用"
                aria-label="移除引用"
                className="shrink-0 rounded p-0.5 text-blue-400 transition-colors hover:bg-blue-200/60 hover:text-blue-700 dark:hover:bg-blue-900/70 dark:hover:text-blue-200 cursor-pointer"
              >
                <X className="h-3 w-3" />
              </button>
            </div>
          </div>
        )
      })}
    </div>
  )
}

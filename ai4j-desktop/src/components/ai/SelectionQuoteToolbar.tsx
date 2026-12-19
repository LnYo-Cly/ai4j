import { MessageSquareQuote, X } from "lucide-react"
import { useCallback, useEffect, useState, type RefObject } from "react"
import { createPortal } from "react-dom"
import { useTranslation } from "react-i18next"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { parseFileLineQuote } from "@/lib/diffReviewBridge"
import { extractSelectedTextInContainer } from "@/lib/selectionText"
import { cn } from "@/lib/utils"
import type { QuotedSnippet } from "@/types"

export { extractSelectedTextInContainer }

const IS_MAC = typeof navigator !== "undefined" && /Mac|iPhone|iPad|iPod/i.test(navigator.platform || "")
export const QUOTE_SHORTCUT_LABEL = IS_MAC ? "⌘L" : "Ctrl+L"
export const SIDE_QUESTION_SHORTCUT_LABEL = IS_MAC ? "⌘E" : "Ctrl+E"
const DOC_SELECTION_EVENTS = ["mouseup", "keyup", "selectionchange"] as const
const TOOLBAR_BTN = "inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-zinc-700 transition-colors hover:bg-zinc-100 hover:text-zinc-950 dark:text-zinc-200 dark:hover:bg-zinc-800 dark:hover:text-white cursor-pointer"
const CHIP_ICON_BTN = "shrink-0 rounded p-0.5 text-blue-400 transition-colors hover:bg-blue-200/60 hover:text-blue-700 dark:hover:bg-blue-900/70 dark:hover:text-blue-200 cursor-pointer"

export function splitLeadingQuotedBlocks(rawText: string): { quotes: string[]; body: string } {
  const lines = rawText.replace(/\r\n/g, "\n").split("\n")
  const quotes: string[] = []
  let i = 0
  while (i < lines.length) {
    while (i < lines.length && lines[i].trim() === "") i++
    if (i >= lines.length || !lines[i].startsWith(">")) break
    const blockLines: string[] = []
    while (i < lines.length && lines[i].startsWith(">")) blockLines.push(lines[i++].replace(/^>\s?/, ""))
    const joined = blockLines.join("\n").trim()
    if (joined) quotes.push(joined)
  }
  return { quotes, body: lines.slice(i).join("\n").trim() }
}

export function QuotedTurnCard({ quote, compact = false }: { quote: string; compact?: boolean }) {
  const { t } = useTranslation()
  const [expanded, setExpanded] = useState(false)
  return (
    <button type="button" onClick={() => setExpanded((v) => !v)} title={expanded ? t("composer.collapseQuote") : t("composer.expandQuote")} className={cn("rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-3 py-1.5 text-left leading-relaxed text-[var(--ai4j-text-primary)] transition-colors hover:border-[var(--ai4j-accent)]/40 cursor-pointer", compact ? "max-w-[88%] text-[12px]" : "max-w-[82%] text-[12px]")}>
      <div className={cn("whitespace-pre-wrap break-words [overflow-wrap:anywhere]", !expanded && "line-clamp-2")}><span className="mr-1 font-serif font-bold text-[var(--ai4j-accent)]">“</span>{quote}</div>
    </button>
  )
}

function computeSelectionAnchor(container: HTMLElement | null): { text: string; top: number; left: number } | null {
  const text = extractSelectedTextInContainer(container)
  const sel = text ? window.getSelection() : null
  if (!text || !sel || sel.rangeCount === 0) return null
  const range = sel.getRangeAt(0)
  const rects = range.getClientRects()
  const rect = rects.length > 0 ? rects[rects.length - 1] : range.getBoundingClientRect()
  if (!rect || (rect.width === 0 && rect.height === 0)) return null
  const left = Math.max(12, Math.min(window.innerWidth - 276, rect.right - 252))
  const top = rect.bottom + 46 <= window.innerHeight - 12 ? Math.max(12, rect.bottom + 8) : Math.max(12, rect.top - 46)
  return { text, top, left }
}

export function SelectionQuoteToolbar({ containerRef, onQuote, onSideQuestion, formatSelection }: {
  containerRef: RefObject<HTMLElement | null>; onQuote: (text: string) => void
  onSideQuestion: (text: string) => void; formatSelection?: (rawText: string) => string
}) {
  const { t } = useTranslation()
  const [anchor, setAnchor] = useState<{ text: string; top: number; left: number } | null>(null)
  const syncSelection = useCallback(() => setAnchor(computeSelectionAnchor(containerRef.current)), [containerRef])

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
    for (const ev of DOC_SELECTION_EVENTS) document.addEventListener(ev, scheduleSync)
    window.addEventListener("resize", clearToolbar)
    const container = containerRef.current
    container?.addEventListener("scroll", clearToolbar, { passive: true })
    return () => {
      if (rafId) window.cancelAnimationFrame(rafId)
      for (const ev of DOC_SELECTION_EVENTS) document.removeEventListener(ev, scheduleSync)
      window.removeEventListener("resize", clearToolbar)
      container?.removeEventListener("scroll", clearToolbar)
    }
  }, [containerRef, syncSelection])

  if (!anchor || typeof document === "undefined") return null

  const triggerAction = (handler: (text: string) => void) => {
    const text = formatSelection ? formatSelection(anchor.text) : anchor.text
    try { window.getSelection()?.removeAllRanges() } catch {}
    setAnchor(null)
    handler(text)
  }

  return createPortal(
    <div role="toolbar" aria-label="选中文本快捷操作" data-no-quote-toolbar="true" style={{ top: anchor.top, left: anchor.left }} onMouseDown={(e) => e.preventDefault()} className="fixed z-[var(--ai4j-z-floating-toolbar,95)] inline-flex items-center overflow-hidden rounded-xl border border-zinc-200/95 bg-white/98 p-0.5 text-[12px] shadow-[0_10px_28px_rgba(15,23,42,0.14)] backdrop-blur-md dark:border-zinc-700/90 dark:bg-[#18181C]/98 dark:shadow-[0_10px_28px_rgba(0,0,0,0.5)]">
      <button type="button" onClick={() => triggerAction(onQuote)} className={TOOLBAR_BTN}>
        <span className="font-medium">{t("composer.quoteAction")}</span>
        <kbd className="font-sans text-[12px] text-zinc-400 dark:text-zinc-500">{QUOTE_SHORTCUT_LABEL}</kbd>
      </button>
      <span className="h-4 w-px bg-zinc-200/90 dark:bg-zinc-700/80" />
      <button type="button" onClick={() => triggerAction(onSideQuestion)} className={TOOLBAR_BTN}>
        <span className="font-medium">{t("composer.sideQuestionAction")}</span>
        <kbd className="font-sans text-[12px] text-zinc-400 dark:text-zinc-500">{SIDE_QUESTION_SHORTCUT_LABEL}</kbd>
      </button>
    </div>,
    document.body,
  )
}

export function QuoteChipList({ quotes, onRemove, onSendToSideQuestion, compact = false }: {
  quotes: QuotedSnippet[]; onRemove: (id: string) => void; onSendToSideQuestion?: (quote: QuotedSnippet) => void; compact?: boolean
}) {
  const [hoveredId, setHoveredId] = useState<string | null>(null)
  const { t } = useTranslation()
  if (quotes.length === 0) return null
  return (
    <div className={cn("flex flex-wrap items-center gap-1.5", compact ? "mb-1.5" : "mb-2")}>
      {quotes.map((q) => {
        const fileRef = parseFileLineQuote(q.text)
        const flat = q.text.replace(/\s+/g, " ").trim()
        const preview = flat.length > 42 ? `${flat.slice(0, 42)}…` : flat
        return (
          <div key={q.id} className="relative max-w-full" onMouseEnter={() => setHoveredId(q.id)} onMouseLeave={() => setHoveredId((cur) => (cur === q.id ? null : cur))}>
            {hoveredId === q.id && (
              <div role="tooltip" className="pointer-events-none absolute bottom-full left-0 z-50 mb-2 w-[360px] max-w-[min(420px,calc(100vw-48px))] rounded-2xl border border-zinc-200/90 bg-white/98 p-3.5 text-[12px] leading-relaxed text-zinc-700 shadow-[0_14px_38px_rgba(15,23,42,0.14)] backdrop-blur-md dark:border-zinc-700/90 dark:bg-[#18181C]/98 dark:text-zinc-200 dark:shadow-[0_14px_38px_rgba(0,0,0,0.5)]">
                <div className="max-h-[220px] overflow-y-auto whitespace-pre-wrap break-words">{q.text}</div>
              </div>
            )}
            {fileRef ? (
              <div data-testid="quote-file-line-chip" className="group/qchip inline-flex max-w-full items-center gap-1.5 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-accent)]/40">
                <WorkspaceFileIcon fileName={fileRef.basename} className="h-3.5 w-3.5 shrink-0" />
                <span className="min-w-0 max-w-[220px] truncate font-medium text-[var(--ai4j-text-primary)]">{fileRef.basename}</span>
                <span className="shrink-0 font-mono text-[11px] text-[var(--ai4j-text-dim)]">#{fileRef.lineTag}</span>
                {onSendToSideQuestion && <button type="button" onClick={() => onSendToSideQuestion(q)} title={t("composer.quoteSendToSide")} className={cn(CHIP_ICON_BTN, "opacity-70 hover:opacity-100")}><MessageSquareQuote className="h-3 w-3" /></button>}
                <button type="button" onClick={() => onRemove(q.id)} title={t("composer.quoteRemove")} aria-label={t("composer.quoteRemove")} className={CHIP_ICON_BTN}><X className="h-3 w-3" /></button>
              </div>
            ) : (
              <div className="group/qchip inline-flex max-w-full items-center gap-1.5 rounded-lg border border-blue-200/80 bg-blue-50/85 px-2.5 py-1 text-[12px] text-blue-700 transition-colors hover:border-blue-300 hover:bg-blue-100/75 dark:border-blue-900/70 dark:bg-blue-500/16 dark:text-blue-300 dark:hover:bg-blue-500/16">
                <span className="shrink-0 font-serif text-[14px] leading-none font-bold text-blue-500 dark:text-blue-400">“</span>
                <span className="min-w-0 max-w-[280px] truncate font-medium">{preview}</span>
                {onSendToSideQuestion && <button type="button" onClick={() => onSendToSideQuestion(q)} title={t("composer.quoteSendToSide")} className={cn(CHIP_ICON_BTN, "opacity-70 hover:opacity-100")}><MessageSquareQuote className="h-3 w-3" /></button>}
                <button type="button" onClick={() => onRemove(q.id)} title={t("composer.quoteRemove")} aria-label={t("composer.quoteRemove")} className={CHIP_ICON_BTN}><X className="h-3 w-3" /></button>
              </div>
            )}
          </div>
        )
      })}
    </div>
  )
}

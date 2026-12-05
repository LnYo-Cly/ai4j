import { MessageSquarePlus, MessagesSquare, X } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { SelectedLineRange } from "@pierre/diffs/react"
import {
  extractCodeLines,
  extractUnifiedDiffLines,
  formatDiffReviewQuote,
  normalizeLineRange,
} from "@/lib/diffReviewBridge"
import { cn } from "@/lib/utils"

export interface DiffCommentPopoverProps {
  filePath: string
  viewMode: "code" | "diff"
  selectedRange: SelectedLineRange
  content: string
  patch?: string
  onSubmitToComposer: (formattedQuote: string) => void
  onSubmitToSideQuestion?: (formattedQuote: string) => void
  onCancel: () => void
}

/**
 * Floating line-anchored review comment composer surfaced when the user selects one or
 * more lines in `@pierre/diffs` (Diff or Code view). Inserts a structured quote token
 * into `InlineTokenComposer` without replacing existing drafts or breaking IME input.
 */
export function DiffCommentPopover({
  filePath,
  viewMode,
  selectedRange,
  content,
  patch,
  onSubmitToComposer,
  onSubmitToSideQuestion,
  onCancel,
}: DiffCommentPopoverProps) {
  const { t } = useTranslation()
  const [comment, setComment] = useState("")
  const textareaRef = useRef<HTMLTextAreaElement | null>(null)
  const composingRef = useRef(false)

  const normalized = useMemo(
    () => normalizeLineRange(selectedRange),
    [selectedRange],
  )

  const extracted = useMemo(() => {
    if (viewMode === "diff" && patch) {
      return extractUnifiedDiffLines(patch, normalized.startLine, normalized.endLine, normalized.side)
    }
    return extractCodeLines(content, normalized.startLine, normalized.endLine)
  }, [viewMode, patch, content, normalized.startLine, normalized.endLine, normalized.side])

  const previewLines = useMemo(() => {
    if (!extracted.text) return []
    return extracted.text.split("\n").slice(0, 4)
  }, [extracted.text])

  useEffect(() => {
    window.requestAnimationFrame(() => {
      textareaRef.current?.focus()
    })
  }, [filePath, normalized.startLine, normalized.endLine])

  const buildPayload = () =>
    formatDiffReviewQuote({
      filePath,
      startLine: normalized.startLine,
      endLine: normalized.endLine,
      side: normalized.side,
      viewMode,
      snippet: extracted.text,
      comment,
    })

  const handleInsertChat = () => {
    const formatted = buildPayload()
    onSubmitToComposer(formatted)
    setComment("")
    onCancel()
  }

  const handleSideQuestion = () => {
    if (!onSubmitToSideQuestion) return
    const formatted = buildPayload()
    onSubmitToSideQuestion(formatted)
    setComment("")
    onCancel()
  }

  const lineCount = Math.max(1, normalized.endLine - normalized.startLine + 1)
  const basename = filePath.replace(/\\/g, "/").split("/").pop() || filePath

  return (
    <div
      data-diff-comment-popover="1"
      className="shrink-0 border-t border-blue-200/80 bg-white/98 px-3 py-2.5 shadow-[0_-8px_24px_rgba(15,23,42,0.08)] backdrop-blur-xs dark:border-blue-900/60 dark:bg-[#141418]/98 dark:shadow-[0_-8px_24px_rgba(0,0,0,0.4)]"
    >
      <div className="mb-1.5 flex items-center justify-between gap-2">
        <div className="flex min-w-0 items-center gap-1.5 text-[11.5px]">
          <span className="inline-flex items-center gap-1 rounded-md bg-blue-50 px-1.5 py-0.5 font-mono font-medium text-blue-700 dark:bg-blue-500/18 dark:text-blue-300">
            <span className="max-w-[160px] truncate">{basename}</span>
            <span>#{normalized.lineTag}</span>
          </span>
          {viewMode === "diff" && (
            <span
              className={cn(
                "rounded px-1.5 py-0.5 text-[10px] font-medium",
                normalized.side === "deletions"
                  ? "bg-rose-50 text-rose-700 dark:bg-rose-500/16 dark:text-rose-300"
                  : "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/16 dark:text-emerald-300",
              )}
            >
              {normalized.side === "deletions"
                ? t("diffReview.diffDeletions")
                : t("diffReview.diffAdditions")}
            </span>
          )}
          <span className="truncate text-[11px] text-zinc-400">
            {t("diffReview.selectedLines", { range: `#${normalized.lineTag}`, count: lineCount })}
          </span>
        </div>
        <button
          type="button"
          onClick={onCancel}
          title={t("diffReview.clearSelection")}
          aria-label={t("diffReview.clearSelection")}
          className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
        >
          <X className="h-3.5 w-3.5" />
        </button>
      </div>

      {previewLines.length > 0 && (
        <pre className="mb-2 max-h-[76px] overflow-x-auto overflow-y-hidden rounded-lg border border-zinc-200/80 bg-zinc-50/90 px-2.5 py-1.5 font-mono text-[11px] leading-[1.45] text-zinc-600 dark:border-zinc-800 dark:bg-zinc-900/75 dark:text-zinc-300">
          {previewLines.join("\n")}
          {extracted.lineCount > previewLines.length ? "\n..." : ""}
        </pre>
      )}

      <textarea
        ref={textareaRef}
        rows={2}
        value={comment}
        onChange={(e) => setComment(e.target.value)}
        onCompositionStart={() => {
          composingRef.current = true
        }}
        onCompositionEnd={() => {
          composingRef.current = false
        }}
        onKeyDown={(e) => {
          if (composingRef.current || e.nativeEvent.isComposing || e.keyCode === 229) {
            return
          }
          if (e.key === "Escape") {
            e.preventDefault()
            onCancel()
            return
          }
          if ((e.metaKey || e.ctrlKey) && e.key === "Enter") {
            e.preventDefault()
            handleInsertChat()
          }
        }}
        placeholder={t("diffReview.placeholder")}
        className="w-full resize-none rounded-lg border border-zinc-200/90 bg-white px-2.5 py-1.5 text-[12.5px] leading-relaxed text-zinc-900 placeholder:text-zinc-400 focus:border-blue-400 focus:outline-none dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100 dark:focus:border-blue-500"
      />

      <div className="mt-2 flex items-center justify-end gap-1.5">
        {onSubmitToSideQuestion && (
          <button
            type="button"
            onClick={handleSideQuestion}
            className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/90 bg-white px-2.5 py-1 text-[11.5px] font-medium text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
          >
            <MessagesSquare className="h-3.5 w-3.5" />
            <span>{t("diffReview.sendToSideQuestion")}</span>
          </button>
        )}
        <button
          type="button"
          onClick={handleInsertChat}
          className="inline-flex items-center gap-1 rounded-lg bg-blue-600 px-2.5 py-1 text-[11.5px] font-medium text-white shadow-2xs transition-colors hover:bg-blue-700 cursor-pointer"
        >
          <MessageSquarePlus className="h-3.5 w-3.5" />
          <span>{t("diffReview.insertToChat")}</span>
        </button>
      </div>
    </div>
  )
}

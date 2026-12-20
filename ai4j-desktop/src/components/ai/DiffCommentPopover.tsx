import { MessagesSquare } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { SelectedLineRange } from "@pierre/diffs/react"
import { extractCodeLines, extractUnifiedDiffLines, formatDiffReviewQuote, normalizeLineRange } from "@/lib/diffReviewBridge"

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
 * Inline accordion review comment rendered directly below the selected code line
 * through the native `@pierre/diffs` line-annotation slot (no bottom bar, no code preview).
 * Minimal surface: `Leave a comment...` + `Cancel` + input-activated `Add Comment`.
 */
export function DiffCommentPopover({
  filePath, viewMode, selectedRange, content, patch, onSubmitToComposer, onSubmitToSideQuestion, onCancel,
}: DiffCommentPopoverProps) {
  const { t } = useTranslation()
  const [comment, setComment] = useState("")
  const textareaRef = useRef<HTMLTextAreaElement | null>(null)
  const composingRef = useRef(false)

  const normalized = useMemo(() => normalizeLineRange(selectedRange), [selectedRange])
  const extracted = useMemo(
    () => viewMode === "diff" && patch
      ? extractUnifiedDiffLines(patch, normalized.startLine, normalized.endLine, normalized.side)
      : extractCodeLines(content, normalized.startLine, normalized.endLine),
    [viewMode, patch, content, normalized.startLine, normalized.endLine, normalized.side],
  )

  useEffect(() => {
    window.requestAnimationFrame(() => textareaRef.current?.focus())
  }, [filePath, normalized.startLine, normalized.endLine])

  const submitWith = (handler?: (quote: string) => void) => {
    if (!handler) return
    handler(formatDiffReviewQuote({
      filePath, startLine: normalized.startLine, endLine: normalized.endLine,
      side: normalized.side, viewMode, snippet: extracted.text, comment,
    }))
    setComment("")
    onCancel()
  }

  const canSubmit = comment.trim().length > 0

  return (
    <div
      data-diff-comment-popover="1"
      data-testid="diff-inline-comment"
      onMouseDown={(e) => e.stopPropagation()}
      className="ai4j-inline-comment my-1 w-full max-w-[640px] rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-2 shadow-[var(--ai4j-shadow-sm)]"
    >
      <textarea
        ref={textareaRef} rows={2} value={comment} onChange={(e) => setComment(e.target.value)}
        onCompositionStart={() => { composingRef.current = true }}
        onCompositionEnd={() => { composingRef.current = false }}
        onKeyDown={(e) => {
          if (composingRef.current || e.nativeEvent.isComposing || e.keyCode === 229) return
          if (e.key === "Escape") {
            e.preventDefault()
            onCancel()
          } else if ((e.metaKey || e.ctrlKey) && e.key === "Enter" && canSubmit) {
            e.preventDefault()
            submitWith(onSubmitToComposer)
          }
        }}
        placeholder={t("diffReview.inlinePlaceholder")}
        className="w-full resize-none rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2 py-1.5 text-[12px] leading-relaxed text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none"
      />
      <div className="mt-1.5 flex items-center justify-end gap-1.5">
        {onSubmitToSideQuestion && (
          <button
            type="button"
            data-testid="diff-inline-comment-side-btn"
            disabled={!canSubmit}
            onClick={() => submitWith(onSubmitToSideQuestion)}
            title={t("diffReview.sendToSideQuestion")}
            aria-label={t("diffReview.sendToSideQuestion")}
            className="inline-flex h-7 w-7 items-center justify-center rounded-md border border-[var(--ai4j-border-default)] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:cursor-not-allowed disabled:opacity-40 cursor-pointer"
          >
            <MessagesSquare className="h-3.5 w-3.5" />
          </button>
        )}
        <button
          type="button"
          data-testid="diff-inline-comment-cancel"
          onClick={onCancel}
          className="inline-flex items-center rounded-md px-2 py-1 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          {t("common.cancel")}
        </button>
        <button
          type="button"
          data-testid="diff-inline-comment-submit"
          disabled={!canSubmit}
          onClick={() => submitWith(onSubmitToComposer)}
          className="inline-flex items-center rounded-md bg-[var(--ai4j-accent)] px-2.5 py-1 text-[12px] font-medium text-[var(--ai4j-accent-fg)] transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-40 cursor-pointer"
        >
          {t("diffReview.addComment")}
        </button>
      </div>
    </div>
  )
}
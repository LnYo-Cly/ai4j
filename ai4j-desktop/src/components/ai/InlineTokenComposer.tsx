import { forwardRef, useCallback, useEffect, useImperativeHandle, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  buildInlineTokenElement,
  findTriggerRangeInEditor,
  isEditorCaretAtStart,
  isEditorCaretOnFirstLine,
  isEditorCaretOnLastLine,
  readTokenFromElement,
  serializeEditorDom,
  type InlineTokenData,
  type InlineTokenKind,
  type SerializedEditorSnapshot,
} from "@/components/ai/inlineTokenDom"
import { useImeGuard } from "@/hooks/useImeGuard"
import { isEnterKeyboardEvent } from "@/lib/imeGuard"
import { cn } from "@/lib/utils"
import type { QuotedSnippet } from "@/types"

export type { InlineTokenData, InlineTokenKind }
export type InlineComposerSnapshot = SerializedEditorSnapshot

export interface InlineTokenComposerHandle {
  focus: (atEnd?: boolean) => void
  clear: () => void
  setPlainText: (text: string, caretPos?: "start" | "end") => void
  insertTokenAtCaret: (token: InlineTokenData, replaceTrigger?: "/" | "@" | "#") => void
  insertQuoteToken: (quote: QuotedSnippet) => void
  removeTriggerBeforeCaret: (trigger: "/" | "@" | "#") => void
  getSnapshot: () => InlineComposerSnapshot
  isCaretOnFirstLine: () => boolean
  isCaretOnLastLine: () => boolean
  isCaretAtStart: () => boolean
}

interface InlineTokenComposerProps {
  placeholder: string
  minRows?: number
  disabled?: boolean
  className?: string
  onSnapshotChange: (snapshot: InlineComposerSnapshot) => void
  onKeyDown?: (e: React.KeyboardEvent<HTMLDivElement>) => void
  onPaste?: (e: React.ClipboardEvent<HTMLDivElement>) => void
  onOpenFile?: (path: string) => void
  onSendQuoteToSideQuestion?: (quote: QuotedSnippet) => void
}

export const InlineTokenComposer = forwardRef<InlineTokenComposerHandle, InlineTokenComposerProps>(
  function InlineTokenComposer(
    {
      placeholder,
      minRows = 1,
      disabled = false,
      className,
      onSnapshotChange,
      onKeyDown,
      onPaste,
      onOpenFile,
      onSendQuoteToSideQuestion,
    },
    ref,
  ) {
    const { t } = useTranslation()
    const editorRef = useRef<HTMLDivElement | null>(null)
    const imeGuard = useImeGuard()
    const lastRangeRef = useRef<Range | null>(null)
    const [isEmpty, setIsEmpty] = useState(true)
    const [isComposing, setIsComposing] = useState(false)
    const [hoveredQuote, setHoveredQuote] = useState<{ id: string; text: string; left: number } | null>(null)

    const serializeDom = useCallback(() => serializeEditorDom(editorRef.current), [])

    const emitSnapshot = useCallback(() => {
      const snap = serializeDom()
      setIsEmpty(snap.isEmpty)
      onSnapshotChange(snap)
      return snap
    }, [onSnapshotChange, serializeDom])

    const saveSelection = useCallback(() => {
      const editor = editorRef.current
      const sel = window.getSelection()
      if (!editor || !sel || sel.rangeCount === 0) return
      const range = sel.getRangeAt(0)
      if (editor.contains(range.commonAncestorContainer)) {
        lastRangeRef.current = range.cloneRange()
      }
    }, [])

    const placeCaretAtEnd = useCallback(() => {
      const editor = editorRef.current
      if (!editor) return
      editor.focus()
      const range = document.createRange()
      range.selectNodeContents(editor)
      range.collapse(false)
      const sel = window.getSelection()
      if (sel) {
        sel.removeAllRanges()
        sel.addRange(range)
      }
      lastRangeRef.current = range.cloneRange()
    }, [])

    const placeCaretAfterNode = useCallback((node: Node) => {
      const editor = editorRef.current
      if (!editor) return
      editor.focus()
      const range = document.createRange()
      if (node.nodeType === Node.TEXT_NODE) {
        const len = (node.textContent || "").length
        range.setStart(node, len)
        range.setEnd(node, len)
      } else {
        range.setStartAfter(node)
        range.collapse(true)
      }
      const sel = window.getSelection()
      if (sel) {
        sel.removeAllRanges()
        sel.addRange(range)
      }
      lastRangeRef.current = range.cloneRange()
    }, [])

    const findActiveTriggerRange = useCallback(
      (trigger: "/" | "@" | "#") =>
        findTriggerRangeInEditor(editorRef.current, lastRangeRef.current, trigger),
      [],
    )

    useImperativeHandle(
      ref,
      () => ({
        focus(atEnd = true) {
          const editor = editorRef.current
          if (!editor) return
          if (atEnd) {
            placeCaretAtEnd()
          } else {
            editor.focus()
          }
        },
        clear() {
          const editor = editorRef.current
          if (!editor) return
          imeGuard.reset()
          setIsComposing(false)
          editor.innerHTML = ""
          lastRangeRef.current = null
          setHoveredQuote(null)
          emitSnapshot()
        },
        setPlainText(text: string, caretPos: "start" | "end" = "end") {
          const editor = editorRef.current
          if (!editor) return
          imeGuard.reset()
          setIsComposing(false)
          editor.innerHTML = ""
          if (text) {
            const tn = document.createTextNode(text)
            editor.appendChild(tn)
          }
          editor.focus()
          const range = document.createRange()
          range.selectNodeContents(editor)
          range.collapse(caretPos === "start")
          const sel = window.getSelection()
          if (sel) {
            sel.removeAllRanges()
            sel.addRange(range)
          }
          lastRangeRef.current = range.cloneRange()
          emitSnapshot()
        },
        insertTokenAtCaret(token: InlineTokenData, replaceTrigger?: "/" | "@" | "#") {
          const editor = editorRef.current
          if (!editor) return

          if (token.kind !== "quote") {
            const existing = editor.querySelector(
              `[data-inline-token="1"][data-token-value="${CSS.escape(token.value)}"]`,
            )
            if (existing) {
              if (replaceTrigger) {
                const hit = findActiveTriggerRange(replaceTrigger)
                if (hit) hit.node.deleteData(hit.start, hit.end - hit.start)
              }
              placeCaretAtEnd()
              emitSnapshot()
              return
            }
          }

          const tokenEl = buildInlineTokenElement(token, t("common.remove"))
          const trailingSpace = document.createTextNode("\u00A0")

          if (replaceTrigger) {
            const hit = findActiveTriggerRange(replaceTrigger)
            if (hit) {
              const range = document.createRange()
              range.setStart(hit.node, hit.start)
              range.setEnd(hit.node, hit.end)
              range.deleteContents()
              range.insertNode(trailingSpace)
              range.insertNode(tokenEl)
              placeCaretAfterNode(trailingSpace)
              emitSnapshot()
              return
            }
          }

          const sel = window.getSelection()
          const activeRange =
            sel && sel.rangeCount > 0 && editor.contains(sel.getRangeAt(0).commonAncestorContainer)
              ? sel.getRangeAt(0)
              : lastRangeRef.current && editor.contains(lastRangeRef.current.commonAncestorContainer)
                ? lastRangeRef.current
                : null

          if (activeRange) {
            const r = activeRange.cloneRange()
            r.deleteContents()
            r.insertNode(trailingSpace)
            r.insertNode(tokenEl)
            placeCaretAfterNode(trailingSpace)
          } else {
            editor.appendChild(tokenEl)
            editor.appendChild(trailingSpace)
            placeCaretAfterNode(trailingSpace)
          }
          emitSnapshot()
        },
        insertQuoteToken(quote: QuotedSnippet) {
          const editor = editorRef.current
          if (!editor) return
          const singleLine = quote.text.replace(/\s+/g, " ").trim()
          if (!singleLine) return
          const existingQuotes = editor.querySelectorAll('[data-inline-token="1"][data-token-kind="quote"]')
          for (let i = 0; i < existingQuotes.length; i++) {
            const el = existingQuotes[i] as HTMLElement
            if (el.dataset.tokenValue === quote.text) {
              placeCaretAtEnd()
              return
            }
          }
          const preview = singleLine.length > 26 ? `${singleLine.slice(0, 26)} ...` : singleLine
          const tokenEl = buildInlineTokenElement(
            {
              id: quote.id,
              kind: "quote",
              label: preview,
              value: quote.text,
              desc: quote.text,
            },
            t("common.remove"),
          )
          const trailingSpace = document.createTextNode("\u00A0")

          let insertAfter: Node | null = null
          for (let i = 0; i < editor.childNodes.length; i++) {
            const child = editor.childNodes[i]
            if (
              child.nodeType === Node.ELEMENT_NODE &&
              (child as HTMLElement).dataset.tokenKind === "quote"
            ) {
              insertAfter = child
              const next = child.nextSibling
              if (next && next.nodeType === Node.TEXT_NODE && /^\s+$/.test(next.textContent || "")) {
                insertAfter = next
              }
            } else {
              break
            }
          }

          if (insertAfter && insertAfter.parentNode === editor) {
            editor.insertBefore(trailingSpace, insertAfter.nextSibling)
            editor.insertBefore(tokenEl, trailingSpace)
          } else {
            editor.insertBefore(trailingSpace, editor.firstChild)
            editor.insertBefore(tokenEl, trailingSpace)
          }
          placeCaretAfterNode(trailingSpace)
          emitSnapshot()
        },
        removeTriggerBeforeCaret(trigger: "/" | "@" | "#") {
          const hit = findActiveTriggerRange(trigger)
          if (!hit) return
          hit.node.deleteData(hit.start, hit.end - hit.start)
          emitSnapshot()
        },
        getSnapshot: serializeDom,
        isCaretAtStart: () => isEditorCaretAtStart(editorRef.current),
        isCaretOnFirstLine: () => isEditorCaretOnFirstLine(editorRef.current),
        isCaretOnLastLine: () => isEditorCaretOnLastLine(editorRef.current),
      }),
      [emitSnapshot, findActiveTriggerRange, placeCaretAfterNode, placeCaretAtEnd, serializeDom, t],
    )

    useEffect(() => {
      const editor = editorRef.current
      if (!editor) return
      if (isEmpty && editor.childNodes.length === 1 && editor.firstChild?.nodeName === "BR") {
        editor.innerHTML = ""
      }
    }, [isEmpty])

    const handleInternalKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
      if (disabled) return
      if (
        imeGuard.isComposing &&
        e.nativeEvent?.isComposing === false &&
        e.keyCode !== 229 &&
        e.nativeEvent?.keyCode !== 229 &&
        e.key !== "Process"
      ) {
        imeGuard.reset()
        setIsComposing(false)
      }
      if (imeGuard.shouldIgnoreKeyDown(e)) {
        if (!imeGuard.isComposing && isEnterKeyboardEvent(e)) e.preventDefault()
        return
      }

      if (e.key === "Backspace" && !e.metaKey && !e.ctrlKey && !e.altKey) {
        const editor = editorRef.current
        const sel = window.getSelection()
        if (editor && sel && sel.isCollapsed && sel.rangeCount > 0) {
          const range = sel.getRangeAt(0)
          const { startContainer, startOffset } = range
          let prevToken: HTMLElement | null = null

          if (startContainer === editor && startOffset > 0) {
            const prev = editor.childNodes[startOffset - 1]
            if (prev?.nodeType === Node.ELEMENT_NODE && (prev as HTMLElement).dataset.inlineToken === "1") {
              prevToken = prev as HTMLElement
            }
          } else if (startContainer.nodeType === Node.TEXT_NODE) {
            const text = startContainer.textContent || ""
            if (startOffset === 0) {
              const prev = startContainer.previousSibling
              if (prev?.nodeType === Node.ELEMENT_NODE && (prev as HTMLElement).dataset.inlineToken === "1") {
                prevToken = prev as HTMLElement
              }
            } else if (startOffset === 1 && /^[\s\u00A0]$/.test(text.slice(0, 1))) {
              const prev = startContainer.previousSibling
              if (prev?.nodeType === Node.ELEMENT_NODE && (prev as HTMLElement).dataset.inlineToken === "1") {
                e.preventDefault()
                ;(startContainer as Text).deleteData(0, 1)
                prev.parentNode?.removeChild(prev)
                setHoveredQuote(null)
                emitSnapshot()
                return
              }
            }
          }

          if (prevToken) {
            e.preventDefault()
            prevToken.parentNode?.removeChild(prevToken)
            setHoveredQuote(null)
            emitSnapshot()
            return
          }
        }
      }

      onKeyDown?.(e)
    }

    const handleInternalPaste = (e: React.ClipboardEvent<HTMLDivElement>) => {
      if (disabled) return
      onPaste?.(e)
      if (e.defaultPrevented) return
      const text = e.clipboardData?.getData("text/plain")
      if (text !== undefined && text !== null) {
        e.preventDefault()
        const sel = window.getSelection()
        const editor = editorRef.current
        if (!editor || !sel || sel.rangeCount === 0) return
        const range = sel.getRangeAt(0)
        range.deleteContents()
        const tn = document.createTextNode(text)
        range.insertNode(tn)
        placeCaretAfterNode(tn)
        emitSnapshot()
      }
    }

    const handleClick = (e: React.MouseEvent<HTMLDivElement>) => {
      const target = e.target as HTMLElement | null
      if (!target) return

      const removeBtn = target.closest("[data-token-remove]") as HTMLElement | null
      if (removeBtn) {
        e.preventDefault()
        e.stopPropagation()
        const tokEl = removeBtn.closest('[data-inline-token="1"]') as HTMLElement | null
        if (tokEl) {
          const next = tokEl.nextSibling
          if (next && next.nodeType === Node.TEXT_NODE && /^[\s\u00A0]$/.test(next.textContent || "")) {
            next.parentNode?.removeChild(next)
          }
          tokEl.parentNode?.removeChild(tokEl)
          setHoveredQuote(null)
          emitSnapshot()
          editorRef.current?.focus()
        }
        return
      }

      const tokEl = target.closest('[data-inline-token="1"]') as HTMLElement | null
      if (tokEl) {
        const tok = readTokenFromElement(tokEl)
        if ((tok.kind === "file" || tok.kind === "skill") && tok.path) {
          e.preventDefault()
          onOpenFile?.(tok.path)
        }
      }
    }

    const handleMouseOver = (e: React.MouseEvent<HTMLDivElement>) => {
      const target = e.target as HTMLElement | null
      const quoteEl = target?.closest('[data-inline-token="1"][data-token-kind="quote"]') as HTMLElement | null
      if (quoteEl && editorRef.current) {
        const editorRect = editorRef.current.getBoundingClientRect()
        const quoteRect = quoteEl.getBoundingClientRect()
        setHoveredQuote({
          id: quoteEl.dataset.tokenId || "",
          text: quoteEl.dataset.tokenValue || "",
          left: Math.max(0, Math.min(quoteRect.left - editorRect.left, Math.max(0, editorRect.width - 340))),
        })
      }
    }

    const handleMouseOut = (e: React.MouseEvent<HTMLDivElement>) => {
      const related = e.relatedTarget as HTMLElement | null
      if (related?.closest?.('[data-inline-token="1"][data-token-kind="quote"]')) return
      if (related?.closest?.('[data-quote-hover-card="1"]')) return
      setHoveredQuote(null)
    }

    return (
      <div
        className="relative w-full"
        onMouseOver={handleMouseOver}
        onMouseOut={handleMouseOut}
      >
        {/* Full-text Hover Popover for Inline Quote Tokens */}
        {hoveredQuote && (
          <div
            data-quote-hover-card="1"
            style={{ left: hoveredQuote.left }}
            onMouseLeave={() => setHoveredQuote(null)}
            className="absolute bottom-full z-[115] mb-2 w-[360px] max-w-[min(420px,calc(100vw-48px))] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-3.5 text-[12.5px] leading-relaxed text-[var(--ai4j-text-secondary)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md ai4j-popover-anim"
          >
            <div className="max-h-[200px] overflow-y-auto whitespace-pre-wrap break-words">
              {hoveredQuote.text}
            </div>
            {onSendQuoteToSideQuestion && (
              <div className="mt-2 flex justify-end border-t border-[var(--ai4j-border-subtle)] pt-2">
                <button
                  type="button"
                  onClick={() => {
                    const q = { id: hoveredQuote.id, text: hoveredQuote.text }
                    const el = editorRef.current?.querySelector(
                      `[data-inline-token="1"][data-token-id="${CSS.escape(hoveredQuote.id)}"]`,
                    )
                    el?.parentNode?.removeChild(el)
                    setHoveredQuote(null)
                    emitSnapshot()
                    onSendQuoteToSideQuestion(q)
                  }}
                  className="rounded-md px-2 py-1 text-[11px] font-medium text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
                >
                  {t("composer.quoteSendToSide")}
                </button>
              </div>
            )}
          </div>
        )}

        {/* Sibling Placeholder (never touches contentEditable DOM) */}
        {isEmpty && !isComposing && (
          <div
            aria-hidden="true"
            className="pointer-events-none absolute top-0 left-0 right-0 select-none truncate text-[14.5px] leading-relaxed text-[var(--ai4j-text-dim)]"
          >
            {placeholder}
          </div>
        )}

        {/* Live Inline Rich-Token Editable Surface */}
        <div
          ref={editorRef}
          role="textbox"
          aria-multiline="true"
          aria-label={placeholder}
          aria-disabled={disabled || undefined}
          data-disabled={disabled ? "true" : undefined}
          contentEditable={!disabled}
          suppressContentEditableWarning
          spellCheck={false}
          data-focus-ring="none"
          onInput={(e) => {
            if (disabled) return
            const nativeComposing = Boolean((e.nativeEvent as InputEvent | undefined)?.isComposing)
            if (!nativeComposing && imeGuard.isComposing) {
              imeGuard.reset()
              setIsComposing(false)
            }
            saveSelection()
            if (!nativeComposing && !imeGuard.isComposing) emitSnapshot()
          }}
          onCompositionStart={() => {
            if (disabled) return
            imeGuard.onCompositionStart()
            setIsComposing(true)
          }}
          onCompositionEnd={() => {
            if (disabled) return
            imeGuard.onCompositionEnd()
            setIsComposing(false)
            saveSelection()
            emitSnapshot()
          }}
          onBlur={() => {
            imeGuard.reset()
            setIsComposing(false)
          }}
          onKeyUp={saveSelection}
          onMouseUp={saveSelection}
          onKeyDown={handleInternalKeyDown}
          onPaste={handleInternalPaste}
          onClick={handleClick}
          className={cn(
            "w-full min-w-0 overflow-y-auto bg-transparent text-[14.5px] leading-relaxed text-[var(--ai4j-text-primary)] outline-none whitespace-pre-wrap break-words [overflow-wrap:anywhere]",
            minRows >= 2 ? "min-h-[52px]" : "min-h-[26px]",
            "max-h-[200px]",
            disabled && "cursor-not-allowed opacity-60",
            className,
          )}
        />
      </div>
    )
  },
)

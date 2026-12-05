import { forwardRef, useCallback, useEffect, useImperativeHandle, useRef, useState } from "react"
import {
  buildInlineTokenElement,
  isEditorCaretAtStart,
  isEditorCaretOnFirstLine,
  isEditorCaretOnLastLine,
  normalizeEditorText,
  readTokenFromElement,
  type InlineTokenData,
  type InlineTokenKind,
} from "@/components/ai/inlineTokenDom"
import { useImeGuard } from "@/hooks/useImeGuard"
import { isEnterKeyboardEvent } from "@/lib/imeGuard"
import { matchHashKnowledgeTrigger } from "@/lib/knowledgeUtils"
import { cn } from "@/lib/utils"
import type { QuotedSnippet } from "@/types"

export type { InlineTokenData, InlineTokenKind }

export interface InlineComposerSnapshot {
  /** Plain typed text without quotes (skills & files serialized inline as `/name` and `@path`) */
  inlineText: string
  /** Raw typed characters only (excluding inline pill values) */
  typedText: string
  /** Text strictly before the caret in the active text node (for `/` and `@` autocomplete) */
  textBeforeCaret: string
  /** All inline tokens currently in DOM order */
  tokens: InlineTokenData[]
  /** True when both typed text and inline tokens are empty */
  isEmpty: boolean
}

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
      className,
      onSnapshotChange,
      onKeyDown,
      onPaste,
      onOpenFile,
      onSendQuoteToSideQuestion,
    },
    ref,
  ) {
    const editorRef = useRef<HTMLDivElement | null>(null)
    const imeGuard = useImeGuard()
    const lastRangeRef = useRef<Range | null>(null)
    const [isEmpty, setIsEmpty] = useState(true)
    const [isComposing, setIsComposing] = useState(false)
    const [hoveredQuote, setHoveredQuote] = useState<{ id: string; text: string; left: number } | null>(null)

    const serializeDom = useCallback((): InlineComposerSnapshot => {
      const editor = editorRef.current
      if (!editor) {
        return {
          inlineText: "",
          typedText: "",
          textBeforeCaret: "",
          tokens: [],
          isEmpty: true,
        }
      }

      const tokens: InlineTokenData[] = []
      const inlineParts: string[] = []
      const typedParts: string[] = []

      const walk = (node: Node) => {
        if (node.nodeType === Node.TEXT_NODE) {
          const t = normalizeEditorText(node.textContent || "")
          inlineParts.push(t)
          typedParts.push(t)
          return
        }
        if (node.nodeType !== Node.ELEMENT_NODE) return
        const el = node as HTMLElement
        if (el.dataset.inlineToken === "1") {
          const tok = readTokenFromElement(el)
          tokens.push(tok)
          if (tok.kind !== "quote") {
            inlineParts.push(tok.value)
          }
          return
        }
        if (el.tagName === "BR") {
          inlineParts.push("\n")
          typedParts.push("\n")
          return
        }
        const isBlock = el.tagName === "DIV" || el.tagName === "P"
        if (isBlock && inlineParts.length > 0 && !inlineParts[inlineParts.length - 1].endsWith("\n")) {
          inlineParts.push("\n")
          typedParts.push("\n")
        }
        for (let i = 0; i < el.childNodes.length; i++) {
          walk(el.childNodes[i])
        }
      }

      for (let i = 0; i < editor.childNodes.length; i++) {
        walk(editor.childNodes[i])
      }

      // Compute text immediately before caret inside current text node (for `/` & `@` popups)
      let textBeforeCaret = ""
      const sel = window.getSelection()
      if (sel && sel.rangeCount > 0 && editor.contains(sel.anchorNode)) {
        const anchorNode = sel.anchorNode
        const anchorOffset = sel.anchorOffset
        if (anchorNode && anchorNode.nodeType === Node.TEXT_NODE) {
          textBeforeCaret = normalizeEditorText(
            (anchorNode.textContent || "").slice(0, anchorOffset),
          )
        } else if (anchorNode && anchorNode.nodeType === Node.ELEMENT_NODE) {
          // If caret sits right after a text node inside editor
          const prevChild = anchorNode.childNodes[anchorOffset - 1]
          if (prevChild && prevChild.nodeType === Node.TEXT_NODE) {
            textBeforeCaret = normalizeEditorText(prevChild.textContent || "")
          }
        }
      }

      const inlineText = inlineParts.join("").replace(/\n+$/, "")
      const typedText = typedParts.join("").replace(/\n+$/, "")
      const empty = tokens.length === 0 && typedText.trim().length === 0

      return {
        inlineText,
        typedText,
        textBeforeCaret,
        tokens,
        isEmpty: empty,
      }
    }, [])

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
      (trigger: "/" | "@" | "#"): { node: Text; start: number; end: number } | null => {
        const editor = editorRef.current
        if (!editor) return null
        const sel = window.getSelection()
        const range =
          sel && sel.rangeCount > 0 && editor.contains(sel.getRangeAt(0).startContainer)
            ? sel.getRangeAt(0)
            : lastRangeRef.current

        const matchInText = (text: string): { start: number; end: number } | null => {
          if (trigger === "#") {
            const hm = matchHashKnowledgeTrigger(text)
            return hm ? { start: hm.start, end: hm.end } : null
          }
          const pattern =
            trigger === "/" ? /(?:^|[\s\u00A0])(\/[^\s\u00A0/]*)$/ : /(?:^|[\s\u00A0])(@[^\s\u00A0@]*)$/
          const m = pattern.exec(text)
          if (!m) return null
          return { start: m.index + m[0].length - m[1].length, end: text.length }
        }

        if (range && range.startContainer.nodeType === Node.TEXT_NODE && editor.contains(range.startContainer)) {
          const textNode = range.startContainer as Text
          const before = (textNode.textContent || "").slice(0, range.startOffset)
          const hit = matchInText(before)
          if (hit) {
            return { node: textNode, start: hit.start, end: range.startOffset }
          }
        }
        // Fallback: check last text node inside editor
        for (let i = editor.childNodes.length - 1; i >= 0; i--) {
          const child = editor.childNodes[i]
          if (child.nodeType === Node.TEXT_NODE) {
            const textNode = child as Text
            const content = textNode.textContent || ""
            const hit = matchInText(content)
            if (hit) {
              return { node: textNode, start: hit.start, end: content.length }
            }
          }
        }
        return null
      },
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

          // Deduplicate non-quote tokens by canonical value
          if (token.kind !== "quote") {
            const existing = editor.querySelector(
              `[data-inline-token="1"][data-token-value="${CSS.escape(token.value)}"]`,
            )
            if (existing) {
              if (replaceTrigger) {
                const hit = findActiveTriggerRange(replaceTrigger)
                if (hit) {
                  hit.node.deleteData(hit.start, hit.end - hit.start)
                }
              }
              placeCaretAtEnd()
              emitSnapshot()
              return
            }
          }

          const tokenEl = buildInlineTokenElement(token)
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
          // Avoid duplicate identical quotes
          const existingQuotes = editor.querySelectorAll('[data-inline-token="1"][data-token-kind="quote"]')
          for (let i = 0; i < existingQuotes.length; i++) {
            const el = existingQuotes[i] as HTMLElement
            if (el.dataset.tokenValue === quote.text) {
              placeCaretAtEnd()
              return
            }
          }
          const preview = singleLine.length > 26 ? `${singleLine.slice(0, 26)} ...` : singleLine
          const tokenEl = buildInlineTokenElement({
            id: quote.id,
            kind: "quote",
            label: preview,
            value: quote.text,
            desc: quote.text,
          })
          const trailingSpace = document.createTextNode("\u00A0")

          // Place inline quote at the beginning (right after any existing quote pills) so user types right next to it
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
      [emitSnapshot, findActiveTriggerRange, placeCaretAfterNode, placeCaretAtEnd, serializeDom],
    )

    // Clean up stray empty <br> when editor becomes empty so placeholder stays crisp
    useEffect(() => {
      const editor = editorRef.current
      if (!editor) return
      if (isEmpty && editor.childNodes.length === 1 && editor.firstChild?.nodeName === "BR") {
        editor.innerHTML = ""
      }
    }, [isEmpty])

    const handleInternalKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
      if (imeGuard.isComposing && e.nativeEvent?.isComposing === false && e.keyCode !== 229 && e.nativeEvent?.keyCode !== 229 && e.key !== "Process") {
        imeGuard.reset(); setIsComposing(false)
      }
      if (imeGuard.shouldIgnoreKeyDown(e)) {
        if (!imeGuard.isComposing && isEnterKeyboardEvent(e)) e.preventDefault()
        return
      }

      // Atomic Backspace deletion of inline pill directly before caret (even across a single trailing space)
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
                // Delete the trailing space AND the pill cleanly in one Backspace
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
      onPaste?.(e)
      if (e.defaultPrevented) return
      // Insert plain text only so rich HTML formatting never pollutes the composer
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
            className="absolute bottom-full z-[115] mb-2 w-[360px] max-w-[min(420px,calc(100vw-48px))] rounded-2xl border border-zinc-200/90 bg-white/98 p-3.5 text-[12.5px] leading-relaxed text-zinc-700 shadow-[0_14px_38px_rgba(15,23,42,0.14)] backdrop-blur-md ai4j-popover-anim dark:border-zinc-700/90 dark:bg-[#18181C]/98 dark:text-zinc-200 dark:shadow-[0_14px_38px_rgba(0,0,0,0.5)]"
          >
            <div className="max-h-[200px] overflow-y-auto whitespace-pre-wrap break-words">
              {hoveredQuote.text}
            </div>
            {onSendQuoteToSideQuestion && (
              <div className="mt-2 flex justify-end border-t border-zinc-100 pt-2 dark:border-zinc-800">
                <button
                  type="button"
                  onClick={() => {
                    const q = { id: hoveredQuote.id, text: hoveredQuote.text }
                    // Remove quote pill from editor
                    const el = editorRef.current?.querySelector(
                      `[data-inline-token="1"][data-token-id="${CSS.escape(hoveredQuote.id)}"]`,
                    )
                    el?.parentNode?.removeChild(el)
                    setHoveredQuote(null)
                    emitSnapshot()
                    onSendQuoteToSideQuestion(q)
                  }}
                  className="rounded-md px-2 py-1 text-[11px] font-medium text-blue-600 transition-colors hover:bg-blue-50 dark:text-blue-400 dark:hover:bg-blue-500/15 cursor-pointer"
                >
                  转到侧边追问
                </button>
              </div>
            )}
          </div>
        )}

        {/* Sibling Placeholder (never touches contentEditable DOM) */}
        {isEmpty && !isComposing && (
          <div
            aria-hidden="true"
            className="pointer-events-none absolute top-0 left-0 right-0 select-none truncate text-[14.5px] leading-relaxed text-zinc-400 dark:text-zinc-500"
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
          contentEditable
          suppressContentEditableWarning
          spellCheck={false}
          data-focus-ring="none"
          onInput={(e) => {
            const nativeComposing = Boolean((e.nativeEvent as InputEvent | undefined)?.isComposing)
            if (!nativeComposing && imeGuard.isComposing) {
              imeGuard.reset()
              setIsComposing(false)
            }
            saveSelection()
            if (!nativeComposing && !imeGuard.isComposing) emitSnapshot()
          }}
          onCompositionStart={() => {
            imeGuard.onCompositionStart()
            setIsComposing(true)
          }}
          onCompositionEnd={() => {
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
            "w-full min-w-0 overflow-y-auto bg-transparent text-[14.5px] leading-relaxed text-zinc-900 outline-none whitespace-pre-wrap break-words [overflow-wrap:anywhere] dark:text-zinc-100",
            minRows >= 2 ? "min-h-[52px]" : "min-h-[26px]",
            "max-h-[200px]",
            className,
          )}
        />
      </div>
    )
  },
)

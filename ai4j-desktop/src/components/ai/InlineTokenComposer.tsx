import { forwardRef, useEffect, useImperativeHandle, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { applyCaretInEditor, buildInlineTokenElement, findTriggerRangeInEditor, isEditorCaretAtStart, isEditorCaretOnFirstLine, isEditorCaretOnLastLine, readTokenFromElement, serializeEditorDom, type InlineTokenData, type InlineTokenKind, type SerializedEditorSnapshot } from "@/components/ai/inlineTokenDom"
import { useImeGuard } from "@/hooks/useImeGuard"
import { formatQuoteTokenLabel } from "@/lib/diffReviewBridge"
import { isEnterKeyboardEvent } from "@/lib/imeGuard"
import { cn } from "@/lib/utils"
import type { QuotedSnippet } from "@/types"

export type { InlineTokenData, InlineTokenKind }
export type InlineComposerSnapshot = SerializedEditorSnapshot

export interface InlineTokenComposerHandle {
  focus: (atEnd?: boolean) => void; clear: () => void
  setPlainText: (text: string, caretPos?: "start" | "end" | "none") => void
  insertTokenAtCaret: (token: InlineTokenData, replaceTrigger?: "/" | "@" | "#") => void
  insertQuoteToken: (quote: QuotedSnippet) => void
  removeTriggerBeforeCaret: (trigger: "/" | "@" | "#") => void
  getSnapshot: () => InlineComposerSnapshot
  isCaretOnFirstLine: () => boolean; isCaretOnLastLine: () => boolean; isCaretAtStart: () => boolean
}

interface InlineTokenComposerProps {
  placeholder: string; minRows?: number; disabled?: boolean; className?: string
  initialValue?: string
  onSnapshotChange: (snapshot: InlineComposerSnapshot) => void
  onKeyDown?: (e: React.KeyboardEvent<HTMLDivElement>) => void
  onPaste?: (e: React.ClipboardEvent<HTMLDivElement>) => void
  onOpenFile?: (path: string) => void
  onSendQuoteToSideQuestion?: (quote: QuotedSnippet) => void
}

const isTokenEl = (node: Node | null | undefined): node is HTMLElement => node?.nodeType === Node.ELEMENT_NODE && (node as HTMLElement).dataset.inlineToken === "1"

export const InlineTokenComposer = forwardRef<InlineTokenComposerHandle, InlineTokenComposerProps>(function InlineTokenComposer(props, ref) {
    const { placeholder, minRows = 1, disabled = false, className, initialValue, onSnapshotChange, onKeyDown, onPaste, onOpenFile, onSendQuoteToSideQuestion } = props
    const { t } = useTranslation()
    const editorRef = useRef<HTMLDivElement | null>(null)
    const imeGuard = useImeGuard()
    const lastRangeRef = useRef<Range | null>(null)
    const [isEmpty, setIsEmpty] = useState(true)
    const [isComposing, setIsComposing] = useState(false)
    const [hoveredQuote, setHoveredQuote] = useState<{ id: string; text: string; left: number } | null>(null)

    const emitSnapshot = () => {
      const snap = serializeEditorDom(editorRef.current)
      setIsEmpty(snap.isEmpty)
      onSnapshotChange(snap)
      return snap
    }
    const saveSelection = () => {
      const editor = editorRef.current
      const sel = window.getSelection()
      if (!editor || !sel || sel.rangeCount === 0) return
      const range = sel.getRangeAt(0)
      if (editor.contains(range.commonAncestorContainer)) lastRangeRef.current = range.cloneRange()
    }
    const moveCaret = (target: "start" | "end" | Node) => {
      if (editorRef.current) lastRangeRef.current = applyCaretInEditor(editorRef.current, target)
    }
    const resetIme = () => {
      imeGuard.reset()
      setIsComposing(false)
    }
    const removeTokenEl = (tokEl: Node, focusEditor = false) => {
      tokEl.parentNode?.removeChild(tokEl)
      setHoveredQuote(null)
      emitSnapshot()
      if (focusEditor) editorRef.current?.focus()
    }
    const resetEditor = (text?: string, caretPos?: "start" | "end" | "none") => {
      const editor = editorRef.current
      if (!editor) return
      resetIme()
      editor.innerHTML = ""
      if (text) editor.appendChild(document.createTextNode(text))
      if (caretPos === "start" || caretPos === "end") moveCaret(caretPos)
      else {
        lastRangeRef.current = null
        setHoveredQuote(null)
      }
      emitSnapshot()
    }
    const mountToken = (token: InlineTokenData, place: (tokenEl: HTMLSpanElement, space: Text) => void) => {
      const space = document.createTextNode("\u00A0")
      place(buildInlineTokenElement(token, t("common.remove")), space)
      moveCaret(space)
      emitSnapshot()
    }
    const findTrigger = (trigger: "/" | "@" | "#") => findTriggerRangeInEditor(editorRef.current, lastRangeRef.current, trigger)

    useImperativeHandle(ref, () => ({
      focus: (atEnd = true) => (atEnd ? moveCaret("end") : editorRef.current?.focus()),
      clear: () => resetEditor(),
      setPlainText: (text: string, caretPos: "start" | "end" | "none" = "end") => resetEditor(text, caretPos),
      insertTokenAtCaret(token: InlineTokenData, replaceTrigger?: "/" | "@" | "#") {
        const editor = editorRef.current
        if (!editor) return
        const hit = replaceTrigger ? findTrigger(replaceTrigger) : null
        if (token.kind !== "quote" && editor.querySelector(`[data-inline-token="1"][data-token-value="${CSS.escape(token.value)}"]`)) {
          if (hit) hit.node.deleteData(hit.start, hit.end - hit.start)
          moveCaret("end")
          emitSnapshot()
          return
        }
        mountToken(token, (tokenEl, space) => {
          const sel = window.getSelection()
          const cur = sel && sel.rangeCount > 0 && editor.contains(sel.getRangeAt(0).commonAncestorContainer) ? sel.getRangeAt(0) : lastRangeRef.current
          const target = hit ? document.createRange() : cur && editor.contains(cur.commonAncestorContainer) ? cur.cloneRange() : null
          if (hit && target) {
            target.setStart(hit.node, hit.start)
            target.setEnd(hit.node, hit.end)
          }
          if (target) {
            target.deleteContents()
            target.insertNode(space)
            target.insertNode(tokenEl)
          } else {
            editor.appendChild(tokenEl)
            editor.appendChild(space)
          }
        })
      },
      insertQuoteToken(quote: QuotedSnippet) {
        const editor = editorRef.current
        const singleLine = quote.text.replace(/\s+/g, " ").trim()
        if (!editor || !singleLine) return
        const existing = Array.from(editor.querySelectorAll('[data-inline-token="1"][data-token-kind="quote"]')) as HTMLElement[]
        if (existing.some((el) => el.dataset.tokenValue === quote.text)) return moveCaret("end")
        const label = formatQuoteTokenLabel(quote.text)
        mountToken({ id: quote.id, kind: "quote", label, value: quote.text, desc: quote.text }, (tokenEl, space) => {
          let refNode: Node | null = editor.firstChild
          while (refNode?.nodeType === Node.ELEMENT_NODE && (refNode as HTMLElement).dataset.tokenKind === "quote") {
            refNode = refNode.nextSibling
            if (refNode?.nodeType === Node.TEXT_NODE && /^\s+$/.test(refNode.textContent || "")) refNode = refNode.nextSibling
          }
          editor.insertBefore(space, refNode)
          editor.insertBefore(tokenEl, space)
        })
      },
      removeTriggerBeforeCaret(trigger: "/" | "@" | "#") {
        const hit = findTrigger(trigger)
        if (!hit) return
        hit.node.deleteData(hit.start, hit.end - hit.start)
        emitSnapshot()
      },
      getSnapshot: () => serializeEditorDom(editorRef.current),
      isCaretAtStart: () => isEditorCaretAtStart(editorRef.current),
      isCaretOnFirstLine: () => isEditorCaretOnFirstLine(editorRef.current),
      isCaretOnLastLine: () => isEditorCaretOnLastLine(editorRef.current),
    }))

    useEffect(() => {
      const editor = editorRef.current
      if (!editor || !initialValue) return
      if (!editor.textContent && editor.childNodes.length === 0) {
        editor.appendChild(document.createTextNode(initialValue))
        setIsEmpty(false)
      }
      // Run on mount only so remounting across landing/chat transition preserves hydrated draft without clobbering edits
      // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [])

    useEffect(() => {
      const editor = editorRef.current
      if (editor && isEmpty && editor.childNodes.length === 1 && editor.firstChild?.nodeName === "BR") editor.innerHTML = ""
    }, [isEmpty])

    const handleKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
      if (disabled) return
      if (imeGuard.isComposing && !isEnterKeyboardEvent(e) && e.nativeEvent?.isComposing === false && e.keyCode !== 229 && e.nativeEvent?.keyCode !== 229 && e.key !== "Process") {
        resetIme()
      }
      if (imeGuard.shouldIgnoreKeyDown(e)) {
        if (!imeGuard.isComposing && isEnterKeyboardEvent(e)) e.preventDefault()
        return
      }
      if (e.key === "Backspace" && !e.metaKey && !e.ctrlKey && !e.altKey) {
        const editor = editorRef.current
        const sel = window.getSelection()
        if (editor && sel && sel.isCollapsed && sel.rangeCount > 0) {
          const { startContainer, startOffset } = sel.getRangeAt(0)
          const isTrailingSpace = startContainer.nodeType === Node.TEXT_NODE && startOffset === 1 && /^[\s\u00A0]$/.test((startContainer.textContent || "").slice(0, 1))
          const prev = startContainer === editor && startOffset > 0 ? editor.childNodes[startOffset - 1] : startContainer.nodeType === Node.TEXT_NODE && (startOffset === 0 || isTrailingSpace) ? startContainer.previousSibling : null
          if (isTokenEl(prev)) {
            e.preventDefault()
            if (isTrailingSpace) (startContainer as Text).deleteData(0, 1)
            return removeTokenEl(prev)
          }
        }
      }
      onKeyDown?.(e)
    }

    const handlePaste = (e: React.ClipboardEvent<HTMLDivElement>) => {
      if (disabled) return
      onPaste?.(e)
      const text = !e.defaultPrevented ? e.clipboardData?.getData("text/plain") : null
      if (text == null) return
      e.preventDefault()
      const sel = window.getSelection()
      if (!editorRef.current || !sel || sel.rangeCount === 0) return
      const range = sel.getRangeAt(0)
      range.deleteContents()
      const tn = document.createTextNode(text)
      range.insertNode(tn)
      moveCaret(tn)
      emitSnapshot()
    }
    const handleClick = (e: React.MouseEvent<HTMLDivElement>) => {
      const target = e.target as HTMLElement | null
      const removeBtn = target?.closest("[data-token-remove]") as HTMLElement | null
      if (removeBtn) {
        e.preventDefault()
        e.stopPropagation()
        const tokEl = removeBtn.closest('[data-inline-token="1"]') as HTMLElement | null
        if (!tokEl) return
        const next = tokEl.nextSibling
        if (next?.nodeType === Node.TEXT_NODE && /^[\s\u00A0]$/.test(next.textContent || "")) next.parentNode?.removeChild(next)
        return removeTokenEl(tokEl, true)
      }
      const tokEl = target?.closest('[data-inline-token="1"]') as HTMLElement | null
      const tok = tokEl ? readTokenFromElement(tokEl) : null
      if (tok && (tok.kind === "file" || tok.kind === "skill") && tok.path) {
        e.preventDefault()
        onOpenFile?.(tok.path)
      }
    }
    const handleMouseOver = (e: React.MouseEvent<HTMLDivElement>) => {
      const quoteEl = (e.target as HTMLElement | null)?.closest('[data-inline-token="1"][data-token-kind="quote"]') as HTMLElement | null
      if (!quoteEl || !editorRef.current) return
      const editorRect = editorRef.current.getBoundingClientRect()
      const left = Math.max(0, Math.min(quoteEl.getBoundingClientRect().left - editorRect.left, Math.max(0, editorRect.width - 340)))
      setHoveredQuote({ id: quoteEl.dataset.tokenId || "", text: quoteEl.dataset.tokenValue || "", left })
    }
    const handleSendHoveredQuote = () => {
      if (!hoveredQuote || !onSendQuoteToSideQuestion) return
      const q = { id: hoveredQuote.id, text: hoveredQuote.text }
      const el = editorRef.current?.querySelector(`[data-inline-token="1"][data-token-id="${CSS.escape(hoveredQuote.id)}"]`)
      if (el) removeTokenEl(el)
      else setHoveredQuote(null)
      onSendQuoteToSideQuestion(q)
    }

    return (
      <div className="relative w-full" onMouseOver={handleMouseOver} onMouseOut={(e) => !(e.relatedTarget as HTMLElement | null)?.closest?.('[data-inline-token="1"][data-token-kind="quote"], [data-quote-hover-card="1"]') && setHoveredQuote(null)}>
        {hoveredQuote && (
          <div data-quote-hover-card="1" style={{ left: hoveredQuote.left }} onMouseLeave={() => setHoveredQuote(null)} className="absolute bottom-full z-[115] mb-2 w-[360px] max-w-[min(420px,calc(100vw-48px))] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-3.5 text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md ai4j-popover-anim">
            <div className="max-h-[200px] overflow-y-auto whitespace-pre-wrap break-words">{hoveredQuote.text}</div>
            {onSendQuoteToSideQuestion && <div className="mt-2 flex justify-end border-t border-[var(--ai4j-border-subtle)] pt-2"><button type="button" onClick={handleSendHoveredQuote} className="rounded-md px-2 py-1 text-[12px] font-medium text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer">{t("composer.quoteSendToSide")}</button></div>}
          </div>
        )}
        {isEmpty && !isComposing && (
          <div aria-hidden="true" className="pointer-events-none absolute top-0 left-0 right-0 select-none truncate text-[14px] leading-relaxed text-[var(--ai4j-text-dim)]">{placeholder}</div>
        )}
        <div
          ref={editorRef} role="textbox" aria-multiline="true" aria-label={placeholder}
          aria-disabled={disabled || undefined} data-disabled={disabled ? "true" : undefined}
          contentEditable={!disabled} suppressContentEditableWarning spellCheck={false} data-focus-ring="none"
          onInput={(e) => {
            if (disabled) return
            const ne = e.nativeEvent as InputEvent | undefined
            const hasNativeComposing = Boolean(ne && "isComposing" in ne)
            const nativeComposing = Boolean(ne?.isComposing)
            if (hasNativeComposing && !nativeComposing && imeGuard.isComposing && !imeGuard.isWithinPostCompositionGuard()) resetIme()
            saveSelection()
            if (!nativeComposing && !imeGuard.isComposing) emitSnapshot()
          }}
          onCompositionStart={() => {
            if (disabled) return
            imeGuard.onCompositionStart()
            setIsComposing(true)
          }}
          onCompositionUpdate={() => {
            if (disabled) return
            imeGuard.onCompositionUpdate()
            setIsComposing(true)
          }}
          onCompositionEnd={() => {
            if (disabled) return
            imeGuard.onCompositionEnd()
            setIsComposing(false)
            saveSelection()
            emitSnapshot()
          }}
          onBlur={resetIme} onKeyUp={saveSelection} onMouseUp={saveSelection}
          onKeyDown={handleKeyDown} onPaste={handlePaste} onClick={handleClick}
          className={cn("w-full min-w-0 overflow-y-auto bg-transparent text-[14px] leading-relaxed text-[var(--ai4j-text-primary)] outline-none whitespace-pre-wrap break-words [overflow-wrap:anywhere] max-h-[200px]", minRows >= 2 ? "min-h-[52px]" : "min-h-[26px]", disabled && "cursor-not-allowed opacity-60", className)}
        />
      </div>
    )
})

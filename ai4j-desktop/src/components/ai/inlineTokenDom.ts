import i18n from "@/i18n"
import { matchHashKnowledgeTrigger } from "@/lib/knowledgeUtils"

export type InlineTokenKind = "skill" | "mcp" | "file" | "quote" | "knowledge"
export interface InlineTokenData { id: string; kind: InlineTokenKind; label: string; value: string; desc?: string; path?: string }
export interface SerializedEditorSnapshot { inlineText: string; typedText: string; textBeforeCaret: string; tokens: InlineTokenData[]; isEmpty: boolean }

const SVG_NS = "http://www.w3.org/2000/svg"
const ICON_PATHS: Record<Exclude<InlineTokenKind, "quote"> | "close", string> = {
  skill: '<path d="M14 9a2 2 0 0 1-2 2H6l-4 4V4a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2z"/><path d="M18 9h2a2 2 0 0 1 2 2v11l-4-4h-6a2 2 0 0 1-2-2v-1"/>',
  mcp: '<rect width="20" height="8" x="2" y="2" rx="2" ry="2"/><rect width="20" height="8" x="2" y="14" rx="2" ry="2"/><line x1="6" x2="6.01" y1="6" y2="6"/><line x1="6" x2="6.01" y1="18" y2="18"/>',
  knowledge: '<path d="M2 3h6a4 4 0 0 1 4 4v14a3 3 0 0 0-3-3H2z"/><path d="M22 3h-6a4 4 0 0 0-4 4v14a3 3 0 0 1 3-3h7z"/>',
  file: '<path d="M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z"/><path d="M14 2v4a2 2 0 0 0 2 2h4"/>',
  close: '<path d="M18 6 6 18"/><path d="m6 6 12 12"/>',
}
const BASE_CLS = "group/tok mx-0.5 inline-flex items-center gap-1 align-baseline rounded-md py-[1px] font-medium transition-colors select-none"
const TOKEN_STYLES: Record<InlineTokenKind, { cls: string; iconCls?: string; clickable?: boolean }> = {
  quote: { cls: "max-w-[280px] px-1 text-[14px] text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]" },
  skill: { cls: "max-w-[240px] bg-[var(--ai4j-surface-2)] px-1.5 text-[13px] text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-medium)]", iconCls: "text-[var(--ai4j-text-muted)]", clickable: true },
  mcp: { cls: "max-w-[240px] bg-violet-500/15 px-1.5 text-[13px] text-violet-700 hover:bg-violet-500/25 dark:text-violet-200", iconCls: "text-violet-600 dark:text-violet-300" },
  knowledge: { cls: "max-w-[240px] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-1.5 text-[12.5px] text-[var(--ai4j-accent)]" },
  file: { cls: "max-w-[240px] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-1.5 text-[12.5px] text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]", iconCls: "text-[var(--ai4j-text-muted)]", clickable: true },
}

function createSvg(icon: keyof typeof ICON_PATHS, size: number, strokeWidth: string, cls?: string): SVGSVGElement {
  const svg = document.createElementNS(SVG_NS, "svg")
  const baseAttrs = { viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", "stroke-width": strokeWidth, "stroke-linecap": "round", "stroke-linejoin": "round", "aria-hidden": "true" }
  for (const [k, v] of Object.entries(baseAttrs)) svg.setAttribute(k, v)
  if (cls) svg.setAttribute("class", cls)
  Object.assign(svg.style, { width: `${size}px`, height: `${size}px`, flexShrink: "0" })
  svg.innerHTML = ICON_PATHS[icon]
  return svg
}

function mkSpan(cls: string, text?: string): HTMLSpanElement {
  const el = document.createElement("span")
  el.className = cls
  if (text !== undefined) el.textContent = text
  return el
}

export function buildInlineTokenElement(token: InlineTokenData, removeLabel?: string): HTMLSpanElement {
  const style = TOKEN_STYLES[token.kind] ?? TOKEN_STYLES.file
  const span = mkSpan(`${BASE_CLS} ${style.cls}${style.clickable && token.path ? " cursor-pointer" : ""}`)
  span.contentEditable = "false"
  Object.assign(span.dataset, {
    inlineToken: "1", tokenId: token.id, tokenKind: token.kind, tokenLabel: token.label, tokenValue: token.value,
    ...(token.desc ? { tokenDesc: token.desc } : {}),
    ...(token.path ? { tokenPath: token.path } : {}),
  })
  span.appendChild(token.kind === "quote" ? mkSpan("shrink-0 font-serif text-[16px] leading-none font-bold text-[var(--ai4j-accent)]", "“") : createSvg(token.kind, 13, "2", style.iconCls))
  span.appendChild(mkSpan("truncate", token.kind === "knowledge" ? `#${token.label}` : token.label))
  const label = removeLabel ?? i18n.t("common.remove")
  const removeBtn = document.createElement("button")
  removeBtn.type = "button"
  removeBtn.dataset.tokenRemove = token.id
  removeBtn.setAttribute("aria-label", label)
  removeBtn.title = label
  removeBtn.className = "ml-0.5 inline-flex h-4 w-4 shrink-0 items-center justify-center rounded text-[var(--ai4j-text-dim)] opacity-60 transition-all hover:bg-[var(--ai4j-alpha-medium)] hover:text-[var(--ai4j-text-primary)] hover:opacity-100 cursor-pointer"
  removeBtn.appendChild(createSvg("close", 11, "2.2"))
  span.appendChild(removeBtn)
  return span
}

export function readTokenFromElement(el: HTMLElement): InlineTokenData {
  const d = el.dataset
  return { id: d.tokenId || "", kind: (d.tokenKind as InlineTokenKind) || "skill", label: d.tokenLabel || "", value: d.tokenValue || "", desc: d.tokenDesc || undefined, path: d.tokenPath || undefined }
}

export const normalizeEditorText = (raw: string): string => raw.replace(/\u00A0/g, " ").replace(/\u200B/g, "")

export function applyCaretInEditor(editor: HTMLElement, target: "start" | "end" | Node): Range {
  editor.focus()
  const range = document.createRange()
  if (target === "start" || target === "end") {
    range.selectNodeContents(editor)
    range.collapse(target === "start")
  } else {
    if (target.nodeType === Node.TEXT_NODE) range.setStart(target, (target.textContent || "").length)
    else range.setStartAfter(target)
    range.collapse(true)
  }
  const sel = window.getSelection()
  if (sel) {
    sel.removeAllRanges()
    sel.addRange(range)
  }
  return range.cloneRange()
}

export function serializeEditorDom(editor: HTMLElement | null): SerializedEditorSnapshot {
  if (!editor) return { inlineText: "", typedText: "", textBeforeCaret: "", tokens: [], isEmpty: true }
  const tokens: InlineTokenData[] = []
  const inlineParts: string[] = []
  const typedParts: string[] = []
  const pushBoth = (s: string) => {
    inlineParts.push(s)
    typedParts.push(s)
  }
  const walk = (node: Node) => {
    if (node.nodeType === Node.TEXT_NODE) return pushBoth(normalizeEditorText(node.textContent || ""))
    if (node.nodeType !== Node.ELEMENT_NODE) return
    const el = node as HTMLElement
    if (el.dataset.inlineToken === "1") {
      const tok = readTokenFromElement(el)
      tokens.push(tok)
      if (tok.kind !== "quote") inlineParts.push(tok.value)
      return
    }
    if (el.tagName === "BR") return pushBoth("\n")
    if ((el.tagName === "DIV" || el.tagName === "P") && inlineParts.length > 0 && !inlineParts[inlineParts.length - 1].endsWith("\n")) pushBoth("\n")
    for (const child of el.childNodes) walk(child)
  }
  for (const child of editor.childNodes) walk(child)

  let textBeforeCaret = ""
  const sel = typeof window !== "undefined" ? window.getSelection() : null
  if (sel && sel.rangeCount > 0 && editor.contains(sel.anchorNode)) {
    const { anchorNode, anchorOffset } = sel
    if (anchorNode?.nodeType === Node.TEXT_NODE) textBeforeCaret = normalizeEditorText((anchorNode.textContent || "").slice(0, anchorOffset))
    else if (anchorNode?.nodeType === Node.ELEMENT_NODE && anchorNode.childNodes[anchorOffset - 1]?.nodeType === Node.TEXT_NODE) {
      textBeforeCaret = normalizeEditorText(anchorNode.childNodes[anchorOffset - 1].textContent || "")
    }
  }
  const inlineText = inlineParts.join("").replace(/\n+$/, "")
  const typedText = typedParts.join("").replace(/\n+$/, "")
  return { inlineText, typedText, textBeforeCaret, tokens, isEmpty: tokens.length === 0 && typedText.trim().length === 0 }
}

export function findTriggerRangeInEditor(editor: HTMLElement | null, lastRange: Range | null, trigger: "/" | "@" | "#"): { node: Text; start: number; end: number } | null {
  if (!editor) return null
  const sel = typeof window !== "undefined" ? window.getSelection() : null
  const range = sel && sel.rangeCount > 0 && editor.contains(sel.getRangeAt(0).startContainer) ? sel.getRangeAt(0) : lastRange
  const matchInText = (text: string) => {
    if (trigger === "#") {
      const hm = matchHashKnowledgeTrigger(text)
      return hm ? { start: hm.start, end: hm.end } : null
    }
    const m = (trigger === "/" ? /(?:^|[\s\u00A0])(\/[^\s\u00A0/]*)$/ : /(?:^|[\s\u00A0])(@[^\s\u00A0@]*)$/).exec(text)
    return m ? { start: m.index + m[0].length - m[1].length, end: text.length } : null
  }
  if (range && range.startContainer.nodeType === Node.TEXT_NODE && editor.contains(range.startContainer)) {
    const hit = matchInText((range.startContainer.textContent || "").slice(0, range.startOffset))
    if (hit) return { node: range.startContainer as Text, start: hit.start, end: range.startOffset }
  }
  for (let i = editor.childNodes.length - 1; i >= 0; i--) {
    const child = editor.childNodes[i]
    if (child.nodeType !== Node.TEXT_NODE) continue
    const content = child.textContent || ""
    const hit = matchInText(content)
    if (hit) return { node: child as Text, start: hit.start, end: content.length }
  }
  return null
}

function hasVisualLineOffset(editor: HTMLElement, range: Range, direction: "first" | "last"): boolean | null {
  if (typeof range.getClientRects !== "function") return null
  const caretRect = Array.from(range.getClientRects()).find((rc) => rc.height > 0)
  if (!caretRect) return null
  const full = document.createRange()
  full.selectNodeContents(editor)
  const rects = Array.from(full.getClientRects()).filter((rc) => rc.height > 0)
  if (rects.length === 0) return null
  const threshold = Math.max(4, caretRect.height * 0.45)
  return direction === "first" ? caretRect.top - Math.min(...rects.map((rc) => rc.top)) <= threshold : Math.max(...rects.map((rc) => rc.bottom)) - caretRect.bottom <= threshold
}

function checkCaretBoundary(editor: HTMLElement | null, mode: "start" | "first" | "last"): boolean {
  const isEnd = mode === "last"
  const sel = typeof window !== "undefined" ? window.getSelection() : null
  if (!editor || !sel || sel.rangeCount === 0 || (mode === "start" && !sel.isCollapsed)) return mode !== "start"
  const r = sel.getRangeAt(0)
  const anchor = isEnd ? r.endContainer : r.startContainer
  if (!editor.contains(anchor)) return mode !== "start"
  let block: HTMLElement | null = null
  for (let cur: Node | null = anchor; cur && cur !== editor; cur = cur.parentNode) {
    if (cur.parentNode === editor && cur.nodeType === Node.ELEMENT_NODE && ((cur as HTMLElement).tagName === "DIV" || (cur as HTMLElement).tagName === "P")) block = cur as HTMLElement
  }
  if (block) {
    const dir = isEnd ? "nextSibling" : "previousSibling"
    for (let cur = block[dir]; cur; cur = cur[dir]) {
      if (cur.nodeType === Node.ELEMENT_NODE || (cur.nodeType === Node.TEXT_NODE && (cur.textContent || "").length > 0)) return false
    }
  }
  const span = document.createRange()
  span.selectNodeContents(editor)
  if (isEnd) span.setStart(r.endContainer, r.endOffset)
  else span.setEnd(r.startContainer, r.startOffset)
  const text = span.toString()
  if (mode === "start") return text.length === 0 && !span.cloneContents().querySelector('br, [data-inline-token="1"]')
  if (text.includes("\n")) return false
  const brs = span.cloneContents().querySelectorAll("br")
  if (isEnd ? brs.length > 1 || (brs.length === 1 && text.trim().length > 0) : brs.length > 0) return false
  return hasVisualLineOffset(editor, r, mode) ?? true
}

export const isEditorCaretAtStart = (editor: HTMLElement | null) => checkCaretBoundary(editor, "start")
export const isEditorCaretOnFirstLine = (editor: HTMLElement | null) => checkCaretBoundary(editor, "first")
export const isEditorCaretOnLastLine = (editor: HTMLElement | null) => checkCaretBoundary(editor, "last")

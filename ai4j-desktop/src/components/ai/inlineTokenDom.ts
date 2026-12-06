import i18n from "@/i18n"
import { matchHashKnowledgeTrigger } from "@/lib/knowledgeUtils"

export type InlineTokenKind = "skill" | "mcp" | "file" | "quote" | "knowledge"

export interface InlineTokenData {
  id: string
  kind: InlineTokenKind
  /** Display label shown inside the inline pill (e.g. "grill-me", "App.tsx", truncated quote) */
  label: string
  /** Canonical serialized value for backend (e.g. "/grill-me", "@src/App.tsx", full quote text) */
  value: string
  /** Optional tooltip / description */
  desc?: string
  /** Optional local file path (clicking opens file in Right Dock) */
  path?: string
}

export interface SerializedEditorSnapshot {
  inlineText: string
  typedText: string
  textBeforeCaret: string
  tokens: InlineTokenData[]
  isEmpty: boolean
}

const SVG_NS = "http://www.w3.org/2000/svg"

function createSvgIcon(kind: InlineTokenKind): SVGSVGElement {
  const svg = document.createElementNS(SVG_NS, "svg")
  svg.setAttribute("viewBox", "0 0 24 24")
  svg.setAttribute("fill", "none")
  svg.setAttribute("stroke", "currentColor")
  svg.setAttribute("stroke-width", "2")
  svg.setAttribute("stroke-linecap", "round")
  svg.setAttribute("stroke-linejoin", "round")
  svg.setAttribute("aria-hidden", "true")
  svg.style.width = "13px"
  svg.style.height = "13px"
  svg.style.flexShrink = "0"

  if (kind === "skill") {
    svg.innerHTML =
      '<path d="M14 9a2 2 0 0 1-2 2H6l-4 4V4a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2z"/><path d="M18 9h2a2 2 0 0 1 2 2v11l-4-4h-6a2 2 0 0 1-2-2v-1"/>'
  } else if (kind === "mcp") {
    svg.innerHTML =
      '<rect width="20" height="8" x="2" y="2" rx="2" ry="2"/><rect width="20" height="8" x="2" y="14" rx="2" ry="2"/><line x1="6" x2="6.01" y1="6" y2="6"/><line x1="6" x2="6.01" y1="18" y2="18"/>'
  } else if (kind === "knowledge") {
    svg.innerHTML =
      '<path d="M2 3h6a4 4 0 0 1 4 4v14a3 3 0 0 0-3-3H2z"/><path d="M22 3h-6a4 4 0 0 0-4 4v14a3 3 0 0 1 3-3h7z"/>'
  } else {
    svg.innerHTML =
      '<path d="M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z"/><path d="M14 2v4a2 2 0 0 0 2 2h4"/>'
  }
  return svg
}

function createCloseSvg(): SVGSVGElement {
  const svg = document.createElementNS(SVG_NS, "svg")
  svg.setAttribute("viewBox", "0 0 24 24")
  svg.setAttribute("fill", "none")
  svg.setAttribute("stroke", "currentColor")
  svg.setAttribute("stroke-width", "2.2")
  svg.setAttribute("stroke-linecap", "round")
  svg.setAttribute("stroke-linejoin", "round")
  svg.style.width = "11px"
  svg.style.height = "11px"
  svg.innerHTML = '<path d="M18 6 6 18"/><path d="m6 6 12 12"/>'
  return svg
}

export function buildInlineTokenElement(token: InlineTokenData, removeLabel?: string): HTMLSpanElement {
  const span = document.createElement("span")
  span.contentEditable = "false"
  span.dataset.inlineToken = "1"
  span.dataset.tokenId = token.id
  span.dataset.tokenKind = token.kind
  span.dataset.tokenLabel = token.label
  span.dataset.tokenValue = token.value
  if (token.desc) span.dataset.tokenDesc = token.desc
  if (token.path) span.dataset.tokenPath = token.path

  if (token.kind === "quote") {
    span.className =
      "group/tok mx-0.5 inline-flex max-w-[280px] items-center gap-1 align-baseline rounded-md px-1 py-[1px] text-[14px] font-medium text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] select-none"
    const qMark = document.createElement("span")
    qMark.textContent = "“"
    qMark.className = "shrink-0 font-serif text-[16px] leading-none font-bold text-[var(--ai4j-accent)]"
    const textEl = document.createElement("span")
    textEl.textContent = token.label
    textEl.className = "truncate"
    span.appendChild(qMark)
    span.appendChild(textEl)
  } else if (token.kind === "skill") {
    span.className =
      "group/tok mx-0.5 inline-flex max-w-[240px] items-center gap-1 align-baseline rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] text-[13px] font-medium text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-alpha-medium)] select-none" +
      (token.path ? " cursor-pointer" : "")
    const icon = createSvgIcon("skill")
    icon.setAttribute("class", "text-[var(--ai4j-text-muted)]")
    const textEl = document.createElement("span")
    textEl.textContent = token.label
    textEl.className = "truncate"
    span.appendChild(icon)
    span.appendChild(textEl)
  } else if (token.kind === "mcp") {
    span.className =
      "group/tok mx-0.5 inline-flex max-w-[240px] items-center gap-1 align-baseline rounded-md bg-violet-500/15 px-1.5 py-[1px] text-[13px] font-medium text-violet-700 transition-colors hover:bg-violet-500/25 dark:text-violet-200 select-none"
    const icon = createSvgIcon("mcp")
    icon.setAttribute("class", "text-violet-600 dark:text-violet-300")
    const textEl = document.createElement("span")
    textEl.textContent = token.label
    textEl.className = "truncate"
    span.appendChild(icon)
    span.appendChild(textEl)
  } else if (token.kind === "knowledge") {
    span.className =
      "group/tok mx-0.5 inline-flex max-w-[240px] items-center gap-1 align-baseline rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-1.5 py-[1px] text-[12.5px] font-medium text-[var(--ai4j-accent)] transition-colors select-none"
    const icon = createSvgIcon("knowledge")
    const textEl = document.createElement("span")
    textEl.textContent = `#${token.label}`
    textEl.className = "truncate"
    span.appendChild(icon)
    span.appendChild(textEl)
  } else {
    span.className =
      "group/tok mx-0.5 inline-flex max-w-[240px] items-center gap-1 align-baseline rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-1.5 py-[1px] text-[12.5px] font-medium text-[var(--ai4j-text-primary)] transition-colors hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] select-none" +
      (token.path ? " cursor-pointer" : "")
    const icon = createSvgIcon("file")
    icon.setAttribute("class", "text-[var(--ai4j-text-muted)]")
    const textEl = document.createElement("span")
    textEl.textContent = token.label
    textEl.className = "truncate"
    span.appendChild(icon)
    span.appendChild(textEl)
  }

  const effectiveRemoveLabel = removeLabel ?? i18n.t("common.remove")
  const removeBtn = document.createElement("button")
  removeBtn.type = "button"
  removeBtn.dataset.tokenRemove = token.id
  removeBtn.setAttribute("aria-label", effectiveRemoveLabel)
  removeBtn.title = effectiveRemoveLabel
  removeBtn.className =
    "ml-0.5 inline-flex h-4 w-4 shrink-0 items-center justify-center rounded text-[var(--ai4j-text-dim)] opacity-60 transition-all hover:bg-[var(--ai4j-alpha-medium)] hover:text-[var(--ai4j-text-primary)] hover:opacity-100 cursor-pointer"
  removeBtn.appendChild(createCloseSvg())
  span.appendChild(removeBtn)

  return span
}

export function readTokenFromElement(el: HTMLElement): InlineTokenData {
  return {
    id: el.dataset.tokenId || "",
    kind: (el.dataset.tokenKind as InlineTokenKind) || "skill",
    label: el.dataset.tokenLabel || "",
    value: el.dataset.tokenValue || "",
    desc: el.dataset.tokenDesc || undefined,
    path: el.dataset.tokenPath || undefined,
  }
}

export function normalizeEditorText(raw: string): string {
  return raw.replace(/\u00A0/g, " ").replace(/\u200B/g, "")
}

export function serializeEditorDom(editor: HTMLElement | null): SerializedEditorSnapshot {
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

  let textBeforeCaret = ""
  const sel = typeof window !== "undefined" ? window.getSelection() : null
  if (sel && sel.rangeCount > 0 && editor.contains(sel.anchorNode)) {
    const anchorNode = sel.anchorNode
    const anchorOffset = sel.anchorOffset
    if (anchorNode && anchorNode.nodeType === Node.TEXT_NODE) {
      textBeforeCaret = normalizeEditorText((anchorNode.textContent || "").slice(0, anchorOffset))
    } else if (anchorNode && anchorNode.nodeType === Node.ELEMENT_NODE) {
      const prevChild = anchorNode.childNodes[anchorOffset - 1]
      if (prevChild && prevChild.nodeType === Node.TEXT_NODE) {
        textBeforeCaret = normalizeEditorText(prevChild.textContent || "")
      }
    }
  }

  const inlineText = inlineParts.join("").replace(/\n+$/, "")
  const typedText = typedParts.join("").replace(/\n+$/, "")
  return {
    inlineText,
    typedText,
    textBeforeCaret,
    tokens,
    isEmpty: tokens.length === 0 && typedText.trim().length === 0,
  }
}

export function findTriggerRangeInEditor(
  editor: HTMLElement | null,
  lastRange: Range | null,
  trigger: "/" | "@" | "#",
): { node: Text; start: number; end: number } | null {
  if (!editor) return null
  const sel = typeof window !== "undefined" ? window.getSelection() : null
  const range =
    sel && sel.rangeCount > 0 && editor.contains(sel.getRangeAt(0).startContainer)
      ? sel.getRangeAt(0)
      : lastRange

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
}

function findDirectChildBlock(editor: HTMLElement, node: Node): HTMLElement | null {
  let cur: Node | null = node
  while (cur && cur !== editor) {
    if (
      cur.parentNode === editor &&
      cur.nodeType === Node.ELEMENT_NODE &&
      ((cur as HTMLElement).tagName === "DIV" || (cur as HTMLElement).tagName === "P")
    ) {
      return cur as HTMLElement
    }
    cur = cur.parentNode
  }
  return null
}

function hasPreviousContentSibling(block: HTMLElement): boolean {
  let prev = block.previousSibling
  while (prev) {
    if (prev.nodeType === Node.ELEMENT_NODE) return true
    if (prev.nodeType === Node.TEXT_NODE && (prev.textContent || "").length > 0) return true
    prev = prev.previousSibling
  }
  return false
}

function hasNextContentSibling(block: HTMLElement): boolean {
  let next = block.nextSibling
  while (next) {
    if (next.nodeType === Node.ELEMENT_NODE) return true
    if (next.nodeType === Node.TEXT_NODE && (next.textContent || "").length > 0) return true
    next = next.nextSibling
  }
  return false
}

function hasVisualLineOffset(
  editor: HTMLElement,
  range: Range,
  direction: "first" | "last",
): boolean | null {
  if (typeof range.getClientRects !== "function") return null
  const caretRects = Array.from(range.getClientRects()).filter((rc) => rc.height > 0)
  const caretRect = caretRects[0]
  if (!caretRect) return null

  const full = document.createRange()
  full.selectNodeContents(editor)
  const contentRects = Array.from(full.getClientRects()).filter((rc) => rc.height > 0)
  if (contentRects.length === 0) return null

  const threshold = Math.max(4, caretRect.height * 0.45)
  if (direction === "first") {
    const minTop = Math.min(...contentRects.map((rc) => rc.top))
    return caretRect.top - minTop <= threshold
  }
  const maxBottom = Math.max(...contentRects.map((rc) => rc.bottom))
  return maxBottom - caretRect.bottom <= threshold
}

export function isEditorCaretAtStart(editor: HTMLElement | null): boolean {
  const sel = typeof window !== "undefined" ? window.getSelection() : null
  if (!editor || !sel || sel.rangeCount === 0 || !sel.isCollapsed) return false
  const r = sel.getRangeAt(0)
  if (!editor.contains(r.startContainer)) return false
  const block = findDirectChildBlock(editor, r.startContainer)
  if (block && hasPreviousContentSibling(block)) return false
  const pre = document.createRange()
  pre.selectNodeContents(editor)
  pre.setEnd(r.startContainer, r.startOffset)
  if (pre.toString().length > 0) return false
  const frag = pre.cloneContents()
  return !frag.querySelector('br, [data-inline-token="1"]')
}

export function isEditorCaretOnFirstLine(editor: HTMLElement | null): boolean {
  const sel = typeof window !== "undefined" ? window.getSelection() : null
  if (!editor || !sel || sel.rangeCount === 0) return true
  const r = sel.getRangeAt(0)
  if (!editor.contains(r.startContainer)) return true
  const block = findDirectChildBlock(editor, r.startContainer)
  if (block && hasPreviousContentSibling(block)) return false
  const pre = document.createRange()
  pre.selectNodeContents(editor)
  pre.setEnd(r.startContainer, r.startOffset)
  if (pre.toString().includes("\n")) return false
  const frag = pre.cloneContents()
  if (frag.querySelector("br")) return false
  const visual = hasVisualLineOffset(editor, r, "first")
  return visual ?? true
}

export function isEditorCaretOnLastLine(editor: HTMLElement | null): boolean {
  const sel = typeof window !== "undefined" ? window.getSelection() : null
  if (!editor || !sel || sel.rangeCount === 0) return true
  const r = sel.getRangeAt(0)
  if (!editor.contains(r.endContainer)) return true
  const block = findDirectChildBlock(editor, r.endContainer)
  if (block && hasNextContentSibling(block)) return false
  const post = document.createRange()
  post.selectNodeContents(editor)
  post.setStart(r.endContainer, r.endOffset)
  if (post.toString().includes("\n")) return false
  const frag = post.cloneContents()
  const brs = frag.querySelectorAll("br")
  if (brs.length > 1) return false
  if (brs.length === 1 && post.toString().trim().length > 0) return false
  const visual = hasVisualLineOffset(editor, r, "last")
  return visual ?? true
}

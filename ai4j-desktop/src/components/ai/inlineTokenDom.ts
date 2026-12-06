import i18n from "@/i18n"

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

export function buildInlineTokenElement(token: InlineTokenData): HTMLSpanElement {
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
      "group/tok mx-0.5 inline-flex max-w-[280px] items-center gap-1 align-baseline rounded-md px-1 py-[1px] text-[14px] font-medium text-blue-700 transition-colors hover:bg-blue-50/90 dark:text-blue-400 dark:hover:bg-blue-500/15 select-none"
    const qMark = document.createElement("span")
    qMark.textContent = "“"
    qMark.className =
      "shrink-0 font-serif text-[16px] leading-none font-bold text-blue-600 dark:text-blue-400"
    const textEl = document.createElement("span")
    textEl.textContent = token.label
    textEl.className = "truncate"
    span.appendChild(qMark)
    span.appendChild(textEl)
  } else if (token.kind === "skill") {
    span.className =
      "group/tok mx-0.5 inline-flex max-w-[240px] items-center gap-1 align-baseline rounded-md bg-zinc-200/80 px-1.5 py-[1px] text-[13px] font-medium text-zinc-900 transition-colors hover:bg-zinc-300/80 dark:bg-zinc-700/85 dark:text-zinc-100 dark:hover:bg-zinc-600/85 select-none" +
      (token.path ? " cursor-pointer" : "")
    const icon = createSvgIcon("skill")
    icon.setAttribute("class", "text-zinc-500 dark:text-zinc-300")
    const textEl = document.createElement("span")
    textEl.textContent = token.label
    textEl.className = "truncate"
    span.appendChild(icon)
    span.appendChild(textEl)
  } else if (token.kind === "mcp") {
    span.className =
      "group/tok mx-0.5 inline-flex max-w-[240px] items-center gap-1 align-baseline rounded-md bg-violet-100/85 px-1.5 py-[1px] text-[13px] font-medium text-violet-800 transition-colors hover:bg-violet-200/80 dark:bg-violet-500/20 dark:text-violet-200 select-none"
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
      "group/tok mx-0.5 inline-flex max-w-[240px] items-center gap-1 align-baseline rounded-md border border-zinc-200/90 bg-zinc-100/90 px-1.5 py-[1px] text-[12.5px] font-medium text-zinc-800 transition-colors hover:border-blue-300 hover:bg-blue-50/50 dark:border-zinc-700/80 dark:bg-zinc-800/90 dark:text-zinc-100 select-none" +
      (token.path ? " cursor-pointer" : "")
    const icon = createSvgIcon("file")
    icon.setAttribute("class", "text-zinc-500 dark:text-zinc-400")
    const textEl = document.createElement("span")
    textEl.textContent = token.label
    textEl.className = "truncate"
    span.appendChild(icon)
    span.appendChild(textEl)
  }

  const removeLabel = i18n.t("common.remove")
  const removeBtn = document.createElement("button")
  removeBtn.type = "button"
  removeBtn.dataset.tokenRemove = token.id
  removeBtn.setAttribute("aria-label", removeLabel)
  removeBtn.title = removeLabel
  removeBtn.className =
    "ml-0.5 inline-flex h-4 w-4 shrink-0 items-center justify-center rounded text-zinc-400 opacity-60 transition-all hover:bg-black/10 hover:text-zinc-800 hover:opacity-100 dark:hover:bg-white/15 dark:hover:text-zinc-100 cursor-pointer"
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
  // Ignore a single trailing placeholder <br> browsers append to keep an empty line focusable
  const brs = frag.querySelectorAll("br")
  if (brs.length > 1) return false
  if (brs.length === 1 && post.toString().trim().length > 0) return false
  const visual = hasVisualLineOffset(editor, r, "last")
  return visual ?? true
}

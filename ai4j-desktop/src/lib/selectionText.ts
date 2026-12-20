const EDITABLE_SELECTOR = "input, textarea, select, [contenteditable='true'], [data-no-quote-toolbar]"

export interface ContainerSelection {
  text: string
  range: Range
  selection: Selection
}

/** A node belongs to the container when it is inside it directly or inside one of its open shadow roots. */
function isInsideContainer(container: HTMLElement, node: Node | null): boolean {
  if (!node) return false
  if (container.contains(node)) return true
  const root = node.getRootNode?.() as ShadowRoot | undefined
  return Boolean(root?.host && container.contains(root.host))
}

function isEditableNode(n: Node | null): boolean {
  return Boolean((n instanceof HTMLElement ? n : n?.parentElement)?.closest(EDITABLE_SELECTOR))
}

/**
 * Reads the live selection that lives inside `container`. Code and diff surfaces render inside an open
 * shadow root (`@pierre/diffs`), where `document.getSelection()` alone reports nothing usable, so the
 * shadow-root selections of the container are consulted as well.
 */
export function readSelectionInContainer(container: HTMLElement | null): ContainerSelection | null {
  if (!container || typeof window === "undefined") return null
  const candidates: Array<Selection | null> = [window.getSelection()]
  for (const el of container.querySelectorAll<HTMLElement>("*")) {
    const root = el.shadowRoot as (ShadowRoot & { getSelection?: () => Selection | null }) | null
    if (typeof root?.getSelection === "function") candidates.push(root.getSelection())
  }
  for (const sel of candidates) {
    if (!sel || sel.isCollapsed || sel.rangeCount === 0) continue
    const text = sel.toString().trim()
    if (!text) continue
    const range = sel.getRangeAt(0)
    if (!isInsideContainer(container, range.commonAncestorContainer)) continue
    if (isEditableNode(range.startContainer) || isEditableNode(range.endContainer)) continue
    return { text, range, selection: sel }
  }
  return null
}

/** Collapses the selection the quote toolbar acted on, including shadow-root selections. */
export function clearSelectionInContainer(container: HTMLElement | null): void {
  if (typeof window === "undefined") return
  try { window.getSelection()?.removeAllRanges() } catch { /* ignore */ }
  if (!container) return
  for (const el of container.querySelectorAll<HTMLElement>("*")) {
    const root = el.shadowRoot as (ShadowRoot & { getSelection?: () => Selection | null }) | null
    try { root?.getSelection?.()?.removeAllRanges() } catch { /* ignore */ }
  }
}

/**
 * Line range of the current selection, read from the `data-line` row attribute the diff/code surface
 * puts on every rendered line. Returns `null` when the selection is not on rendered lines.
 */
export function readSelectionLineRange(container: HTMLElement | null): { start: number; end: number } | null {
  const sel = readSelectionInContainer(container)
  if (!sel) return null
  const lineOf = (node: Node | null): number | null => {
    const el = node instanceof HTMLElement ? node : node?.parentElement
    const row = el?.closest?.("[data-line]")
    const n = Number.parseInt(row?.getAttribute("data-line") ?? "", 10)
    return Number.isFinite(n) && n > 0 ? n : null
  }
  const a = lineOf(sel.range.startContainer)
  const b = lineOf(sel.range.endContainer)
  if (a == null || b == null) return null
  return { start: Math.min(a, b), end: Math.max(a, b) }
}

export function extractSelectedTextInContainer(container: HTMLElement | null): string | null {
  return readSelectionInContainer(container)?.text ?? null
}

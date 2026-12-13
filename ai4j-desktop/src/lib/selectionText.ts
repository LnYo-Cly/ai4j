const EDITABLE_SELECTOR = "input, textarea, select, [contenteditable='true'], [data-no-quote-toolbar]"

export function extractSelectedTextInContainer(container: HTMLElement | null): string | null {
  if (!container || typeof window === "undefined") return null
  const sel = window.getSelection()
  if (!sel || sel.isCollapsed || sel.rangeCount === 0) return null
  const text = sel.toString().trim()
  if (!text) return null
  const range = sel.getRangeAt(0)
  const isEd = (n: Node | null) => Boolean((n instanceof HTMLElement ? n : n?.parentElement)?.closest(EDITABLE_SELECTOR))
  if (!container.contains(range.commonAncestorContainer) || isEd(range.startContainer) || isEd(range.endContainer)) return null
  return text
}

export interface InspectedElementSnapshot {
  tagName: string; id: string; classes: string[]; selector: string
  textPreview: string; htmlPreview: string; rect: { width: number; height: number }
  styles: Record<string, string>; pageUrl?: string
}
export interface SameOriginProbeResult { accessible: boolean; doc: Document | null; reason?: "not_ready" | "cross_origin" }

const STYLE_KEYS = [
  "display", "position", "color", "backgroundColor", "fontSize",
  "fontWeight", "padding", "margin", "borderRadius", "gap",
] as const
const OVERLAY_ATTR = "data-ai4j-inspector-overlay"
const OVERLAY_CSS =
  "position:fixed;z-index:2147483647;pointer-events:none;border:2px solid #2563eb;background:rgba(37,99,235,0.12);border-radius:4px;transition:all 60ms ease-out;display:none"
const BADGE_CSS =
  "position:absolute;top:-22px;left:0;padding:1px 6px;border-radius:4px;background:#2563eb;color:#ffffff;font:600 11px/16px ui-monospace,SFMono-Regular,Menlo,monospace;white-space:nowrap;box-shadow:0 2px 6px rgba(15,23,42,0.25)"

export function isLikelyCrossOriginUrl(targetUrl: string, hostOrigin: string): boolean {
  const raw = (targetUrl || "").trim()
  if (!raw || /^(?:\/|\.\.?\/|about:|blob:|data:)/i.test(raw)) return false
  try {
    return new URL(raw, hostOrigin).origin !== new URL(hostOrigin).origin
  } catch {
    return true
  }
}

export function probeIframeSameOrigin(iframe: HTMLIFrameElement | null): SameOriginProbeResult {
  if (!iframe) return { accessible: false, doc: null, reason: "not_ready" }
  try {
    const win = iframe.contentWindow
    const doc = iframe.contentDocument ?? win?.document ?? null
    if (!doc?.documentElement) return { accessible: false, doc: null, reason: "not_ready" }
    void win?.location?.href
    void doc.body
    return { accessible: true, doc }
  } catch {
    return { accessible: false, doc: null, reason: "cross_origin" }
  }
}

export function buildConciseSelector(el: Element): string {
  const parts: string[] = []
  let cur: Element | null = el
  for (let depth = 0; cur && depth < 3; depth += 1) {
    const tag = cur.tagName.toLowerCase()
    if (tag === "html" || tag === "body") {
      if (parts.length === 0) parts.unshift(tag)
      break
    }
    if (cur.id && /^[a-zA-Z][\w-]*$/.test(cur.id)) {
      parts.unshift(`${tag}#${cur.id}`)
      break
    }
    const cls = typeof cur.className === "string"
      ? cur.className.trim().split(/\s+/).filter((c) => c && !c.startsWith("ai4j-inspector")).slice(0, 2)
      : []
    parts.unshift(cls.length > 0 ? `${tag}.${cls.join(".")}` : tag)
    cur = cur.parentElement
  }
  return parts.join(" > ") || el.tagName.toLowerCase()
}

export function compactHtmlPreview(rawHtml: string, maxChars = 360): string {
  const normalized = (rawHtml || "").replace(/\s+/g, " ").trim()
  return normalized.length <= maxChars ? normalized : `${normalized.slice(0, maxChars)}...`
}

export function extractElementSnapshot(el: Element, pageUrl?: string): InspectedElementSnapshot {
  const tagName = el.tagName.toLowerCase()
  const classes = typeof el.className === "string" ? el.className.trim().split(/\s+/).filter(Boolean).slice(0, 6) : []
  const rawText = (el.textContent || "").replace(/\s+/g, " ").trim()
  const rectObj = typeof el.getBoundingClientRect === "function" ? el.getBoundingClientRect() : null
  const styles: Record<string, string> = {}
  const view = el.ownerDocument?.defaultView
  if (view && typeof view.getComputedStyle === "function") {
    try {
      const computed = view.getComputedStyle(el)
      for (const key of STYLE_KEYS) {
        const val = computed[key]
        if (val && val !== "none" && val !== "normal" && val !== "0px" && val !== "rgba(0, 0, 0, 0)") styles[key] = val
      }
    } catch {
      // Ignore computed style failure on detached elements
    }
  }
  return {
    tagName, id: el.id || "", classes, selector: buildConciseSelector(el),
    textPreview: rawText.length > 120 ? `${rawText.slice(0, 120)}...` : rawText,
    htmlPreview: compactHtmlPreview(el.outerHTML || `<${tagName}>`),
    rect: { width: Math.round(rectObj?.width ?? 0), height: Math.round(rectObj?.height ?? 0) },
    styles, pageUrl,
  }
}

export function formatInspectedElementQuote(snapshot: InspectedElementSnapshot): string {
  const sizeTag = snapshot.rect.width > 0 || snapshot.rect.height > 0 ? ` (${snapshot.rect.width}x${snapshot.rect.height})` : ""
  const lines = [`[DOM ${snapshot.selector}${sizeTag}]`]
  if (snapshot.pageUrl) lines.push(`Page: ${snapshot.pageUrl}`)
  if (snapshot.textPreview) lines.push(`Text: ${snapshot.textPreview}`)
  const stylePairs = Object.entries(snapshot.styles).map(([k, v]) => `${k}: ${v}`)
  if (stylePairs.length > 0) lines.push(`Styles: ${stylePairs.join("; ")}`)
  if (snapshot.htmlPreview) lines.push(`\`\`\`html\n${snapshot.htmlPreview}\n\`\`\``)
  return lines.join("\n")
}

export function attachSameOriginElementInspector(
  iframe: HTMLIFrameElement | null,
  callbacks: { onPick: (snapshot: InspectedElementSnapshot) => void; onCancel: () => void; onBlocked: (reason: "not_ready" | "cross_origin") => void },
): () => void {
  const probe = probeIframeSameOrigin(iframe)
  const doc = probe.accessible ? probe.doc : null
  const root = doc ? doc.body ?? doc.documentElement : null
  if (!doc || !root) {
    callbacks.onBlocked(probe.accessible ? "not_ready" : (probe.reason ?? "cross_origin"))
    return () => {}
  }

  let overlay: HTMLDivElement | null = null
  let badge: HTMLDivElement | null = null
  let cleaned = false
  try {
    overlay = doc.createElement("div")
    overlay.setAttribute(OVERLAY_ATTR, "1")
    overlay.style.cssText = OVERLAY_CSS
    badge = doc.createElement("div")
    badge.style.cssText = BADGE_CSS
    overlay.appendChild(badge)
    root.appendChild(overlay)
  } catch {
    callbacks.onBlocked("cross_origin")
    return () => {}
  }

  const pickableTarget = (target: EventTarget | null): Element | null => {
    if (!target || typeof target !== "object" || !("nodeType" in target) || (target as Node).nodeType !== 1) return null
    const el = target as Element
    return typeof el.getBoundingClientRect === "function" && !(typeof el.closest === "function" && el.closest(`[${OVERLAY_ATTR}="1"]`)) ? el : null
  }

  const onMouseMove = (e: MouseEvent) => {
    const el = !cleaned && overlay && badge ? pickableTarget(e.target) : null
    if (!el || !overlay || !badge) return
    const r = el.getBoundingClientRect()
    Object.assign(overlay.style, {
      display: "block", left: `${Math.max(0, r.left)}px`, top: `${Math.max(0, r.top)}px`,
      width: `${Math.max(0, r.width)}px`, height: `${Math.max(0, r.height)}px`,
    })
    badge.textContent = `${buildConciseSelector(el)} · ${Math.round(r.width)}×${Math.round(r.height)}`
    badge.style.top = r.top < 26 ? `${Math.max(0, r.height + 4)}px` : "-22px"
  }

  const onClick = (e: MouseEvent) => {
    const el = cleaned ? null : pickableTarget(e.target)
    if (!el) return
    e.preventDefault()
    e.stopPropagation()
    e.stopImmediatePropagation()
    let pageUrl: string | undefined
    try {
      pageUrl = doc.defaultView?.location?.href
    } catch {
      pageUrl = undefined
    }
    const snapshot = extractElementSnapshot(el, pageUrl)
    cleanup()
    callbacks.onPick(snapshot)
  }

  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key !== "Escape") return
    e.preventDefault()
    cleanup()
    callbacks.onCancel()
  }

  const listeners = [["mousemove", onMouseMove], ["click", onClick], ["keydown", onKeyDown]] as const
  const cleanup = () => {
    if (cleaned) return
    cleaned = true
    try {
      for (const [ev, fn] of listeners) doc.removeEventListener(ev, fn as EventListener, true)
      overlay?.remove()
    } catch {
      // Safe cleanup even if iframe navigated cross-origin
    }
    overlay = null
    badge = null
  }

  try {
    for (const [ev, fn] of listeners) doc.addEventListener(ev, fn as EventListener, true)
  } catch {
    cleanup()
    callbacks.onBlocked("cross_origin")
    return () => {}
  }
  return cleanup
}

export interface InspectedElementSnapshot {
  tagName: string
  id: string
  classes: string[]
  selector: string
  textPreview: string
  htmlPreview: string
  rect: { width: number; height: number }
  styles: Record<string, string>
  pageUrl?: string
}

export interface SameOriginProbeResult {
  accessible: boolean
  doc: Document | null
  reason?: "not_ready" | "cross_origin"
}

const STYLE_KEYS = [
  "display",
  "position",
  "color",
  "backgroundColor",
  "fontSize",
  "fontWeight",
  "padding",
  "margin",
  "borderRadius",
  "gap",
] as const

const OVERLAY_ATTR = "data-ai4j-inspector-overlay"

/**
 * Fast syntactic pre-check comparing a preview URL against the host window origin.
 * Always paired with a real `try/catch` DOM probe in `probeIframeSameOrigin`.
 */
export function isLikelyCrossOriginUrl(targetUrl: string, hostOrigin: string): boolean {
  const raw = (targetUrl || "").trim()
  if (!raw || raw.startsWith("/") || raw.startsWith("./") || raw.startsWith("../")) {
    return false
  }
  if (/^(?:about:|blob:|data:)/i.test(raw)) return false
  try {
    const parsed = new URL(raw, hostOrigin)
    const host = new URL(hostOrigin)
    return parsed.origin !== host.origin
  } catch {
    return true
  }
}

/**
 * Safely probes whether an iframe's document is accessible under the browser's
 * Same-Origin Policy (SOP). Never throws a `SecurityError`.
 */
export function probeIframeSameOrigin(iframe: HTMLIFrameElement | null): SameOriginProbeResult {
  if (!iframe) return { accessible: false, doc: null, reason: "not_ready" }
  try {
    const win = iframe.contentWindow
    const doc = iframe.contentDocument ?? win?.document ?? null
    if (!doc || !doc.documentElement) {
      return { accessible: false, doc: null, reason: "not_ready" }
    }
    // Touching `win.location.href` and `doc.body` forces an explicit SOP check inside try/catch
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
  let depth = 0
  while (cur && depth < 3) {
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
      ? cur.className
          .trim()
          .split(/\s+/)
          .filter((c) => c && !c.startsWith("ai4j-inspector"))
          .slice(0, 2)
      : []
    const suffix = cls.length > 0 ? `.${cls.join(".")}` : ""
    parts.unshift(`${tag}${suffix}`)
    cur = cur.parentElement
    depth += 1
  }
  return parts.join(" > ") || el.tagName.toLowerCase()
}

export function compactHtmlPreview(rawHtml: string, maxChars = 360): string {
  const normalized = (rawHtml || "").replace(/\s+/g, " ").trim()
  if (normalized.length <= maxChars) return normalized
  return `${normalized.slice(0, maxChars)}...`
}

export function extractElementSnapshot(
  el: Element,
  pageUrl?: string,
): InspectedElementSnapshot {
  const tagName = el.tagName.toLowerCase()
  const id = el.id || ""
  const classes =
    typeof el.className === "string"
      ? el.className.trim().split(/\s+/).filter(Boolean).slice(0, 6)
      : []
  const selector = buildConciseSelector(el)
  const rawText = (el.textContent || "").replace(/\s+/g, " ").trim()
  const textPreview = rawText.length > 120 ? `${rawText.slice(0, 120)}...` : rawText
  const htmlPreview = compactHtmlPreview(el.outerHTML || `<${tagName}>`)
  const rectObj = typeof el.getBoundingClientRect === "function" ? el.getBoundingClientRect() : null
  const rect = {
    width: Math.round(rectObj?.width ?? 0),
    height: Math.round(rectObj?.height ?? 0),
  }

  const styles: Record<string, string> = {}
  const view = el.ownerDocument?.defaultView
  if (view && typeof view.getComputedStyle === "function") {
    try {
      const computed = view.getComputedStyle(el)
      for (const key of STYLE_KEYS) {
        const val = computed[key]
        if (val && val !== "none" && val !== "normal" && val !== "0px" && val !== "rgba(0, 0, 0, 0)") {
          styles[key] = val
        }
      }
    } catch {
      // Ignore computed style failure on detached elements
    }
  }

  return {
    tagName,
    id,
    classes,
    selector,
    textPreview,
    htmlPreview,
    rect,
    styles,
    pageUrl,
  }
}

export function formatInspectedElementQuote(snapshot: InspectedElementSnapshot): string {
  const sizeTag =
    snapshot.rect.width > 0 || snapshot.rect.height > 0
      ? ` (${snapshot.rect.width}x${snapshot.rect.height})`
      : ""
  const lines: string[] = [`[DOM ${snapshot.selector}${sizeTag}]`]
  if (snapshot.pageUrl) {
    lines.push(`Page: ${snapshot.pageUrl}`)
  }
  if (snapshot.textPreview) {
    lines.push(`Text: ${snapshot.textPreview}`)
  }
  const stylePairs = Object.entries(snapshot.styles).map(([k, v]) => `${k}: ${v}`)
  if (stylePairs.length > 0) {
    lines.push(`Styles: ${stylePairs.join("; ")}`)
  }
  if (snapshot.htmlPreview) {
    lines.push(`\`\`\`html\n${snapshot.htmlPreview}\n\`\`\``)
  }
  return lines.join("\n")
}

/**
 * Attaches a non-intrusive hover-highlight and click-to-pick inspector overlay inside
 * a same-origin iframe document. Always returns a safe cleanup function and reports
 * cross-origin restrictions via `onBlocked` without throwing.
 */
export function attachSameOriginElementInspector(
  iframe: HTMLIFrameElement | null,
  callbacks: {
    onPick: (snapshot: InspectedElementSnapshot) => void
    onCancel: () => void
    onBlocked: (reason: "not_ready" | "cross_origin") => void
  },
): () => void {
  const probe = probeIframeSameOrigin(iframe)
  if (!probe.accessible || !probe.doc) {
    callbacks.onBlocked(probe.reason ?? "cross_origin")
    return () => {}
  }

  const doc = probe.doc
  const root = doc.body ?? doc.documentElement
  if (!root) {
    callbacks.onBlocked("not_ready")
    return () => {}
  }

  let overlay: HTMLDivElement | null = null
  let badge: HTMLDivElement | null = null
  let cleaned = false

  try {
    overlay = doc.createElement("div")
    overlay.setAttribute(OVERLAY_ATTR, "1")
    overlay.style.cssText = [
      "position:fixed",
      "z-index:2147483647",
      "pointer-events:none",
      "border:2px solid #2563eb",
      "background:rgba(37,99,235,0.12)",
      "border-radius:4px",
      "transition:all 60ms ease-out",
      "display:none",
    ].join(";")

    badge = doc.createElement("div")
    badge.style.cssText = [
      "position:absolute",
      "top:-22px",
      "left:0",
      "padding:1px 6px",
      "border-radius:4px",
      "background:#2563eb",
      "color:#ffffff",
      "font:600 11px/16px ui-monospace,SFMono-Regular,Menlo,monospace",
      "white-space:nowrap",
      "box-shadow:0 2px 6px rgba(15,23,42,0.25)",
    ].join(";")
    overlay.appendChild(badge)
    root.appendChild(overlay)
  } catch {
    callbacks.onBlocked("cross_origin")
    return () => {}
  }

  const isDomElement = (target: EventTarget | null): target is Element =>
    Boolean(
      target &&
      typeof target === "object" &&
      "nodeType" in target &&
      (target as Node).nodeType === 1 &&
      typeof (target as Element).getBoundingClientRect === "function",
    )

  const isOverlayNode = (target: EventTarget | null): boolean => {
    if (!isDomElement(target)) return true
    return Boolean(typeof target.closest === "function" && target.closest(`[${OVERLAY_ATTR}="1"]`))
  }

  const onMouseMove = (e: MouseEvent) => {
    if (cleaned || !overlay || !badge) return
    const target = e.target
    if (!isDomElement(target) || isOverlayNode(target)) return
    const r = target.getBoundingClientRect()
    overlay.style.display = "block"
    overlay.style.left = `${Math.max(0, r.left)}px`
    overlay.style.top = `${Math.max(0, r.top)}px`
    overlay.style.width = `${Math.max(0, r.width)}px`
    overlay.style.height = `${Math.max(0, r.height)}px`
    badge.textContent = `${buildConciseSelector(target)} · ${Math.round(r.width)}×${Math.round(r.height)}`
    badge.style.top = r.top < 26 ? `${Math.max(0, r.height + 4)}px` : "-22px"
  }

  const onClick = (e: MouseEvent) => {
    if (cleaned) return
    const target = e.target
    if (!isDomElement(target) || isOverlayNode(target)) return
    e.preventDefault()
    e.stopPropagation()
    e.stopImmediatePropagation()
    let pageUrl: string | undefined
    try {
      pageUrl = doc.defaultView?.location?.href
    } catch {
      pageUrl = undefined
    }
    const snapshot = extractElementSnapshot(target, pageUrl)
    cleanup()
    callbacks.onPick(snapshot)
  }

  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key === "Escape") {
      e.preventDefault()
      cleanup()
      callbacks.onCancel()
    }
  }

  const cleanup = () => {
    if (cleaned) return
    cleaned = true
    try {
      doc.removeEventListener("mousemove", onMouseMove, true)
      doc.removeEventListener("click", onClick, true)
      doc.removeEventListener("keydown", onKeyDown, true)
      overlay?.remove()
    } catch {
      // Safe cleanup even if iframe navigated cross-origin
    }
    overlay = null
    badge = null
  }

  try {
    doc.addEventListener("mousemove", onMouseMove, true)
    doc.addEventListener("click", onClick, true)
    doc.addEventListener("keydown", onKeyDown, true)
  } catch {
    cleanup()
    callbacks.onBlocked("cross_origin")
    return () => {}
  }

  return cleanup
}

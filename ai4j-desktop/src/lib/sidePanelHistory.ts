import type { SidePanelTarget } from "@/lib/workbenchOverview"

export const MIN_CENTER_INLINE_WIDTH = 560
export const COMPACT_CENTER_WIDTH = 640
export const MIN_WIDE_EXPAND_DELTA = 80
export const DEFAULT_SIDE_PANEL_HISTORY_DEPTH = 24
export const OVERVIEW_CARD_WIDTH_PX = 264
export const OVERVIEW_INLINE_RESERVE_PX = 288
export const MIN_CENTER_WITH_OVERVIEW_PX = 560
/** Overview rendered as a real squeezed column beside chat + side panel. */
export const OVERVIEW_COLUMN_WIDTH_PX = 264
/** Minimum chat width that must survive before Overview may coexist with the side panel. */
export const MIN_CHAT_WITH_OVERVIEW_COLUMN_PX = 480

export function canInlineOverviewPanel(
  centerWidthPx: number,
  opts?: { isMobile?: boolean; hasRightDock?: boolean; hasSplitPane?: boolean },
): boolean {
  if (opts?.isMobile || opts?.hasRightDock || opts?.hasSplitPane) return false
  if (!Number.isFinite(centerWidthPx)) return false
  return centerWidthPx >= MIN_CENTER_WITH_OVERVIEW_PX + OVERVIEW_INLINE_RESERVE_PX
}

export interface FourColumnInput {
  viewportWidth: number
  sidebarWidth: number
  rightDockWidth: number
  isMobile?: boolean
  hasSplitPane?: boolean
  overviewWidth?: number
}

export interface FourColumnMetrics {
  /** Overview + chat + side panel may all stay mounted without horizontal overflow. */
  canCoexist: boolean
  overviewWidth: number
  chatWidth: number
}

/**
 * Four-column budget: left nav | chat | Overview | side panel.
 * Coexistence is granted only when the chat column keeps at least
 * `MIN_CHAT_WITH_OVERVIEW_COLUMN_PX` after the Overview column is inserted.
 */
export function computeFourColumnMetrics(input: FourColumnInput): FourColumnMetrics {
  const overviewWidth = Math.max(0, Math.round(Number.isFinite(input.overviewWidth as number) ? (input.overviewWidth as number) : OVERVIEW_COLUMN_WIDTH_PX))
  const viewport = Number.isFinite(input.viewportWidth) ? Math.max(0, Math.round(input.viewportWidth)) : 0
  const sidebar = Number.isFinite(input.sidebarWidth) ? Math.max(0, Math.round(input.sidebarWidth)) : 0
  const dock = Number.isFinite(input.rightDockWidth) ? Math.max(0, Math.round(input.rightDockWidth)) : 0
  const chatWidth = viewport - sidebar - dock - overviewWidth
  return {
    canCoexist: !input.isMobile && !input.hasSplitPane && viewport > 0 && chatWidth >= MIN_CHAT_WITH_OVERVIEW_COLUMN_PX,
    overviewWidth,
    chatWidth: Math.max(0, chatWidth),
  }
}

export interface SidePanelHistoryEntry {
  target: SidePanelTarget
  filterQuery?: string
  expandedPaths?: string[]
  treeRoot?: string
  changedOnly?: boolean
  scrollTop?: number
  triggerFilePath?: string | null
  triggerSelector?: string | null
}

export interface SidePanelHistoryStack {
  entries: SidePanelHistoryEntry[]
  maxDepth: number
}

export function createSidePanelHistory(maxDepth = DEFAULT_SIDE_PANEL_HISTORY_DEPTH): SidePanelHistoryStack {
  return { entries: [], maxDepth: Math.max(1, maxDepth) }
}

export function pushSidePanelHistory(
  stack: SidePanelHistoryStack,
  entry: SidePanelHistoryEntry,
): SidePanelHistoryStack {
  const normalized: SidePanelHistoryEntry = {
    ...entry,
    expandedPaths: entry.expandedPaths ? Array.from(new Set(entry.expandedPaths)) : undefined,
    scrollTop: typeof entry.scrollTop === "number" && Number.isFinite(entry.scrollTop) ? Math.max(0, Math.round(entry.scrollTop)) : 0,
  }
  const prev = stack.entries
  const last = prev[prev.length - 1]
  if (last && last.target === normalized.target) {
    return {
      ...stack,
      entries: [...prev.slice(0, -1), normalized],
    }
  }
  const next = [...prev, normalized]
  return {
    ...stack,
    entries: next.length > stack.maxDepth ? next.slice(next.length - stack.maxDepth) : next,
  }
}

export function popSidePanelHistory(
  stack: SidePanelHistoryStack,
): { stack: SidePanelHistoryStack; entry: SidePanelHistoryEntry | null } {
  if (stack.entries.length === 0) {
    return { stack, entry: null }
  }
  const entry = stack.entries[stack.entries.length - 1] ?? null
  return {
    stack: { ...stack, entries: stack.entries.slice(0, -1) },
    entry,
  }
}

export function peekSidePanelHistory(stack: SidePanelHistoryStack): SidePanelHistoryEntry | null {
  return stack.entries.length > 0 ? stack.entries[stack.entries.length - 1] : null
}

export function canGoBackSidePanel(stack: SidePanelHistoryStack): boolean {
  return stack.entries.length > 0
}

export function clearSidePanelHistory(stack: SidePanelHistoryStack): SidePanelHistoryStack {
  return stack.entries.length === 0 ? stack : { ...stack, entries: [] }
}

export interface ShellLayoutInput {
  viewportWidth: number
  sidebarOpen: boolean
  sidebarWidth: number
  collapsedSidebarWidth: number
  rightDockOpen: boolean
  rightDockWidth: number
  minRightDockWidth: number
  maxRightDockWidth?: number
  isMobileViewport: boolean
  wide?: boolean
}

export interface ShellLayoutMetrics {
  sidebarRenderedWidth: number
  centerWidthWithoutDock: number
  inlineCenterWidth: number
  centerNetWidth: number
  isRightDockOverlay: boolean
  isCompactCenter: boolean
  basePanelWidth: number
  widePanelWidth: number
  effectivePanelWidth: number
  canExpandWide: boolean
  isSidePanelModal: boolean
}

export function computeShellLayoutMetrics(input: ShellLayoutInput): ShellLayoutMetrics {
  const rawViewport = Number.isFinite(input.viewportWidth) ? input.viewportWidth : 1280
  const rawSidebar = Number.isFinite(input.sidebarWidth) ? input.sidebarWidth : 252
  const rawCollapsed = Number.isFinite(input.collapsedSidebarWidth) ? input.collapsedSidebarWidth : 56
  const rawDock = Number.isFinite(input.rightDockWidth) ? input.rightDockWidth : 420
  const rawMinDock = Number.isFinite(input.minRightDockWidth) ? input.minRightDockWidth : 300
  const viewportW = Math.max(320, Math.round(rawViewport))
  const sidebarRenderedWidth = input.isMobileViewport
    ? 0
    : input.sidebarOpen
      ? Math.max(0, rawSidebar)
      : Math.max(0, rawCollapsed)
  const centerWidthWithoutDock = Math.max(0, viewportW - sidebarRenderedWidth)
  const minW = Math.min(Math.max(240, rawMinDock), viewportW)
  const overlayMaxW = Math.max(minW, Math.min(1120, viewportW - 48))
  const inlineMaxW = Math.max(minW, Math.min(1120, centerWidthWithoutDock - MIN_CENTER_INLINE_WIDTH))
  const baseCap =
    input.maxRightDockWidth && Number.isFinite(input.maxRightDockWidth)
      ? Math.min(input.maxRightDockWidth, overlayMaxW)
      : overlayMaxW
  const clampedWidth = Math.max(minW, Math.min(rawDock, baseCap))

  const inlineCenterWidth = centerWidthWithoutDock - clampedWidth
  const isRightDockOverlay = input.isMobileViewport || inlineCenterWidth < MIN_CENTER_INLINE_WIDTH
  const centerNetWidth = input.rightDockOpen && !isRightDockOverlay ? inlineCenterWidth : centerWidthWithoutDock
  const isCompactCenter = centerNetWidth < COMPACT_CENTER_WIDTH

  const basePanelWidth = input.isMobileViewport
    ? viewportW
    : isRightDockOverlay
      ? Math.min(Math.max(clampedWidth, minW), overlayMaxW)
      : Math.min(Math.max(clampedWidth, minW), inlineMaxW)

  const wideRatio = isRightDockOverlay ? 0.68 : 0.56
  const wideTargetCap = Math.min(1120, viewportW - 64)
  const rawWideWidth = Math.min(
    input.maxRightDockWidth && !isRightDockOverlay ? Math.max(input.maxRightDockWidth, wideTargetCap) : wideTargetCap,
    Math.max(basePanelWidth, Math.round(viewportW * wideRatio)),
  )
  const widePanelWidth = input.isMobileViewport ? viewportW : Math.max(basePanelWidth, rawWideWidth)
  const canExpandWide = !input.isMobileViewport && widePanelWidth - basePanelWidth >= MIN_WIDE_EXPAND_DELTA
  const activeWide = Boolean(input.wide && canExpandWide)
  const effectivePanelWidth = activeWide ? widePanelWidth : basePanelWidth
  const isSidePanelModal = input.isMobileViewport || isRightDockOverlay || activeWide

  return {
    sidebarRenderedWidth,
    centerWidthWithoutDock,
    inlineCenterWidth,
    centerNetWidth,
    isRightDockOverlay,
    isCompactCenter,
    basePanelWidth,
    widePanelWidth,
    effectivePanelWidth,
    canExpandWide,
    isSidePanelModal,
  }
}

const FOCUSABLE_SELECTOR = [
  "a[href]",
  "button:not([disabled])",
  "input:not([disabled])",
  "select:not([disabled])",
  "textarea:not([disabled])",
  "[tabindex]:not([tabindex='-1'])",
].join(",")

export interface FocusableElementLike {
  focus?: () => void
  hasAttribute?: (name: string) => boolean
  getAttribute?: (name: string) => string | null
  closest?: (selector: string) => unknown
  disabled?: boolean
  offsetParent?: unknown
  getClientRects?: () => { length: number }
}

export interface FocusContainerLike {
  querySelectorAll(selector: string): ArrayLike<FocusableElementLike>
  contains?(node: any): boolean
  focus?(): void
  getClientRects?(): { length: number }
}

export function getFocusableElements(container: FocusContainerLike | null | undefined): FocusableElementLike[] {
  if (!container) return []
  const raw = Array.from(container.querySelectorAll(FOCUSABLE_SELECTOR))
  let checkLayoutRects = false
  if (typeof container.getClientRects === "function") {
    try {
      checkLayoutRects = container.getClientRects().length > 0
    } catch {
      checkLayoutRects = false
    }
  }
  return raw.filter((el) => {
    if (!el || el.disabled) return false
    if (el.hasAttribute?.("disabled") || el.hasAttribute?.("hidden")) return false
    if (el.getAttribute?.("aria-hidden") === "true") return false
    if (el.getAttribute?.("tabindex") === "-1") return false
    if (typeof el.closest === "function") {
      try {
        if (el.closest("[hidden],[aria-hidden='true']")) return false
      } catch {
        // Ignore in minimal test doubles
      }
    }
    if (checkLayoutRects && typeof el.getClientRects === "function") {
      try {
        if (el.getClientRects().length === 0) return false
      } catch {
        // Ignore in minimal/non-layout test environments
      }
    }
    return true
  })
}

export function trapFocusKeyDown(
  e: { key: string; shiftKey?: boolean; preventDefault: () => void },
  container: FocusContainerLike | null | undefined,
  activeElement: unknown,
): boolean {
  if (e.key !== "Tab" || !container) return false
  const items = getFocusableElements(container)
  if (items.length === 0) {
    e.preventDefault()
    container.focus?.()
    return true
  }
  const first = items[0]
  const last = items[items.length - 1]
  const inside = container.contains ? container.contains(activeElement) : items.includes(activeElement as FocusableElementLike)
  if (!inside) {
    e.preventDefault()
    ;(e.shiftKey ? last : first).focus?.()
    return true
  }
  if (e.shiftKey) {
    if (activeElement === first || activeElement === container) {
      e.preventDefault()
      last.focus?.()
      return true
    }
    return false
  }
  if (activeElement === last) {
    e.preventDefault()
    first.focus?.()
    return true
  }
  return false
}

export const SIDE_PANEL_FALLBACK_TRIGGER_SELECTORS = [
  '[data-testid="header-side-panel-btn"]',
  '[data-testid="header-overview-btn"]',
] as const

export interface CapturedSidePanelTrigger {
  element: FocusableElementLike | null
  fallbackSelector: string | null
}

export interface TriggerDocumentLike {
  activeElement?: unknown
  body?: { contains?: (node: unknown) => boolean } | null
  documentElement?: unknown
  querySelector?: (selector: string) => FocusableElementLike | null
}

export function captureSidePanelTriggerElement(doc?: TriggerDocumentLike | null): CapturedSidePanelTrigger {
  const d = doc ?? (typeof document !== "undefined" ? (document as unknown as TriggerDocumentLike) : null)
  if (!d) return { element: null, fallbackSelector: null }
  const active = d.activeElement as (FocusableElementLike & { closest?: (sel: string) => unknown }) | null
  if (!active || active === d.body || active === d.documentElement) {
    return { element: null, fallbackSelector: null }
  }
  try {
    if (active.closest?.('[data-testid="side-panel-host"]')) {
      return { element: null, fallbackSelector: null }
    }
    const insideOverview = Boolean(
      active.closest?.("[data-radix-popper-content-wrapper]") ||
        active.closest?.('[data-testid="session-overview-card"]'),
    )
    const fallbackSelector = insideOverview ? '[data-testid="header-overview-btn"]' : null
    return { element: active, fallbackSelector }
  } catch {
    return { element: active, fallbackSelector: null }
  }
}

export function restoreSidePanelTriggerElement(
  captured: CapturedSidePanelTrigger | null | undefined,
  doc?: TriggerDocumentLike | null,
): FocusableElementLike | null {
  const d = doc ?? (typeof document !== "undefined" ? (document as unknown as TriggerDocumentLike) : null)
  const el = captured?.element ?? null
  if (el && typeof el.focus === "function") {
    const connected = !d?.body?.contains || d.body.contains(el)
    if (connected && !el.disabled && !el.hasAttribute?.("disabled")) {
      el.focus()
      return el
    }
  }
  if (!d?.querySelector) return null
  const selectors = captured?.fallbackSelector
    ? [captured.fallbackSelector, ...SIDE_PANEL_FALLBACK_TRIGGER_SELECTORS]
    : [...SIDE_PANEL_FALLBACK_TRIGGER_SELECTORS]
  for (const sel of selectors) {
    const fallback = d.querySelector(sel)
    if (fallback && typeof fallback.focus === "function" && !fallback.disabled && !fallback.hasAttribute?.("disabled")) {
      fallback.focus()
      return fallback
    }
  }
  return null
}

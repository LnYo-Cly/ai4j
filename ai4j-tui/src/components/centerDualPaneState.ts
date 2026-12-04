/**
 * Pure deterministic keyboard state machine and sliding viewport windowing for
 * OpenTUI `HarnessCenterDualPane`.
 */

export type CenterPaneSection = "tasks" | "agenda" | "works" | "fleet"
export type CenterPromptMode = null | "steer" | "escalation" | "login_token"

export interface CenterDualPaneState {
  fullscreen: boolean
  section: CenterPaneSection
  selectedIndex: number
  pageIndex: number
  cursorStack: Array<string | null>
  nextCursor: string | null
  hasMore: boolean
  promptMode: CenterPromptMode
  promptBuffer: string
}

export interface CenterDualPaneKeyEffect {
  state: CenterDualPaneState
  action?:
    | "close"
    | "refresh"
    | "next_page"
    | "prev_page"
    | "approve"
    | "reject"
    | "login"
    | "submit_steer"
    | "submit_escalation"
    | "submit_login_token"
}

export interface VisibleWindow<T> {
  start: number
  end: number
  total: number
  items: T[]
}

export function createCenterDualPaneState(): CenterDualPaneState {
  return {
    fullscreen: true,
    section: "tasks",
    selectedIndex: 0,
    pageIndex: 0,
    cursorStack: [null],
    nextCursor: null,
    hasMore: false,
    promptMode: null,
    promptBuffer: "",
  }
}

/**
 * Computes a sliding viewport window centered around `selectedIndex` so every item
 * on a 50-item cursor page remains visible and reachable via `j`/`k` navigation.
 */
export function computeVisibleWindow<T>(
  items: readonly T[],
  selectedIndex: number,
  viewportSize = 18,
): VisibleWindow<T> {
  const total = items.length
  if (total === 0) {
    return { start: 0, end: 0, total: 0, items: [] }
  }
  const size = Math.max(1, viewportSize)
  const clampedIdx = Math.max(0, Math.min(total - 1, selectedIndex))
  if (total <= size) {
    return { start: 0, end: total, total, items: items.slice() }
  }
  const half = Math.floor(size / 2)
  const maxStart = total - size
  const start = Math.max(0, Math.min(maxStart, clampedIdx - half))
  const end = Math.min(total, start + size)
  return {
    start,
    end,
    total,
    items: items.slice(start, end),
  }
}

const SECTION_ORDER: CenterPaneSection[] = ["tasks", "agenda", "works", "fleet"]

/**
 * Pure deterministic keyboard state machine for the OpenTUI Center Dual-Pane console:
 * - `f`: toggle fullscreen dual-pane vs split overlay
 * - `1`-`4` / `tab`: switch section (`tasks` / `agenda` / `works` / `fleet`)
 * - `j`/`k` / `up`/`down`: navigate list (with sliding viewport window)
 * - `n`/`p`: server-side cursor pagination next/previous page
 * - `y`: single-key approve (submission or pending fleet node)
 * - `x`: single-key reject / request changes
 * - `s`: trigger inline `steer` prompt for selected task/execution
 * - `a`: trigger inline `escalation` answer prompt
 * - `l`: trigger `/api/auth/methods`-driven login (Local / Device Code / OIDC / Token or user:pass)
 */
export function reduceCenterDualPaneKey(
  state: CenterDualPaneState,
  key: { name?: string; sequence?: string; ctrl?: boolean },
  listLength: number,
): CenterDualPaneKeyEffect {
  const name = (key.name || "").toLowerCase()

  if (state.promptMode !== null) {
    if (name === "escape") {
      return { state: { ...state, promptMode: null, promptBuffer: "" } }
    }
    if (name === "return" || name === "enter") {
      const action =
        state.promptMode === "steer"
          ? "submit_steer"
          : state.promptMode === "escalation"
            ? "submit_escalation"
            : "submit_login_token"
      return { state, action }
    }
    if (name === "backspace") {
      return { state: { ...state, promptBuffer: state.promptBuffer.slice(0, -1) } }
    }
    if (key.sequence && key.sequence.length === 1 && !key.ctrl && key.sequence >= " ") {
      return { state: { ...state, promptBuffer: state.promptBuffer + key.sequence } }
    }
    return { state }
  }

  if (name === "escape") return { state, action: "close" }
  if (name === "f") return { state: { ...state, fullscreen: !state.fullscreen } }
  if (name === "r") return { state, action: "refresh" }
  if (name === "l") return { state, action: "login" }
  if (name === "1") return { state: { ...state, section: "tasks", selectedIndex: 0 } }
  if (name === "2") return { state: { ...state, section: "agenda", selectedIndex: 0 } }
  if (name === "3") return { state: { ...state, section: "works", selectedIndex: 0 } }
  if (name === "4") return { state: { ...state, section: "fleet", selectedIndex: 0 } }
  if (name === "tab") {
    const nextIdx = (SECTION_ORDER.indexOf(state.section) + 1) % SECTION_ORDER.length
    return { state: { ...state, section: SECTION_ORDER[nextIdx], selectedIndex: 0 } }
  }
  if (name === "up" || name === "k") {
    return { state: { ...state, selectedIndex: Math.max(0, state.selectedIndex - 1) } }
  }
  if (name === "down" || name === "j") {
    return {
      state: {
        ...state,
        selectedIndex: Math.min(Math.max(0, listLength - 1), state.selectedIndex + 1),
      },
    }
  }
  if (name === "n" && state.hasMore && state.nextCursor) {
    return {
      state: {
        ...state,
        pageIndex: state.pageIndex + 1,
        cursorStack: [...state.cursorStack, state.nextCursor],
        selectedIndex: 0,
      },
      action: "next_page",
    }
  }
  if (name === "p" && state.pageIndex > 0) {
    return {
      state: {
        ...state,
        pageIndex: state.pageIndex - 1,
        cursorStack: state.cursorStack.slice(0, -1),
        selectedIndex: 0,
      },
      action: "prev_page",
    }
  }
  if (name === "y") return { state, action: "approve" }
  if (name === "x") return { state, action: "reject" }
  if (name === "s") return { state: { ...state, promptMode: "steer", promptBuffer: "" } }
  if (name === "a") return { state: { ...state, promptMode: "escalation", promptBuffer: "" } }
  return { state }
}

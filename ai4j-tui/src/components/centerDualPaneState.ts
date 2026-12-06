/**
 * Pure deterministic keyboard state machine and sliding viewport windowing for
 * OpenTUI `HarnessCenterDualPane` (Ledger / Fleet / Dispatch / Peers).
 */

export type CenterPaneSection = "tasks" | "agenda" | "works" | "fleet" | "dispatch" | "peers"
export type CenterViewMode = "ledger" | "fleet" | "dispatch" | "peers"
export type CenterPromptMode = null | "steer" | "escalation" | "login_token" | "peer_reply"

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
    | "dispatch_review"
    | "recover_dispatch"
    | "recover_stale"
    | "ack_peer"
    | "submit_steer"
    | "submit_escalation"
    | "submit_login_token"
    | "submit_peer_reply"
}

export interface VisibleWindow<T> {
  start: number
  end: number
  total: number
  items: T[]
}

export function getCenterViewMode(section: CenterPaneSection): CenterViewMode {
  if (section === "fleet" || section === "dispatch" || section === "peers") return section
  return "ledger"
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

const SECTION_ORDER: CenterPaneSection[] = ["tasks", "agenda", "works", "fleet", "dispatch", "peers"]

/**
 * Pure deterministic keyboard state machine for the OpenTUI Center Dual-Pane console:
 * - `f`: toggle fullscreen dual-pane vs split overlay
 * - `1`-`6` / `tab`: switch section (`tasks` / `agenda` / `works` / `fleet` / `dispatch` / `peers`)
 * - `d` / `i`: direct jump to `dispatch` / `peers` views
 * - `j`/`k` / `up`/`down`: navigate list (with sliding viewport window)
 * - `n`/`p`: server-side cursor pagination next/previous page
 * - `y`: single-key approve (submission or pending fleet node)
 * - `x`: single-key reject / request changes
 * - `s`: trigger inline `steer` prompt for selected task/execution
 * - `a`: trigger inline `escalation` answer prompt
 * - `l`: trigger `/api/auth/methods`-driven login
 * - `v`: trigger automatic independent `dispatch-review` on selected `IN_REVIEW` task
 * - `R` (Shift+R) / `u`: trigger atomic `recover-dispatch` / stale dispatch recovery
 * - `r`: refresh current view
 * - `c` / `K` (Shift+K) in `peers`: acknowledge selected peer message
 * - `m` / `Enter` in `peers`: open inline peer reply prompt
 */
export function reduceCenterDualPaneKey(
  state: CenterDualPaneState,
  key: { name?: string; sequence?: string; ctrl?: boolean; shift?: boolean },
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
            : state.promptMode === "peer_reply"
              ? "submit_peer_reply"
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
  if ((key.shift && name === "r") || key.sequence === "R") {
    return { state, action: "recover_dispatch" }
  }
  if (name === "r") return { state, action: "refresh" }
  if (name === "u") return { state, action: "recover_stale" }
  if (name === "l") return { state, action: "login" }
  if (name === "1") return { state: { ...state, section: "tasks", selectedIndex: 0 } }
  if (name === "2") return { state: { ...state, section: "agenda", selectedIndex: 0 } }
  if (name === "3") return { state: { ...state, section: "works", selectedIndex: 0 } }
  if (name === "4") return { state: { ...state, section: "fleet", selectedIndex: 0 } }
  if (name === "5" || name === "d") return { state: { ...state, section: "dispatch", selectedIndex: 0 } }
  if (name === "6" || name === "i") return { state: { ...state, section: "peers", selectedIndex: 0 } }
  if (name === "tab") {
    const nextIdx = (SECTION_ORDER.indexOf(state.section) + 1) % SECTION_ORDER.length
    return { state: { ...state, section: SECTION_ORDER[nextIdx], selectedIndex: 0 } }
  }
  if (state.section === "peers" && ((key.shift && name === "k") || key.sequence === "K" || name === "c")) {
    return { state, action: "ack_peer" }
  }
  if (state.section === "peers" && (name === "m" || name === "return" || name === "enter")) {
    return { state: { ...state, promptMode: "peer_reply", promptBuffer: "" } }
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
  if (name === "v") return { state, action: "dispatch_review" }
  if (name === "y") return { state, action: "approve" }
  if (name === "x") return { state, action: "reject" }
  if (name === "s") return { state: { ...state, promptMode: "steer", promptBuffer: "" } }
  if (name === "a") return { state: { ...state, promptMode: "escalation", promptBuffer: "" } }
  return { state }
}

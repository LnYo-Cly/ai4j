import type { ChatTurn } from "@/types"

export interface PromptHistoryState {
  entries: string[]
  index: number
  liveDraft: string
}

export interface PromptHistoryKeyContext {
  key: "ArrowUp" | "ArrowDown"
  /** True when the composer holds any typed text, inline tokens, or pasted text chips. */
  hasNonEmptyContent: boolean
  onFirstLine: boolean
  onLastLine: boolean
}

export interface PromptHistoryNavigationResult {
  handled: boolean
  nextText?: string
  caretPos?: "start" | "end"
}

export function createPromptHistoryState(initialEntries: string[] = []): PromptHistoryState {
  return {
    entries: [...initialEntries],
    index: -1,
    liveDraft: "",
  }
}

export function resetPromptHistory(
  state: PromptHistoryState,
  entries: string[] = [],
): void {
  state.entries = entries.slice(-100)
  state.index = -1
  state.liveDraft = ""
}

export function recordPromptHistory(state: PromptHistoryState, rawUserText: string): void {
  const trimmed = rawUserText.trim()
  if (!trimmed) return
  if (state.entries[state.entries.length - 1] !== trimmed) {
    state.entries.push(trimmed)
    if (state.entries.length > 100) {
      state.entries.shift()
    }
  }
  state.index = -1
  state.liveDraft = ""
}

export function extractSessionPromptHistory(
  turns: ChatTurn[],
  stripContexts?: (raw: string) => string,
): string[] {
  const out: string[] = []
  for (const turn of turns) {
    if (turn.role !== "user") continue
    const raw = stripContexts ? stripContexts(turn.text) : turn.text
    const cleaned = raw.trim()
    if (!cleaned) continue
    if (out[out.length - 1] !== cleaned) {
      out.push(cleaned)
    }
  }
  return out.slice(-100)
}

/**
 * ArrowUp / ArrowDown prompt-history navigation state machine.
 *
 * Rules:
 * - Never intercepts ArrowUp when history is empty (e.g. brand-new conversations).
 * - Never hijacks ArrowUp when the user has typed/pasted non-empty content and is NOT
 *   already browsing history (`index === -1`), so multiline cursor movement always works.
 * - While browsing history (`index !== -1`), ArrowUp only cycles on the visual first line
 *   and ArrowDown only cycles/exits on the visual last line.
 */
export function navigatePromptHistory(
  state: PromptHistoryState,
  ctx: PromptHistoryKeyContext,
): PromptHistoryNavigationResult {
  if (ctx.key === "ArrowUp") {
    if (state.entries.length === 0) {
      return { handled: false }
    }
    if (state.index === -1) {
      if (ctx.hasNonEmptyContent) {
        return { handled: false }
      }
      state.liveDraft = ""
      state.index = state.entries.length - 1
      return {
        handled: true,
        nextText: state.entries[state.index] ?? "",
        caretPos: "start",
      }
    }
    if (!ctx.onFirstLine) {
      return { handled: false }
    }
    if (state.index > 0) {
      state.index -= 1
      return {
        handled: true,
        nextText: state.entries[state.index] ?? "",
        caretPos: "start",
      }
    }
    return { handled: true }
  }

  if (ctx.key === "ArrowDown") {
    if (state.index === -1 || !ctx.onLastLine) {
      return { handled: false }
    }
    if (state.index < state.entries.length - 1) {
      state.index += 1
      return {
        handled: true,
        nextText: state.entries[state.index] ?? "",
        caretPos: "end",
      }
    }
    state.index = -1
    const draft = state.liveDraft
    state.liveDraft = ""
    return {
      handled: true,
      nextText: draft,
      caretPos: "end",
    }
  }

  return { handled: false }
}

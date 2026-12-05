import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import {
  createImeCompositionGuard,
  isEnterKeyboardEvent,
  isImeComposingEvent,
  WEBKIT_POST_COMPOSITION_GUARD_MS,
} from "../src/lib/imeGuard"

describe("IME Composition & WebKit Post-Composition Guard", () => {
  test("blocks active composition events via isComposing, nativeEvent.isComposing, keyCode 229, and Process key", () => {
    expect(isImeComposingEvent({ key: "Enter", isComposing: true })).toBe(true)
    expect(isImeComposingEvent({ key: "Enter", nativeEvent: { isComposing: true } })).toBe(true)
    expect(isImeComposingEvent({ key: "Enter", keyCode: 229 })).toBe(true)
    expect(isImeComposingEvent({ key: "Enter", nativeEvent: { keyCode: 229 } })).toBe(true)
    expect(isImeComposingEvent({ key: "Enter", which: 229 })).toBe(true)
    expect(isImeComposingEvent({ key: "Process", keyCode: 0 })).toBe(true)
    expect(isImeComposingEvent({ key: "Enter", isComposing: false }, { isComposing: true })).toBe(true)

    // Plain Enter with no composition is allowed immediately
    expect(isImeComposingEvent({ key: "Enter", keyCode: 13, isComposing: false })).toBe(false)
    expect(isEnterKeyboardEvent({ key: "Enter" })).toBe(true)
    expect(isEnterKeyboardEvent({ keyCode: 13 })).toBe(true)
    expect(isEnterKeyboardEvent({ key: "Escape", keyCode: 27 })).toBe(false)
  })

  test("negative control: blocks WebKit rogue Enter within 80ms after compositionend and allows fast real Enter after 100ms", () => {
    let clock = 1000
    const guard = createImeCompositionGuard({ now: () => clock })
    expect(WEBKIT_POST_COMPOSITION_GUARD_MS).toBe(80)

    // Enter before any composition passes immediately
    expect(guard.shouldIgnoreKeyDown({ key: "Enter", keyCode: 13, isComposing: false })).toBe(false)

    // User enters CJK composition
    guard.onCompositionStart()
    expect(guard.isComposing).toBe(true)
    expect(guard.shouldIgnoreKeyDown({ key: "Enter", keyCode: 13, isComposing: false })).toBe(true)
    expect(guard.shouldIgnoreKeyDown({ key: "ArrowDown", keyCode: 40, isComposing: false })).toBe(true)

    // WebKit fires compositionend first, then a rogue keydown(Enter, isComposing=false, keyCode=13) within ~0-50ms
    clock = 2000
    guard.onCompositionEnd()
    expect(guard.isComposing).toBe(false)
    expect(guard.isWithinPostCompositionGuard(2030)).toBe(true)

    clock = 2030
    expect(guard.shouldIgnoreKeyDown({ key: "Enter", keyCode: 13, isComposing: false })).toBe(true)

    clock = 2070
    expect(guard.shouldIgnoreKeyDown({ key: "Enter", keyCode: 13, isComposing: false })).toBe(true)

    // 100ms after compositionend (fast real user Enter after Space commit), normal Enter submission is allowed
    clock = 2100
    expect(guard.isWithinPostCompositionGuard()).toBe(false)
    expect(guard.shouldIgnoreKeyDown({ key: "Enter", keyCode: 13, isComposing: false })).toBe(false)
  })

  test("non-Enter printable key after compositionend clears stale cooldown so follow-up Enter submits cleanly", () => {
    let clock = 5000
    const guard = createImeCompositionGuard({ now: () => clock })
    guard.onCompositionStart()
    guard.onCompositionEnd()

    clock = 5040
    // Printable punctuation passes and clears cooldown
    expect(guard.shouldIgnoreKeyDown({ key: "!", isComposing: false })).toBe(false)

    clock = 5080
    expect(guard.shouldIgnoreKeyDown({ key: "Enter", keyCode: 13, isComposing: false })).toBe(false)
  })

  test("all 6 primary and secondary inputs wire shared useImeGuard and src/lib/imeGuard obeys layering", () => {
    const imeLibSrc = readFileSync(join(import.meta.dir, "../src/lib/imeGuard.ts"), "utf8")
    expect(imeLibSrc.split(/\r?\n/).length).toBeLessThanOrEqual(200)
    expect(imeLibSrc).not.toContain("@/components")
    expect(imeLibSrc).not.toContain("@/App")

    const guardedInputs = [
      "../src/components/ai/InlineTokenComposer.tsx",
      "../src/components/workbench/ComposerInteractionCards.tsx",
      "../src/components/LeftSidebar.tsx",
      "../src/components/workbench/FloatingTaskGoalTray.tsx",
      "../src/components/CommandPaletteModal.tsx",
      "../src/components/ai/SideQuestionPanel.tsx",
    ]

    for (const relPath of guardedInputs) {
      const src = readFileSync(join(import.meta.dir, relPath), "utf8")
      expect(src).toContain("useImeGuard")
      expect(src).toContain("shouldIgnoreKeyDown")
    }
  })
})

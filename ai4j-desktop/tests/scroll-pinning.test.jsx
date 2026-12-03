import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import {
  createSmartScrollPinningController,
  DEFAULT_DETACH_BOTTOM_PX,
  DEFAULT_REATTACH_BOTTOM_PX,
  DEFAULT_USER_SCROLL_COOLDOWN_MS,
} from "../src/hooks/useSmartScrollPinning"

describe("useSmartScrollPinning Controller & Streaming Scroll Guard", () => {
  test("stays pinned during streaming writes and isolates programmatic scroll events", () => {
    let clock = 1000
    const pendingFrames = []
    const el = { scrollTop: 600, scrollHeight: 1000, clientHeight: 400 }
    const pinnedEvents = []

    const ctrl = createSmartScrollPinningController({
      getElement: () => el,
      now: () => clock,
      scheduleFrame: (cb) => pendingFrames.push(cb),
      onPinnedChange: (next) => pinnedEvents.push(next),
    })

    expect(DEFAULT_USER_SCROLL_COOLDOWN_MS).toBe(150)
    expect(DEFAULT_REATTACH_BOTTOM_PX).toBe(24)
    expect(DEFAULT_DETACH_BOTTOM_PX).toBe(80)
    expect(ctrl.isPinned()).toBe(true)

    // Streaming chunk appends content
    el.scrollHeight = 1240
    expect(ctrl.snapToBottomIfPinned()).toBe(true)
    expect(el.scrollTop).toBe(1240)

    // Programmatic scroll event fires before rAF clears flag -> must NOT detach or lock
    ctrl.handleScroll()
    expect(ctrl.isPinned()).toBe(true)
    expect(ctrl.isUserScrollLocked()).toBe(false)
    expect(pinnedEvents).toEqual([])

    while (pendingFrames.length) pendingFrames.shift()()
  })

  test("negative control: user upward scroll arms 150ms cooldown lock and blocks streaming hijack until user returns to bottom", () => {
    let clock = 2000
    const pendingFrames = []
    const el = { scrollTop: 600, scrollHeight: 1000, clientHeight: 400 }
    const pinnedEvents = []

    const ctrl = createSmartScrollPinningController({
      getElement: () => el,
      now: () => clock,
      scheduleFrame: (cb) => pendingFrames.push(cb),
      onPinnedChange: (next) => pinnedEvents.push(next),
    })

    // Sync initial prevScrollTop at bottom
    ctrl.handleScroll()
    expect(ctrl.isPinned()).toBe(true)

    // User scrolls upward via mouse wheel at t=2000
    ctrl.handleWheel(-60)
    el.scrollTop = 420
    ctrl.handleScroll()

    expect(ctrl.isPinned()).toBe(false)
    expect(ctrl.isUserScrollLocked(2080)).toBe(true)
    expect(pinnedEvents).toEqual([false])

    // Streaming chunks arrive during the 150ms cooldown lock (t=2050, t=2120) -> MUST NOT pull scrollTop down
    clock = 2050
    el.scrollHeight = 1350
    expect(ctrl.snapToBottomIfPinned()).toBe(false)
    expect(el.scrollTop).toBe(420)

    clock = 2120
    el.scrollHeight = 1600
    expect(ctrl.snapToBottomIfPinned()).toBe(false)
    expect(el.scrollTop).toBe(420)

    // Even after 150ms lock expires (t=2300), staying scrolled up keeps pinning disengaged
    clock = 2300
    expect(ctrl.isUserScrollLocked()).toBe(false)
    el.scrollHeight = 1850
    expect(ctrl.snapToBottomIfPinned()).toBe(false)
    expect(el.scrollTop).toBe(420)

    // User scrolls back down within 24px bottom tolerance (dist = 1850 - 1435 - 400 = 15 <= 24)
    clock = 2400
    el.scrollTop = 1435
    ctrl.handleScroll()
    expect(ctrl.isPinned()).toBe(true)
    expect(pinnedEvents).toEqual([false, true])

    // Subsequent streaming chunk automatically resumes pinning to bottom
    clock = 2450
    el.scrollHeight = 2050
    expect(ctrl.snapToBottomIfPinned()).toBe(true)
    expect(el.scrollTop).toBe(2050)
  })

  test("stale near-bottom scroll event during active 150ms cooldown cannot prematurely re-pin, while explicit pinToBottom overrides lock", () => {
    let clock = 3000
    const el = { scrollTop: 600, scrollHeight: 1000, clientHeight: 400 }

    const ctrl = createSmartScrollPinningController({
      getElement: () => el,
      now: () => clock,
      scheduleFrame: (cb) => cb(),
    })

    // User starts upward wheel at bottom
    ctrl.handleWheel(-20)
    expect(ctrl.isPinned()).toBe(false)
    expect(ctrl.isUserScrollLocked(3050)).toBe(true)

    // Residual scroll event still near bottom 50ms later must NOT immediately re-pin
    clock = 3050
    el.scrollTop = 590
    ctrl.handleScroll()
    expect(ctrl.isPinned()).toBe(false)

    // Explicit pinToBottom (e.g. clicking '回到底部' or sending a new question) clears lock and snaps
    ctrl.pinToBottom()
    expect(ctrl.isPinned()).toBe(true)
    expect(ctrl.isUserScrollLocked()).toBe(false)
    expect(el.scrollTop).toBe(1000)
  })

  test("SideQuestionPanel and ChatMessageStream wire useSmartScrollPinning without unconditional scrollTop hijack", () => {
    const hookSrc = readFileSync(join(import.meta.dir, "../src/hooks/useSmartScrollPinning.ts"), "utf8")
    expect(hookSrc.split(/\r?\n/).length).toBeLessThanOrEqual(200)

    const sideSrc = readFileSync(join(import.meta.dir, "../src/components/ai/SideQuestionPanel.tsx"), "utf8")
    expect(sideSrc).toContain("useSmartScrollPinning")
    expect(sideSrc).not.toContain("el.scrollTop = el.scrollHeight")

    const streamSrc = readFileSync(
      join(import.meta.dir, "../src/components/workbench/ChatMessageStream.tsx"),
      "utf8",
    )
    expect(streamSrc).toContain("useSmartScrollPinning")
    expect(streamSrc).toContain("lastTurn?.timeline?.length")
    expect(streamSrc).not.toContain("el.scrollTop = el.scrollHeight")
  })
})

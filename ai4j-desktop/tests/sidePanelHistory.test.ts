import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { SidePanelHost, type SidePanelHostProps } from "../src/components/workbench/SidePanelHost"
import i18n from "../src/i18n"
import {
  canGoBackSidePanel,
  clearSidePanelHistory,
  COMPACT_CENTER_WIDTH,
  computeShellLayoutMetrics,
  createSidePanelHistory,
  getFocusableElements,
  MIN_CENTER_INLINE_WIDTH,
  peekSidePanelHistory,
  popSidePanelHistory,
  pushSidePanelHistory,
  trapFocusKeyDown,
  type FocusableElementLike,
  type FocusContainerLike,
} from "../src/lib/sidePanelHistory"

const SRC_ROOT = resolve(import.meta.dir, "../src")

function makeStubClient() {
  return {
    resolveRawFileUrl: (fp: string) => `/raw/${fp}`,
    listFileTree: async () => ({ entries: [] }),
    searchFiles: async () => [],
    getJobOutput: async () => ({ output: "ok" }),
  } as never
}

function makeSidePanelProps(overrides: Partial<SidePanelHostProps> = {}): SidePanelHostProps {
  return {
    open: true,
    activeTarget: "changes",
    onSelectTarget: () => {},
    onClose: () => {},
    width: 420,
    maxWidth: 1040,
    onResizeWidth: () => {},
    client: makeStubClient(),
    sessionId: "sess-1",
    connected: true,
    jobs: { jobs: [], runningCount: 0, totalCount: 0 },
    agents: null,
    deliverables: [],
    selectedDeliverable: null,
    onSelectDeliverable: () => {},
    previewFile: null,
    modifiedFiles: [],
    onOpenFile: () => {},
    workspaceName: "ai4j-sdk",
    workspacePath: "/ws/ai4j-sdk",
    onKillJob: () => {},
    onRefreshJobs: () => {},
    ...overrides,
  }
}

describe("D05/D06/D07: sidePanelHistory, modal focus trap & responsive layout metrics", () => {
  test("D05: pure history stack pushes, deduplicates consecutive targets, preserves view state, pops and caps depth", () => {
    let stack = createSidePanelHistory(3)
    expect(canGoBackSidePanel(stack)).toBe(false)
    expect(peekSidePanelHistory(stack)).toBeNull()
    expect(popSidePanelHistory(stack).entry).toBeNull()

    stack = pushSidePanelHistory(stack, {
      target: "files",
      filterQuery: "App",
      expandedPaths: ["src", "src/components", "src"],
      treeRoot: "",
      changedOnly: true,
      scrollTop: 184.4,
      triggerFilePath: "src/App.tsx",
    })
    expect(canGoBackSidePanel(stack)).toBe(true)
    expect(peekSidePanelHistory(stack)).toEqual({
      target: "files",
      filterQuery: "App",
      expandedPaths: ["src", "src/components"],
      treeRoot: "",
      changedOnly: true,
      scrollTop: 184,
      triggerFilePath: "src/App.tsx",
    })

    // Consecutive push on same target updates snapshot instead of duplicating
    stack = pushSidePanelHistory(stack, {
      target: "files",
      filterQuery: "SidePanel",
      expandedPaths: ["src/components/workbench"],
      scrollTop: 240,
      triggerFilePath: "src/components/workbench/SidePanelHost.tsx",
    })
    expect(stack.entries.length).toBe(1)
    expect(peekSidePanelHistory(stack)?.filterQuery).toBe("SidePanel")

    // Multi-level navigation & maxDepth capping
    stack = pushSidePanelHistory(stack, { target: "changes", filterQuery: "diff", scrollTop: 92 })
    stack = pushSidePanelHistory(stack, { target: "deliverables", scrollTop: 10 })
    stack = pushSidePanelHistory(stack, { target: "jobs", scrollTop: 0 })
    expect(stack.entries.map((e) => e.target)).toEqual(["changes", "deliverables", "jobs"])

    const pop1 = popSidePanelHistory(stack)
    expect(pop1.entry?.target).toBe("jobs")
    const pop2 = popSidePanelHistory(pop1.stack)
    expect(pop2.entry?.target).toBe("deliverables")
    const pop3 = popSidePanelHistory(pop2.stack)
    expect(pop3.entry).toMatchObject({ target: "changes", filterQuery: "diff", scrollTop: 92 })
    expect(canGoBackSidePanel(pop3.stack)).toBe(false)

    stack = pushSidePanelHistory(pop3.stack, { target: "files" })
    expect(clearSidePanelHistory(stack).entries).toEqual([])
  })

  test("D06: Tab / Shift+Tab focus trap cycles inside container and recaptures stray focus", () => {
    let focused: string | null = null
    const makeBtn = (id: string, disabled = false): FocusableElementLike => ({
      disabled,
      hasAttribute: (n) => (n === "disabled" ? disabled : false),
      getAttribute: () => null,
      focus: () => { focused = id },
    })
    const first = makeBtn("back-btn")
    const middle = makeBtn("search-input")
    const disabledBtn = makeBtn("disabled-btn", true)
    const last = makeBtn("close-btn")
    const outside = makeBtn("composer-input")

    const container: FocusContainerLike = {
      querySelectorAll: () => [first, middle, disabledBtn, last],
      contains: (n) => n === first || n === middle || n === last,
      focus: () => { focused = "container" },
    }

    expect(getFocusableElements(container).length).toBe(3)

    // Forward Tab from last wraps to first
    let prevented = false
    const wrappedFwd = trapFocusKeyDown({ key: "Tab", shiftKey: false, preventDefault: () => { prevented = true } }, container, last)
    expect(wrappedFwd).toBe(true)
    expect(prevented).toBe(true)
    expect(focused).toBe("back-btn")

    // Shift+Tab from first wraps to last
    prevented = false
    const wrappedBack = trapFocusKeyDown({ key: "Tab", shiftKey: true, preventDefault: () => { prevented = true } }, container, first)
    expect(wrappedBack).toBe(true)
    expect(prevented).toBe(true)
    expect(focused).toBe("close-btn")

    // Middle element forward Tab leaves native browser focus alone
    prevented = false
    expect(trapFocusKeyDown({ key: "Tab", shiftKey: false, preventDefault: () => { prevented = true } }, container, middle)).toBe(false)
    expect(prevented).toBe(false)

    // Focus escaped outside -> recaptured back inside container
    prevented = false
    expect(trapFocusKeyDown({ key: "Tab", shiftKey: false, preventDefault: () => { prevented = true } }, container, outside)).toBe(true)
    expect(prevented).toBe(true)
    expect(focused).toBe("back-btn")
  })

  test("D07: responsive layout switches right panel to overlay whenever center width < 560px and compacts below 640px", () => {
    expect(MIN_CENTER_INLINE_WIDTH).toBe(560)
    expect(COMPACT_CENTER_WIDTH).toBe(640)

    // 1380x880: 1380 - 252 - 420 = 708px >= 560px -> inline side-by-side, non-compact, wide expandable
    const desktop = computeShellLayoutMetrics({
      viewportWidth: 1380, sidebarOpen: true, sidebarWidth: 252, collapsedSidebarWidth: 56,
      rightDockOpen: true, rightDockWidth: 420, minRightDockWidth: 300, maxRightDockWidth: 1040, isMobileViewport: false,
    })
    expect(desktop.isRightDockOverlay).toBe(false)
    expect(desktop.centerNetWidth).toBe(708)
    expect(desktop.isCompactCenter).toBe(false)
    expect(desktop.canExpandWide).toBe(true)
    expect(desktop.isSidePanelModal).toBe(false)

    // 1100x700: 1100 - 252 - 420 = 428px < 560px -> switches to overlay so center keeps full 848px!
    const laptop = computeShellLayoutMetrics({
      viewportWidth: 1100, sidebarOpen: true, sidebarWidth: 252, collapsedSidebarWidth: 56,
      rightDockOpen: true, rightDockWidth: 420, minRightDockWidth: 300, maxRightDockWidth: 1040, isMobileViewport: false,
    })
    expect(laptop.inlineCenterWidth).toBe(428)
    expect(laptop.isRightDockOverlay).toBe(true)
    expect(laptop.centerNetWidth).toBe(848)
    expect(laptop.isSidePanelModal).toBe(true)

    // 1024x660 with 420px dock -> overlay modal, wide expands noticeably (> 420 + 80)
    const narrow = computeShellLayoutMetrics({
      viewportWidth: 1024, sidebarOpen: true, sidebarWidth: 252, collapsedSidebarWidth: 56,
      rightDockOpen: true, rightDockWidth: 420, minRightDockWidth: 300, maxRightDockWidth: 1040, isMobileViewport: false, wide: true,
    })
    expect(narrow.isRightDockOverlay).toBe(true)
    expect(narrow.canExpandWide).toBe(true)
    expect(narrow.effectivePanelWidth).toBeGreaterThan(narrow.basePanelWidth + 80)

    // Narrow viewport where base width already fills available room -> hides wide toggle!
    const noWideRoom = computeShellLayoutMetrics({
      viewportWidth: 780, sidebarOpen: true, sidebarWidth: 252, collapsedSidebarWidth: 56,
      rightDockOpen: true, rightDockWidth: 500, minRightDockWidth: 300, maxRightDockWidth: 732, isMobileViewport: false,
    })
    expect(noWideRoom.canExpandWide).toBe(false)

    // 125% zoom on 1100px => 880px viewport, 880 - 252 = 628px < 640px -> isCompactCenter=true
    const zoomed = computeShellLayoutMetrics({
      viewportWidth: 880, sidebarOpen: true, sidebarWidth: 252, collapsedSidebarWidth: 56,
      rightDockOpen: true, rightDockWidth: 420, minRightDockWidth: 300, maxRightDockWidth: 832, isMobileViewport: false,
    })
    expect(zoomed.isRightDockOverlay).toBe(true)
    expect(zoomed.centerNetWidth).toBe(628)
    expect(zoomed.isCompactCenter).toBe(true)
  })

  test("D06 SSR contract: SidePanelHost renders role=dialog aria-modal=true in overlay/wide mode and hides wide toggle when no room", () => {
    const overlayHtml = renderToStaticMarkup(
      React.createElement(
        I18nextProvider,
        { i18n },
        React.createElement(
          TooltipProvider,
          null,
          React.createElement(SidePanelHost, makeSidePanelProps({ isOverlay: true, width: 420 })),
        ),
      ),
    )
    expect(overlayHtml).toContain('role="dialog"')
    expect(overlayHtml).toContain('aria-modal="true"')
    expect(overlayHtml).toContain('data-side-panel-modal="true"')
    expect(overlayHtml).toContain('data-side-panel-backdrop="true"')

    const inlineHtml = renderToStaticMarkup(
      React.createElement(
        I18nextProvider,
        { i18n },
        React.createElement(
          TooltipProvider,
          null,
          React.createElement(SidePanelHost, makeSidePanelProps({ isOverlay: false, wide: false, width: 420 })),
        ),
      ),
    )
    expect(inlineHtml).not.toContain('role="dialog"')
    expect(inlineHtml).toContain('data-side-panel-modal="false"')

    // Pure-layer rule: src/lib/sidePanelHistory.ts MUST NOT import components or App
    const libSrc = readFileSync(resolve(SRC_ROOT, "lib/sidePanelHistory.ts"), "utf8")
    expect(libSrc).not.toMatch(/from\s+["']@\/components\//)
    expect(libSrc).not.toMatch(/from\s+["']@\/App["']/)
    expect(libSrc.split(/\r?\n/).length).toBeLessThanOrEqual(600)
  })
})

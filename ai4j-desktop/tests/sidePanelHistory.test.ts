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
  captureSidePanelTriggerElement,
  clearSidePanelHistory,
  COMPACT_CENTER_WIDTH,
  computeFourColumnMetrics,
  computeShellLayoutMetrics,
  createSidePanelHistory,
  getFocusableElements,
  MIN_CENTER_INLINE_WIDTH,
  peekSidePanelHistory,
  popSidePanelHistory,
  pushSidePanelHistory,
  restoreSidePanelTriggerElement,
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

  test("F-02 regression: collapsed-sidebar wide-toggle consistency between useShellChrome and SidePanelHost", () => {
    // 1280px with collapsed sidebar (56px) and 650px dock -> inline (1280-56-650=574 >= 560), widePanelWidth=717, delta=67 < 80 -> canExpandWide=false
    const collapsedWideDock = computeShellLayoutMetrics({
      viewportWidth: 1280, sidebarOpen: false, sidebarWidth: 252, collapsedSidebarWidth: 56,
      rightDockOpen: true, rightDockWidth: 650, minRightDockWidth: 300, maxRightDockWidth: 664, isMobileViewport: false,
    })
    expect(collapsedWideDock.isRightDockOverlay).toBe(false)
    expect(collapsedWideDock.canExpandWide).toBe(false)

    // Authoritative canExpandWide={false} hides side-panel-wide-toggle so no dead no-op button renders
    const hiddenWideHtml = renderToStaticMarkup(
      React.createElement(
        I18nextProvider,
        { i18n },
        React.createElement(
          TooltipProvider,
          null,
          React.createElement(SidePanelHost, makeSidePanelProps({
            isOverlay: false, width: 650, maxWidth: 664,
            canExpandWide: collapsedWideDock.canExpandWide,
            wideWidth: collapsedWideDock.widePanelWidth,
          })),
        ),
      ),
    )
    expect(hiddenWideHtml).not.toContain('data-testid="side-panel-wide-toggle"')

    // 1100x700 with collapsed sidebar (56px) and 420px dock -> inline (1100-56-420=624 >= 560), authoritative wideWidth=616 applied in wide mode
    const collapsed1100 = computeShellLayoutMetrics({
      viewportWidth: 1100, sidebarOpen: false, sidebarWidth: 252, collapsedSidebarWidth: 56,
      rightDockOpen: true, rightDockWidth: 420, minRightDockWidth: 300, maxRightDockWidth: 484, isMobileViewport: false, wide: true,
    })
    expect(collapsed1100.isRightDockOverlay).toBe(false)
    expect(collapsed1100.canExpandWide).toBe(true)
    const wideAppliedHtml = renderToStaticMarkup(
      React.createElement(
        I18nextProvider,
        { i18n },
        React.createElement(
          TooltipProvider,
          null,
          React.createElement(SidePanelHost, makeSidePanelProps({
            isOverlay: false, wide: true, width: 420, maxWidth: 484,
            canExpandWide: collapsed1100.canExpandWide,
            wideWidth: collapsed1100.widePanelWidth,
          })),
        ),
      ),
    )
    // Wide (maximized) mode is now a borderless full-width focus workspace: no dark backdrop, no inline width, mini composer present
    expect(wideAppliedHtml).not.toContain('data-side-panel-backdrop="true"')
    expect(wideAppliedHtml).toContain('data-side-panel-focus="true"')
    expect(wideAppliedHtml).toContain("w-full max-w-none")
    expect(wideAppliedHtml).toContain('data-testid="floating-mini-composer"')
    expect(wideAppliedHtml).not.toContain(`width:${collapsed1100.widePanelWidth}px`)
  })

  test("Four-column budget: Overview may coexist with the side panel only when chat keeps >= 480px", () => {
    // 1680 - 252 - 420 - 264 = 744 >= 480 -> coexist
    expect(computeFourColumnMetrics({ viewportWidth: 1680, sidebarWidth: 252, rightDockWidth: 420 })).toEqual({
      canCoexist: true, overviewWidth: 264, chatWidth: 744,
    })
    // 1280 - 252 - 420 - 264 = 344 < 480 -> no coexistence (graceful degradation keeps the old exclusive behavior)
    expect(computeFourColumnMetrics({ viewportWidth: 1280, sidebarWidth: 252, rightDockWidth: 420 }).canCoexist).toBe(false)
    expect(computeFourColumnMetrics({ viewportWidth: 1680, sidebarWidth: 252, rightDockWidth: 420, isMobile: true }).canCoexist).toBe(false)
    expect(computeFourColumnMetrics({ viewportWidth: 1680, sidebarWidth: 252, rightDockWidth: 420, hasSplitPane: true }).canCoexist).toBe(false)
    // Threshold edge: exactly 480px chat
    expect(computeFourColumnMetrics({ viewportWidth: 480 + 252 + 420 + 264, sidebarWidth: 252, rightDockWidth: 420 }).canCoexist).toBe(true)
    expect(computeFourColumnMetrics({ viewportWidth: 480 + 252 + 420 + 264 - 1, sidebarWidth: 252, rightDockWidth: 420 }).canCoexist).toBe(false)
  })

  test("F-03 regression: synchronous pre-inert trigger capture and ephemeral popover fallback restoration", () => {
    const focused: string[] = []
    const body = { contains: (node: unknown) => node === headerBtn || node === overviewBtn }
    const headerBtn = { focus: () => focused.push("header-side-panel-btn"), closest: () => null }
    const overviewBtn = { focus: () => focused.push("header-overview-btn"), closest: () => null }
    const popoverItemBtn = {
      focus: () => focused.push("popover-item"),
      closest: (sel: string) => (sel === "[data-radix-popper-content-wrapper]" ? {} : null),
    }
    const insidePanelBtn = {
      focus: () => focused.push("inside-panel"),
      closest: (sel: string) => (sel === '[data-testid="side-panel-host"]' ? {} : null),
    }
    const querySelector = (sel: string) => {
      if (sel === '[data-testid="header-side-panel-btn"]') return headerBtn
      if (sel === '[data-testid="header-overview-btn"]') return overviewBtn
      return null
    }

    // 1. Capture before inert blurs activeElement to body, then restore after inert clears
    const capturedDirect = captureSidePanelTriggerElement({ activeElement: headerBtn, body, querySelector })
    expect(capturedDirect.element).toBe(headerBtn)
    const restoredDirect = restoreSidePanelTriggerElement(capturedDirect, { activeElement: body, body, querySelector })
    expect(restoredDirect).toBe(headerBtn)
    expect(focused).toEqual(["header-side-panel-btn"])

    // 2. Capture ephemeral popover item (unmounts before close) -> falls back to overview trigger, never body
    const capturedPopover = captureSidePanelTriggerElement({ activeElement: popoverItemBtn, body, querySelector })
    expect(capturedPopover.fallbackSelector).toBe('[data-testid="header-overview-btn"]')
    const restoredPopover = restoreSidePanelTriggerElement(capturedPopover, { activeElement: body, body, querySelector })
    expect(restoredPopover).toBe(overviewBtn)
    expect(focused[focused.length - 1]).toBe("header-overview-btn")

    // 3. Elements inside SidePanelHost are never captured; null capture falls back to mounted header side-panel toggle
    const ignoredInside = captureSidePanelTriggerElement({ activeElement: insidePanelBtn, body, querySelector })
    expect(ignoredInside.element).toBeNull()
    const restoredFallback = restoreSidePanelTriggerElement(ignoredInside, { activeElement: body, body, querySelector })
    expect(restoredFallback).toBe(headerBtn)

    // 4. App.tsx wires useRightDockFocusState -> onRestoreTriggerFocus & authoritative canExpandWide/wideWidth
    const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
    expect(appSrc).toContain("useRightDockFocusState")
    expect(appSrc).toContain("onRestoreTriggerFocus={restoreTriggerFocus}")
    expect(appSrc).toContain("canExpandWide={chrome.canExpandSidePanelWide}")
    expect(appSrc).toContain("wideWidth={chrome.widePanelWidth}")
  })
})

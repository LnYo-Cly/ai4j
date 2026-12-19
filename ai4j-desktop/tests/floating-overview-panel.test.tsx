import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act, useState } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  buildOverviewStageStyle,
  FloatingOverviewHost,
  resolveOverviewInlineMode,
  resolveOverviewLayoutMode,
  useOverviewPanelControls,
} from "../src/components/workbench/FloatingOverviewHost"
import { SessionOverviewCard, type SessionOverviewCardProps } from "../src/components/workbench/SessionOverviewCard"
import { WorkbenchHeader, type WorkbenchHeaderProps } from "../src/components/workbench/WorkbenchHeader"
import i18n from "../src/i18n"
import {
  canInlineOverviewPanel,
  captureSidePanelTriggerElement,
  MIN_CENTER_WITH_OVERVIEW_PX,
  OVERVIEW_INLINE_RESERVE_PX,
} from "../src/lib/sidePanelHistory"
import type { NavPage } from "../src/types"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const SRC_ROOT = resolve(import.meta.dir, "../src")
const cleanups: Array<() => Promise<void> | void> = []

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    await fn?.()
  }
})

function makeOverviewProps(overrides: Partial<SessionOverviewCardProps> = {}): SessionOverviewCardProps {
  return {
    modifiedFiles: [],
    deliverables: [],
    agents: null,
    jobs: { runningCount: 0, totalCount: 0, jobs: [] },
    onOpenTarget: () => {},
    onOpenFile: () => {},
    onOpenControlPlane: () => {},
    ...overrides,
  }
}

async function clickNode(el: FakeNode | null) {
  if (!el) throw new Error("Expected clickable element")
  await act(async () => { el.click() })
}

describe("Floating inline Session Overview panel", () => {
  test("canInlineOverviewPanel & resolveOverviewInlineMode compute exact wide vs overlay thresholds", () => {
    const threshold = MIN_CENTER_WITH_OVERVIEW_PX + OVERVIEW_INLINE_RESERVE_PX
    expect(canInlineOverviewPanel(threshold)).toBe(true)
    expect(canInlineOverviewPanel(threshold - 1)).toBe(false)
    expect(canInlineOverviewPanel(1200, { isMobile: true })).toBe(false)
    expect(canInlineOverviewPanel(1200, { hasRightDock: true })).toBe(false)
    expect(canInlineOverviewPanel(1200, { hasSplitPane: true })).toBe(false)

    expect(resolveOverviewInlineMode({
      isChatStage: true, workbenchTab: "chat", centerNetWidth: 1100, isMobile: false, rightDockOpen: false, hasSplitPane: false,
    })).toBe(true)
    expect(resolveOverviewInlineMode({
      isChatStage: true, workbenchTab: "stats", centerNetWidth: 1100, isMobile: false, rightDockOpen: false, hasSplitPane: false,
    })).toBe(false)

    expect(buildOverviewStageStyle(true)).toEqual({ "--ai4j-overview-inset": `${OVERVIEW_INLINE_RESERVE_PX}px` } as React.CSSProperties)
    expect(buildOverviewStageStyle(false)).toEqual({ "--ai4j-overview-inset": "0px" } as React.CSSProperties)
  })

  test("FloatingOverviewHost stays persistent in inline mode, dismisses on outside click in overlay mode, and plays exit phase", async () => {
    const { doc, container, root } = installTestDom(cleanups)
    let closeCount = 0
    const outside = doc.createElement("div")
    doc.body.appendChild(outside)

    // 1) Inline mode: outside pointerdown does NOT close
    await act(async () => {
      root.render(
        <FloatingOverviewHost open={true} inline={true} onClose={() => { closeCount += 1 }}>
          <div data-testid="inside-card">Overview</div>
        </FloatingOverviewHost>,
      )
    })
    const panelInline = container.querySelector('[data-testid="floating-overview-panel"]')
    expect(panelInline?.getAttribute("data-layout-mode")).toBe("inline")
    expect(panelInline?.getAttribute("data-state")).toBe("open")
    await act(async () => { doc.dispatchEvent({ type: "pointerdown", target: outside }) })
    expect(closeCount).toBe(0)

    // 2) Overlay mode: outside pointerdown closes, inside & header trigger clicks ignored
    await act(async () => {
      root.render(
        <FloatingOverviewHost open={true} inline={false} onClose={() => { closeCount += 1 }}>
          <div data-testid="inside-card">Overview</div>
        </FloatingOverviewHost>,
      )
    })
    const insideCard = container.querySelector('[data-testid="inside-card"]')!
    const headerBtn = doc.createElement("button")
    headerBtn.setAttribute("data-testid", "header-overview-btn")
    ;(headerBtn as unknown as { closest: (sel: string) => unknown }).closest = (sel: string) => (sel === '[data-testid="header-overview-btn"]' ? headerBtn : null)
    await act(async () => { doc.dispatchEvent({ type: "pointerdown", target: insideCard }) })
    await act(async () => { doc.dispatchEvent({ type: "pointerdown", target: headerBtn }) })
    expect(closeCount).toBe(0)
    await act(async () => { doc.dispatchEvent({ type: "pointerdown", target: outside }) })
    expect(closeCount).toBe(1)

    // 3) Closing retains DOM in data-state="closed" and latches prior layout mode during exit fade
    await act(async () => {
      root.render(
        <FloatingOverviewHost open={true} inline={true} onClose={() => {}}>
          {(mode) => <div data-testid="inside-card" data-mode={mode}>Overview</div>}
        </FloatingOverviewHost>,
      )
    })
    await act(async () => {
      root.render(
        <FloatingOverviewHost open={false} inline={false} onClose={() => {}}>
          {(mode) => <div data-testid="inside-card" data-mode={mode}>Overview</div>}
        </FloatingOverviewHost>,
      )
    })
    const exiting = container.querySelector('[data-testid="floating-overview-panel"]')
    expect(exiting).not.toBeNull()
    expect(exiting?.getAttribute("data-state")).toBe("closed")
    expect(exiting?.getAttribute("data-layout-mode")).toBe("inline")
    expect(container.querySelector('[data-testid="inside-card"]')?.getAttribute("data-mode")).toBe("inline")
    expect(exiting?.getAttribute("aria-hidden")).toBe("true")
    await act(async () => { await new Promise((r) => setTimeout(r, 260)) })
    expect(container.querySelector('[data-testid="floating-overview-panel"]')).toBeNull()
  })

  test("SessionOverviewCard uses sleek ~264px single-column layout, shows file parent paths, and toggles See all when > 4 files", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const files = [
        { path: "src/scripts/epro2_to_cbb.py", added: 40, removed: 2 },
        { path: "src/scripts/convert_one.js", added: 15, removed: 0 },
        { path: "src/scripts/batch_convert.py", added: 22, removed: 5 },
        { path: "docs/REPORT.md", added: 18, removed: 1 },
        { path: "src/extra/fifth_file.ts", added: 7, removed: 3 },
      ]
      const inlineHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SessionOverviewCard {...makeOverviewProps({ modifiedFiles: files, surfaceMode: "inline" })} />
        </I18nextProvider>,
      )
      expect(inlineHtml).toContain('data-surface-mode="inline"')
      expect(inlineHtml).toContain("w-[264px]")
      expect(inlineHtml).not.toContain("grid-cols-2")
      expect(inlineHtml).toContain("epro2_to_cbb.py")
      expect(inlineHtml).toContain("src/scripts")
      expect(inlineHtml).not.toContain("fifth_file.ts")
      expect(inlineHtml).toContain('data-testid="overview-files-see-all"')

      const { container, root } = installTestDom(cleanups)
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SessionOverviewCard {...makeOverviewProps({ modifiedFiles: files, surfaceMode: "inline" })} />
          </I18nextProvider>,
        )
      })
      const seeAllBtn = container.querySelector('[data-testid="overview-files-see-all"]')
      expect(seeAllBtn).not.toBeNull()
      await clickNode(seeAllBtn)
      const filesSection = container.querySelector('[data-testid="overview-section-files"]')
      expect(filesSection?.textContent).toContain("fifth_file.ts")
      expect(filesSection?.textContent).toContain("src/extra")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("WorkbenchHeader toggles Overview directly on desktop without Popover, and useOverviewPanelControls allows 4-column coexistence when the budget fits", async () => {
    const headerSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/WorkbenchHeader.tsx"), "utf8")
    expect(headerSrc).toContain('p.isMac ? "⌘⌥O" : "Ctrl+Alt+O"')
    expect(headerSrc).not.toContain("overviewCardSlot ? (")

    const cssSrc = readFileSync(resolve(SRC_ROOT, "styles.css"), "utf8")
    expect(cssSrc).toContain(".ai4j-overview-shift")
    expect(cssSrc).toContain(".ai4j-overview-card-motion")
    expect(cssSrc).toContain("cubic-bezier(0.16, 1, 0.3, 1)")
    expect(cssSrc).toMatch(/\[data-overview-stage="inline"\]\s+\.ai4j-overview-minimap-slot\s*\{[^}]*opacity:\s*0;[^}]*visibility:\s*hidden;[^}]*pointer-events:\s*none;/s)
    expect(cssSrc).toMatch(/\[data-overview-stage="inline"\]\s+\.ai4j-overview-minimap-slot\s+\*\s*\{[^}]*pointer-events:\s*none;/s)
    expect(cssSrc).toMatch(/@media\s*\(prefers-reduced-motion:\s*reduce\)[\s\S]*\[data-overview-stage="inline"\]\s+\.ai4j-overview-minimap-slot\s*\{\s*transition:\s*none;\s*\}/)

    const overviewCardSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/SessionOverviewCard.tsx"), "utf8")
    expect(overviewCardSrc).not.toContain("transition-all")

    const fakeBtn = {
      focus: () => {},
      closest: (sel: string) => (sel === '[data-testid="session-overview-card"]' ? {} : null),
    }
    const captured = captureSidePanelTriggerElement({ activeElement: fakeBtn })
    expect(captured.fallbackSelector).toBe('[data-testid="header-overview-btn"]')

    const { container, root } = installTestDom(cleanups)
    function CoexistenceHarness({ canCoexist }: { canCoexist: boolean }) {
      const [modals, setModals] = useState({ overview: false })
      const [rightDockOpen, setRightDockOpen] = useState(false)
      const [navPage, setNavPage] = useState<NavPage>("workbench")
      const ctrl = useOverviewPanelControls({ overviewOpen: modals.overview, setModals, setNavPage, rightDockOpen, setRightDockOpen, canCoexist })
      const hdrProps: WorkbenchHeaderProps = {
        navPage, workbenchTab: "chat", showWorkbenchTabs: false, isEmptyLanding: false, isMobileViewport: false, isMac: false,
        workspaceName: "ai4j-sdk", hasPairedDeviceToken: false, modeInfo: { label: "Standard", desc: "", icon: null },
        agentsSnapshot: null, jobs: { runningCount: 0, totalCount: 0, jobs: [] }, files: [], deliverables: [],
        activeGoal: null, enabledPluginCount: 0, turnsCount: 2, trajectoryCount: 0, pluginConversationViews: [],
        rightDockOpen, rightDockTab: "changes", overviewPopoverOpen: modals.overview, daemonReconnect: null, connectError: null,
        onOpenMobileDrawer: () => {}, onSelectNavPage: setNavPage, onSelectWorkbenchTab: () => {},
        onOpenRightDockTab: () => setRightDockOpen(true), onToggleRightDock: () => setRightDockOpen((v) => !v),
        onSetOverviewPopoverOpen: ctrl.setOverviewOpen, onReconnectDaemon: () => {}, onExportMarkdown: () => {},
        onOpenCommandPalette: () => {}, onUndo: () => {},
      }
      return (
        <I18nextProvider i18n={i18n}>
          <div data-testid="state-probe" data-overview={String(modals.overview)} data-dock={String(rightDockOpen)}>
            <WorkbenchHeader {...hdrProps} />
          </div>
        </I18nextProvider>
      )
    }

    // Wide desktop (budget fits): Overview and side panel stay open together
    await act(async () => { root.render(<CoexistenceHarness canCoexist={true} />) })
    const probe = () => container.querySelector('[data-testid="state-probe"]')!
    expect(probe().getAttribute("data-overview")).toBe("false")
    expect(probe().getAttribute("data-dock")).toBe("false")

    await clickNode(container.querySelector('[data-testid="header-overview-btn"]'))
    expect(probe().getAttribute("data-overview")).toBe("true")
    expect(container.querySelector('[data-testid="header-overview-btn"]')?.getAttribute("aria-pressed")).toBe("true")

    await clickNode(container.querySelector('[data-testid="header-side-panel-btn"]'))
    expect(probe().getAttribute("data-dock")).toBe("true")
    expect(probe().getAttribute("data-overview")).toBe("true")

    // Narrow viewport (budget does not fit): graceful degradation keeps mutual exclusion
    await act(async () => { root.render(<CoexistenceHarness canCoexist={false} />) })
    const narrowProbe = () => container.querySelector('[data-testid="state-probe"]')!
    // Dock is still open from the wide phase; Overview must now be auto-closed by the effect
    expect(narrowProbe().getAttribute("data-dock")).toBe("true")
    expect(narrowProbe().getAttribute("data-overview")).toBe("false")

    await clickNode(container.querySelector('[data-testid="header-side-panel-btn"]'))
    expect(narrowProbe().getAttribute("data-dock")).toBe("false")
    await clickNode(container.querySelector('[data-testid="header-overview-btn"]'))
    expect(narrowProbe().getAttribute("data-overview")).toBe("true")
    await clickNode(container.querySelector('[data-testid="header-side-panel-btn"]'))
    expect(narrowProbe().getAttribute("data-dock")).toBe("true")
    expect(narrowProbe().getAttribute("data-overview")).toBe("false")
  })

  test("resolveOverviewLayoutMode picks column / inline / overlay / closed and FloatingOverviewHost renders a squeezed 4th column", async () => {
    expect(resolveOverviewLayoutMode({
      isChatStage: true, workbenchTab: "chat", centerNetWidth: 900, viewportWidth: 1680, sidebarWidth: 252, rightDockWidth: 420,
      isMobile: false, rightDockOpen: true, hasSplitPane: false, open: true,
    })).toBe("column")
    expect(resolveOverviewLayoutMode({
      isChatStage: true, workbenchTab: "chat", centerNetWidth: 900, viewportWidth: 1280, sidebarWidth: 252, rightDockWidth: 420,
      isMobile: false, rightDockOpen: true, hasSplitPane: false, open: true,
    })).toBe("closed")
    expect(resolveOverviewLayoutMode({
      isChatStage: true, workbenchTab: "chat", centerNetWidth: 1100, viewportWidth: 1680, sidebarWidth: 252, rightDockWidth: 420,
      isMobile: false, rightDockOpen: false, hasSplitPane: false, open: true,
    })).toBe("inline")
    expect(resolveOverviewLayoutMode({
      isChatStage: true, workbenchTab: "chat", centerNetWidth: 600, viewportWidth: 1680, sidebarWidth: 252, rightDockWidth: 420,
      isMobile: false, rightDockOpen: false, hasSplitPane: false, open: true,
    })).toBe("overlay")
    expect(resolveOverviewLayoutMode({
      isChatStage: true, workbenchTab: "chat", centerNetWidth: 900, viewportWidth: 1680, sidebarWidth: 252, rightDockWidth: 420,
      isMobile: true, rightDockOpen: true, hasSplitPane: false, open: true,
    })).toBe("closed")

    const { doc, container, root } = installTestDom(cleanups)
    let closeCount = 0
    const outside = doc.createElement("div")
    doc.body.appendChild(outside)
    await act(async () => {
      root.render(
        <FloatingOverviewHost open={true} inline={false} layout="column" onClose={() => { closeCount += 1 }}>
          {(mode) => <div data-testid="inside-card" data-mode={mode}>Overview</div>}
        </FloatingOverviewHost>,
      )
    })
    const host = container.querySelector('[data-testid="floating-overview-host"]')
    expect(host?.getAttribute("data-layout-mode")).toBe("column")
    expect(host?.className).toContain("w-[264px]")
    expect(host?.className).toContain("border-l")
    expect(host?.className).not.toContain("absolute")
    expect(container.querySelector('[data-testid="inside-card"]')?.getAttribute("data-mode")).toBe("inline")

    // Column mode never dismisses on outside pointerdown (chat + review stay usable)
    await act(async () => { doc.dispatchEvent({ type: "pointerdown", target: outside }) })
    expect(closeCount).toBe(0)
  })
})

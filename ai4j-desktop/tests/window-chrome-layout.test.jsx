import { describe, expect, test } from "bun:test"
import { existsSync, readFileSync } from "node:fs"
import { join } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { LeftSidebar } from "../src/components/LeftSidebar"
import { SidePanelHost } from "../src/components/workbench/SidePanelHost"
import { TooltipProvider } from "../src/components/ui/tooltip"
import {
  hasOverlayWindowControls,
  WINDOW_CONTROLS_WIDTH,
  WindowControls,
} from "../src/components/WindowControls"
import { KnowledgeHeaderBar } from "../src/components/knowledge/KnowledgeHeaderBar"
import { KnowledgeTreeSidebar } from "../src/components/knowledge/KnowledgeTreeSidebar"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"

const noop = () => {}
const asyncNoop = async () => {}

function withRuntimeEnv({ tauri = false, platform = "", userAgent = "", innerWidth = 1440 }, fn) {
  const prevWindow = Object.getOwnPropertyDescriptor(globalThis, "window")
  const prevNavigator = Object.getOwnPropertyDescriptor(globalThis, "navigator")

  const nextWindow = {
    innerWidth,
    addEventListener: noop,
    removeEventListener: noop,
  }

  setTauriBridgeForTests(tauri ? { isTauri: () => true, invoke: async () => false } : null)
  Object.defineProperty(globalThis, "window", { value: nextWindow, configurable: true, writable: true })
  Object.defineProperty(globalThis, "navigator", {
    value: { platform, userAgent },
    configurable: true,
    writable: true,
  })

  try {
    return fn()
  } finally {
    resetTauriBridgeForTests()
    if (prevWindow) Object.defineProperty(globalThis, "window", prevWindow)
    else delete globalThis.window
    if (prevNavigator) Object.defineProperty(globalThis, "navigator", prevNavigator)
    else delete globalThis.navigator
  }
}

function renderWorkbenchHeader(overrides = {}) {
  return renderToStaticMarkup(
    <TooltipProvider>
      <WorkbenchHeader
        navPage="workbench"
        workbenchTab="chat"
        showWorkbenchTabs={false}
        isEmptyLanding={false}
        isMobileViewport={false}
        isMac={false}
        workspaceName="ai4j-sdk"
        hasPairedDeviceToken={false}
        modeInfo={{ label: "Standard", desc: "", icon: null }}
        agentsSnapshot={null}
        jobs={{ runningCount: 0, totalCount: 0, items: [] }}
        files={[]}
        deliverables={[]}
        activeGoal={null}
        enabledPluginCount={0}
        turnsCount={0}
        trajectoryCount={0}
        pluginConversationViews={[]}
        rightDockOpen={false}
        rightDockOverlay={false}
        rightDockTab="overview"
        filesDrawerOpen={false}
        overviewPopoverOpen={false}
        daemonReconnect={null}
        connectError={null}
        onOpenMobileDrawer={noop}
        onSelectNavPage={noop}
        onSelectWorkbenchTab={noop}
        onOpenRightDockTab={noop}
        onToggleRightDock={noop}
        onToggleFilesDrawer={noop}
        onCloseFilesDrawer={noop}
        onSetOverviewPopoverOpen={noop}
        onReconnectDaemon={noop}
        onExportMarkdown={noop}
        onOpenCommandPalette={noop}
        onUndo={noop}
        onSelectDeliverable={noop}
        onFocusGoal={noop}
        {...overrides}
      />
    </TooltipProvider>,
  )
}

function renderRightDock(overrides = {}) {
  const { activeTab, onSelectTab, ...rest } = overrides
  return renderToStaticMarkup(
    <TooltipProvider>
      <SidePanelHost
        open={true}
        activeTarget={activeTab ?? "changes"}
        onSelectTarget={onSelectTab ?? noop}
        onClose={noop}
        width={420}
        maxWidth={820}
        onResizeWidth={noop}
        client={{ resolveRawFileUrl: (p) => p }}
        jobs={{ runningCount: 0, totalCount: 0, jobs: [] }}
        agents={null}
        deliverables={[]}
        selectedDeliverable={null}
        onSelectDeliverable={noop}
        previewFile={null}
        modifiedFiles={[]}
        onOpenFile={noop}
        pluginTabs={[]}
        slotProps={{}}
        onKillJob={noop}
        onRefreshJobs={noop}
        {...rest}
      />
    </TooltipProvider>,
  )
}

describe("Desktop Native Window Chrome Alignment & Guardrails", () => {
  test("WindowControls renders shell-anchored top-right controls only on Windows/Linux Tauri and never on Web or macOS", () => {
    expect(WINDOW_CONTROLS_WIDTH).toBe(138)

    const winHtml = withRuntimeEnv({ tauri: true, platform: "Win32" }, () => {
      expect(hasOverlayWindowControls()).toBe(true)
      return renderToStaticMarkup(<WindowControls />)
    })
    expect(winHtml).toContain('data-window-controls="true"')
    expect(winHtml).toContain('data-window-controls-placement="shell"')
    expect(winHtml).toContain("fixed top-0 right-0")
    expect(winHtml).toContain("bg-[var(--ai4j-surface-0)]")
    expect(winHtml).toContain("h-12 w-[46px]")
    expect(winHtml).toContain("rounded-none")

    const linuxHtml = withRuntimeEnv({ tauri: true, platform: "Linux x86_64" }, () => {
      expect(hasOverlayWindowControls()).toBe(true)
      return renderToStaticMarkup(<WindowControls />)
    })
    expect(linuxHtml).toContain('data-window-controls="true"')

    // Negative controls: Web and macOS Tauri render nothing
    const webHtml = withRuntimeEnv({ tauri: false, platform: "Win32" }, () => {
      expect(hasOverlayWindowControls()).toBe(false)
      return renderToStaticMarkup(<WindowControls />)
    })
    expect(webHtml).toBe("")

    const macHtml = withRuntimeEnv({ tauri: true, platform: "MacIntel" }, () => {
      expect(hasOverlayWindowControls()).toBe(false)
      return renderToStaticMarkup(<WindowControls />)
    })
    expect(macHtml).toBe("")

    // Restore icon must be crisp overlapping-squares SVG, never lucide Copy
    const wcSrc = readFileSync(join(import.meta.dir, "../src/components/WindowControls.tsx"), "utf8")
    expect(wcSrc).toContain('data-icon="window-restore"')
    expect(wcSrc).not.toContain("Copy")
  })

  test("WorkbenchHeader never embeds WindowControls, reserves right inset only when touching right edge, and adds macOS inset when sidebar hidden", () => {
    const winClosedHtml = withRuntimeEnv({ tauri: true, platform: "Win32" }, () =>
      renderWorkbenchHeader({ rightDockOpen: false, rightDockOverlay: false }),
    )
    expect(winClosedHtml).not.toContain('data-window-controls="true"')
    expect(winClosedHtml).toContain('data-window-controls-inset="true"')
    expect(winClosedHtml).toContain("pr-[144px]")

    const winDockedOpenHtml = withRuntimeEnv({ tauri: true, platform: "Win32" }, () =>
      renderWorkbenchHeader({ rightDockOpen: true, rightDockOverlay: false }),
    )
    expect(winDockedOpenHtml).not.toContain('data-window-controls="true"')
    expect(winDockedOpenHtml).not.toContain('data-window-controls-inset="true"')

    const macHiddenSidebarHtml = withRuntimeEnv({ tauri: true, platform: "MacIntel" }, () =>
      renderWorkbenchHeader({ isMobileViewport: true, isMac: true }),
    )
    expect(macHiddenSidebarHtml).toContain('data-macos-header-inset="true"')
    expect(macHiddenSidebarHtml).toContain("pl-[80px]")

    // Single-track Knowledge view hides WorkbenchHeader and owns its own aligned chrome insets
    const knowledgeWorkbenchHeader = renderWorkbenchHeader({ navPage: "knowledge" })
    expect(knowledgeWorkbenchHeader).toBe("")

    const winKbHeaderHtml = withRuntimeEnv({ tauri: true, platform: "Win32" }, () =>
      renderToStaticMarkup(
        <TooltipProvider>
          <KnowledgeHeaderBar
            activeDataset={null}
            isMounted={false}
            rightDrawer="none"
            syncingDatasetId={null}
            syncProgress={null}
            onToggleMount={noop}
            onRequestReindex={noop}
            onToggleDrawer={noop}
          />
        </TooltipProvider>,
      ),
    )
    expect(winKbHeaderHtml).toContain('data-window-controls-inset="true"')
    expect(winKbHeaderHtml).toContain("pr-[148px]")

    const macKbSidebarHtml = withRuntimeEnv({ tauri: true, platform: "MacIntel" }, () =>
      renderToStaticMarkup(
        <TooltipProvider>
          <KnowledgeTreeSidebar
            width={268}
            datasets={[]}
            activeDatasetId={null}
            activeDocumentId={null}
            documentsByDataset={{}}
            syncingDatasetId={null}
            uploadingDatasetId={null}
            onSelectDataset={noop}
            onSelectDocument={noop}
            onOpenCreateDataset={noop}
            onOpenLinkFolder={noop}
            onOpenCreateNote={noop}
            onOpenConnectRemote={noop}
            onUploadFiles={noop}
            onSyncDataset={noop}
            onRequestDeleteDataset={noop}
            onRequestDeleteDocument={noop}
            onBackToWorkbench={noop}
          />
        </TooltipProvider>,
      ),
    )
    const macKbInsetMatch = macKbSidebarHtml.match(/<div[^>]*data-macos-titlebar-inset="true"[^>]*>/)
    expect(macKbInsetMatch).not.toBeNull()
    expect(macKbInsetMatch[0]).toContain("data-tauri-drag-region")
    expect(macKbInsetMatch[0]).toContain("h-9")
    expect(macKbSidebarHtml).not.toContain("pl-[78px]")
    expect(macKbSidebarHtml).toContain('data-testid="knowledge-back-to-workbench"')
    const macKbInsetIdx = macKbSidebarHtml.indexOf('data-macos-titlebar-inset="true"')
    const macKbBackIdx = macKbSidebarHtml.indexOf('data-testid="knowledge-back-to-workbench"')
    expect(macKbBackIdx).toBeGreaterThan(macKbInsetIdx)
    expect(macKbSidebarHtml.slice(macKbInsetIdx, macKbBackIdx)).toContain("h-10")
    expect(macKbSidebarHtml.slice(macKbInsetIdx, macKbBackIdx)).not.toContain("h-12")

    const winKbSidebarHtml = withRuntimeEnv({ tauri: true, platform: "Win32" }, () =>
      renderToStaticMarkup(
        <TooltipProvider>
          <KnowledgeTreeSidebar
            width={268}
            datasets={[]}
            activeDatasetId={null}
            activeDocumentId={null}
            documentsByDataset={{}}
            syncingDatasetId={null}
            uploadingDatasetId={null}
            onSelectDataset={noop}
            onSelectDocument={noop}
            onOpenCreateDataset={noop}
            onOpenLinkFolder={noop}
            onOpenCreateNote={noop}
            onOpenConnectRemote={noop}
            onUploadFiles={noop}
            onSyncDataset={noop}
            onRequestDeleteDataset={noop}
            onRequestDeleteDocument={noop}
            onBackToWorkbench={noop}
          />
        </TooltipProvider>,
      ),
    )
    expect(winKbSidebarHtml).not.toContain('data-macos-titlebar-inset="true"')
    expect(winKbSidebarHtml).not.toContain("pl-[78px]")
    expect(winKbSidebarHtml).toContain("h-12")
    expect(winKbSidebarHtml).toContain('data-testid="knowledge-back-to-workbench"')

    const headerSrc = readFileSync(
      join(import.meta.dir, "../src/components/workbench/WorkbenchHeader.tsx"),
      "utf8",
    )
    expect(headerSrc).not.toContain("<WindowControls")
    expect(headerSrc).toContain("PopoverTrigger")
    expect(headerSrc).toContain("PopoverContent")
  })

  test("SidePanelHost aligns header to h-12 with drag region, prevents header overflow behind Windows controls, and adds dismissible backdrop at 1050px", () => {
    const narrowHtml = withRuntimeEnv({ tauri: true, platform: "Win32", innerWidth: 1050 }, () =>
      renderRightDock({ width: 420 }),
    )
    expect(narrowHtml).toContain('data-right-dock-backdrop="true"')
    expect(narrowHtml).toContain('data-right-dock-overlay="true"')
    expect(narrowHtml).toContain('data-right-dock-header="true"')
    expect(narrowHtml).toContain('data-side-panel-header="true"')
    expect(narrowHtml).toContain("data-tauri-drag-region")
    expect(narrowHtml).toContain("h-12")
    expect(narrowHtml).toContain("pr-[144px]")
    expect(narrowHtml).toContain("min-w-0 flex-1")

    const fileTabHtml = withRuntimeEnv({ tauri: true, platform: "Win32", innerWidth: 1440 }, () =>
      renderRightDock({
        width: 380,
        activeTab: "file:src/App.tsx",
        openFileTabs: [{ path: "src/App.tsx", basename: "App.tsx", viewMode: "code", content: "export {}" }],
      }),
    )
    expect(fileTabHtml).toContain("overflow-hidden")
    expect(fileTabHtml).toContain("min-w-0 flex-1")
    expect(fileTabHtml).toContain("overflow-x-auto")
    expect(fileTabHtml).toContain("pr-[144px]")

    const wideHtml = withRuntimeEnv({ tauri: true, platform: "Win32", innerWidth: 1440 }, () =>
      renderRightDock({ width: 520 }),
    )
    expect(wideHtml).not.toContain('data-right-dock-backdrop="true"')
    expect(wideHtml).toContain('data-right-dock-overlay="false"')
    expect(wideHtml).toContain("h-12")
    expect(wideHtml).toContain('data-side-panel-header="true"')
  })

  test("LeftSidebar displays accurate ⌘⇧N / Ctrl+Shift+N shortcut copy instead of bare Shift+N", () => {
    const renderSidebar = (platform) =>
      withRuntimeEnv({ tauri: true, platform }, () =>
        renderToStaticMarkup(
          <TooltipProvider>
            <LeftSidebar
              open={true}
              width={252}
              onToggleOpen={noop}
              brandSlot={<span>AI4J Studio</span>}
              brandMarkOnly={<span>A</span>}
              navPage="workbench"
              workbenchTab="chat"
              onSelectNav={noop}
              pluginMainPanels={[]}
              enabledPluginCount={0}
              harnessAlertCount={0}
              workspaceName="ai4j"
              workspacePath="/ws/ai4j"
              workspaces={[{ workspace: "/ws/ai4j", workspaceName: "ai4j", mode: "standard", busy: false }]}
              sessions={[]}
              activeSessionId={null}
              activeSessionBusy={false}
              activePendingApprovalCount={0}
              activePendingQuestionCount={0}
              connected={true}
              theme="light"
              onToggleTheme={noop}
              onNewSession={noop}
              onRefresh={noop}
              onSwitchWorkspace={noop}
              onOpenCreateWorkspace={noop}
              onRemoveWorkspace={asyncNoop}
              onResumeSession={noop}
              onRenameSession={asyncNoop}
              onPinSession={asyncNoop}
              onArchiveSession={asyncNoop}
              onAutoTitleSession={asyncNoop}
              onDeleteSession={asyncNoop}
              onCopySessionId={noop}
            />
          </TooltipProvider>,
        ),
      )

    expect(renderSidebar("MacIntel")).toContain("⌘⇧N")
    expect(renderSidebar("Win32")).toContain("Ctrl+Shift+N")
    expect(renderSidebar("Win32")).not.toContain(">Shift+N<")
  })

  test("LeftSidebar places Search in expanded brand header, keeps 3 primary nav rows + transparent new-session row, and keeps Search in collapsed icon stack", () => {
    const renderWithOpen = (open, platform = "Win32") =>
      withRuntimeEnv({ tauri: true, platform }, () =>
        renderToStaticMarkup(
          <TooltipProvider>
            <LeftSidebar
              open={open}
              width={252}
              onToggleOpen={noop}
              brandSlot={<span>AI4J Studio</span>}
              brandMarkOnly={<span>A</span>}
              navPage="workbench"
              workbenchTab="chat"
              onSelectNav={noop}
              pluginMainPanels={[]}
              enabledPluginCount={0}
              harnessAlertCount={0}
              workspaceName="ai4j"
              workspacePath="/ws/ai4j"
              workspaces={[{ workspace: "/ws/ai4j", workspaceName: "ai4j", mode: "standard", busy: false }]}
              sessions={[]}
              activeSessionId={null}
              activeSessionBusy={false}
              activePendingApprovalCount={0}
              activePendingQuestionCount={0}
              connected={true}
              theme="light"
              onToggleTheme={noop}
              onNewSession={noop}
              onRefresh={noop}
              onSwitchWorkspace={noop}
              onOpenCreateWorkspace={noop}
              onRemoveWorkspace={asyncNoop}
              onResumeSession={noop}
              onRenameSession={asyncNoop}
              onPinSession={asyncNoop}
              onArchiveSession={asyncNoop}
              onAutoTitleSession={asyncNoop}
              onDeleteSession={asyncNoop}
              onCopySessionId={noop}
            />
          </TooltipProvider>,
        ),
      )

    const expandedHtml = renderWithOpen(true, "Win32")
    const searchIdx = expandedHtml.indexOf('data-testid="nav-sidebar-search"')
    const navIdx = expandedHtml.indexOf("<nav")
    expect(searchIdx).toBeGreaterThan(-1)
    expect(navIdx).toBeGreaterThan(searchIdx)

    const navSlice = expandedHtml.slice(navIdx, expandedHtml.indexOf("</nav>", navIdx))
    expect(navSlice).not.toContain('data-testid="nav-sidebar-search"')
    expect(navSlice).toContain('data-testid="nav-needs-you"')
    expect(navSlice).toContain('data-testid="nav-utility-knowledge"')
    expect(navSlice).toContain('data-testid="nav-utility-capabilities"')

    // Resting new-session row stays whisper-light without filled card background
    const newSessionBtn = expandedHtml.slice(0, navIdx).split("<button").find((part) => part.includes("<kbd"))
    expect(newSessionBtn).toBeDefined()
    expect(newSessionBtn).not.toContain("bg-[var(--ai4j-alpha-soft)]")

    // Collapsed icon rail keeps Search inside <nav>
    const collapsedHtml = renderWithOpen(false, "Win32")
    const collapsedNavIdx = collapsedHtml.indexOf("<nav")
    const collapsedNavSlice = collapsedHtml.slice(collapsedNavIdx, collapsedHtml.indexOf("</nav>", collapsedNavIdx))
    expect(collapsedNavSlice).toContain('data-testid="nav-sidebar-search"')
    expect(collapsedNavSlice).toContain('data-testid="nav-needs-you"')
    expect(collapsedNavSlice).toContain('data-testid="nav-utility-knowledge"')
    expect(collapsedNavSlice).toContain('data-testid="nav-utility-capabilities"')

    // Chat WorkbenchHeader remains borderless while preserving core controls & insets
    const chatHeaderHtml = withRuntimeEnv({ tauri: true, platform: "Win32" }, () =>
      renderWorkbenchHeader({ rightDockOpen: false, rightDockOverlay: false }),
    )
    const headerTag = chatHeaderHtml.match(/<header[^>]*>/)?.[0] ?? ""
    expect(headerTag).not.toContain("border-b")
    expect(chatHeaderHtml).toContain('data-testid="header-breadcrumb"')
    expect(chatHeaderHtml).toContain('data-testid="header-session-actions"')
    expect(chatHeaderHtml).toContain('data-testid="header-overview-btn"')
    expect(chatHeaderHtml).toContain('data-testid="header-side-panel-btn"')
  })

  test("App shell anchors WindowControls outside <main>, adds Splash drag region, enforces Z-Index & focus-visible, and removes dead assets", () => {
    const appSrc = readFileSync(join(import.meta.dir, "../src/App.tsx"), "utf8")
    const wcIdx = appSrc.indexOf("<WindowControls />")
    const mainIdx = appSrc.indexOf("<main ")
    expect(wcIdx).toBeGreaterThan(-1)
    expect(mainIdx).toBeGreaterThan(wcIdx)
    expect(appSrc).toContain('data-splash-drag-region="true"')
    expect(appSrc).not.toContain("MultiAgentDrawer")

    const harnessSrc = readFileSync(join(import.meta.dir, "../src/components/HarnessView.tsx"), "utf8")
    expect(harnessSrc).not.toContain("<WindowControls")
    expect(harnessSrc).toContain("hasOverlayWindowControls()")

    const tokensSrc = readFileSync(join(import.meta.dir, "../src/styles/tokens.css"), "utf8")
    expect(tokensSrc).toContain("--ai4j-page-bg: var(--ai4j-surface-0)")
    expect(tokensSrc).toContain("--ai4j-z-floating-toolbar: 95")
    expect(tokensSrc).toContain("--ai4j-z-popover: 110")
    expect(tokensSrc).toContain("--ai4j-z-lightbox: 130")
    expect(tokensSrc).toContain("--ai4j-z-window-controls: 140")

    const stylesSrc = readFileSync(join(import.meta.dir, "../src/styles.css"), "utf8")
    expect(stylesSrc).toContain(":focus-visible")
    expect(stylesSrc).toContain("var(--ai4j-accent)")
    expect(stylesSrc).toContain(".ai4j-dialog-top-anim")
    expect(stylesSrc).not.toContain(".hljs-")

    // F-02: Tailwind CSS v4 uses individual `translate` for -translate-x-1/2 / -translate-y-1/2;
    // dialog keyframes MUST animate only relative deltas without translate(-50% / translateX(-50%.
    const dialogInMatch = stylesSrc.match(/@keyframes\s+ai4j-dialog-in\s*\{[\s\S]*?\n\}/)
    const dialogTopInMatch = stylesSrc.match(/@keyframes\s+ai4j-dialog-top-in\s*\{[\s\S]*?\n\}/)
    expect(dialogInMatch).not.toBeNull()
    expect(dialogTopInMatch).not.toBeNull()
    expect(dialogInMatch[0]).not.toContain("translate(-50%")
    expect(dialogInMatch[0]).not.toContain("translateX(-50%")
    expect(dialogTopInMatch[0]).not.toContain("translate(-50%")
    expect(dialogTopInMatch[0]).not.toContain("translateX(-50%")

    const paletteSrc = readFileSync(join(import.meta.dir, "../src/components/CommandPaletteModal.tsx"), "utf8")
    expect(paletteSrc).toContain('placement="top"')
    expect(paletteSrc).not.toContain("top-[12vh] flex max-w-xl translate-y-0")

    const deliverableSrc = readFileSync(join(import.meta.dir, "../src/components/ai/DeliverableCard.tsx"), "utf8")
    expect(deliverableSrc).toContain("z-[var(--ai4j-z-lightbox,130)]")
    expect(deliverableSrc).toContain("createPortal")

    const tableSrc = readFileSync(join(import.meta.dir, "../src/components/ai/MarkdownTableBlock.tsx"), "utf8")
    expect(tableSrc).toContain("z-[var(--ai4j-z-lightbox,130)]")
    expect(tableSrc).toContain("createPortal")
    expect(tableSrc).toContain("group/mdtable relative my-4 overflow-visible")
    expect(tableSrc).not.toContain("bg-[var(--ai4j-surface-elevated)] shadow-2xs")
    expect(stylesSrc).toContain(".ai4j-prose thead tr { background: transparent;")
    expect(stylesSrc).toContain(".ai4j-prose th:first-child, .ai4j-prose td:first-child { padding-left: 0; }")
    expect(stylesSrc).toContain(".ai4j-prose th:last-child, .ai4j-prose td:last-child { padding-right: 0; }")
    expect(stylesSrc).not.toContain("border-right: var(--ai4j-hairline)")

    const minimapSrc = readFileSync(join(import.meta.dir, "../src/components/ai/ConversationMinimap.tsx"), "utf8")
    expect(minimapSrc).toContain("focus-visible:ring-2")

    // Dead dependencies & dead files must be completely gone
    const pkgSrc = readFileSync(join(import.meta.dir, "../package.json"), "utf8")
    expect(pkgSrc).not.toContain('"highlight.js"')
    expect(pkgSrc).not.toContain('"rehype-highlight"')
    expect(pkgSrc).not.toContain('"@radix-ui/react-scroll-area"')
    expect(existsSync(join(import.meta.dir, "../src/components/MultiAgentDrawer.tsx"))).toBe(false)
    expect(existsSync(join(import.meta.dir, "../src/components/ui/scroll-area.tsx"))).toBe(false)
  })
})

import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { LeftSidebar } from "../src/components/LeftSidebar"
import { SettingsSidebar } from "../src/components/settings/SettingsSidebar"
import { TooltipProvider } from "../src/components/ui/tooltip"
import {
  COLLAPSED_SIDEBAR_WIDTH,
  getCollapsedSidebarWidth,
  isMacTauriDesktop,
  MAC_COLLAPSED_SIDEBAR_WIDTH,
} from "../src/components/WindowControls"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"

const noop = () => {}
const asyncNoop = async () => {}

function withRuntimeEnv({ tauri = false, platform = "", userAgent = "" }, fn) {
  const prevWindow = Object.getOwnPropertyDescriptor(globalThis, "window")
  const prevNavigator = Object.getOwnPropertyDescriptor(globalThis, "navigator")

  setTauriBridgeForTests(tauri ? { isTauri: () => true, invoke: async () => undefined } : null)
  Object.defineProperty(globalThis, "window", {
    value: {},
    configurable: true,
    writable: true,
  })
  Object.defineProperty(globalThis, "navigator", {
    value: { platform, userAgent },
    configurable: true,
    writable: true,
  })

  try {
    return fn()
  } finally {
    resetTauriBridgeForTests()
    if (prevWindow) {
      Object.defineProperty(globalThis, "window", prevWindow)
    } else {
      delete globalThis.window
    }
    if (prevNavigator) {
      Object.defineProperty(globalThis, "navigator", prevNavigator)
    } else {
      delete globalThis.navigator
    }
  }
}

function renderSidebar({ open, width = 252 }) {
  return renderToStaticMarkup(
    <TooltipProvider>
      <LeftSidebar
        open={open}
        width={width}
        onToggleOpen={noop}
        brandSlot={<span data-testid="brand-slot">AI4J Studio</span>}
        brandMarkOnly={<span data-testid="brand-mark">A</span>}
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
  )
}

test("WindowControls platform & collapsed sidebar width contract matches macOS Tauri vs non-macOS/Web", () => {
  expect(COLLAPSED_SIDEBAR_WIDTH).toBe(56)
  expect(MAC_COLLAPSED_SIDEBAR_WIDTH).toBe(80)
  expect(MAC_COLLAPSED_SIDEBAR_WIDTH).toBeGreaterThan(68)

  withRuntimeEnv({ tauri: true, platform: "MacIntel" }, () => {
    expect(isMacTauriDesktop()).toBe(true)
    expect(getCollapsedSidebarWidth()).toBe(80)
  })

  withRuntimeEnv({ tauri: true, platform: "Win32" }, () => {
    expect(isMacTauriDesktop()).toBe(false)
    expect(getCollapsedSidebarWidth()).toBe(56)
  })

  withRuntimeEnv({ tauri: true, platform: "Linux x86_64" }, () => {
    expect(isMacTauriDesktop()).toBe(false)
    expect(getCollapsedSidebarWidth()).toBe(56)
  })

  withRuntimeEnv({ tauri: false, platform: "MacIntel" }, () => {
    expect(isMacTauriDesktop()).toBe(false)
    expect(getCollapsedSidebarWidth()).toBe(56)
  })
})

test("macOS Tauri expanded LeftSidebar renders dedicated 36px draggable safe inset above h-10 brand row", () => {
  const html = withRuntimeEnv({ tauri: true, platform: "MacIntel" }, () =>
    renderSidebar({ open: true, width: 252 }),
  )

  expect(html).toContain('data-collapsed="false"')
  expect(html).toContain("width:252px")

  // Dedicated top safe-area inset for macOS Overlay traffic lights (y=9..22px -> 36px inset)
  const insetMatch = html.match(/<div[^>]*data-macos-titlebar-inset="true"[^>]*>/)
  expect(insetMatch).not.toBeNull()
  expect(insetMatch[0]).toContain("data-tauri-drag-region")
  expect(insetMatch[0]).toContain("h-9")

  // Brand row below inset uses independent h-10 without cramped h-12 + pt-3 combination
  const insetIndex = html.indexOf('data-macos-titlebar-inset="true"')
  const brandIndex = html.indexOf('data-testid="brand-slot"')
  expect(insetIndex).toBeGreaterThan(-1)
  expect(brandIndex).toBeGreaterThan(insetIndex)

  const headerSlice = html.slice(insetIndex, brandIndex)
  expect(headerSlice).toContain("h-10")
  expect(headerSlice).not.toContain("h-12")
  expect(headerSlice).not.toContain("pt-3")
})

test("macOS Tauri collapsed LeftSidebar widens to 80px and keeps expand button below 36px safe inset", () => {
  const html = withRuntimeEnv({ tauri: true, platform: "MacIntel" }, () =>
    renderSidebar({ open: false, width: 252 }),
  )

  expect(html).toContain('data-collapsed="true"')
  expect(html).toContain("width:80px")
  expect(html).not.toContain("width:56px")

  const asideWidthMatch = html.match(/<aside[^>]*style="width:(\d+)px"/)
  expect(asideWidthMatch).not.toBeNull()
  expect(Number(asideWidthMatch[1])).toBeGreaterThanOrEqual(80)

  const insetMatch = html.match(/<div[^>]*data-macos-titlebar-inset="true"[^>]*>/)
  expect(insetMatch).not.toBeNull()
  expect(insetMatch[0]).toContain("data-tauri-drag-region")
  expect(insetMatch[0]).toContain("h-9")

  const insetIndex = html.indexOf('data-macos-titlebar-inset="true"')
  const expandButtonIndex = html.indexOf('data-testid="brand-mark"')
  expect(expandButtonIndex).toBeGreaterThan(insetIndex)

  const headerSlice = html.slice(insetIndex, expandButtonIndex)
  expect(headerSlice).toContain("h-10")
  expect(headerSlice).toContain("h-9 w-9")
  expect(headerSlice).not.toContain("h-12")
  expect(headerSlice).not.toContain("pt-3")
})

test("Negative controls: Windows Tauri and macOS Web keep h-12 top row, 56px collapsed width, and no macOS inset", () => {
  const cases = [
    { label: "Windows Tauri", env: { tauri: true, platform: "Win32" } },
    { label: "macOS Web", env: { tauri: false, platform: "MacIntel" } },
  ]

  for (const { env } of cases) {
    const expandedHtml = withRuntimeEnv(env, () => renderSidebar({ open: true, width: 252 }))
    expect(expandedHtml).not.toContain('data-macos-titlebar-inset="true"')
    expect(expandedHtml).toContain("h-12")
    expect(expandedHtml).not.toContain("pt-3")

    const collapsedHtml = withRuntimeEnv(env, () => renderSidebar({ open: false, width: 252 }))
    expect(collapsedHtml).not.toContain('data-macos-titlebar-inset="true"')
    expect(collapsedHtml).toContain('data-collapsed="true"')
    expect(collapsedHtml).toContain("width:56px")
    expect(collapsedHtml).not.toContain("width:80px")
    expect(collapsedHtml).toContain("h-12")
  }
})

test("App.tsx and HarnessView.tsx share the WindowControls macOS titlebar and collapsed width contract", () => {
  const appSource = readFileSync(join(import.meta.dir, "../src/App.tsx"), "utf8")
  const chromeSource = readFileSync(join(import.meta.dir, "../src/hooks/useShellChrome.ts"), "utf8")
  expect(appSource).toContain("useShellChrome(")
  expect(chromeSource).toContain('getCollapsedSidebarWidth, hasOverlayWindowControls } from "@/components/WindowControls"')
  expect(chromeSource).toContain("sidebarOpen ? leftSidebarPane.size : getCollapsedSidebarWidth()")
  expect(chromeSource).not.toContain("sidebarOpen ? leftSidebarPane.size : 56")
  expect(appSource).not.toContain("sidebarOpen ? leftSidebarPane.size : 56")

  const harnessSource = readFileSync(join(import.meta.dir, "../src/components/HarnessView.tsx"), "utf8")
  expect(harnessSource).toContain('isMacTauriDesktop() && "pt-9"')
  expect(harnessSource).not.toContain('isTauriDesktop() && isMacPlatform() && "pt-8"')
})

test("In-stage SettingsSidebar stays inside persistent shell without duplicate macOS inset or Back-to-Workbench chrome (D16/D29)", () => {
  const renderSettingsSidebar = () =>
    renderToStaticMarkup(
      <SettingsSidebar
        width={220}
        sections={[]}
        activeId="general"
        searchQuery=""
        activeLocale="zh-CN"
        remoteStatus={null}
        hasAppearanceInSections={false}
        onSelectSection={noop}
        onSearchChange={noop}
      />,
    )

  for (const env of [
    { tauri: true, platform: "MacIntel" },
    { tauri: true, platform: "Win32" },
    { tauri: false, platform: "MacIntel" },
  ]) {
    const html = withRuntimeEnv(env, renderSettingsSidebar)
    expect(html).toContain('data-testid="settings-stage-sidebar"')
    expect(html).not.toContain('data-macos-titlebar-inset="true"')
    expect(html).not.toContain('data-testid="settings-back-to-workbench"')
    expect(html).not.toContain("pl-[78px]")
    expect(html).toContain('data-testid="settings-rail-group-app"')
    expect(html).toContain('data-testid="settings-rail-group-data"')
    expect(html).toContain('data-testid="settings-rail-group-system"')
    for (const id of [
      "general",
      "appearance",
      "__models__",
      "__memory__",
      "__center__",
      "__remote_access__",
      "__doctor__",
      "__host__",
      "__network__",
      "__usage__",
      "__about__",
    ]) {
      expect(html).toContain(`data-testid="settings-nav-${id}"`)
    }
    expect(html).not.toContain('data-testid="settings-nav-__system__"')
  }
})

test("Full-page SettingsSidebar with onBack renders tactile back button and macOS Tauri pt-9 clearance", () => {
  const renderFullPageSidebar = () =>
    renderToStaticMarkup(
      <SettingsSidebar
        width={240}
        sections={[]}
        activeId="general"
        searchQuery=""
        activeLocale="zh-CN"
        remoteStatus={null}
        onBack={noop}
        onSelectSection={noop}
        onSearchChange={noop}
      />,
    )

  const macHtml = withRuntimeEnv({ tauri: true, platform: "MacIntel" }, renderFullPageSidebar)
  expect(macHtml).toContain('data-testid="settings-back-btn"')
  expect(macHtml).toContain("data-tauri-drag-region")
  expect(macHtml).toContain("pt-9")

  const winHtml = withRuntimeEnv({ tauri: true, platform: "Win32" }, renderFullPageSidebar)
  expect(winHtml).toContain('data-testid="settings-back-btn"')
  expect(winHtml).toContain("data-tauri-drag-region")
  expect(winHtml).not.toContain("pt-9")
})

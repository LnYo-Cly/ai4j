import { afterEach, describe, expect, test } from "bun:test"
import React, { act, useState } from "react"
import { I18nextProvider } from "react-i18next"
import type { OpenFileTabItem } from "../src/components/ai/WorkspaceFileTabViewer"
import { SidePanelHost, type SidePanelHostProps } from "../src/components/workbench/SidePanelHost"
import { useSidePanelToolTabs } from "../src/hooks/useSidePanelToolTabs"
import i18n from "../src/i18n"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    await fn?.()
  }
})

function getReactProps(node: FakeNode): Record<string, unknown> {
  const rec = node as unknown as Record<string, unknown>
  const key = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  return key ? (rec[key] as Record<string, unknown>) : {}
}

async function clickNode(el: FakeNode | null) {
  if (!el) throw new Error("Expected clickable element")
  await act(async () => { el.click() })
}

function makeStubClient() {
  return {
    resolveRawFileUrl: (fp: string) => `/raw/${fp}`,
    listFileTree: async () => ({ entries: [] }),
    searchFiles: async () => [],
    getJobOutput: async () => ({ output: "ok" }),
  } as never
}

function makeFileTab(path: string): OpenFileTabItem {
  return { path, basename: path.split("/").pop() ?? path, content: "const a = 1\n", size: 12 }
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

const TOOL_TARGETS = ["changes", "files"] as const

function ToolTabsProbe({ fileTabKeys, onSelect, onClosePanel }: { fileTabKeys: string[]; onSelect: (t: string) => void; onClosePanel: () => void }) {
  const [active, setActive] = useState("changes")
  const { toolTabs, closeToolTab } = useSidePanelToolTabs({
    activeTarget: active,
    toolTargets: TOOL_TARGETS,
    fileTabKeys,
    onSelectTarget: (next) => { onSelect(next); setActive(next) },
    onClosePanel,
  })
  return (
    <div>
      <span data-testid="probe-active">{active}</span>
      <span data-testid="probe-tabs">{toolTabs.join(",")}</span>
      {TOOL_TARGETS.map((key) => (
        <button key={`open-${key}`} type="button" data-testid={`probe-open-${key}`} onClick={() => setActive(key)} />
      ))}
      {toolTabs.map((key) => (
        <button key={`close-${key}`} type="button" data-testid={`probe-close-${key}`} onClick={() => closeToolTab(key)} />
      ))}
    </div>
  )
}

describe("Right-panel tab strip: tool views and file tabs coexist, switch and close", () => {
  test("tool tab state: appends visited tools, closes to neighbour, falls back to a file tab, closes the panel when empty", async () => {
    const { container, root } = installTestDom(cleanups)
    const selected: string[] = []
    let closed = 0
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <ToolTabsProbe fileTabKeys={["file:src/App.tsx"]} onSelect={(t) => selected.push(t)} onClosePanel={() => { closed += 1 }} />
        </I18nextProvider>,
      )
    })
    expect(container.querySelector('[data-testid="probe-tabs"]')?.textContent).toBe("changes")

    await clickNode(container.querySelector('[data-testid="probe-open-files"]'))
    expect(container.querySelector('[data-testid="probe-tabs"]')?.textContent).toBe("changes,files")

    // Closing the active tool tab activates the neighbouring tool tab.
    await clickNode(container.querySelector('[data-testid="probe-close-files"]'))
    expect(selected).toEqual(["changes"])
    expect(container.querySelector('[data-testid="probe-tabs"]')?.textContent).toBe("changes")

    // Closing an inactive tool tab keeps the current target untouched.
    await clickNode(container.querySelector('[data-testid="probe-open-files"]'))
    await clickNode(container.querySelector('[data-testid="probe-open-changes"]'))
    await clickNode(container.querySelector('[data-testid="probe-close-files"]'))
    expect(selected).toEqual(["changes"])
    expect(container.querySelector('[data-testid="probe-tabs"]')?.textContent).toBe("changes")

    // With no tool tab left the open file tab becomes active instead of losing the panel.
    await clickNode(container.querySelector('[data-testid="probe-close-changes"]'))
    expect(selected[selected.length - 1]).toBe("file:src/App.tsx")
    expect(closed).toBe(0)
  })

  test("tool tab state: closing the last remaining tab closes the panel", async () => {
    const { container, root } = installTestDom(cleanups)
    const selected: string[] = []
    let closed = 0
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <ToolTabsProbe fileTabKeys={[]} onSelect={(t) => selected.push(t)} onClosePanel={() => { closed += 1 }} />
        </I18nextProvider>,
      )
    })
    await clickNode(container.querySelector('[data-testid="probe-open-files"]'))
    await clickNode(container.querySelector('[data-testid="probe-close-changes"]'))
    await clickNode(container.querySelector('[data-testid="probe-close-files"]'))
    expect(selected).toEqual([])
    expect(closed).toBe(1)
  })

  test("SidePanelHost renders one strip with tool + file tabs, switches on click and closes the active tool tab into a file tab", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const { container, root } = installTestDom(cleanups)
      const selected: string[] = []
      const closedFiles: string[] = []
      const props = makeSidePanelProps({
        activeTarget: "changes",
        openFileTabs: [makeFileTab("src/App.tsx")],
        onSelectTarget: (tgt) => selected.push(tgt),
        onCloseFileTab: (path) => closedFiles.push(path),
      })
      await act(async () => { root.render(<I18nextProvider i18n={i18n}><SidePanelHost {...props} /></I18nextProvider>) })

      expect(container.querySelector('[data-side-panel-header="true"]')?.querySelector('[data-testid="side-panel-tab-bar"]')).toBeTruthy()
      expect(container.querySelector('[data-testid="side-panel-tool-tab-changes"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="side-panel-file-tab"]')).not.toBeNull()
      expect(getReactProps(container.querySelector('[data-testid="side-panel-tool-tab-changes"]')!).disabled).toBeFalsy()

      // Switching to a file tab goes through the same strip.
      await clickNode(container.querySelector('[data-testid="side-panel-file-tab"]'))
      expect(selected).toEqual(["file:src/App.tsx"])

      // Closing the active tool tab falls back to the open file tab.
      await clickNode(container.querySelector('[data-testid="side-panel-tool-tab-close-changes"]'))
      expect(selected[selected.length - 1]).toBe("file:src/App.tsx")
      // One tab left: the strip collapses back to the single-tab header.
      expect(container.querySelector('[data-testid="side-panel-tab-bar"]')).toBeNull()
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("SidePanelHost hides the strip for a single tab and on the mobile sheet", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const { container, root } = installTestDom(cleanups)
      await act(async () => {
        root.render(<I18nextProvider i18n={i18n}><SidePanelHost {...makeSidePanelProps({ activeTarget: "changes" })} /></I18nextProvider>)
      })
      expect(container.querySelector('[data-testid="side-panel-tab-bar"]')).toBeNull()

      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SidePanelHost {...makeSidePanelProps({ activeTarget: "changes", isMobileViewport: true, openFileTabs: [makeFileTab("src/App.tsx")] })} />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="side-panel-tab-bar"]')).toBeNull()
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("SidePanelHost accumulates visited tool views as tabs", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const { container, root } = installTestDom(cleanups)
      await act(async () => {
        root.render(<I18nextProvider i18n={i18n}><SidePanelHost {...makeSidePanelProps({ activeTarget: "changes" })} /></I18nextProvider>)
      })
      expect(container.querySelector('[data-testid="side-panel-tab-bar"]')).toBeNull()

      await act(async () => {
        root.render(<I18nextProvider i18n={i18n}><SidePanelHost {...makeSidePanelProps({ activeTarget: "files" })} /></I18nextProvider>)
      })
      expect(container.querySelector('[data-testid="side-panel-tab-bar"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="side-panel-tool-tab-changes"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="side-panel-tool-tab-files"]')).not.toBeNull()
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
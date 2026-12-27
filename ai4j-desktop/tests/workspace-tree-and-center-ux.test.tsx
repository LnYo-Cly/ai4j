import { afterEach, describe, expect, test } from "bun:test"
import React, { act, useCallback, useRef } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { HttpTransport } from "@/api/http"
import { LeftSidebar, type LeftSidebarProps } from "@/components/LeftSidebar"
import { SettingsView } from "@/components/SettingsView"
import { SETTINGS_CENTER_ID } from "@/components/settings/settingsIds"
import { TooltipProvider } from "@/components/ui/tooltip"
import { RELOAD_SESSION_STORAGE_KEY, useAppSessionState } from "@/hooks/useAppSessionState"
import { useDaemonConnection } from "@/hooks/useDaemonConnection"
import i18n from "@/i18n"
import { NO_PROJECT_WORKSPACE_ID } from "@/lib/sessionTitle"
import { UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { SessionListItem, SessionSnapshot } from "@/types"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
afterEach(async () => {
  while (cleanups.length > 0) await cleanups.pop()?.()
})

async function clickNode(node: FakeNode | null | undefined) {
  expect(node).toBeTruthy()
  await act(async () => { node!.click() })
}

async function flushMicrotasks(rounds = 3) {
  for (let i = 0; i < rounds; i++) {
    await act(async () => {
      await Promise.resolve()
      await new Promise<void>((r) => (typeof setImmediate === "function" ? setImmediate(r) : setTimeout(r, 0)))
    })
  }
}

async function withMockDom(fn: (ctx: { container: FakeNode; mount: (el: React.ReactElement) => Promise<void> }) => Promise<void>) {
  const { container, root } = installTestDom(cleanups)
  const mount = async (el: React.ReactElement) => {
    await act(async () => { root.render(el) })
    await flushMicrotasks(2)
  }
  await fn({ container, mount })
}

function makeWorkspace(path: string, name: string): SessionSnapshot {
  return {
    workspace: path,
    workspaceName: name,
    mode: "standard",
    busy: false,
    configured: true,
    provider: "openai",
    protocol: "chat",
    model: "gpt-5",
    contextTokens: 0,
    contextLimit: 128000,
    modifiedFiles: [],
    mcpServers: [],
    pendingApprovals: [],
  }
}

function makeSidebarProps(overrides: Partial<LeftSidebarProps> = {}): LeftSidebarProps {
  return {
    open: true,
    width: 260,
    onToggleOpen: () => {},
    brandSlot: <span>AI4J Studio</span>,
    brandMarkOnly: <span>A</span>,
    navPage: "workbench",
    workbenchTab: "chat",
    onSelectNav: () => {},
    pluginMainPanels: [],
    workspaceName: "ai4j-sdk",
    workspacePath: "/ws/ai4j-sdk",
    workspaces: [
      makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk"),
      makeWorkspace("/ws/tmp", "tmp"),
    ],
    sessions: [
      { sessionId: "s-sdk-1", summary: "SDK Main Thread", updatedAt: 1700000000000 },
    ],
    activeSessionId: null,
    activeSessionBusy: false,
    activePendingApprovalCount: 0,
    activePendingQuestionCount: 0,
    connected: true,
    onNewSession: () => {},
    onRefresh: () => {},
    onSwitchWorkspace: () => {},
    onOpenCreateWorkspace: () => {},
    onEditWorkspace: () => {},
    onRemoveWorkspace: async () => {},
    onResumeSession: () => {},
    onRenameSession: async () => {},
    onPinSession: async () => {},
    onArchiveSession: async () => {},
    onAutoTitleSession: async () => {},
    onDeleteSession: async () => {},
    onCopySessionId: () => {},
    ...overrides,
  }
}

describe("Workspace tree, General Chats, Cold-start landing & Center Settings UX", () => {
  test("Settings -> Center & Sync removes header jump button and routes Center row directly to Center Control Plane", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      let openControlPlaneCalls = 0
      let openCenterCalls = 0
      const stubClient = {
        request: async () => ({ enabled: false, state: "UNAVAILABLE", installed: false, peers: [] }),
        getRemoteStatus: async () => ({ enabled: false, bindHost: "127.0.0.1", port: 0, lanUrls: [], allowedHosts: [], pairingActive: false, pairedDeviceCount: 0 }),
      } as unknown as DesktopDaemonClient

      await withMockDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <SettingsView
                client={stubClient}
                settings={{ revision: 1, sections: [], values: {} }}
                initialSection={SETTINGS_CENTER_ID}
                onUpdateSection={async () => {}}
                onOpenControlPlane={() => { openControlPlaneCalls += 1 }}
                onOpenCenterControlPlane={() => { openCenterCalls += 1 }}
              />
            </TooltipProvider>
          </I18nextProvider>,
        )
        const panel = container.querySelector('[data-testid="settings-center-panel"]')
        expect(panel).not.toBeNull()
        // No jarring "打开中心运维视图" button inside the section header
        expect(panel!.textContent).not.toContain("打开中心运维视图")
        // Clean bottom SettingsRow navigates directly to Center Control Plane
        const openBtn = panel!.querySelector('[data-testid="settings-open-center-ops"]')
        expect(openBtn).not.toBeNull()
        await clickNode(openBtn)
        expect(openCenterCalls).toBe(1)
        expect(openControlPlaneCalls).toBe(0)
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("LeftSidebar workspace rows act as multi-expand folder tree with symmetric hover actions and separate General Chats section", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const requestedPaths: string[] = []
      const switchedWorkspaces: string[] = []
      const newInWorkspaces: string[] = []
      const resumedCrossWorkspace: Array<{ ws: string; sid: string }> = []
      const peekTransport: HttpTransport = {
        async request<T>(_method: string, path: string): Promise<T> {
          requestedPaths.push(path)
          if (path.includes("workspace=%2Fws%2Ftmp")) {
            return {
              sessions: [{ sessionId: "s-tmp-1", summary: "Tmp Scratch Session", updatedAt: 1700000001000 }] as SessionListItem[],
            } as T
          }
          if (path.includes(`workspace=${encodeURIComponent(NO_PROJECT_WORKSPACE_ID)}`)) {
            return {
              sessions: [{ sessionId: "s-gen-1", summary: "Quick Brainstorm", updatedAt: 1700000002000 }] as SessionListItem[],
            } as T
          }
          return { sessions: [] } as T
        },
      }

      await withMockDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <LeftSidebar
                {...makeSidebarProps({
                  daemonClient: peekTransport,
                  onSwitchWorkspace: (ws) => switchedWorkspaces.push(ws),
                  onNewSessionInWorkspace: (ws) => newInWorkspaces.push(ws),
                  onResumeWorkspaceSession: (ws, sid) => resumedCrossWorkspace.push({ ws, sid }),
                })}
              />
            </TooltipProvider>
          </I18nextProvider>,
        )
        await flushMicrotasks(2)

        // 1) Symmetric hover actions: EVERY workspace row has '+' (new session) & '...' menu — zero exposed red 'X' remove button!
        const newSessionBtns = container.querySelectorAll('[data-testid="workspace-row-new-session"]')
        const moreBtns = container.querySelectorAll('[data-testid="workspace-row-more-btn"]')
        expect(newSessionBtns).toHaveLength(2)
        expect(moreBtns).toHaveLength(2)
        expect(container.querySelector('[aria-label="从列表移除工作区"]')).toBeNull()

        // 2) Clicking inactive workspace 'tmp' ONLY expands it via peek=1, NEVER switches workspace!
        const toggles = container.querySelectorAll('[data-testid="sidebar-workspace-toggle"]')
        expect(toggles).toHaveLength(2)
        await clickNode(toggles[1])
        await flushMicrotasks(2)

        expect(switchedWorkspaces).toHaveLength(0)
        expect(requestedPaths.some((p) => p.includes("/sessions") && p.includes("workspace=%2Fws%2Ftmp") && p.includes("peek=1"))).toBe(true)
        // Both ai4j-sdk and tmp sessions are visible simultaneously in the tree!
        expect(container.textContent).toContain("SDK Main Thread")
        expect(container.textContent).toContain("Tmp Scratch Session")

        // 3) Clicking a session inside expanded 'tmp' invokes onResumeWorkspaceSession("/ws/tmp", "s-tmp-1")
        const tmpSessionBtn = Array.from(container.querySelectorAll("button")).find((b) => (b.textContent || "").includes("Tmp Scratch Session"))
        expect(tmpSessionBtn).toBeTruthy()
        await clickNode(tmpSessionBtn!)
        expect(resumedCrossWorkspace).toEqual([{ ws: "/ws/tmp", sid: "s-tmp-1" }])

        // 4) Clicking '+' on 'tmp' calls onNewSessionInWorkspace("/ws/tmp")
        await clickNode(newSessionBtns[1])
        expect(newInWorkspaces).toContain("/ws/tmp")

        // 5) Non-workspace conversations render in dedicated "通用对话" section outside "工作区"
        const generalSection = container.querySelector('[data-testid="sidebar-general-chats"]')
        expect(generalSection).not.toBeNull()
        expect(generalSection!.textContent).toContain("通用对话")
        expect(generalSection!.textContent).toContain("Quick Brainstorm")

        const newGeneralBtn = container.querySelector('[data-testid="sidebar-new-general-chat"]')
        expect(newGeneralBtn).not.toBeNull()
        await clickNode(newGeneralBtn)
        expect(newInWorkspaces).toContain(NO_PROJECT_WORKSPACE_ID)
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("Cold boot lands cleanly on workspace without auto-resuming historical sessions, and clears stale idle daemon session", async () => {
    let resumeCalls = 0
    let clearCalls = 0
    const mockClient = {
      getWorkspace: () => "/ws/ai4j-sdk",
      getTarget: () => ({ baseUrl: "http://127.0.0.1:18080", isLocal: true }),
      hasPairedDeviceToken: () => false,
      ensureTauriDaemonReady: async () => {},
      initialize: async () => ({
        config: { configured: true, provider: "openai", protocol: "chat", model: "gpt-5", baseUrl: "" },
        session: {
          ...makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk"),
          sessionId: "stale-idle-session",
          busy: false,
        },
      }),
      listSessions: async () => [
        { sessionId: "stale-idle-session", summary: "Old Thread", updatedAt: 1700000000000 },
      ],
      listWorkspaces: async () => [makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk")],
      getTrajectory: async () => ({ entries: [{ id: "e1", role: "user", text: "old" }] }),
      getSettings: async () => ({ revision: 1, sections: [], values: {} }),
      resumeSession: async () => {
        resumeCalls += 1
        return { session: makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk"), turns: [] }
      },
      clearSession: async () => {
        clearCalls += 1
        return makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk")
      },
      listPlugins: async () => null,
      listPluginRegistries: async () => null,
      getHarnessOverview: async () => null,
      getMcpGateway: async () => null,
      getSkills: async () => [],
      listCheckpoints: async () => null,
      subscribeEvents: () => () => {},
    } as unknown as DesktopDaemonClient

    const slotRegistry = new UiSlotRegistry()
    const noopT = ((k: string) => k) as Parameters<typeof useDaemonConnection>[0]["t"]
    let latestState: { activeSessionId: string | null; turnsCount: number; workspace: string | null; booting: boolean } | null = null

    function BootProbe() {
      const session = useAppSessionState(mockClient, slotRegistry)
      const handleSseEventRef = useRef(() => {})
      const hydrateA2uiFromResumeTurns = useCallback(() => {}, [])
      const onResetAuxState = useCallback(() => {}, [])
      const setRightDockOpen = useCallback(() => {}, [])
      const showToast = useCallback(() => {}, [])
      const daemon = useDaemonConnection({
        client: mockClient, t: noopT, slotRegistry, session, handleSseEventRef,
        hydrateA2uiFromResumeTurns, onResetAuxState, setRightDockOpen, showToast,
      })
      latestState = {
        activeSessionId: session.activeSessionId,
        turnsCount: session.turns.length,
        workspace: session.activeWorkspacePath,
        booting: daemon.appBooting,
      }
      return null
    }

    await withMockDom(async ({ mount }) => {
      await mount(<BootProbe />)
      await flushMicrotasks(4)
      expect(latestState?.booting).toBe(false)
      expect(latestState?.workspace).toBe("/ws/ai4j-sdk")
      expect(latestState?.activeSessionId).toBeNull()
      expect(latestState?.turnsCount).toBe(0)
      expect(resumeCalls).toBe(0)
      expect(clearCalls).toBe(1)
    })
  })

  test("Same-window Page.reload() rehydrates open session when sessionStorage marker is present", async () => {
    let trajectoryCalls = 0
    let clearCalls = 0
    const mockClient = {
      getWorkspace: () => "/ws/ai4j-sdk",
      getTarget: () => ({ baseUrl: "http://127.0.0.1:18080", isLocal: true }),
      hasPairedDeviceToken: () => false,
      ensureTauriDaemonReady: async () => {},
      initialize: async () => ({
        config: { configured: true, provider: "openai", protocol: "chat", model: "gpt-5", baseUrl: "" },
        session: {
          ...makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk"),
          sessionId: "sess-reloaded",
          busy: false,
        },
      }),
      listSessions: async () => [
        { sessionId: "sess-reloaded", summary: "Active Thread", updatedAt: 1700000000000 },
      ],
      listWorkspaces: async () => [makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk")],
      getTrajectory: async () => {
        trajectoryCalls += 1
        return {
          entries: [
            { id: "e1", kind: "user_message", text: "Hello before reload" },
            { id: "e2", kind: "assistant_message", text: "Hi after reload" },
          ],
        }
      },
      getSettings: async () => ({ revision: 1, sections: [], values: {} }),
      clearSession: async () => {
        clearCalls += 1
        return makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk")
      },
      listPlugins: async () => null,
      listPluginRegistries: async () => null,
      getHarnessOverview: async () => null,
      getMcpGateway: async () => null,
      getSkills: async () => [],
      listCheckpoints: async () => null,
      subscribeEvents: () => () => {},
    } as unknown as DesktopDaemonClient

    const slotRegistry = new UiSlotRegistry()
    const noopT = ((k: string) => k) as Parameters<typeof useDaemonConnection>[0]["t"]
    let latestState: { activeSessionId: string | null; turnsCount: number } | null = null

    function ReloadProbe() {
      const session = useAppSessionState(mockClient, slotRegistry)
      const handleSseEventRef = useRef(() => {})
      const hydrateA2uiFromResumeTurns = useCallback(() => {}, [])
      const onResetAuxState = useCallback(() => {}, [])
      const setRightDockOpen = useCallback(() => {}, [])
      const showToast = useCallback(() => {}, [])
      useDaemonConnection({
        client: mockClient, t: noopT, slotRegistry, session, handleSseEventRef,
        hydrateA2uiFromResumeTurns, onResetAuxState, setRightDockOpen, showToast,
      })
      latestState = { activeSessionId: session.activeSessionId, turnsCount: session.turns.length }
      return null
    }

    await withMockDom(async ({ mount }) => {
      window.sessionStorage.setItem(RELOAD_SESSION_STORAGE_KEY, JSON.stringify({ workspace: "/ws/ai4j-sdk", sessionId: "sess-reloaded" }))
      await mount(<ReloadProbe />)
      await flushMicrotasks(4)
      expect(latestState?.activeSessionId).toBe("sess-reloaded")
      expect(latestState?.turnsCount).toBeGreaterThan(0)
      expect(trajectoryCalls).toBe(1)
      expect(clearCalls).toBe(0)
    })
  })

  test("LeftSidebar never renders __no_project__ as a fake folder under Workspaces", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <LeftSidebar
            {...makeSidebarProps({
              workspacePath: NO_PROJECT_WORKSPACE_ID,
              workspaces: [makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk"), makeWorkspace(NO_PROJECT_WORKSPACE_ID, "不关联项目")],
            })}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    const toggleMatches = html.match(/data-testid="sidebar-workspace-toggle"/g) ?? []
    expect(toggleMatches).toHaveLength(1)
    expect(html).not.toContain('data-testid="sidebar-local-ledger-badge"')
    expect(html).toContain('data-testid="sidebar-general-chats"')
  })
})

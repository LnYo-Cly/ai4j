import { afterEach, describe, expect, mock, test } from "bun:test"
import React, { act, useCallback, useRef } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"

mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))
import type { DesktopDaemonClient } from "../src/api/client"
import { LeftSidebar } from "../src/components/LeftSidebar"
import { AboutUpdatesPanel } from "../src/components/settings/AboutUpdatesPanel"
import { HostLifecyclePanel } from "../src/components/settings/HostLifecyclePanel"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { DaemonAuthMismatchBanner } from "../src/components/workbench/DaemonAuthMismatchBanner"
import { QuitImpactDialog, useTrayRequestQuitListener } from "../src/components/workbench/QuitImpactDialog"
import { useAppSessionState } from "../src/hooks/useAppSessionState"
import { resetAppUpdateStoreForTests, setAppUpdateStateForTests } from "../src/hooks/useAppUpdate"
import { useDaemonConnection, type DaemonReconnectInfo } from "../src/hooks/useDaemonConnection"
import i18n from "../src/i18n"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"
import { installTestDom } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
const defaultLang = i18n.language

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    if (fn) await fn()
  }
  resetTauriBridgeForTests()
  resetAppUpdateStoreForTests()
  if (i18n.language !== defaultLang) await i18n.changeLanguage(defaultLang)
})

function makeFakeDaemonClient(overrides: Record<string, unknown> = {}) {
  const authUpdates: Array<{ url: string; token: string }> = []
  let curUrl = "http://127.0.0.1:41000"
  let curToken = "initial-token"
  let onReconnectingCb: ((info: DaemonReconnectInfo) => void) | null = null
  let initCalls = 0
  const client = {
    getWorkspace: () => "/ws/demo",
    getTarget: () => ({ baseUrl: curUrl, isLocal: true }),
    getAuthToken: () => curToken,
    setTauriSessionAuth: (url: string, tok: string) => {
      curUrl = url
      curToken = tok
      authUpdates.push({ url, token: tok })
    },
    setTarget: (url: string | null, tok?: string) => {
      if (url) curUrl = url
      curToken = tok ?? ""
      authUpdates.push({ url: curUrl, token: curToken })
    },
    setDeviceToken: () => {},
    hasPairedDeviceToken: () => false,
    ensureTauriDaemonReady: async () => curUrl,
    initialize: async () => {
      initCalls += 1
      return {
        config: { configured: true, provider: "openai", protocol: "chat", model: "gpt-5", baseUrl: "" },
        session: {
          workspace: "/ws/demo", workspaceName: "demo", sessionId: "sess-1", mode: "standard",
          busy: false, configured: true, provider: "openai", protocol: "chat", model: "gpt-5",
          contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [],
        },
      }
    },
    listSessions: async () => [],
    listWorkspaces: async () => [],
    getTrajectory: async () => ({ entries: [] }),
    getSettings: async () => ({ revision: 1, sections: [], values: {} }),
    listPlugins: async () => null,
    listPluginRegistries: async () => null,
    getHarnessOverview: async () => null,
    getMcpGateway: async () => null,
    getSkills: async () => [],
    listCheckpoints: async () => null,
    subscribeEvents: (
      _onEvent: unknown,
      _onError?: unknown,
      _onReconnected?: unknown,
      onReconnecting?: (info: DaemonReconnectInfo) => void,
    ) => {
      onReconnectingCb = onReconnecting ?? null
      return () => {}
    },
    ...overrides,
  } as unknown as DesktopDaemonClient
  return {
    client,
    authUpdates,
    getInitCalls: () => initCalls,
    triggerSseReconnect: (info: DaemonReconnectInfo) => onReconnectingCb?.(info),
  }
}

describe("Desktop daemon restart rebinding, crash auto-recovery, auth mismatch recovery, and tray quit", () => {
  test("AboutUpdatesPanel captures restart_daemon DaemonInfo, rebinds client auth/URL, and reconnects", async () => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    setAppUpdateStateForTests({ isDesktopApp: true, currentVersion: "0.1.5" })

    const authBound: Array<{ url: string; token: string }> = []
    let reconnectCalls = 0
    const toasts: string[] = []
    const invoked: string[] = []

    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async (cmd: string) => {
        invoked.push(cmd)
        if (cmd === "restart_daemon") {
          return {
            url: "http://127.0.0.1:59123",
            port: 59123,
            running: true,
            ready: true,
            authToken: "restarted-ephemeral-token",
          } as never
        }
        return null as never
      },
    })

    const stubClient = {
      setTauriSessionAuth: (url: string, token: string) => { authBound.push({ url, token }) },
      setTarget: () => {},
    }

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <AboutUpdatesPanel
            client={stubClient}
            onReconnectDaemon={async () => { reconnectCalls += 1 }}
            onToast={(m) => toasts.push(m)}
          />
        </I18nextProvider>,
      )
    })

    const btn = container.querySelector('[data-testid="about-restart-daemon-btn"]')
    expect(btn).toBeTruthy()
    await act(async () => {
      btn!.click()
      await new Promise((r) => setTimeout(r, 20))
    })

    expect(invoked).toContain("restart_daemon")
    expect(authBound).toEqual([{ url: "http://127.0.0.1:59123", token: "restarted-ephemeral-token" }])
    expect(reconnectCalls).toBe(1)
    expect(toasts).toContain("Local service restarted")
  })

  test("useDaemonConnection auto-recovers crashed Tauri daemon on SSE reconnect failure and manual reconnect", async () => {
    const { root } = installTestDom(cleanups)
    const { client, authUpdates, getInitCalls, triggerSseReconnect } = makeFakeDaemonClient()

    let daemonRunning = true
    let restartCount = 0
    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async (cmd: string) => {
        if (cmd === "discover_standalone_daemon_lock") {
          return { found: false, alive: false, healthy: false, stalePidCleaned: false, upgradeRequired: false, lock: null, authToken: null, tokenPath: "", lockPath: "" } as never
        }
        if (cmd === "get_daemon_session_token") {
          return daemonRunning
            ? { url: "http://127.0.0.1:41000", port: 41000, running: true, ready: true, authToken: "initial-token" } as never
            : { url: "http://127.0.0.1:41000", port: 41000, running: false, ready: false, authToken: null } as never
        }
        if (cmd === "restart_daemon") {
          restartCount += 1
          daemonRunning = true
          return {
            url: `http://127.0.0.1:${52000 + restartCount}`,
            port: 52000 + restartCount,
            running: true,
            ready: true,
            authToken: `recovered-token-${restartCount}`,
          } as never
        }
        return null as never
      },
    })

    let latestApi: ReturnType<typeof useDaemonConnection> | null = null
    const slotRegistry = new UiSlotRegistry()
    const noopT = ((k: string) => k) as Parameters<typeof useDaemonConnection>[0]["t"]

    function Harness() {
      const session = useAppSessionState(client, slotRegistry)
      const handleSseEventRef = useRef(() => {})
      const hydrate = useCallback(() => {}, [])
      const resetAux = useCallback(() => {}, [])
      const setDock = useCallback(() => {}, [])
      const showToast = useCallback(() => {}, [])
      latestApi = useDaemonConnection({
        client, t: noopT, slotRegistry, session, handleSseEventRef,
        hydrateA2uiFromResumeTurns: hydrate, onResetAuxState: resetAux,
        setRightDockOpen: setDock, showToast,
      })
      return null
    }

    await act(async () => {
      root.render(<Harness />)
      await new Promise((r) => setTimeout(r, 35))
    })
    expect(latestApi?.connected).toBe(true)
    expect(getInitCalls()).toBe(1)

    // Simulate mid-session JVM crash -> SSE disconnect triggers recovery via get_daemon_session_token + restart_daemon
    daemonRunning = false
    await act(async () => {
      triggerSseReconnect({ attempt: 1, delayMs: 1000, reason: "Failed to fetch" })
      await new Promise((r) => setTimeout(r, 50))
    })

    expect(restartCount).toBe(1)
    expect(authUpdates.some((u) => u.url === "http://127.0.0.1:52001" && u.token === "recovered-token-1")).toBe(true)
    expect(getInitCalls()).toBeGreaterThanOrEqual(2)
    expect(latestApi?.connected).toBe(true)

    // Simulate manual "Reconnect now" while daemon is dead -> restarts & rebinds
    daemonRunning = false
    await act(async () => {
      await latestApi!.connectDaemon({ allowRestart: true })
      await new Promise((r) => setTimeout(r, 35))
    })
    expect(restartCount).toBe(2)
    expect(authUpdates.some((u) => u.url === "http://127.0.0.1:52002" && u.token === "recovered-token-2")).toBe(true)
    expect(latestApi?.connected).toBe(true)
  })

  test("HTTP 401 authMismatch renders top-level recovery banner, accurate LeftSidebar badge, and active HostLifecyclePanel re-handshake", async () => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    setTauriBridgeForTests({ isTauri: () => true, invoke: async () => null as never })

    let recoveredCalls = 0
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <DaemonAuthMismatchBanner
            authMismatch={{ status: 401, message: "Unauthorized" }}
            isLocalTarget
            onRecoverTokenHandshake={async () => { recoveredCalls += 1 }}
          />
        </I18nextProvider>,
      )
    })
    expect(container.querySelector('[data-testid="daemon-auth-mismatch-banner"]')).toBeTruthy()
    const bannerBtn = container.querySelector('[data-testid="daemon-auth-rehandshake-btn"]')
    expect(bannerBtn).toBeTruthy()
    await act(async () => {
      bannerBtn!.click()
      await Promise.resolve()
    })
    expect(recoveredCalls).toBe(1)

    // LeftSidebar shows distinct auth-mismatch indicator instead of "Reconnecting to daemon"
    const noop = () => {}
    const asyncNoop = async () => {}
    const sidebarHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <LeftSidebar
            open width={252} onToggleOpen={noop} brandSlot={<span>AI4J</span>} brandMarkOnly={<span>A</span>}
            navPage="workbench" onSelectNav={noop} pluginMainPanels={[]} workspaceName="demo"
            workspaces={[]} sessions={[]} activeSessionId={null} activeSessionBusy={false}
            activePendingApprovalCount={0} activePendingQuestionCount={0}
            connected={false} authMismatch onRecoverAuthMismatch={noop}
            onNewSession={noop} onRefresh={noop} onSwitchWorkspace={noop} onOpenCreateWorkspace={noop}
            onRemoveWorkspace={asyncNoop} onResumeSession={noop} onRenameSession={asyncNoop}
            onPinSession={asyncNoop} onArchiveSession={asyncNoop} onAutoTitleSession={asyncNoop}
            onDeleteSession={asyncNoop} onCopySessionId={noop}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(sidebarHtml).toContain('data-testid="sidebar-daemon-auth-mismatch"')
    expect(sidebarHtml).toContain("Daemon auth mismatch")
    expect(sidebarHtml).not.toContain('data-testid="sidebar-daemon-disconnected"')
    expect(sidebarHtml).not.toContain("Reconnecting to daemon")

    // HostLifecyclePanel displays & triggers host-rehandshake-btn even when connected === false && authMismatch === true
    let panelRecoverCalls = 0
    let healthRequests = 0
    const stubClient = {
      request: async () => {
        healthRequests += 1
        return {
          ok: true, checkedAt: 1, watchState: "WATCHING", watchLabel: "Watching", activeWatchPromised: true,
          onlineHostCount: 1, unknownHostCount: 0, offlineHostCount: 0, hosts: [], schedules: [],
        }
      },
    } as unknown as DesktopDaemonClient

    await act(async () => {
      root.render(
        <HostLifecyclePanel
          client={stubClient}
          connected={false}
          authMismatch
          onRecoverTokenHandshake={async () => { panelRecoverCalls += 1 }}
          activeLocale="en"
        />,
      )
    })

    const rehandshakeBtn = container.querySelector('[data-testid="host-rehandshake-btn"]')
    expect(container.querySelector('[data-testid="host-auth-mismatch-alert"]')).toBeTruthy()
    expect(rehandshakeBtn).toBeTruthy()
    await act(async () => {
      rehandshakeBtn!.click()
      await new Promise((r) => setTimeout(r, 20))
    })
    expect(panelRecoverCalls).toBe(1)
    expect(healthRequests).toBe(1)
  })

  test("useTrayRequestQuitListener subscribes to Tauri studio://request-quit and triggers QuitImpactDialog", async () => {
    const { doc, root } = installTestDom(cleanups)
    let capturedHandler: ((evt: { payload?: unknown }) => void) | null = null
    let capturedEventName = ""
    let unlistenCalled = false

    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async () => null as never,
      listen: async (eventName, handler) => {
        capturedEventName = eventName
        capturedHandler = handler
        return () => { unlistenCalled = true }
      },
    })

    const received: unknown[] = []
    function ListenerProbe() {
      useTrayRequestQuitListener((payload) => { received.push(payload) })
      return null
    }

    await act(async () => {
      root.render(<ListenerProbe />)
      await Promise.resolve()
    })
    expect(capturedEventName).toBe("studio://request-quit")
    expect(capturedHandler).not.toBeNull()

    await act(async () => {
      capturedHandler!({ payload: { activeRunCount: 2, enabledScheduleCount: 1, willKillDaemon: true } })
    })
    expect(received).toEqual([{ activeRunCount: 2, enabledScheduleCount: 1, willKillDaemon: true }])

    // Shared QuitImpactDialog mounts cleanly into portal and displays impacted run/schedule metrics
    let hideClicked = 0
    await act(async () => {
      root.render(
        <QuitImpactDialog
          open
          onOpenChange={() => {}}
          activeLocale="en"
          onHideToTray={() => { hideClicked += 1 }}
          onConfirmQuit={() => {}}
          summary={{
            mode: "desktop_managed",
            willKillDaemon: true,
            daemonRunning: true,
            activeRunCount: 2,
            enabledScheduleCount: 1,
            impactedSchedules: [{ id: "s1", name: "Nightly Audit", activeRun: true, hostLocation: "Local" }],
            recommendedAction: "hide_to_tray",
            summaryMessage: "Full quit will stop 2 active run(s).",
          }}
        />,
      )
      await new Promise((r) => setTimeout(r, 20))
    })
    expect(unlistenCalled).toBe(true)
    expect(doc.body.textContent).toContain("Nightly Audit")
    expect(doc.body.textContent).toContain("Full quit will stop 2 active run(s).")
    const hideBtn = doc.body.querySelector('[data-testid="quit-impact-hide-tray"]')
    expect(hideBtn).toBeTruthy()
    await act(async () => { hideBtn!.click() })
    expect(hideClicked).toBe(1)
  })
})

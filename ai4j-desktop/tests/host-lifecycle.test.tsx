import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { useCallback, useRef } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  fetchQuitImpactSummary,
  invokeConfirmFullQuit,
  invokeHideMainWindowToTray,
  isDaemonAuthMismatchError,
  syncLocalDaemonTokenHandshake,
  type HostHealthOverview,
  type HostLifecycleConfig,
} from "@/api/hostLifecycleClient"
import { HttpStatusError } from "@/api/http"
import { HostLifecyclePanel } from "@/components/settings/HostLifecyclePanel"
import { SettingsView } from "@/components/SettingsView"
import { useAppSessionState } from "@/hooks/useAppSessionState"
import { useDaemonConnection } from "@/hooks/useDaemonConnection"
import i18n from "@/i18n"
import { HOST_LIFECYCLE_EN, HOST_LIFECYCLE_ZH } from "@/i18n/hostLifecycleLocales"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "@/lib/tauriBridge"
import { UiSlotRegistry } from "@/slots/UiSlotRegistry"

function createHookRunner<T>(useHook: () => T) {
  const internals = (React as unknown as {
    __CLIENT_INTERNALS_DO_NOT_USE_OR_WARN_USERS_THEY_CANNOT_UPGRADE: { H: unknown }
  }).__CLIENT_INTERNALS_DO_NOT_USE_OR_WARN_USERS_THEY_CANNOT_UPGRADE
  const states: unknown[] = []
  const refs: Array<{ current: unknown }> = []
  const memos: Array<{ value: unknown; deps?: unknown[] }> = []
  const effects: Array<{ cleanup?: (() => void) | void; deps?: unknown[] }> = []
  let pendingEffects: Array<{ idx: number; create: () => (() => void) | void; deps?: unknown[] }> = []
  let latest!: T
  let scheduled = false
  let unmounted = false

  const depsChanged = (prev?: unknown[], next?: unknown[]) => {
    if (!prev || !next || prev.length !== next.length) return true
    return next.some((v, i) => !Object.is(prev[i], v))
  }

  const flush = () => {
    if (unmounted) return
    scheduled = false
    let stateIdx = 0
    let refIdx = 0
    let memoIdx = 0
    let effectIdx = 0
    pendingEffects = []
    const scheduleRerender = () => {
      if (scheduled || unmounted) return
      scheduled = true
      queueMicrotask(flush)
    }
    const dispatcher = {
      readContext: (ctx: { _currentValue: unknown }) => ctx._currentValue,
      useContext: (ctx: { _currentValue: unknown }) => ctx._currentValue,
      useState: (init: unknown) => {
        const idx = stateIdx++
        if (!(idx in states)) states[idx] = typeof init === "function" ? (init as () => unknown)() : init
        const setState = (next: unknown) => {
          const prev = states[idx]
          const resolved = typeof next === "function" ? (next as (p: unknown) => unknown)(prev) : next
          if (!Object.is(prev, resolved)) {
            states[idx] = resolved
            scheduleRerender()
          }
        }
        return [states[idx], setState]
      },
      useReducer: (reducer: (s: unknown, a: unknown) => unknown, initArg: unknown, init?: (a: unknown) => unknown) => {
        const idx = stateIdx++
        if (!(idx in states)) states[idx] = init ? init(initArg) : initArg
        const dispatch = (action: unknown) => {
          const prev = states[idx]
          const next = reducer(prev, action)
          if (!Object.is(prev, next)) {
            states[idx] = next
            scheduleRerender()
          }
        }
        return [states[idx], dispatch]
      },
      useRef: (init: unknown) => {
        const idx = refIdx++
        if (!(idx in refs)) refs[idx] = { current: init }
        return refs[idx]
      },
      useMemo: (factory: () => unknown, deps?: unknown[]) => {
        const idx = memoIdx++
        const prev = memos[idx]
        if (!prev || depsChanged(prev.deps, deps)) {
          const value = factory()
          memos[idx] = { value, deps }
          return value
        }
        return prev.value
      },
      useCallback: (fn: unknown, deps?: unknown[]) => dispatcher.useMemo(() => fn, deps),
      useEffect: (create: () => (() => void) | void, deps?: unknown[]) => {
        const idx = effectIdx++
        const prev = effects[idx]
        if (!prev || depsChanged(prev.deps, deps)) pendingEffects.push({ idx, create, deps })
      },
      useLayoutEffect: (create: () => (() => void) | void, deps?: unknown[]) => dispatcher.useEffect(create, deps),
    }
    const prevH = internals.H
    internals.H = dispatcher
    try {
      latest = useHook()
    } finally {
      internals.H = prevH
    }
    const toRun = pendingEffects
    pendingEffects = []
    for (const eff of toRun) {
      effects[eff.idx]?.cleanup?.()
      effects[eff.idx] = { cleanup: eff.create(), deps: eff.deps }
    }
  }

  flush()
  return {
    get current() { return latest },
    unmount() {
      unmounted = true
      for (const eff of effects) eff?.cleanup?.()
    },
  }
}

const SAMPLE_OVERVIEW: HostHealthOverview = {
  ok: true,
  checkedAt: 1_760_000_000_000,
  watchState: "NOT_WATCHING",
  watchLabel: "未在值守",
  activeWatchPromised: false,
  onlineHostCount: 0,
  unknownHostCount: 1,
  offlineHostCount: 1,
  hosts: [
    {
      hostId: "host-local",
      displayName: "本机桌面",
      hostKind: "desktop_managed",
      locationLabel: "依赖此电脑和应用",
      authorized: true,
      hostHealthStatus: "OFFLINE",
      lastHeartbeatAt: 1_759_999_800_000,
    },
    {
      hostId: "host-srv",
      displayName: "研发服务器",
      hostKind: "remote_server",
      locationLabel: "由研发服务器运行",
      authorized: true,
      hostHealthStatus: "UNKNOWN",
      lastHeartbeatAt: 1_759_999_950_000,
    },
  ],
  schedules: [
    {
      scheduleId: "sched-ro",
      name: "每日代码巡检",
      intervalMs: 3_600_000,
      cronExpr: "0 * * * *",
      scheduleEnabledStatus: "ENABLED",
      hostHealthStatus: "OFFLINE",
      lastRunStatus: "CATCH_UP_ONCE",
      assignedHostId: "host-local",
      hostKind: "desktop_managed",
      hostLocationLabel: "未在值守",
      lastHeartbeatAt: 1_759_999_800_000,
      hostLeaseEpoch: 2,
      lastScheduledTickAt: 1_759_996_400_000,
      missedRunPolicy: "CATCH_UP_ONCE",
      writeCapable: false,
      activeRunId: null,
      runHistoryCount: 4,
    },
    {
      scheduleId: "sched-rw",
      name: "夜间自动发布",
      intervalMs: 86_400_000,
      cronExpr: "0 2 * * *",
      scheduleEnabledStatus: "PAUSED",
      hostHealthStatus: "UNKNOWN",
      lastRunStatus: "MISSED_WRITE_SKIPPED",
      assignedHostId: "host-srv",
      hostKind: "remote_server",
      hostLocationLabel: "由研发服务器运行",
      lastHeartbeatAt: 1_759_999_950_000,
      hostLeaseEpoch: 1,
      lastScheduledTickAt: 1_759_913_600_000,
      missedRunPolicy: "MARK_MISSED",
      writeCapable: true,
      activeRunId: null,
      runHistoryCount: 2,
    },
  ],
}

const SAMPLE_CONFIG: HostLifecycleConfig = {
  mode: "standalone_local_service",
  platform: "windows",
  tokenPath: "~/.ai4j/daemon.token",
  lockPath: "~/.ai4j/daemon.lock.json",
  supportedModes: ["desktop_managed", "standalone_local_service"],
  neverPassesNoAuth: true,
  descriptorPreview: {
    platform: "windows",
    fileName: "ai4j-studio-daemon-task.xml",
    filePath: "~/.ai4j/service/ai4j-studio-daemon-task.xml",
    content: "<Task />",
    installCommand: "powershell -ExecutionPolicy Bypass -File install-ai4j-standalone-service.ps1",
    uninstallCommand: "Unregister-ScheduledTask -TaskName 'AI4J-Studio-Standalone-Daemon' -Confirm:$false",
    neverPassesNoAuth: true,
  },
}

describe("W15 host lifecycle, token handshake, and 3-status governance UI", () => {
  test("locale bundles keep 1:1 keys, zero D22 %, ETA, or pricing, and clean CJK punctuation", () => {
    const zhKeys = Object.keys(HOST_LIFECYCLE_ZH).sort()
    const enKeys = Object.keys(HOST_LIFECYCLE_EN).sort()
    expect(zhKeys).toEqual(enKeys)

    const allStrings = [...Object.values(HOST_LIFECYCLE_ZH), ...Object.values(HOST_LIFECYCLE_EN)]
    for (const val of allStrings) {
      expect(val).not.toContain("%")
      expect(val).not.toMatch(/\bETA\b|\$\d/)
      expect(val).not.toContain("!")
    }
    expect(HOST_LIFECYCLE_ZH.locDesktopManaged).toBe("依赖此电脑和应用")
    expect(HOST_LIFECYCLE_ZH.locStandaloneService).toBe("本机独立服务")
    expect(HOST_LIFECYCLE_ZH.locRemoteServer).toBe("由研发服务器运行")
    expect(HOST_LIFECYCLE_ZH.locNotWatching).toBe("未在值守")
  })

  test("HostLifecyclePanel renders 3 distinct status badges, NOT_WATCHING, descriptor, and uses only design tokens", () => {
    const stubClient = {
      request: async () => SAMPLE_OVERVIEW,
    } as unknown as DesktopDaemonClient

    const html = renderToStaticMarkup(
      <HostLifecyclePanel
        client={stubClient}
        connected
        activeLocale="zh-CN"
        initialOverview={SAMPLE_OVERVIEW}
        initialLifecycleConfig={SAMPLE_CONFIG}
      />,
    )

    expect(html).toContain("data-testid=\"host-lifecycle-panel\"")
    expect(html).toContain("data-testid=\"host-watch-state-badge\"")
    expect(html).toContain("空闲")
    expect(html).not.toContain("强制随机令牌")
    expect(html).toContain("随桌面托盘运行")
    expect(html).toContain("安装为系统服务")
    // Standalone service mode displays OS service descriptor; desktop tray mode hides it
    expect(html).toContain("ai4j-studio-daemon-task.xml")

    const trayHtml = renderToStaticMarkup(
      <HostLifecyclePanel
        client={stubClient}
        connected
        activeLocale="zh-CN"
        initialOverview={SAMPLE_OVERVIEW}
        initialLifecycleConfig={{ ...SAMPLE_CONFIG, mode: "desktop_managed" }}
      />,
    )
    expect(trayHtml).not.toContain("ai4j-studio-daemon-task.xml")

    // Three separate status badges per schedule
    expect(html).toContain("data-testid=\"badge-enabled-sched-ro\"")
    expect(html).toContain("data-testid=\"badge-health-sched-ro\"")
    expect(html).toContain("data-testid=\"badge-lastrun-sched-ro\"")
    expect(html).toContain("已补跑一次")
    expect(html).toContain("写操作已跳过")
    expect(html).toContain("由研发服务器运行")

    // Verify HostLifecyclePanel.tsx uses Graphite tokens.css variables (no raw hex color literals)
    const src = readFileSync(resolve(import.meta.dir, "../src/components/settings/HostLifecyclePanel.tsx"), "utf8")
    expect(src).not.toMatch(/#[0-9a-fA-F]{3,8}\b/)
  })

  test("HostLifecyclePanel is live-mounted inside SettingsView when host rail page is selected (both legacy 'host' and SETTINGS_HOST_ID)", () => {
    const stubClient = {
      getRemoteStatus: async () => null,
      request: async () => SAMPLE_OVERVIEW,
    } as unknown as DesktopDaemonClient

    for (const initialSection of ["host", "__host__"]) {
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SettingsView
            client={stubClient}
            connected
            settings={{ revision: 1, sections: [], values: {} }}
            initialSection={initialSection}
            onUpdateSection={async () => {}}
          />
        </I18nextProvider>,
      )

      expect(html).toContain("data-testid=\"settings-system-panel\"")
      expect(html).toContain("data-testid=\"host-lifecycle-panel\"")
      expect(html).toContain("data-testid=\"settings-nav-__host__\"")
    }
  })

  test("HTTP 401 mismatch detection and standalone vs desktop_managed quit impact summary", async () => {
    expect(isDaemonAuthMismatchError(new HttpStatusError(401, "Missing or invalid authorization token"))).toBe(true)
    expect(isDaemonAuthMismatchError(new Error("HTTP 401 Unauthorized"))).toBe(true)
    expect(isDaemonAuthMismatchError(new HttpStatusError(500, "Internal Server Error"))).toBe(false)

    const mockClient = {
      request: async () => ({
        activeRunCount: 2,
        enabledScheduleCount: 3,
        impactedSchedules: [
          { id: "sched-1", name: "巡检", activeRun: true, hostLocation: "desktop_managed" },
        ],
      }),
    } as unknown as DesktopDaemonClient

    const standaloneQuit = await fetchQuitImpactSummary(mockClient, "standalone_local_service")
    expect(standaloneQuit.willKillDaemon).toBe(false)
    expect(standaloneQuit.recommendedAction).toBe("safe_quit_detached")

    const desktopQuit = await fetchQuitImpactSummary(mockClient, "desktop_managed")
    expect(desktopQuit.willKillDaemon).toBe(true)
    expect(desktopQuit.activeRunCount).toBe(2)
    expect(desktopQuit.recommendedAction).toBe("hide_to_tray")
  })

  test("useDaemonConnection performs standalone lockfile token handshake and surfaces HTTP 401 mismatch cleanly", async () => {
    const targetsSet: Array<{ url: string | null; token?: string }> = []
    let failFirstWith401 = true
    const mockClient = {
      getWorkspace: () => "/repo",
      getTarget: () => ({ baseUrl: "http://127.0.0.1:18080", isLocal: true }),
      setTarget: (url: string | null, token?: string) => {
        targetsSet.push({ url, token })
      },
      setDeviceToken: (token: string | null) => {
        targetsSet.push({ url: "device", token: token ?? undefined })
      },
      hasPairedDeviceToken: () => false,
      ensureTauriDaemonReady: async () => "http://127.0.0.1:18080",
      initialize: async () => {
        if (failFirstWith401) {
          failFirstWith401 = false
          throw new HttpStatusError(401, "Missing or invalid authorization token")
        }
        return {
          config: { configured: true, provider: "openai", protocol: "chat", model: "gpt-5", baseUrl: "" },
          session: {
            workspace: "/repo", workspaceName: "repo", sessionId: "sess-w15", mode: "standard",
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
      subscribeEvents: () => () => {},
    } as unknown as DesktopDaemonClient

    const prevWindow = (globalThis as unknown as { window?: unknown }).window
    ;(globalThis as unknown as { window?: unknown }).window = {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
      location: { href: "http://127.0.0.1:18080/" },
      history: { state: null, replaceState: () => {} },
    }
    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async (cmd: string) => {
        if (cmd === "discover_standalone_daemon_lock") {
          return {
            found: true,
            alive: true,
            healthy: true,
            stalePidCleaned: false,
            upgradeRequired: false,
            lock: {
              url: "http://127.0.0.1:18080",
              port: 18080,
              pid: 4242,
              mode: "standalone_local_service",
              tokenPath: "~/.ai4j/daemon.token",
              startedAt: 1_760_000_000_000,
              version: "0.1.1",
            },
            authToken: "a".repeat(64),
            tokenPath: "~/.ai4j/daemon.token",
            lockPath: "~/.ai4j/daemon.lock.json",
          } as never
        }
        return null as never
      },
    })

    try {
      const slotRegistry = new UiSlotRegistry()
      const noopT = ((k: string) => k) as Parameters<typeof useDaemonConnection>[0]["t"]
      const runner = createHookRunner(() => {
        const session = useAppSessionState(mockClient, slotRegistry)
        const handleSseEventRef = useRef(() => {})
        const hydrateA2uiFromResumeTurns = useCallback(() => {}, [])
        const onResetAuxState = useCallback(() => {}, [])
        const setRightDockOpen = useCallback(() => {}, [])
        const showToast = useCallback(() => {}, [])
        return useDaemonConnection({
          client: mockClient, t: noopT, slotRegistry, session, handleSseEventRef,
          hydrateA2uiFromResumeTurns, onResetAuxState, setRightDockOpen, showToast,
        })
      })

      await new Promise((r) => setTimeout(r, 40))
      expect(targetsSet.length).toBeGreaterThanOrEqual(1)
      expect(targetsSet[0]?.token).toBe("a".repeat(64))
      expect(runner.current.hostLifecycleMode).toBe("standalone_local_service")
      expect(runner.current.authMismatch?.status).toBe(401)
      expect(runner.current.connected).toBe(false)

      await runner.current.recoverTokenHandshake()
      await new Promise((r) => setTimeout(r, 40))
      expect(runner.current.authMismatch).toBeNull()
      expect(runner.current.connected).toBe(true)
      runner.unmount()
    } finally {
      resetTauriBridgeForTests()
      ;(globalThis as unknown as { window?: unknown }).window = prevWindow
    }
  })

  test("F1: remote node target (isLocal: false) and explicit manualToken are never clobbered by local Tauri handshake", async () => {
    const targetsSet: Array<{ url: string | null; token?: string }> = []
    const deviceTokensSet: Array<string | null> = []
    const remoteClient = {
      getWorkspace: () => "/remote-repo",
      getTarget: () => ({ baseUrl: "https://center.company.example", isLocal: false }),
      setTarget: (url: string | null, token?: string) => { targetsSet.push({ url, token }) },
      setDeviceToken: (token: string | null) => { deviceTokensSet.push(token) },
      hasPairedDeviceToken: () => false,
      ensureTauriDaemonReady: async () => "http://127.0.0.1:18080",
      initialize: async () => ({
        config: { configured: true, provider: "openai", protocol: "chat", model: "gpt-5", baseUrl: "" },
        session: {
          workspace: "/remote-repo", workspaceName: "remote", sessionId: "sess-remote", mode: "standard",
          busy: false, configured: true, provider: "openai", protocol: "chat", model: "gpt-5",
          contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [],
        },
      }),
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
      subscribeEvents: () => () => {},
    } as unknown as DesktopDaemonClient

    const prevWindow = (globalThis as unknown as { window?: unknown }).window
    ;(globalThis as unknown as { window?: unknown }).window = {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
      location: { href: "http://127.0.0.1:18080/" },
      history: { state: null, replaceState: () => {} },
    }
    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async (cmd: string) => {
        if (cmd === "discover_standalone_daemon_lock") {
          return {
            found: true, alive: true, healthy: true, stalePidCleaned: false, upgradeRequired: false,
            lock: { url: "http://127.0.0.1:18080", port: 18080, pid: 4242, mode: "standalone_local_service", tokenPath: "~/.ai4j/daemon.token", startedAt: 1, version: "0.1.1" },
            authToken: "local-lock-token-should-not-overwrite",
            tokenPath: "~/.ai4j/daemon.token", lockPath: "~/.ai4j/daemon.lock.json",
          } as never
        }
        return null as never
      },
    })

    try {
      // 1. Remote target (isLocal: false) must NEVER be overwritten to 127.0.0.1
      const slotRegistry = new UiSlotRegistry()
      const noopT = ((k: string) => k) as Parameters<typeof useDaemonConnection>[0]["t"]
      const runner = createHookRunner(() => {
        const session = useAppSessionState(remoteClient, slotRegistry)
        const handleSseEventRef = useRef(() => {})
        const hydrateA2uiFromResumeTurns = useCallback(() => {}, [])
        const onResetAuxState = useCallback(() => {}, [])
        const setRightDockOpen = useCallback(() => {}, [])
        const showToast = useCallback(() => {}, [])
        return useDaemonConnection({
          client: remoteClient, t: noopT, slotRegistry, session, handleSseEventRef,
          hydrateA2uiFromResumeTurns, onResetAuxState, setRightDockOpen, showToast,
        })
      })
      await new Promise((r) => setTimeout(r, 40))
      expect(targetsSet).toEqual([])
      expect(runner.current.connected).toBe(true)

      // 2. Manual token on remote node updates remote target, never 127.0.0.1
      await runner.current.recoverTokenHandshake("manual-remote-token-999")
      await new Promise((r) => setTimeout(r, 40))
      expect(targetsSet).toEqual([{ url: "https://center.company.example", token: "manual-remote-token-999" }])
      runner.unmount()

      // 3. Explicit manual token on local target is preserved across connectDaemon() (not clobbered by lockfile token)
      const localTargets: Array<{ url: string | null; token?: string }> = []
      const localDeviceTokens: Array<string | null> = []
      const localClient = {
        ...remoteClient,
        getTarget: () => ({ baseUrl: "http://127.0.0.1:18080", isLocal: true }),
        setTarget: (url: string | null, token?: string) => { localTargets.push({ url, token }) },
        setDeviceToken: (token: string | null) => { localDeviceTokens.push(token) },
      } as unknown as DesktopDaemonClient
      const runner2 = createHookRunner(() => {
        const session = useAppSessionState(localClient, slotRegistry)
        const handleSseEventRef = useRef(() => {})
        const hydrateA2uiFromResumeTurns = useCallback(() => {}, [])
        const onResetAuxState = useCallback(() => {}, [])
        const setRightDockOpen = useCallback(() => {}, [])
        const showToast = useCallback(() => {}, [])
        return useDaemonConnection({
          client: localClient, t: noopT, slotRegistry, session, handleSseEventRef,
          hydrateA2uiFromResumeTurns, onResetAuxState, setRightDockOpen, showToast,
        })
      })
      await new Promise((r) => setTimeout(r, 40))
      localTargets.length = 0
      await runner2.current.recoverTokenHandshake("explicit-manual-local-token")
      await new Promise((r) => setTimeout(r, 40))
      expect(localDeviceTokens).toEqual(["explicit-manual-local-token"])
      expect(localTargets).toEqual([])
      runner2.unmount()
    } finally {
      resetTauriBridgeForTests()
      ;(globalThis as unknown as { window?: unknown }).window = prevWindow
    }
  })

  test("F5 & Polish: EN locale has zero mixed CJK punctuation, re-handshake syncs local token, and Tauri hide/quit IPC works", async () => {
    const stubClient = { request: async () => SAMPLE_OVERVIEW } as unknown as DesktopDaemonClient
    const enHtml = renderToStaticMarkup(
      <HostLifecyclePanel
        client={stubClient}
        connected
        activeLocale="en"
        initialOverview={SAMPLE_OVERVIEW}
        initialLifecycleConfig={SAMPLE_CONFIG}
      />,
    )
    expect(enHtml).toContain("Schedule: Enabled")
    expect(enHtml).toContain("Host health: Offline")
    expect(enHtml).toContain("Last run: Caught up once")
    expect(enHtml).not.toContain("Schedule：")
    expect(enHtml).not.toContain("Heartbeat：")

    const enQuit = await fetchQuitImpactSummary(
      { request: async () => ({ activeRunCount: 1, enabledScheduleCount: 2, impactedSchedules: [] }) } as unknown as DesktopDaemonClient,
      "desktop_managed",
      "en",
    )
    expect(enQuit.summaryMessage).toContain("Full quit will stop 1 active run(s)")

    const invoked: string[] = []
    const synced: Array<{ url: string | null; token?: string }> = []
    const prevWindow = (globalThis as unknown as { window?: unknown }).window
    ;(globalThis as unknown as { window?: unknown }).window = {}
    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async (cmd: string) => {
        invoked.push(cmd)
        if (cmd === "discover_standalone_daemon_lock") {
          return {
            found: true, alive: true, healthy: true, stalePidCleaned: false, upgradeRequired: false,
            lock: { url: "http://127.0.0.1:18080", port: 18080, pid: 100, mode: "standalone_local_service", tokenPath: "~/.ai4j/daemon.token", startedAt: 1, version: "0.1.1" },
            authToken: "refreshed-tok-64",
            tokenPath: "~/.ai4j/daemon.token", lockPath: "~/.ai4j/daemon.lock.json",
          } as never
        }
        return null as never
      },
    })
    try {
      const mode = await syncLocalDaemonTokenHandshake({
        getTarget: () => ({ baseUrl: "http://127.0.0.1:18080", isLocal: true }),
        setTarget: (url, token) => { synced.push({ url, token }) },
      })
      expect(mode).toBe("standalone_local_service")
      expect(synced).toEqual([{ url: "http://127.0.0.1:18080", token: "refreshed-tok-64" }])
      expect(await invokeHideMainWindowToTray()).toBe(true)
      expect(await invokeConfirmFullQuit()).toBe(true)
      expect(invoked).toContain("hide_main_window_to_tray")
      expect(invoked).toContain("confirm_full_quit")
    } finally {
      resetTauriBridgeForTests()
      ;(globalThis as unknown as { window?: unknown }).window = prevWindow
    }
  })
})

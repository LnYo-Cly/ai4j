import { describe, expect, test } from "bun:test"
import React, { useCallback, useRef } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { CommandPaletteModal } from "@/components/CommandPaletteModal"
import { CreateWorkspaceModal } from "@/components/CreateWorkspaceModal"
import { EditWorkspaceModal } from "@/components/modals/EditWorkspaceModal"
import { SessionActionModals } from "@/components/modals/SessionActionModals"
import { ShortcutsModal } from "@/components/ShortcutsModal"
import { TooltipProvider } from "@/components/ui/tooltip"
import { useAppSessionState } from "@/hooks/useAppSessionState"
import { useDaemonConnection } from "@/hooks/useDaemonConnection"
import i18n from "@/i18n"
import { UiSlotRegistry } from "@/slots/UiSlotRegistry"

function createHookRunner<T>(useHook: () => T) {
  const internals = (React as unknown as { __CLIENT_INTERNALS_DO_NOT_USE_OR_WARN_USERS_THEY_CANNOT_UPGRADE: { H: unknown } }).__CLIENT_INTERNALS_DO_NOT_USE_OR_WARN_USERS_THEY_CANNOT_UPGRADE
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

describe("TP-M2-05 boot stability and closed modal non-occlusion", () => {
  test("useDaemonConnection finishes booting in one pass without re-looping on session state updates", async () => {
    let initCalls = 0
    let sseCalls = 0
    const mockClient = {
      getWorkspace: () => "/repo",
      getTarget: () => ({ baseUrl: "http://127.0.0.1:18080", isLocal: true }),
      hasPairedDeviceToken: () => false,
      ensureTauriDaemonReady: async () => {},
      initialize: async () => {
        initCalls += 1
        await new Promise((r) => setTimeout(r, 10))
        return {
          config: { configured: true, provider: "openai", protocol: "chat", model: "gpt-5", baseUrl: "" },
          session: { workspace: "/repo", workspaceName: "repo", sessionId: "sess-1", mode: "standard", busy: false, configured: true, provider: "openai", protocol: "chat", model: "gpt-5", contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [] },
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
      subscribeEvents: () => {
        sseCalls += 1
        return () => {}
      },
    } as unknown as DesktopDaemonClient
    const slotRegistry = new UiSlotRegistry()
    const noopT = ((k: string) => k) as Parameters<typeof useDaemonConnection>[0]["t"]

    const runner = createHookRunner(() => {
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
      return { session, daemon }
    })

    const initialConnectRef = runner.current.daemon.connectDaemon
    expect(runner.current.daemon.appBooting).toBe(true)

    await new Promise((r) => setTimeout(r, 60))

    expect(initCalls).toBe(1)
    expect(sseCalls).toBe(1)
    expect(runner.current.daemon.connected).toBe(true)
    expect(runner.current.daemon.appBooting).toBe(false)
    expect(runner.current.daemon.connectDaemon).toBe(initialConnectRef)

    runner.current.session.patchState({ model: "claude-sonnet-5-5" })
    await new Promise((r) => setTimeout(r, 30))

    expect(initCalls).toBe(1)
    expect(runner.current.daemon.connectDaemon).toBe(initialConnectRef)
    runner.unmount()
  })

  test("closed modals do not render fixed backdrop overlays that could occlude header controls", () => {
    const stubClient = { getTarget: () => ({ baseUrl: "http://127.0.0.1:18080", isLocal: true }) } as unknown as DesktopDaemonClient
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <CreateWorkspaceModal open={false} client={stubClient} onClose={() => {}} onCreated={() => {}} />
          <EditWorkspaceModal workspace={null} client={stubClient} onClose={() => {}} onSaved={() => {}} onRemoveWorkspace={async () => {}} />
          <ShortcutsModal open={false} isMac={false} onClose={() => {}} />
          <CommandPaletteModal
            open={false} onClose={() => {}} isMac={false} mode="standard" theme="light" sidebarOpen rightDockOpen={false}
            sessions={[]} activeSessionId={null} onNewSession={() => {}} onCompact={() => {}} onUndo={() => {}} onExportMarkdown={() => {}}
            onToggleTheme={() => {}} onToggleSidebar={() => {}} onToggleRightDock={() => {}} onOpenPreview={() => {}} onOpenShortcuts={() => {}}
            onNavigate={() => {}} onChangeMode={() => {}} onResumeSession={() => {}}
          />
          <SessionActionModals
            rewindDialogTarget={null} rewindMode="both" rewinding={false} onChangeRewindMode={() => {}} onCloseRewind={() => {}} onConfirmRewind={() => {}}
            forkDialogTarget={null} forkTitle="" forkCreateWorktree={false} forking={false} onChangeForkTitle={() => {}} onChangeForkWorktree={() => {}} onCloseFork={() => {}} onConfirmFork={() => {}}
            teamDisableConfirmOpen={false} onCloseTeamDisable={() => {}} onConfirmTeamDisable={() => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(html).not.toContain("fixed inset-0")
    expect(html).not.toContain("role=\"dialog\"")
  })
})

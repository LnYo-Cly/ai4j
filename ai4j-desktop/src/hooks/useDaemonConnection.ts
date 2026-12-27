import { interruptionForSession } from "@/lib/interruptedTurn"
import { useCallback, useEffect, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  fetchQuitImpactSummary,
  hasTauriIpc,
  invokeDiscoverStandaloneDaemonLock,
  invokeGetDaemonSessionToken,
  invokeRestartDaemon,
  isDaemonAuthMismatchError,
  type HostLifecycleMode,
  type QuitImpactSummary,
} from "@/api/hostLifecycleClient"
import { splitContextInjections } from "@/lib/contextInjections"
import { applyHarnessOverview, clearTimerRef, fetchAndSyncModelCatalog, readStorage, toErrMsg, useLatestRef } from "@/hooks/hookUtils"
import { RELOAD_SESSION_STORAGE_KEY, type AppSessionState } from "@/hooks/useAppSessionState"
import { normalizeTreeWorkspaceKey } from "@/hooks/useWorkspaceTreeSessions"
import { EMPTY_STATS } from "@/lib/demoData"
import { extractSessionPromptHistory, resetPromptHistory } from "@/lib/promptHistory"
import { mapResumeTurns } from "@/lib/sessionEventGuard"
import { detectClientDeviceName } from "@/lib/studioGuards"
import { extractCompactInfoFromRecord, hydrateTurnsFromTrajectory } from "@/lib/trajectoryHydrator"
import type { UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { SessionStats, TrajectoryEntry } from "@/types"

export interface DaemonReconnectInfo { attempt: number, delayMs: number, reason: string }
export interface DaemonAuthMismatchInfo { status: 401, message: string, tokenPath?: string, lockPath?: string }
export interface ConnectDaemonOptions { allowRestart?: boolean; freshSession?: boolean; skipAutoHydrate?: boolean }
export interface UseDaemonConnectionParams {
  client: DesktopDaemonClient, t: TFunction, slotRegistry: UiSlotRegistry, session: AppSessionState
  handleSseEventRef: MutableRefObject<(event: string, data: Record<string, unknown>) => void>
  hydrateA2uiFromResumeTurns: (turns: unknown) => void, onResetAuxState: () => void
  setRightDockOpen: Dispatch<SetStateAction<boolean>>, showToast: (msg: string) => void
}

const cleanInjectedText = (raw: string) => splitContextInjections(raw).cleanText

function readReloadSessionMarker(): { workspace: string; sessionId: string } | null {
  const raw = readStorage(RELOAD_SESSION_STORAGE_KEY, true)
  if (!raw) return null
  try {
    const parsed = JSON.parse(raw) as { workspace?: unknown; sessionId?: unknown }
    const sessionId = typeof parsed?.sessionId === "string" ? parsed.sessionId.trim() : ""
    const workspace = typeof parsed?.workspace === "string" ? parsed.workspace.trim() : ""
    return sessionId ? { workspace, sessionId } : null
  } catch {
    return null
  }
}

async function redeemPairingTokenIfPresent(client: DesktopDaemonClient, onPaired: (device: string) => void, onFail: (message: string) => void) {
  if (typeof window === "undefined" || !window.location?.href) return
  const url = new URL(window.location.href)
  const pairToken = (url.searchParams.get("pair") || "").trim()
  if (!pairToken) return
  url.searchParams.delete("pair")
  window.history.replaceState(window.history.state, document.title, `${url.pathname}${url.search}${url.hash}`)
  try {
    const res = await client.redeemRemotePairing({ pairingToken: pairToken, deviceName: detectClientDeviceName(), userAgent: typeof navigator !== "undefined" ? navigator.userAgent : undefined })
    if (res?.deviceToken) {
      client.setDeviceToken(res.deviceToken)
      onPaired(res.deviceName || detectClientDeviceName())
    }
  } catch (err) { onFail(toErrMsg(err)) }
}

function applyTrajectoryPayload(traj: { entries?: TrajectoryEntry[], stats?: SessionStats } | null, session: Pick<AppSessionState, "patchState" | "set">) {
  if (!traj) return []
  const entries = traj.entries || []
  const hydrated = hydrateTurnsFromTrajectory(entries)
  session.patchState({ trajectory: entries, ...(traj.stats ? { stats: traj.stats } : {}) })
  if (hydrated.length > 0) session.set.setTurns((prev) => (prev.length === 0 ? hydrated : prev))
  return hydrated
}

export function useDaemonConnection(p: UseDaemonConnectionParams) {
  const { client, t, slotRegistry, session, handleSseEventRef, hydrateA2uiFromResumeTurns, setRightDockOpen, showToast } = p
  const { streamingStore, refs, set, patchState, applyPlugins, applySnapshot, flushAllStreamingToTurns } = session
  const [connected, setConnected] = useState(false)
  const [appBooting, setAppBooting] = useState(true)
  const [connectError, setConnectError] = useState<string | null>(null)
  const [daemonReconnect, setDaemonReconnect] = useState<DaemonReconnectInfo | null>(null)
  const [authMismatch, setAuthMismatch] = useState<DaemonAuthMismatchInfo | null>(null)
  const [hostLifecycleMode, setHostLifecycleMode] = useState<HostLifecycleMode>("desktop_managed")
  const [quitImpact, setQuitImpact] = useState<QuitImpactSummary | null>(null)
  const [hasPairedDeviceToken, setHasPairedDeviceToken] = useState(() => client.hasPairedDeviceToken())
  const hostLifecycleModeRef = useLatestRef(hostLifecycleMode)
  const manualTokenOverrideRef = useRef<string | null>(null)
  const hasConnectedOnceRef = useRef(false)
  const sseRecoveryInFlightRef = useRef(false)
  const connectDaemonRef = useRef<(opts?: ConnectDaemonOptions) => Promise<void>>(async () => {})
  const bootReconnectTimerRef = useRef<number | null>(null)
  const bootReconnectAttemptRef = useRef(0)
  const unsubSseRef = useRef<(() => void) | null>(null)
  const pairBootstrapDoneRef = useRef(false)
  const onResetAuxStateRef = useLatestRef(p.onResetAuxState)
  const tRef = useRef(t)
  tRef.current = t

  const handleDisablePlugin = useCallback((pluginId: string) => {
    slotRegistry.disposeOwner(`plugin:${pluginId}`)
    if (!connected) return showToast(t("appWave3.pluginSlotDisabled", { id: pluginId }))
    void client.togglePlugin(pluginId, false).then((payload) => {
      applyPlugins(payload)
      showToast(t("appWave3.pluginDisabled", { id: pluginId }))
    }).catch(() => showToast(t("appWave3.pluginSlotIsolated", { id: pluginId })))
  }, [applyPlugins, client, connected, showToast, slotRegistry, t])
  const resetWorkspaceScopedState = useCallback((nextWorkspacePath?: string | null, nextWorkspaceName?: string) => {
    refs.sessionDataEpochRef.current += 1
    streamingStore.resetEpoch()
    unsubSseRef.current?.()
    unsubSseRef.current = null
    refs.pendingOptRef.current = null
    refs.activeSessionIdRef.current = null
    patchState({
      ...(nextWorkspacePath !== undefined ? { activeWorkspacePath: nextWorkspacePath } : {}),
      ...(nextWorkspaceName ? { rawWorkspaceName: nextWorkspaceName } : {}),
      activeWorkspaceAdditionalFolders: [], sessions: [], sessionsLoading: true, activeSessionId: null,
      turns: [], trajectory: [], stats: EMPTY_STATS, todos: [], files: [], approvals: [], questions: [],
      deliverables: [], selectedDeliverable: null, queuedPrompts: [], jobs: { jobs: [], runningCount: 0, totalCount: 0 },
      teamBoard: null, agentsSnapshot: null, activeGoal: null, harnessOverview: null, skills: [], busy: false, compacting: false,
    })
    resetPromptHistory(refs.promptHistoryStateRef.current)
    onResetAuxStateRef.current()
  }, [onResetAuxStateRef, patchState, refs, streamingStore])
  const refreshHarnessOverview = useCallback(async () => {
    if (!connected) return
    set.setHarnessLoading(true)
    try { set.setHarnessOverview(await client.getHarnessOverview()) } catch { /* ignore */ } finally { set.setHarnessLoading(false) }
  }, [client, connected, set])

  const applyTauriAuth = useCallback((url: string, tok: string) => {
    if (typeof client.setTauriSessionAuth === "function") client.setTauriSessionAuth(url, tok)
    else client.setTarget?.(url, tok)
  }, [client])

  const syncTauriDaemonAuth = useCallback(async (allowRestart: boolean): Promise<{ changed: boolean; restarted: boolean }> => {
    if (!hasTauriIpc() || client.getTarget?.().isLocal === false || manualTokenOverrideRef.current) {
      return { changed: false, restarted: false }
    }
    const prevUrl = (client.getTarget?.().baseUrl ?? "").trim()
    const prevToken = (client.getAuthToken?.() ?? "").trim()
    const applyIfPresent = (url?: string | null, token?: string | null): boolean => {
      const nextUrl = (url ?? "").trim()
      const nextToken = (token ?? "").trim()
      if (!nextUrl) return false
      if (nextToken || nextUrl !== prevUrl) applyTauriAuth(nextUrl, nextToken)
      return nextUrl !== prevUrl || (Boolean(nextToken) && nextToken !== prevToken)
    }
    const discovered = await invokeDiscoverStandaloneDaemonLock()
    if (discovered?.found && discovered.alive && discovered.healthy && discovered.lock?.url && discovered.authToken) {
      setHostLifecycleMode(discovered.lock.mode)
      return { changed: applyIfPresent(discovered.lock.url, discovered.authToken), restarted: false }
    }
    const sessionAuth = await invokeGetDaemonSessionToken()
    if (sessionAuth?.lifecycleMode) setHostLifecycleMode(sessionAuth.lifecycleMode)
    if (allowRestart && sessionAuth && sessionAuth.running === false) {
      const restarted = await invokeRestartDaemon().catch(() => null)
      if (restarted?.lifecycleMode) setHostLifecycleMode(restarted.lifecycleMode)
      if (restarted?.url) {
        return { changed: applyIfPresent(restarted.url, restarted.authToken), restarted: true }
      }
    }
    if (sessionAuth?.url && sessionAuth.authToken) {
      return { changed: applyIfPresent(sessionAuth.url, sessionAuth.authToken), restarted: false }
    }
    return { changed: false, restarted: false }
  }, [applyTauriAuth, client])

  const connectDaemon = useCallback(async (opts?: ConnectDaemonOptions) => {
    const epoch = ++refs.connectEpochRef.current
    const isStale = () => refs.connectEpochRef.current !== epoch
    const isColdBoot = !hasConnectedOnceRef.current
    clearTimerRef(bootReconnectTimerRef)
    unsubSseRef.current?.()
    unsubSseRef.current = null
    setConnectError(null)
    const stableSession = { streamingStore, refs, set, patchState, applySnapshot }
    const shouldAutoRestart = Boolean(opts?.allowRestart || hasConnectedOnceRef.current || bootReconnectAttemptRef.current > 0)
    try {
      if (!pairBootstrapDoneRef.current) {
        pairBootstrapDoneRef.current = true
        await redeemPairingTokenIfPresent(client, (device) => {
          setHasPairedDeviceToken(true)
          showToast(tRef.current("mobile.pairingSuccess", { device }))
        }, (message) => showToast(tRef.current("mobile.pairingFailed", { message })))
      }
      if (shouldAutoRestart) {
        await syncTauriDaemonAuth(true)
      }
      await client.ensureTauriDaemonReady()
      await syncTauriDaemonAuth(shouldAutoRestart)
      const [init, sessList] = await Promise.all([client.initialize(), client.listSessions().catch(() => [])])
      if (isStale()) return
      hasConnectedOnceRef.current = true
      bootReconnectAttemptRef.current = 0
      setAuthMismatch(null)
      setConnected(true)
      setDaemonReconnect(null)
      const marker = interruptionForSession(init.session?.sessionId, init.session?.interruptedTurn ?? init.interruptedTurn)
      const hasLiveRun = Boolean(init.session?.busy || (marker && !opts?.freshSession && !refs.explicitNewSessionRef.current))
      const reloadMarker = isColdBoot ? readReloadSessionMarker() : null
      const resolvedWsKey = normalizeTreeWorkspaceKey(init.session?.workspace ?? client.getWorkspace())
      const isSameWindowReload = Boolean(
        reloadMarker
        && (!reloadMarker.workspace || !resolvedWsKey || reloadMarker.workspace === resolvedWsKey),
      )
      const startCleanWorkspace = !opts?.skipAutoHydrate && !hasLiveRun && Boolean(
        (isColdBoot && !isSameWindowReload) || opts?.freshSession || refs.explicitNewSessionRef.current,
      )
      const initialSnap = startCleanWorkspace || opts?.skipAutoHydrate ? { ...init.session, sessionId: null, interruptedTurn: null } : { ...init.session, interruptedTurn: marker }
      patchState({ config: init.config, sessions: sessList, sessionsLoading: false })
      applySnapshot(initialSnap)
      if (init.config?.baseUrl?.trim()) {
        void fetchAndSyncModelCatalog(client, init.config.provider, init.config.baseUrl.trim(), init.session?.model || init.config?.model, stableSession, isStale, init.config.activeProfile)
          .then((m) => { if (m?.contextWindow && m.contextWindow > 0) set.setStats((prev) => ({ ...prev, contextLimit: m.contextWindow! })) }).catch(() => {})
      }
      const [wsList, trajPayload, settingsPayload] = await Promise.all([
        client.listWorkspaces().catch(() => []),
        startCleanWorkspace || opts?.skipAutoHydrate ? Promise.resolve(null) : client.getTrajectory().catch(() => null),
        client.getSettings().catch(() => null),
      ])
      if (isStale()) return
      patchState({ workspaces: wsList, ...(settingsPayload ? { settings: settingsPayload } : {}) })
      if (settingsPayload?.values?.general?.autoOpenRightbar) setRightDockOpen(true)
      if (startCleanWorkspace) {
        refs.activeSessionIdRef.current = null
        patchState({ activeSessionId: null, turns: [], trajectory: [], deliverables: [], selectedDeliverable: null })
        resetPromptHistory(refs.promptHistoryStateRef.current)
        if ((init.session?.sessionId || "").trim() && typeof client.clearSession === "function") {
          void client.clearSession().catch(() => {})
        }
      } else if (!opts?.skipAutoHydrate) {
        const hydrated = applyTrajectoryPayload(trajPayload, stableSession)
        resetPromptHistory(refs.promptHistoryStateRef.current, trajPayload ? extractSessionPromptHistory(hydrated, cleanInjectedText) : undefined)
        const activeSid = (init.session?.sessionId || "").trim()
        if (!refs.explicitNewSessionRef.current && !hydrated.length && activeSid && sessList.some((s) => s.sessionId === activeSid)) {
          try {
            const resumed = await client.resumeSession(activeSid)
            if (isStale()) return
            const mapped = mapResumeTurns(resumed.turns, extractCompactInfoFromRecord)
            if (mapped.length > 0) {
              hydrateA2uiFromResumeTurns(resumed.turns)
              patchState({ turns: mapped })
              resetPromptHistory(refs.promptHistoryStateRef.current, extractSessionPromptHistory(mapped, cleanInjectedText))
            }
          } catch { /* fallback */ }
        }
      }
      setAppBooting(false)
      void Promise.all([
        client.listPlugins().catch(() => null), client.listPluginRegistries().catch(() => null),
        client.getHarnessOverview().catch(() => null), client.getMcpGateway().catch(() => null),
        client.getSkills().catch(() => []), client.listCheckpoints().catch(() => null),
      ]).then(([plugPayload, regPayload, hOverview, mcpPayload, skillsList, cpPayload]) => {
        if (isStale()) return
        patchState({
          skills: skillsList, ...(cpPayload ? { canRedo: Boolean(cpPayload.canRedo) } : {}),
          ...(regPayload ? { registrySources: regPayload.sources ?? [], registryCatalog: regPayload.catalog ?? [] } : {}),
          ...(mcpPayload ? { mcpGateway: mcpPayload } : {}),
        })
        if (plugPayload) applyPlugins(plugPayload)
        if (hOverview) applyHarnessOverview(hOverview, stableSession)
      })
      const onLiveSse = <A extends unknown[]>(fn: (...args: A) => void) => (...args: A) => {
        if (isStale()) return
        flushAllStreamingToTurns()
        fn(...args)
      }
      unsubSseRef.current = client.subscribeEvents(
        (ev) => { if (!isStale()) handleSseEventRef.current(ev.event, ev.data) },
        onLiveSse((err: Error) => {
          setConnected(false)
          setConnectError(err.message)
        }),
        onLiveSse(() => {
          setConnected(true)
          setConnectError(null)
          setDaemonReconnect(null)
          showToast(tRef.current("appWave3.reconnectedDaemon"))
          const seqAtReconnect = refs.liveStatusSeqRef.current
          void Promise.all([client.getSession().catch(() => null), client.getTrajectory().catch(() => null), client.getHarnessOverview().catch(() => null)])
            .then(([snap, traj, ov]) => {
              if (isStale()) return
              if (snap) applySnapshot(snap, { syncBusy: refs.liveStatusSeqRef.current === seqAtReconnect })
              applyTrajectoryPayload(traj, stableSession)
              if (ov) applyHarnessOverview(ov, stableSession)
            })
        }),
        onLiveSse((info: DaemonReconnectInfo) => {
          setConnected(false)
          setDaemonReconnect(info)
          if (
            !sseRecoveryInFlightRef.current
            && hasTauriIpc()
            && client.getTarget?.().isLocal !== false
            && !manualTokenOverrideRef.current
          ) {
            sseRecoveryInFlightRef.current = true
            void syncTauriDaemonAuth(true)
              .then(({ changed, restarted }) => {
                if (isStale()) return
                if (changed || restarted) void connectDaemonRef.current({ allowRestart: false })
              })
              .catch(() => {})
              .finally(() => {
                sseRecoveryInFlightRef.current = false
              })
          }
        }),
      )
    } catch (err) {
      if (isStale()) return
      setAppBooting(false)
      set.setSessionsLoading(false)
      setConnected(false)
      const reason = toErrMsg(err)
      setConnectError(reason)
      if (isDaemonAuthMismatchError(err)) {
        const discovered = hasTauriIpc() ? await invokeDiscoverStandaloneDaemonLock() : null
        setAuthMismatch({
          status: 401,
          message: reason,
          tokenPath: discovered?.tokenPath,
          lockPath: discovered?.lockPath,
        })
        setDaemonReconnect(null)
        return
      }
      setAuthMismatch(null)
      const attempt = ++bootReconnectAttemptRef.current
      const delayMs = Math.min(10000, 1500 * Math.pow(2, Math.min(3, attempt - 1)))
      setDaemonReconnect({ attempt, delayMs, reason })
      bootReconnectTimerRef.current = window.setTimeout(() => {
        bootReconnectTimerRef.current = null
        void connectDaemon({ allowRestart: true })
      }, delayMs)
    }
  }, [applyPlugins, applySnapshot, client, flushAllStreamingToTurns, handleSseEventRef, hydrateA2uiFromResumeTurns, patchState, refs, set, setRightDockOpen, showToast, streamingStore, syncTauriDaemonAuth])
  connectDaemonRef.current = connectDaemon

  const recoverTokenHandshake = useCallback(async (manualToken?: string) => {
    const trimmed = manualToken?.trim()
    const target = client.getTarget?.()
    const isLocalTarget = target?.isLocal !== false
    if (trimmed) {
      manualTokenOverrideRef.current = trimmed
      if (isLocalTarget) {
        client.setDeviceToken?.(trimmed)
      } else if (target?.baseUrl) {
        client.setTarget?.(target.baseUrl, trimmed)
      }
      setAuthMismatch(null)
      await connectDaemon()
      return
    }
    manualTokenOverrideRef.current = null
    if (hasTauriIpc() && isLocalTarget) {
      const applyTauriAuth = (url: string, tok: string) => {
        if (typeof client.setTauriSessionAuth === "function") client.setTauriSessionAuth(url, tok)
        else client.setTarget?.(url, tok)
      }
      const discovered = await invokeDiscoverStandaloneDaemonLock()
      if (discovered?.lock?.url && discovered.authToken) {
        applyTauriAuth(discovered.lock.url, discovered.authToken)
        setHostLifecycleMode(discovered.lock.mode)
      } else {
        const sessionAuth = await invokeGetDaemonSessionToken()
        if (sessionAuth?.url && sessionAuth.authToken) {
          applyTauriAuth(sessionAuth.url, sessionAuth.authToken)
        }
      }
    }
    setAuthMismatch(null)
    await connectDaemon()
  }, [client, connectDaemon])

  const refreshQuitImpactSummary = useCallback(async () => {
    const summary = await fetchQuitImpactSummary(client, hostLifecycleModeRef.current)
    setQuitImpact(summary)
    return summary
  }, [client, hostLifecycleModeRef])

  useEffect(() => {
    void connectDaemon()
    return () => {
      clearTimerRef(bootReconnectTimerRef)
      streamingStore.resetEpoch()
      unsubSseRef.current?.()
    }
  }, [connectDaemon, streamingStore])
  return {
    connected, appBooting, connectError, daemonReconnect, authMismatch, hostLifecycleMode, quitImpact,
    hasPairedDeviceToken, handleDisablePlugin, resetWorkspaceScopedState, refreshHarnessOverview,
    connectDaemon, recoverTokenHandshake, refreshQuitImpactSummary,
  }
}

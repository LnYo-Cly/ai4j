import { useCallback, useEffect, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { splitContextInjections } from "@/components/ai/AgentBlocks"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import { EMPTY_STATS } from "@/lib/demoData"
import { extractSessionPromptHistory, resetPromptHistory } from "@/lib/promptHistory"
import { mapResumeTurns, mergeHydratedAndLiveTurns } from "@/lib/sessionEventGuard"
import { detectClientDeviceName } from "@/lib/studioGuards"
import { extractCompactInfoFromRecord, findModelDescriptor, hydrateTurnsFromTrajectory } from "@/lib/trajectoryHydrator"
import type { UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { SessionListItem } from "@/types"

export interface DaemonReconnectInfo {
  attempt: number
  delayMs: number
  reason: string
}

export interface UseDaemonConnectionParams {
  client: DesktopDaemonClient
  t: TFunction
  slotRegistry: UiSlotRegistry
  session: AppSessionState
  handleSseEventRef: MutableRefObject<(event: string, data: Record<string, unknown>) => void>
  hydrateA2uiFromResumeTurns: (turns: unknown) => void
  onResetAuxState: () => void
  setRightDockOpen: Dispatch<SetStateAction<boolean>>
  showToast: (msg: string) => void
}

function pickMostRecentSession(sessions: SessionListItem[]): SessionListItem | null {
  const active = sessions.filter((s) => !s.archived && Boolean(s.sessionId))
  if (active.length === 0) return null
  active.sort((a, b) => (b.updatedAt ?? b.createdAt ?? 0) - (a.updatedAt ?? a.createdAt ?? 0))
  return active[0] ?? null
}

export function useDaemonConnection(p: UseDaemonConnectionParams) {
  const {
    client, t, slotRegistry, session, handleSseEventRef, hydrateA2uiFromResumeTurns,
    onResetAuxState, setRightDockOpen, showToast,
  } = p
  const { streamingStore, refs, set, applyPlugins, applySnapshot, flushAllStreamingToTurns } = session

  const [connected, setConnected] = useState(false)
  const [appBooting, setAppBooting] = useState(true)
  const [connectError, setConnectError] = useState<string | null>(null)
  const [daemonReconnect, setDaemonReconnect] = useState<DaemonReconnectInfo | null>(null)
  const [hasPairedDeviceToken, setHasPairedDeviceToken] = useState(() => client.hasPairedDeviceToken())

  const bootReconnectTimerRef = useRef<number | null>(null)
  const bootReconnectAttemptRef = useRef(0)
  const unsubSseRef = useRef<(() => void) | null>(null)
  const pairBootstrapDoneRef = useRef(false)
  const onResetAuxStateRef = useRef(onResetAuxState)
  onResetAuxStateRef.current = onResetAuxState
  const tRef = useRef(t)
  tRef.current = t

  const handleDisablePlugin = useCallback(
    (pluginId: string) => {
      slotRegistry.disposeOwner(`plugin:${pluginId}`)
      if (!connected) {
        showToast(t("appWave3.pluginSlotDisabled", { id: pluginId }))
        return
      }
      void client
        .togglePlugin(pluginId, false)
        .then((payload) => {
          applyPlugins(payload)
          showToast(t("appWave3.pluginDisabled", { id: pluginId }))
        })
        .catch(() => showToast(t("appWave3.pluginSlotIsolated", { id: pluginId })))
    },
    [applyPlugins, client, connected, showToast, slotRegistry, t],
  )

  const resetWorkspaceScopedState = useCallback(
    (nextWorkspacePath?: string | null, nextWorkspaceName?: string) => {
      refs.sessionDataEpochRef.current += 1
      streamingStore.resetEpoch()
      unsubSseRef.current?.()
      unsubSseRef.current = null
      refs.pendingOptRef.current = null
      if (nextWorkspacePath !== undefined) set.setActiveWorkspacePath(nextWorkspacePath)
      if (nextWorkspaceName) set.setWorkspaceName(nextWorkspaceName)
      set.setActiveWorkspaceAdditionalFolders([])
      set.setSessions([])
      set.setSessionsLoading(true)
      refs.activeSessionIdRef.current = null
      set.setActiveSessionId(null)
      set.setTurns([])
      set.setTrajectory([])
      set.setStats(EMPTY_STATS)
      set.setTodos([])
      set.setFiles([])
      set.setApprovals([])
      set.setQuestions([])
      set.setDeliverables([])
      set.setSelectedDeliverable(null)
      set.setQueuedPrompts([])
      set.setJobs({ jobs: [], runningCount: 0, totalCount: 0 })
      set.setTeamBoard(null)
      set.setAgentsSnapshot(null)
      set.setActiveGoal(null)
      set.setHarnessOverview(null)
      set.setSkills([])
      set.setBusy(false)
      set.setCompacting(false)
      resetPromptHistory(refs.promptHistoryStateRef.current)
      onResetAuxStateRef.current()
    },
    [refs, set, streamingStore],
  )

  const refreshHarnessOverview = useCallback(async () => {
    if (!connected) return
    set.setHarnessLoading(true)
    try {
      set.setHarnessOverview(await client.getHarnessOverview())
    } catch {
      // ignore transient errors
    } finally {
      set.setHarnessLoading(false)
    }
  }, [client, connected, set])

  const connectDaemon = useCallback(async () => {
    const epoch = ++refs.connectEpochRef.current
    if (bootReconnectTimerRef.current !== null) {
      window.clearTimeout(bootReconnectTimerRef.current)
      bootReconnectTimerRef.current = null
    }
    unsubSseRef.current?.()
    unsubSseRef.current = null
    setConnectError(null)
    try {
      if (!pairBootstrapDoneRef.current && typeof window !== "undefined") {
        pairBootstrapDoneRef.current = true
        const url = new URL(window.location.href)
        const pairToken = (url.searchParams.get("pair") || "").trim()
        if (pairToken) {
          url.searchParams.delete("pair")
          window.history.replaceState(window.history.state, document.title, `${url.pathname}${url.search}${url.hash}`)
          try {
            const redeemed = await client.redeemRemotePairing({
              pairingToken: pairToken,
              deviceName: detectClientDeviceName(),
              userAgent: typeof navigator !== "undefined" ? navigator.userAgent : undefined,
            })
            if (redeemed?.deviceToken) {
              client.setDeviceToken(redeemed.deviceToken)
              setHasPairedDeviceToken(true)
              showToast(tRef.current("mobile.pairingSuccess", { device: redeemed.deviceName || detectClientDeviceName() }))
            }
          } catch (pairErr) {
            showToast(tRef.current("mobile.pairingFailed", { message: pairErr instanceof Error ? pairErr.message : String(pairErr) }))
          }
        }
      }

      await client.ensureTauriDaemonReady()

      const [init, sessList] = await Promise.all([
        client.initialize(),
        client.listSessions().catch(() => []),
      ])
      if (refs.connectEpochRef.current !== epoch) return
      bootReconnectAttemptRef.current = 0
      setConnected(true)
      setDaemonReconnect(null)
      set.setConfig(init.config)
      applySnapshot(init.session)
      if (init.interruptedTurn !== undefined) set.setInterruptedTurn(init.interruptedTurn ?? null)
      set.setSessions(sessList)
      set.setSessionsLoading(false)

      if (init.config?.baseUrl?.trim()) {
        const targetModelId = init.session?.model || init.config?.model
        void client
          .fetchModels({ provider: init.config.provider, baseUrl: init.config.baseUrl.trim() })
          .then((res) => {
            if (refs.connectEpochRef.current !== epoch || !Array.isArray(res.items) || res.items.length === 0) return
            set.setModelCatalog(res.items)
            const matched = findModelDescriptor(res.items, targetModelId)
            if (matched) {
              set.setActiveModelMeta(matched)
              if (matched.contextWindow && matched.contextWindow > 0) {
                set.setStats((prev) => ({ ...prev, contextLimit: matched.contextWindow! }))
              }
            }
          })
          .catch(() => {})
      }

      const [wsList, trajPayload, settingsPayload] = await Promise.all([
        client.listWorkspaces().catch(() => []),
        client.getTrajectory().catch(() => null),
        client.getSettings().catch(() => null),
      ])
      if (refs.connectEpochRef.current !== epoch) return
      set.setWorkspaces(wsList)
      if (settingsPayload) {
        set.setSettings(settingsPayload)
        if (settingsPayload.values?.general?.autoOpenRightbar) setRightDockOpen(true)
      }

      const hydrated = trajPayload ? hydrateTurnsFromTrajectory(trajPayload.entries || []) : []
      if (trajPayload) {
        set.setTrajectory(trajPayload.entries || [])
        if (trajPayload.stats) set.setStats(trajPayload.stats)
        if (hydrated.length > 0) set.setTurns((prev) => (prev.length === 0 ? hydrated : prev))
        resetPromptHistory(
          refs.promptHistoryStateRef.current,
          extractSessionPromptHistory(hydrated, (raw) => splitContextInjections(raw).cleanText),
        )
      } else {
        resetPromptHistory(refs.promptHistoryStateRef.current)
      }

      // D27: Default first screen = last active non-archived session (guarded against explicit `+ 新会话`)
      if (!refs.explicitNewSessionRef.current && !init.session?.sessionId && hydrated.length === 0) {
        const latestSession = pickMostRecentSession(sessList)
        if (latestSession) {
          try {
            const resumed = await client.resumeSession(latestSession.sessionId)
            if (refs.connectEpochRef.current !== epoch) return
            streamingStore.resetEpoch()
            set.setDeliverables([])
            set.setSelectedDeliverable(null)
            if (resumed.session.interruptedTurn === undefined) set.setInterruptedTurn(null)
            applySnapshot(resumed.session)
            const mapped = mapResumeTurns(resumed.turns, extractCompactInfoFromRecord)
            const resumedTraj = await client.getTrajectory().catch(() => null)
            if (refs.connectEpochRef.current !== epoch) return
            hydrateA2uiFromResumeTurns(resumed.turns)
            const nextTurns = resumedTraj
              ? mergeHydratedAndLiveTurns(
                  hydrateTurnsFromTrajectory(resumedTraj.entries || []),
                  mapped,
                  (raw) => splitContextInjections(raw).cleanText,
                )
              : mapped
            if (resumedTraj) {
              set.setTrajectory(resumedTraj.entries || [])
              if (resumedTraj.stats) set.setStats(resumedTraj.stats)
            }
            set.setTurns(nextTurns)
            resetPromptHistory(
              refs.promptHistoryStateRef.current,
              extractSessionPromptHistory(nextTurns, (raw) => splitContextInjections(raw).cleanText),
            )
            void client.listSessions().then((list) => {
              if (refs.connectEpochRef.current === epoch) set.setSessions(list)
            }).catch(() => {})
          } catch {
            // Fall back cleanly to empty landing if resuming last session fails
          }
        }
      }

      setAppBooting(false)

      void Promise.all([
        client.listPlugins().catch(() => null),
        client.listPluginRegistries().catch(() => null),
        client.getHarnessOverview().catch(() => null),
        client.getMcpGateway().catch(() => null),
        client.getSkills().catch(() => []),
        client.listCheckpoints().catch(() => null),
      ]).then(([plugPayload, regPayload, hOverview, mcpPayload, skillsList, cpPayload]) => {
        if (refs.connectEpochRef.current !== epoch) return
        set.setSkills(skillsList)
        if (cpPayload) set.setCanRedo(Boolean(cpPayload.canRedo))
        if (plugPayload) applyPlugins(plugPayload)
        if (regPayload) {
          set.setRegistrySources(regPayload.sources ?? [])
          set.setRegistryCatalog(regPayload.catalog ?? [])
        }
        if (mcpPayload) set.setMcpGateway(mcpPayload)
        if (hOverview) {
          set.setHarnessOverview(hOverview)
          if (hOverview.activeGoal !== undefined) set.setActiveGoal(hOverview.activeGoal ?? null)
          if (hOverview.agents) set.setAgentsSnapshot(hOverview.agents)
        }
      })

      unsubSseRef.current = client.subscribeEvents(
        (ev) => {
          if (refs.connectEpochRef.current === epoch) handleSseEventRef.current(ev.event, ev.data)
        },
        (err) => {
          if (refs.connectEpochRef.current !== epoch) return
          flushAllStreamingToTurns()
          setConnected(false)
          setConnectError(err.message)
        },
        () => {
          if (refs.connectEpochRef.current !== epoch) return
          flushAllStreamingToTurns()
          setConnected(true)
          setConnectError(null)
          setDaemonReconnect(null)
          showToast(tRef.current("appWave3.reconnectedDaemon"))
          const statusSeqAtReconnect = refs.liveStatusSeqRef.current
          void Promise.all([
            client.getSession().catch(() => null),
            client.getTrajectory().catch(() => null),
            client.getHarnessOverview().catch(() => null),
          ]).then(([snap, traj, ov]) => {
            if (refs.connectEpochRef.current !== epoch) return
            if (snap) applySnapshot(snap, { syncBusy: refs.liveStatusSeqRef.current === statusSeqAtReconnect })
            if (traj) {
              const entries = traj.entries || []
              set.setTrajectory(entries)
              if (traj.stats) set.setStats(traj.stats)
              const h = hydrateTurnsFromTrajectory(entries)
              if (h.length > 0) set.setTurns((prev) => (prev.length === 0 ? h : prev))
            }
            if (ov) {
              set.setHarnessOverview(ov)
              if (ov.activeGoal !== undefined) set.setActiveGoal(ov.activeGoal ?? null)
              if (ov.agents) set.setAgentsSnapshot(ov.agents)
            }
          })
        },
        (info) => {
          if (refs.connectEpochRef.current !== epoch) return
          flushAllStreamingToTurns()
          setConnected(false)
          setDaemonReconnect(info)
        },
      )
    } catch (err) {
      if (refs.connectEpochRef.current !== epoch) return
      setAppBooting(false)
      set.setSessionsLoading(false)
      setConnected(false)
      const reason = err instanceof Error ? err.message : String(err)
      setConnectError(reason)
      bootReconnectAttemptRef.current += 1
      const attempt = bootReconnectAttemptRef.current
      const delayMs = Math.min(10000, 1500 * Math.pow(2, Math.min(3, attempt - 1)))
      setDaemonReconnect({ attempt, delayMs, reason })
      bootReconnectTimerRef.current = window.setTimeout(() => {
        bootReconnectTimerRef.current = null
        void connectDaemon()
      }, delayMs)
    }
  }, [
    applyPlugins, applySnapshot, client, flushAllStreamingToTurns, handleSseEventRef,
    hydrateA2uiFromResumeTurns, refs, set, setRightDockOpen, showToast, streamingStore,
  ])

  useEffect(() => {
    void connectDaemon()
    return () => {
      if (bootReconnectTimerRef.current !== null) {
        window.clearTimeout(bootReconnectTimerRef.current)
        bootReconnectTimerRef.current = null
      }
      streamingStore.resetEpoch()
      unsubSseRef.current?.()
    }
  }, [connectDaemon, streamingStore])

  return {
    connected,
    appBooting,
    connectError,
    daemonReconnect,
    hasPairedDeviceToken,
    handleDisablePlugin,
    resetWorkspaceScopedState,
    refreshHarnessOverview,
    connectDaemon,
  }
}

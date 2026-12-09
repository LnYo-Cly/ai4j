import { ArrowLeft, Radio, RefreshCw } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { DEFAULT_CENTER_BASE_PATH, HarnessCenterClient, type CenterSseSubscriptionHandle } from "@/api/centerClient"
import { HarnessCenterM2Client } from "@/api/centerM2Client"
import type { AuthMethodsDiscoveryResponse, CenterAgendaItem, CenterLoginPayload, CenterProfile, CenterTaskRecord, PublicHarnessBoardResponse } from "@/api/centerTypes"
import { CenterAuthShell } from "@/components/control-plane/CenterAuthShell"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { CenterDispatchTab } from "@/components/control-plane/CenterDispatchTab"
import { CenterFleetTab } from "@/components/control-plane/CenterFleetTab"
import { CenterPeerInboxTab } from "@/components/control-plane/CenterPeerInboxTab"
import { LocalHubCard } from "@/components/control-plane/LocalHubCard"
import { PublicHarnessBoardView } from "@/components/control-plane/PublicHarnessBoardView"
import type { MeshHttpTransport } from "@/services/meshClient"
import { CenterConflictBanners, CenterLedgerPane } from "@/components/control-plane/CenterLedgerPane"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { applyCenterSseEvent, buildWorkBlockerTree, createInitialCenterState, dismissCenterConflict, loadCenterProfiles, mergeCursorPage, recordCenterConflict, saveCenterProfiles, upsertCenterProfile } from "@/lib/centerStore"

export interface CenterOpsPanelProps {
  daemonClient?: MeshHttpTransport
  projectKey?: string | null
  onToast: (msg: string) => void
  initialProfiles?: CenterProfile[]
  webHostedMode?: boolean
  initialAuthDiscovery?: AuthMethodsDiscoveryResponse | null
  initialPublicBoard?: PublicHarnessBoardResponse | null
}

const DEFAULT_PAGE_LIMIT = 100

export function CenterOpsPanel({
  daemonClient,
  projectKey = null,
  onToast,
  initialProfiles,
  webHostedMode = false,
  initialAuthDiscovery = null,
  initialPublicBoard = null,
}: CenterOpsPanelProps) {
  const { t } = useTranslation()

  const loaded = useMemo(() => {
    if (initialProfiles && initialProfiles.length > 0) {
      return { profiles: initialProfiles, activeProfileId: initialProfiles[0].id }
    }
    return loadCenterProfiles()
  }, [initialProfiles])

  const [profiles, setProfiles] = useState<CenterProfile[]>(loaded.profiles)
  const [activeProfileId, setActiveProfileId] = useState<string>(loaded.activeProfileId)
  const activeProfile = useMemo(
    () => profiles.find((p) => p.id === activeProfileId) ?? profiles[0],
    [profiles, activeProfileId],
  )

  const [state, setState] = useState(() => ({
    ...createInitialCenterState(activeProfile?.tenantId),
    authDiscovery: initialAuthDiscovery,
  }))
  const boundScope = (projectKey || "").trim()
  const [subTab, setSubTab] = useState<"ledger" | "fleet" | "dispatch" | "peers">("ledger")
  const [scopeFilter, setScopeFilter] = useState(() => boundScope)
  const [statusFilter, setStatusFilter] = useState("")
  const [selectedTaskId, setSelectedTaskId] = useState<string | null>(null)
  const [discovering, setDiscovering] = useState(false)
  const [signingIn, setSigningIn] = useState(false)
  const [loadingPage, setLoadingPage] = useState(false)
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const [publicBoard, setPublicBoard] = useState<PublicHarnessBoardResponse | null>(initialPublicBoard)
  const [loadingPublicBoard, setLoadingPublicBoard] = useState(false)
  const [showAuthShell, setShowAuthShell] = useState(false)
  const initialProbeConsumedRef = useRef(false)
  const prevBoundScopeRef = useRef(boundScope)

  const sseHandleRef = useRef<CenterSseSubscriptionHandle | null>(null)

  const client = useMemo(
    () => new HarnessCenterClient({
      baseUrl: activeProfile.baseUrl,
      basePath: activeProfile.basePath,
      accessToken: activeProfile.accessToken,
      tenantId: activeProfile.tenantId,
    }),
    [activeProfile.baseUrl, activeProfile.basePath, activeProfile.accessToken, activeProfile.tenantId],
  )
  const m2Client = useMemo(() => HarnessCenterM2Client.fromCenterClient(client), [client])

  const persistProfiles = useCallback((nextProfiles: CenterProfile[], nextActiveId: string) => {
    setProfiles(nextProfiles)
    setActiveProfileId(nextActiveId)
    saveCenterProfiles(nextProfiles, nextActiveId)
  }, [])
  const handleCenterError = useCallback((err: unknown, entityId?: string | null) => setState((prev) => recordCenterConflict(prev, err, entityId)), [])

  const discoverAuth = useCallback(async () => {
    setDiscovering(true)
    try {
      const discovery = await client.discoverAuthMethods()
      setState((prev) => ({ ...prev, authDiscovery: discovery }))
    } catch (err) {
      setState((prev) => recordCenterConflict(prev, err))
    } finally {
      setDiscovering(false)
    }
  }, [client])

  const refreshPublicBoard = useCallback(async () => {
    setLoadingPublicBoard(true)
    try {
      const board = await client.fetchPublicBoard()
      setPublicBoard(board)
    } catch {
      setPublicBoard(null)
    } finally {
      setLoadingPublicBoard(false)
    }
  }, [client])

  const handleConnectLocalHub = useCallback(
    (hubUrl: string) => {
      const clean = hubUrl.trim().replace(/\/+$/, "")
      const profile: CenterProfile = {
        id: "local-hub",
        name: `Local Hub (${clean.replace(/^https?:\/\//i, "")})`,
        baseUrl: clean,
        basePath: DEFAULT_CENTER_BASE_PATH,
        isSameOrigin: false,
      }
      setShowAuthShell(true)
      persistProfiles(upsertCenterProfile(profiles, profile), profile.id)
    },
    [persistProfiles, profiles],
  )

  const loadInitialPages = useCallback(
    async (opts?: { scope?: string; status?: string }) => {
      if (!client.getAccessToken()) return
      setLoadingPage(true)
      const scope = (opts?.scope ?? scopeFilter).trim() || boundScope || undefined
      const status = (opts?.status ?? statusFilter).trim() || undefined
      try {
        const [worksPage, tasksPage, execPage, agenda, nodes] = await Promise.all([
          client.listWorks({ scope, limit: DEFAULT_PAGE_LIMIT }),
          client.listTasks({ scope, status, limit: DEFAULT_PAGE_LIMIT }),
          client.listExecutions({ scope, limit: DEFAULT_PAGE_LIMIT }),
          client.getAgenda({ scope }),
          client.listNodes().catch(() => []),
        ])
        setState((prev) => ({
          ...prev,
          works: mergeCursorPage(prev.works, worksPage, (w) => w.workId, false),
          tasks: mergeCursorPage(prev.tasks, tasksPage, (item) => item.taskId, false),
          executions: mergeCursorPage(prev.executions, execPage, (e) => e.executionId, false),
          agenda,
          nodes,
        }))
      } catch (err) {
        setState((prev) => recordCenterConflict(prev, err))
      } finally {
        setLoadingPage(false)
      }
    },
    [boundScope, client, scopeFilter, statusFilter],
  )

  const loadMoreTasks = useCallback(async () => {
    if (loadingPage || !state.tasks.hasMore || !state.tasks.nextCursor) return
    setLoadingPage(true)
    try {
      const nextPage = await client.listTasks({
        scope: scopeFilter.trim() || boundScope || undefined,
        status: statusFilter.trim() || undefined,
        cursor: state.tasks.nextCursor,
        limit: DEFAULT_PAGE_LIMIT,
      })
      setState((prev) => ({
        ...prev,
        tasks: mergeCursorPage(prev.tasks, nextPage, (item) => item.taskId, true),
      }))
    } catch (err) {
      setState((prev) => recordCenterConflict(prev, err))
    } finally {
      setLoadingPage(false)
    }
  }, [boundScope, client, loadingPage, scopeFilter, statusFilter, state.tasks.hasMore, state.tasks.nextCursor])

  useEffect(() => {
    if (prevBoundScopeRef.current === boundScope) return
    prevBoundScopeRef.current = boundScope
    setScopeFilter(boundScope)
    if (state.principal && client.getAccessToken()) void loadInitialPages({ scope: boundScope })
  }, [boundScope, client, loadInitialPages, state.principal])

  useEffect(() => {
    const reuseInitial = !initialProbeConsumedRef.current
    initialProbeConsumedRef.current = true
    setState({ ...createInitialCenterState(activeProfile.tenantId), authDiscovery: reuseInitial ? initialAuthDiscovery : null })
    if (!(reuseInitial && initialAuthDiscovery)) void discoverAuth()
    if (!activeProfile.accessToken) {
      if (!(reuseInitial && initialPublicBoard)) void refreshPublicBoard()
      return
    }
    void client
      .me()
      .then(async (principal) => {
        const depts = await client.listDepartments(principal.tenantId).catch(() => null)
        setState((prev) => ({ ...prev, principal, activeTenantId: principal.tenantId, departments: depts?.departments ?? [] }))
        await loadInitialPages()
      })
      .catch((err) => setState((prev) => recordCenterConflict(prev, err)))
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeProfile.id])

  useEffect(() => {
    if (sseHandleRef.current) { sseHandleRef.current.close(); sseHandleRef.current = null }
    if (!state.principal || !client.getAccessToken()) return
    const handle = client.subscribeEvents({
      afterSeq: state.lastEventSeq,
      onStatusChange: (sseStatus) => setState((prev) => ({ ...prev, sseStatus })),
      onEvent: (frame) => setState((prev) => applyCenterSseEvent(prev, frame)),
      onError: (err) => setState((prev) => recordCenterConflict(prev, err)),
    })
    sseHandleRef.current = handle
    return () => {
      handle.close()
      if (sseHandleRef.current === handle) sseHandleRef.current = null
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [client, state.principal?.principalId, state.principal?.tenantId])

  const runMutatingAction = async <T,>(key: string, entityId: string | null, fn: () => Promise<T>): Promise<T | null> => {
    setBusyAction(key)
    try {
      return await fn()
    } catch (err) {
      setState((prev) => recordCenterConflict(prev, err, entityId))
      return null
    } finally {
      setBusyAction(null)
    }
  }

  const handleLogin = async (payload: CenterLoginPayload) => {
    setSigningIn(true)
    try {
      const session = await client.login(payload)
      const updatedProfile: CenterProfile = {
        ...activeProfile,
        providerId: payload.providerId || activeProfile.providerId,
        tenantId: session.principal.tenantId,
        accessToken: session.accessToken,
        principal: session.principal,
        lastConnectedAt: Date.now(),
      }
      persistProfiles(upsertCenterProfile(profiles, updatedProfile), updatedProfile.id)
      const depts = await client.listDepartments(session.principal.tenantId).catch(() => null)
      setState((prev) => ({
        ...prev,
        principal: session.principal,
        activeTenantId: session.principal.tenantId,
        departments: depts?.departments ?? [],
      }))
      onToast(
        t("center.auth.signedInToast", {
          tenant: session.principal.tenantId,
          name: session.principal.displayName || session.principal.principalId,
        }),
      )
      await loadInitialPages()
    } catch (err) {
      setState((prev) => recordCenterConflict(prev, err))
    } finally {
      setSigningIn(false)
    }
  }

  const handleLogout = async () => {
    try {
      await client.logout()
    } catch {
      // Clear local state even if server already expired the session
    }
    const cleared: CenterProfile = { ...activeProfile, accessToken: undefined, principal: null }
    persistProfiles(upsertCenterProfile(profiles, cleared), cleared.id)
    setState((prev) => ({
      ...createInitialCenterState(cleared.tenantId),
      authDiscovery: prev.authDiscovery,
    }))
    onToast(t("center.auth.signedOutToast"))
  }

  const activeScope = scopeFilter.trim() || boundScope
  const { scopedWorks, scopedTasks, scopedExecs, scopedAgenda } = useMemo(() => {
    if (!activeScope) {
      return { scopedWorks: state.works.items, scopedTasks: state.tasks.items, scopedExecs: state.executions.items, scopedAgenda: state.agenda }
    }
    const ok = (s?: string | null) => !s || s === activeScope || s.startsWith(`${activeScope}/`)
    return {
      scopedWorks: state.works.items.filter((w) => ok(w.scopeKey)),
      scopedTasks: state.tasks.items.filter((item) => ok(item.scopeKey)),
      scopedExecs: state.executions.items.filter((e) => ok(e.scopeKey)),
      scopedAgenda: state.agenda
        ? { ...state.agenda, awaitingRuling: (state.agenda.awaitingRuling ?? []).filter((a) => ok(a.scopeKey)), answeredPendingFollowUp: (state.agenda.answeredPendingFollowUp ?? []).filter((a) => ok(a.scopeKey)) }
        : null,
    }
  }, [activeScope, state.agenda, state.executions.items, state.tasks.items, state.works.items])

  const blockerTree = useMemo(
    () => buildWorkBlockerTree(scopedWorks, scopedTasks, scopedExecs, scopedAgenda),
    [scopedWorks, scopedTasks, scopedExecs, scopedAgenda],
  )

  const selectedTask: CenterTaskRecord | null = useMemo(() => {
    if (!selectedTaskId) return scopedTasks[0] ?? null
    return scopedTasks.find((item) => item.taskId === selectedTaskId) ?? scopedTasks[0] ?? null
  }, [selectedTaskId, scopedTasks])

  const selectedTaskExecs = useMemo(
    () => (selectedTask ? scopedExecs.filter((e) => e.taskId === selectedTask.taskId) : []),
    [selectedTask, scopedExecs],
  )

  const handleApproveSubmission = async (item: CenterAgendaItem) => {
    if (!item.submissionId || !item.taskId) return
    const ok = await runMutatingAction(`approve:${item.submissionId}`, item.taskId, async () => {
      await client.reviewSubmission(item.submissionId!, { verdict: "APPROVED" })
      await client.grantReviewConsent(item.submissionId!, { approved: true })
      await client.completeTask(item.taskId!, { submissionId: item.submissionId! })
      return true
    })
    if (ok) {
      onToast(t("center.ledger.approvedToast", { id: item.taskId }))
      await loadInitialPages()
    }
  }

  const handleRequestChanges = async (item: CenterAgendaItem) => {
    if (!item.submissionId) return
    const ok = await runMutatingAction(`rework:${item.submissionId}`, item.submissionId, async () => {
      await client.reviewSubmission(item.submissionId!, {
        verdict: "CHANGES_REQUESTED",
        findingsSummary: "Changes requested from Center Control Plane",
      })
      return true
    })
    if (ok) {
      onToast(t("center.ledger.returnedToast", { id: item.submissionId }))
      await loadInitialPages()
    }
  }

  const handleAnswerEscalation = async (
    item: CenterAgendaItem,
    answer: string,
    selectedOption?: string,
  ) => {
    const escId = item.escalationId || item.itemId
    const ok = await runMutatingAction(`esc:${escId}`, escId, async () => {
      await client.answerEscalation(escId, { answer, selectedOption })
      return true
    })
    if (ok) {
      onToast(t("center.ledger.escalationAnsweredToast", { id: escId }))
      await loadInitialPages()
    }
  }

  const handleSendSteer = async (instructions: string) => {
    const targetExec = selectedTaskExecs[0]
    const execId = targetExec?.executionId || selectedTask?.lastExecutionId
    if (!execId) return
    const ok = await runMutatingAction(`steer:${execId}`, execId, async () => {
      await client.steerExecution(execId, {
        expectedTaskId: selectedTask?.taskId,
        expectedVersion: targetExec?.version,
        instructions,
      })
      return true
    })
    if (ok) onToast(t("center.ledger.steerSentToast", { id: execId }))
  }

  const sseDotColor =
    state.sseStatus === "connected"
      ? "bg-emerald-500"
      : state.sseStatus === "reconnecting" || state.sseStatus === "connecting"
        ? "bg-amber-500 animate-pulse"
        : "bg-zinc-400"

  const showingPublicBoard = Boolean(!state.principal && publicBoard?.enabled && !showAuthShell)

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      {!showingPublicBoard && (
        <div className="shrink-0 space-y-3 border-b border-zinc-200/80 bg-[#FAFAFB] px-5 py-3.5 dark:border-zinc-800/80 dark:bg-[#0D0D10]">
          {!state.principal && publicBoard?.enabled && (
            <div className="flex justify-end">
              <Button
                size="sm"
                variant="ghost"
                data-testid="center-back-to-public-board"
                onClick={() => setShowAuthShell(false)}
              >
                <ArrowLeft className="h-3.5 w-3.5" />
                <span>{t("publicBoard.backToBoard")}</span>
              </Button>
            </div>
          )}
          <CenterAuthShell
          profiles={profiles}
          activeProfile={activeProfile}
          discovery={state.authDiscovery}
          discovering={discovering}
          signingIn={signingIn}
          principal={state.principal}
          departments={state.departments}
          onSelectProfile={(id) => persistProfiles(profiles, id)}
          onSaveProfile={(p) => persistProfiles(upsertCenterProfile(profiles, p), p.id)}
          onRemoveProfile={(id) => {
            const remaining = profiles.filter((p) => p.id !== id)
            if (remaining.length > 0) persistProfiles(remaining, remaining[0].id)
          }}
          onDiscover={discoverAuth}
          onLogin={handleLogin}
          onLogout={handleLogout}
        />

        <CenterConflictBanners
          conflicts={state.conflicts}
          onRefresh={() => void loadInitialPages()}
          onDismiss={(id) => setState((prev) => dismissCenterConflict(prev, id))}
        />

        {state.principal && (
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div data-testid="center-subtabs">
              <SegmentedControl<"ledger" | "fleet" | "dispatch" | "peers">
                value={subTab}
                onValueChange={setSubTab}
                testIdPrefix="center-subtab"
                options={[
                  { value: "ledger", label: t("center.tabs.ledger"), count: scopedTasks.length },
                  { value: "fleet", label: t("center.tabs.fleet"), count: state.nodes.length },
                  { value: "dispatch", label: t("centerDispatch.tabLabel") },
                  { value: "peers", label: t("centerPeers.tabLabel") },
                ]}
              />
            </div>
            <div className="flex flex-wrap items-center gap-2 text-[11.5px] text-zinc-500">
              <span
                data-testid="center-sse-badge"
                className="inline-flex items-center gap-1.5 rounded-full border border-zinc-200/80 bg-white px-2.5 py-0.5 dark:border-zinc-800 dark:bg-zinc-900"
              >
                <span className={`h-2 w-2 rounded-full ${sseDotColor}`} />
                <Radio className="h-3 w-3 text-blue-500" />
                <span>{t(`center.sse.${state.sseStatus}`)}</span>
                <span className="font-mono text-zinc-400">
                  {t("center.sse.seqLabel", { seq: state.lastEventSeq })}
                </span>
              </span>
              <Button
                size="sm"
                variant="outline"
                data-testid="center-refresh-btn"
                onClick={() => void loadInitialPages()}
                disabled={loadingPage}
              >
                <RefreshCw className={`h-3.5 w-3.5 ${loadingPage ? "animate-spin" : ""}`} />
                <span>{t("common.refresh")}</span>
              </Button>
            </div>
          </div>
        )}
      </div>
      )}

      {showingPublicBoard && publicBoard ? (
        <PublicHarnessBoardView
          board={publicBoard}
          refreshing={loadingPublicBoard}
          onRefresh={refreshPublicBoard}
          onOpenSignIn={() => setShowAuthShell(true)}
        />
      ) : !state.principal ? (
        <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-5">
          {!webHostedMode && (
            <>
              <LocalHubCard
                transport={daemonClient}
                onConnectLocalHub={handleConnectLocalHub}
                onToast={onToast}
              />
              <CenterMeshCard transport={daemonClient} onToast={onToast} />
            </>
          )}
        </div>
      ) : subTab === "fleet" ? (
        <CenterFleetTab
          nodes={state.nodes}
          busyAction={busyAction}
          meshTransport={webHostedMode ? undefined : daemonClient}
          hideLocalMesh={webHostedMode}
          onRefreshNodes={async () => {
            const nodes = await runMutatingAction("refresh-nodes", null, () => client.listNodes())
            if (nodes) setState((prev) => ({ ...prev, nodes }))
          }}
          onIssueInvite={async (opts) => {
            const res = await runMutatingAction("issue-invite", opts.preboundNodeId ?? null, () => client.issueNodeInvite(opts))
            if (res) { onToast(t("center.fleet.inviteIssuedToast", { nodeId: res.nodeId })); await loadInitialPages() }
            return res
          }}
          onApproveNode={async (nodeId) => {
            const res = await runMutatingAction(`approve:${nodeId}`, nodeId, () => client.approveNode(nodeId))
            if (res) { onToast(t("center.fleet.approvedToast", { nodeId })); await loadInitialPages() }
            return res
          }}
          onDrainNode={async (nodeId, reason) => {
            const res = await runMutatingAction(`drain:${nodeId}`, nodeId, () => client.drainNode(nodeId, reason))
            if (res) { onToast(t("center.fleet.drainedToast", { nodeId })); await loadInitialPages() }
          }}
          onRevokeNode={async (nodeId, reason) => {
            const res = await runMutatingAction(`revoke:${nodeId}`, nodeId, () => client.revokeNode(nodeId, reason))
            if (res) { onToast(t("center.fleet.revokedToast", { nodeId })); await loadInitialPages() }
          }}
          onToast={onToast}
        />
      ) : subTab === "dispatch" ? (
        <CenterDispatchTab
          m2Client={m2Client}
          tasks={scopedTasks}
          executions={scopedExecs}
          recentEvents={state.recentEvents}
          onRefreshCenter={loadInitialPages}
          onError={handleCenterError}
          onToast={onToast}
        />
      ) : subTab === "peers" ? (
        <CenterPeerInboxTab
          m2Client={m2Client}
          defaultActorId={state.principal.principalId}
          recentEvents={state.recentEvents}
          onError={handleCenterError}
          onToast={onToast}
        />
      ) : (
        <CenterLedgerPane
          blockerTree={blockerTree}
          loadedTaskCount={scopedTasks.length}
          loadedPages={state.tasks.loadedPages}
          hasMoreTasks={state.tasks.hasMore}
          loadingPage={loadingPage}
          projectKey={boundScope || undefined}
          scopeFilter={scopeFilter}
          statusFilter={statusFilter}
          selectedTask={selectedTask}
          selectedTaskExecs={selectedTaskExecs}
          agenda={scopedAgenda}
          busyAction={busyAction}
          onScopeChange={setScopeFilter}
          onStatusChange={(nextStatus) => {
            setStatusFilter(nextStatus)
            void loadInitialPages({ status: nextStatus })
          }}
          onApplyFilters={() => void loadInitialPages()}
          onSelectTask={setSelectedTaskId}
          onLoadMoreTasks={() => void loadMoreTasks()}
          onSendSteer={handleSendSteer}
          onApproveSubmission={handleApproveSubmission}
          onRequestChanges={handleRequestChanges}
          onAnswerEscalation={handleAnswerEscalation}
          onAddDependsOn={async (fromId, toId) => {
            const res = await runMutatingAction(`dep:${fromId}:${toId}`, fromId, () => client.createRelation({ type: "DEPENDS_ON", fromId, toId, scopeKey: scopeFilter || undefined }))
            if (res) { onToast(t("overlap.dependsOnAddedToast", { from: fromId, to: toId })); await loadInitialPages() }
          }}
        />
      )}
    </div>
  )
}

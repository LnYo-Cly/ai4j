import { subscribeSessions } from "@/api/centerSessions"
import { hasCenterAuth } from "@/lib/centerProfiles"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { HarnessCenterClient, type CenterSseSubscriptionHandle } from "@/api/centerClient"
import { DesktopDaemonClient } from "@/api/client"
import { CENTER_BINDINGS_UPDATED_EVENT } from "@/hooks/useCenterBindings"
import { approveAndCompleteTaskAsOwner, cancelHarnessWorker, getGlobalHarnessInbox, rejectTaskForRework, saveRuntimeSecretLocally } from "@/api/icebergClient"
import { applyControlReceiptEvent, parseCancelResponseReceipt, parseSteerResponseReceipt, upsertControlReceipts, type CenterControlReceipt } from "@/lib/centerControlReceipts"
import { loadCenterProfiles } from "@/lib/centerProfiles"
import { getCenterSseCursor, saveCenterSseCursor } from "@/lib/centerSseCursor"
import {
  deriveLocalWorkspaceMicroCards, emptyInboxCounts, extractCenterConflictInboxItems, extractCenterInboxItems,
  extractCenterPeerInboxItems, extractResidentCeoProposalInboxItems, mergeGlobalInboxSources, selectNewHighPriorityNeedsYouItems,
} from "@/lib/icebergInbox"
import { createResidentCeoClient } from "@/lib/residentCeoClient"
import type { ResidentCeoProfile, ResidentCeoProposal } from "@/lib/residentCeoTypes"
import { buildTaskResumePrompt, deriveResumableTasks, deriveTaskRecoveryContext, type TaskRecoveryContextView } from "@/lib/sessionTaskRecovery"
import type { HarnessOverview, HarnessTask, SessionListItem } from "@/types"
import type { IcebergEnrichedTask, IcebergGlobalInboxResponse, IcebergInboxItem, IcebergSecretDraft, IcebergTaskInspectTarget } from "@/types/iceberg"

export interface ReviewDrawerTarget {
  taskId?: string | null
  submissionId?: string | null
  taskTitle?: string | null
  centerProfileId?: string | null
  centerName?: string | null
}

export interface UseIcebergWorkbenchOptions {
  client: DesktopDaemonClient, activeWorkspacePath: string | null, activeWorkspaceName?: string | null
  activeSessionId?: string | null, sessions?: SessionListItem[]
  harnessOverview: HarnessOverview | null, onRefreshHarnessOverview: () => void | Promise<void>
  onSelectWorkspace: (workspacePath: string) => void | Promise<void>
  onOpenHarnessDrawer?: (taskId?: string | null) => void, onOpenControlPlane?: () => void
  onNeedsYouItems?: (newItems: IcebergInboxItem[], totalCount: number) => void
}

const EMPTY_INBOX: IcebergGlobalInboxResponse = { workspacesScanned: 0, totalCount: 0, counts: emptyInboxCounts(), items: [], syncConflicts: [] }
const ACTIVE_EXEC_STATUSES = new Set(["RUNNING", "LEASED", "CLAIMED"])
const ACTIVE_AGENT_STATUSES = new Set(["running", "in_progress", "leased", "working"])

export function buildIcebergInboxSyncKey(harnessOverview: HarnessOverview | null | undefined): string {
  const runningExecCount = (harnessOverview?.executions ?? []).filter((ex) =>
    ACTIVE_EXEC_STATUSES.has((ex.status || "").toUpperCase()),
  ).length
  const agents = harnessOverview?.agents
  const reportedAgentsRunning = agents
    ? (agents.workerRunning || 0) + (agents.subagentRunning || 0) + (agents.teamRunning || 0)
    : 0
  const activeActivityCount = (agents?.activities ?? []).filter((act) =>
    ACTIVE_AGENT_STATUSES.has((act.status || "").toLowerCase()),
  ).length
  return [
    harnessOverview?.stats?.stateVersion ?? 0,
    harnessOverview?.tasks?.length ?? 0,
    harnessOverview?.escalations?.length ?? 0,
    harnessOverview?.decisions?.length ?? 0,
    harnessOverview?.consents?.length ?? 0,
    harnessOverview?.executions?.length ?? 0,
    runningExecCount,
    Math.max(reportedAgentsRunning, activeActivityCount),
  ].join(":")
}
const getAuthCenterProfiles = () => { try { return loadCenterProfiles().profiles.filter(hasCenterAuth) } catch { return [] } }
const makeCenterClient = (p: ReturnType<typeof getAuthCenterProfiles>[number]) =>
  new HarnessCenterClient({ profileId: p.id, baseUrl: p.baseUrl, basePath: p.basePath, accessToken: p.accessToken, tenantId: p.tenantId })

async function withScopedLocalClient<T>(baseClient: DesktopDaemonClient, targetWorkspace: string | null | undefined, fn: (scoped: DesktopDaemonClient) => Promise<T>): Promise<T> {
  const currentWs = typeof baseClient.getWorkspace === "function" ? baseClient.getWorkspace() : null
  const trimmed = (targetWorkspace || "").trim()
  if (!trimmed || trimmed === (currentWs || "").trim()) return fn(baseClient)
  if (baseClient instanceof DesktopDaemonClient) return fn(new DesktopDaemonClient(baseClient.getTarget().baseUrl, baseClient.getAuthToken(), trimmed))
  const fallback = baseClient as DesktopDaemonClient
  fallback.setWorkspace(trimmed)
  try { return await fn(fallback) } finally { fallback.setWorkspace(currentWs) }
}

export function useIcebergWorkbench({
  client, activeWorkspacePath, activeWorkspaceName, activeSessionId = null, sessions = [], harnessOverview,
  onRefreshHarnessOverview, onSelectWorkspace, onOpenHarnessDrawer, onOpenControlPlane, onNeedsYouItems,
}: UseIcebergWorkbenchOptions) {
  const [globalInbox, setGlobalInbox] = useState<IcebergGlobalInboxResponse>(EMPTY_INBOX)
  const [globalInboxLoading, setGlobalInboxLoading] = useState(false)
  const [selectedDrawerTaskId, setSelectedDrawerTaskId] = useState<string | null>(null)
  const [showSecretEntryCard, setShowSecretEntryCard] = useState(false)
  const [reviewDrawer, setReviewDrawer] = useState<ReviewDrawerTarget | null>(null)
  const [controlReceipts, setControlReceipts] = useState<CenterControlReceipt[]>([])
  const [centerConflictItems, setCenterConflictItems] = useState<IcebergInboxItem[]>([])
  const [residentCeoProfile, setResidentCeoProfile] = useState<ResidentCeoProfile | null>(null)
  const [residentCeoProposals, setResidentCeoProposals] = useState<ResidentCeoProposal[]>([])
  const residentCeoClient = useMemo(() => createResidentCeoClient(client), [client])
  const [centerAuthEpoch, setCenterAuthEpoch] = useState(0)
  const inboxAbortRef = useRef<AbortController | null>(null)
  const pendingInspectRef = useRef<{ workspacePath: string, taskId: string } | null>(null)
  const highPrioritySeenRef = useRef<Set<string> | null>(null)
  const onNeedsYouItemsRef = useRef(onNeedsYouItems)
  onNeedsYouItemsRef.current = onNeedsYouItems
  const sseHandlesRef = useRef<Map<string, CenterSseSubscriptionHandle>>(new Map())
  const sseRefreshTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null)
  const refreshInboxRef = useRef<() => Promise<void>>(async () => {})

  useEffect(() => {
    const pending = pendingInspectRef.current
    if (pending && pending.workspacePath === activeWorkspacePath) {
      setSelectedDrawerTaskId(pending.taskId)
      pendingInspectRef.current = null
    } else setSelectedDrawerTaskId(null)
    setShowSecretEntryCard(false)
  }, [activeWorkspacePath])

  const refreshGlobalInbox = useCallback(async () => {
    inboxAbortRef.current?.abort()
    const ctrl = new AbortController()
    inboxAbortRef.current = ctrl
    setGlobalInboxLoading(true)
    try {
      const [localInbox, remoteSettled, residentSettled] = await Promise.all([
        getGlobalHarnessInbox(client, ctrl.signal).catch(() => null),
        Promise.allSettled(getAuthCenterProfiles().map(async (p) => {
          const cc = makeCenterClient(p)
          const [agendaRes, tasksRes, peersRes] = await Promise.allSettled([
            cc.getAgenda(), cc.listTasks({ limit: 50 }), cc.listPeerInbox({ limit: 50 }),
          ])
          const agenda = agendaRes.status === "fulfilled" ? agendaRes.value : null
          const tasks = tasksRes.status === "fulfilled" ? tasksRes.value.items : []
          const peers = peersRes.status === "fulfilled" ? peersRes.value.items : []
          return [
            ...extractCenterInboxItems({ centerProfileId: p.id, centerName: p.name, agenda, tasks }),
            ...extractCenterPeerInboxItems({ centerProfileId: p.id, centerName: p.name, messages: peers }),
          ]
        })),
        Promise.allSettled([
          residentCeoClient.getProfile(activeWorkspacePath),
          residentCeoClient.listProposals(activeWorkspacePath),
        ]),
      ])
      if (ctrl.signal.aborted) return
      const nextProfile = residentSettled[0].status === "fulfilled" ? residentSettled[0].value : null
      const nextProposals = residentSettled[1].status === "fulfilled" ? residentSettled[1].value.proposals : []
      if (nextProfile) setResidentCeoProfile(nextProfile)
      setResidentCeoProposals(nextProposals)
      const residentProposalItems = extractResidentCeoProposalInboxItems({
        proposals: nextProposals,
        workspacePath: activeWorkspacePath,
        workspaceName: activeWorkspaceName || "Current Workspace",
      })
      const merged = mergeGlobalInboxSources(localInbox, remoteSettled.flatMap((r) => (r.status === "fulfilled" ? r.value : [])))
      const withConflicts = mergeGlobalInboxSources(merged, centerConflictItems)
      const withProposals = mergeGlobalInboxSources(withConflicts, residentProposalItems)
      setGlobalInbox(withProposals)
      const highPriority = withProposals.items.filter((it) => it.category === "escalation" || it.category === "exception" || it.category === "approval" || it.code === "PEER_REQUEST")
      const prevSeen = highPrioritySeenRef.current
      highPrioritySeenRef.current = new Set(withProposals.items.map((it) => it.id))
      if (prevSeen) {
        const fresh = selectNewHighPriorityNeedsYouItems(prevSeen, highPriority)
        if (fresh.length > 0) onNeedsYouItemsRef.current?.(fresh, withProposals.totalCount)
      }
    } finally { if (!ctrl.signal.aborted) setGlobalInboxLoading(false) }
  }, [activeWorkspaceName, activeWorkspacePath, centerConflictItems, client, residentCeoClient])

  const syncKey = buildIcebergInboxSyncKey(harnessOverview)
  refreshInboxRef.current = refreshGlobalInbox
  useEffect(() => {
    if (typeof window === "undefined") return
    const onBindingsUpdated = () => setCenterAuthEpoch((n) => n + 1)
    window.addEventListener(CENTER_BINDINGS_UPDATED_EVENT, onBindingsUpdated)
    const unsubscribe = subscribeSessions(onBindingsUpdated)
    return () => {
      unsubscribe()
      window.removeEventListener(CENTER_BINDINGS_UPDATED_EVENT, onBindingsUpdated)
    }
  }, [])
  const authProfilesKey = `${centerAuthEpoch}|${getAuthCenterProfiles().map((p) => `${p.id}:${p.baseUrl}:${p.tenantId ?? ""}`).join("|")}`
  useEffect(() => {
    void refreshGlobalInbox()
    return () => { inboxAbortRef.current?.abort() }
  }, [activeWorkspacePath, syncKey, refreshGlobalInbox, authProfilesKey])

  // Hub SSE catch-up: durable per-center seq cursor + live needs-you / EPOCH_FENCED / control receipts.
  useEffect(() => {
    const profiles = getAuthCenterProfiles()
    const wanted = new Set(profiles.map((p) => p.id))
    for (const [id, handle] of Array.from(sseHandlesRef.current.entries())) {
      if (!wanted.has(id)) { handle.close(); sseHandlesRef.current.delete(id) }
    }
    for (const p of profiles) {
      if (sseHandlesRef.current.has(p.id)) continue
      const cc = makeCenterClient(p)
      const handle = cc.subscribeEvents({
        afterSeq: getCenterSseCursor(p.id),
        onEvent: (frame) => {
          if (frame.seq > 0) saveCenterSseCursor(p.id, frame.seq)
          setControlReceipts((prev) => applyControlReceiptEvent(prev, frame))
          const payloadError = String(frame.payload?.errorCode || frame.payload?.code || "").toUpperCase()
          if (payloadError === "EPOCH_FENCED" || payloadError === "STALE_READ_SET" || payloadError === "ZERO_CREDENTIAL_VIOLATION") {
            const conflicts = extractCenterConflictInboxItems({
              centerProfileId: p.id, centerName: p.name,
              conflicts: [{ id: frame.eventId || `seq:${frame.seq}`, code: payloadError, severity: payloadError === "STALE_READ_SET" ? "warning" : "error", message: String(frame.payload?.message || payloadError), entityId: frame.entityId ?? null, occurredAtEpochMs: frame.timestampEpochMs || Date.now() }],
            })
            if (conflicts.length > 0) setCenterConflictItems((prev) => [...conflicts, ...prev.filter((x) => !conflicts.some((c) => c.id === x.id))].slice(0, 20))
          }
          const ev = (frame.eventType || "").toLowerCase()
          if (/^(steer|edge\.|submission|review|execution_review|consent|escalation|task\.|execution\.|peer\.|decision\.|fact\.|work\.)/.test(ev)) {
            if (sseRefreshTimerRef.current) clearTimeout(sseRefreshTimerRef.current)
            sseRefreshTimerRef.current = setTimeout(() => { sseRefreshTimerRef.current = null; void refreshInboxRef.current() }, 250)
          }
        },
        onStatusChange: () => {},
        onError: () => {},
        onRequireSnapshotResync: async () => {
          await refreshInboxRef.current()
          return { lastSeq: sseHandlesRef.current.get(p.id)?.getLastSeq?.() ?? 0 }
        },
      })
      sseHandlesRef.current.set(p.id, handle)
    }
    if (profiles.length > 0) void refreshInboxRef.current()
    return () => {
      for (const handle of sseHandlesRef.current.values()) handle.close()
      sseHandlesRef.current.clear()
      if (sseRefreshTimerRef.current) { clearTimeout(sseRefreshTimerRef.current); sseRefreshTimerRef.current = null }
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [authProfilesKey])

  const localMicroCards = useMemo(() => deriveLocalWorkspaceMicroCards(harnessOverview, activeWorkspacePath, activeWorkspaceName || "Current Workspace"), [harnessOverview, activeWorkspacePath, activeWorkspaceName])
  const resumableTasks = useMemo<TaskRecoveryContextView[]>(() => deriveResumableTasks(harnessOverview, sessions, activeSessionId), [harnessOverview, sessions, activeSessionId])
  const archivedOriginTaskCount = useMemo(() => resumableTasks.filter((tk) => tk.originSessionArchived).length, [resumableTasks])
  const getTaskRecoveryContext = useCallback((task: HarnessTask) => deriveTaskRecoveryContext(task, harnessOverview, sessions), [harnessOverview, sessions])
  const formatTaskResumePrompt = useCallback((task: HarnessTask) => buildTaskResumePrompt(deriveTaskRecoveryContext(task, harnessOverview, sessions)), [harnessOverview, sessions])
  const ambientRunningCount = useMemo(() => {
    const a = harnessOverview?.agents
    return !a ? 0 : ((a.workerRunning || 0) + (a.subagentRunning || 0) + (a.teamRunning || 0)) || (a.activities || []).filter((x) => (x.status || "").toLowerCase() === "running").length
  }, [harnessOverview?.agents])

  const refreshAll = useCallback(async () => { await Promise.all([Promise.resolve(onRefreshHarnessOverview()), refreshGlobalInbox()]) }, [onRefreshHarnessOverview, refreshGlobalInbox])
  const attachReceipt = useCallback((receipt: CenterControlReceipt | null) => {
    if (receipt) setControlReceipts((prev) => upsertControlReceipts(prev, receipt))
  }, [])
  const runInboxAction = useCallback(async <T = void,>(
    item: IcebergInboxItem,
    handlers: { center?: (cc: HarnessCenterClient) => Promise<T>, local: (scoped: DesktopDaemonClient) => Promise<T>, centerError?: string },
  ): Promise<T> => {
    let result: T
    if (item.source === "center") {
      if (handlers.centerError) throw new Error(handlers.centerError)
      const profile = item.centerProfileId ? getAuthCenterProfiles().find((p) => p.id === item.centerProfileId) : null
      if (!profile) throw new Error("Center profile not connected")
      result = (await handlers.center?.(makeCenterClient(profile))) as T
    } else result = await withScopedLocalClient(client, item.workspacePath, handlers.local)
    await refreshAll()
    return result
  }, [client, refreshAll])

  const inboxHandlers = useMemo(() => ({
    handleApproveItem: (item: IcebergInboxItem, rationale?: string) => runInboxAction(item, {
      center: async (cc) => {
        if (!item.taskId || !item.submissionId) throw new Error("Missing Center session or submissionId")
        await cc.grantReviewConsent(item.submissionId, { approved: true, submissionDigest: item.submissionDigest || undefined, rationale })
        await cc.completeTask(item.taskId, { submissionId: item.submissionId })
      },
      local: (scoped) => approveAndCompleteTaskAsOwner(scoped, { taskId: item.taskId || "", submissionId: item.submissionId || "", submissionDigest: item.submissionDigest, rationale }).then(() => undefined),
    }),
    handleRejectItem: (item: IcebergInboxItem, reason: string) => runInboxAction(item, {
      center: async (cc) => {
        if (!item.taskId) throw new Error("Missing Center session or taskId")
        if (item.submissionId) try { await cc.grantReviewConsent(item.submissionId, { approved: false, submissionDigest: item.submissionDigest || undefined, rationale: reason }) } catch { /* proceed */ }
        await cc.transitionTask(item.taskId, { targetStatus: "ACTIVE", reason })
      },
      local: (scoped) => rejectTaskForRework(scoped, { taskId: item.taskId || "", submissionId: item.submissionId, submissionDigest: item.submissionDigest, reason }).then(() => undefined),
    }),
    handleAnswerEscalation: (item: IcebergInboxItem, answer: string, selectedOption?: string) =>
      !item.escalationId ? Promise.reject(new Error("escalationId is required")) : runInboxAction(item, {
        center: (cc) => cc.answerEscalation(item.escalationId!, { answer, selectedOption }).then(() => undefined),
        local: (scoped) => scoped.answerEscalation({ escalationId: item.escalationId!, answer, selectedOption }).then(() => undefined),
      }),
    handleResolveDecision: (item: IcebergInboxItem, status: "ACCEPTED" | "REJECTED", rationale?: string) =>
      item.source !== "center" && !item.decisionId ? Promise.reject(new Error("decisionId is required")) : runInboxAction(item, {
        centerError: "Remote Center decisions must be resolved in the Center Control Plane",
        local: (scoped) => scoped.resolveHarnessDecision(item.decisionId!, status, rationale).then(() => undefined),
      }),
    handleSteerItem: (item: IcebergInboxItem, instructions: string) =>
      !item.executionId ? Promise.reject(new Error("executionId is required")) : runInboxAction(item, {
        center: (cc) => cc.steerExecution(item.executionId!, { expectedTaskId: item.taskId || undefined, instructions }),
        local: (scoped) => scoped.steerExecution(item.executionId!, instructions),
      }).then((res) => { if (item.source === "center") attachReceipt(parseSteerResponseReceipt(res, item.executionId!)) }),
    handleCancelItem: (item: IcebergInboxItem) => runInboxAction(item, {
      center: (cc) => {
        if (!item.executionId) throw new Error("executionId is required for cancel")
        return cc.cancelExecution(item.executionId, { expectedTaskId: item.taskId || undefined, reason: "Cancelled by human:owner from Needs You inbox" })
      },
      local: (scoped) => cancelHarnessWorker(scoped, { executionId: item.executionId || undefined, taskId: item.taskId || undefined, reason: "Cancelled by human:owner from Global Inbox" }),
    }).then((res) => { if (item.source === "center") attachReceipt(parseCancelResponseReceipt(res, item.executionId || "")) }),
  }), [attachReceipt, runInboxAction])

  const openReviewDrawer = useCallback((item: IcebergInboxItem) => {
    setReviewDrawer({
      taskId: item.taskId ?? null, submissionId: item.submissionId ?? null,
      taskTitle: item.title, centerProfileId: item.centerProfileId ?? null, centerName: item.centerName ?? null,
    })
  }, [])
  const closeReviewDrawer = useCallback(() => setReviewDrawer(null), [])

  const handleApproveTask = useCallback(async (task: IcebergEnrichedTask, rationale?: string) => {
    const sub = (harnessOverview?.submissions || []).filter((s) => s.taskId === task.taskId).slice(-1)[0]
    await approveAndCompleteTaskAsOwner(client, { taskId: task.taskId, submissionId: task.submissionId || sub?.submissionId || "", submissionDigest: task.submissionDigest || sub?.submissionDigest || null, rationale })
    await refreshAll()
  }, [client, harnessOverview?.submissions, refreshAll])
  const handleSaveSecretLocally = useCallback(async (draft: IcebergSecretDraft): Promise<void> => {
    await saveRuntimeSecretLocally({
      createRuntimeInstance: (input) => client.createRuntimeInstance(input),
      saveProvider: (input) => client.saveProvider({ provider: input.id || input.name || "openai", profileName: input.name, baseUrl: input.apiHost, apiKey: input.apiKey, model: input.model || "gpt-4o-mini", protocol: input.protocol }),
    }, draft)
  }, [client])
  const handleInspectTask = useCallback(async (target: IcebergTaskInspectTarget) => {
    if (target.source === "center") return onOpenControlPlane?.()
    if (target.workspacePath && target.workspacePath !== activeWorkspacePath) {
      pendingInspectRef.current = { workspacePath: target.workspacePath, taskId: target.taskId }
      await onSelectWorkspace(target.workspacePath)
    }
    setSelectedDrawerTaskId(target.taskId)
    onOpenHarnessDrawer?.(target.taskId)
  }, [activeWorkspacePath, onSelectWorkspace, onOpenHarnessDrawer, onOpenControlPlane])
  const handleApproveResidentProposal = useCallback(async (proposal: ResidentCeoProposal, input: { targetNodeId?: string; agentId?: string } = {}) => {
    await residentCeoClient.approveProposal(proposal.proposalId, { workspacePath: activeWorkspacePath, ...input })
    await refreshAll()
  }, [activeWorkspacePath, refreshAll, residentCeoClient])
  const handleRejectResidentProposal = useCallback(async (proposal: ResidentCeoProposal, reason: string) => {
    await residentCeoClient.rejectProposal(proposal.proposalId, reason, activeWorkspacePath)
    await refreshAll()
  }, [activeWorkspacePath, refreshAll, residentCeoClient])
  const handleAutoTrustResidentSender = useCallback(async (proposal: ResidentCeoProposal) => {
    if (!proposal.senderId) return
    await residentCeoClient.trustSender({
      workspacePath: activeWorkspacePath,
      senderId: proposal.senderId,
      displayName: proposal.senderDisplayName,
      trustLevel: "auto-delegate",
    })
    await refreshAll()
  }, [activeWorkspacePath, refreshAll, residentCeoClient])

  return {
    globalInbox, syncConflicts: globalInbox.syncConflicts ?? [], globalInboxLoading, refreshGlobalInbox, selectedDrawerTaskId, setSelectedDrawerTaskId,
    showSecretEntryCard, setShowSecretEntryCard, localMicroCards, resumableTasks, archivedOriginTaskCount,
    getTaskRecoveryContext, formatTaskResumePrompt, ambientRunningCount, ambientPendingCount: localMicroCards.length,
    reviewDrawer, openReviewDrawer, closeReviewDrawer, controlReceipts, residentCeoProfile, residentCeoProposals,
    ...inboxHandlers, handleApproveTask, handleSaveSecretLocally, handleInspectTask,
    handleApproveResidentProposal, handleRejectResidentProposal, handleAutoTrustResidentSender,
  }
}

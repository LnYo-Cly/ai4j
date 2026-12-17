import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { HarnessCenterClient } from "@/api/centerClient"
import { DesktopDaemonClient } from "@/api/client"
import { approveAndCompleteTaskAsOwner, cancelHarnessWorker, getGlobalHarnessInbox, rejectTaskForRework, saveRuntimeSecretLocally } from "@/api/icebergClient"
import { loadCenterProfiles } from "@/lib/centerStore"
import { deriveLocalWorkspaceMicroCards, emptyInboxCounts, extractCenterInboxItems, mergeGlobalInboxSources } from "@/lib/icebergInbox"
import { buildTaskResumePrompt, deriveResumableTasks, deriveTaskRecoveryContext, type TaskRecoveryContextView } from "@/lib/sessionTaskRecovery"
import type { HarnessOverview, HarnessTask, SessionListItem } from "@/types"
import type { IcebergEnrichedTask, IcebergGlobalInboxResponse, IcebergInboxItem, IcebergSecretDraft, IcebergTaskInspectTarget } from "@/types/iceberg"

export interface UseIcebergWorkbenchOptions {
  client: DesktopDaemonClient, activeWorkspacePath: string | null, activeWorkspaceName?: string | null
  activeSessionId?: string | null, sessions?: SessionListItem[]
  harnessOverview: HarnessOverview | null, onRefreshHarnessOverview: () => void | Promise<void>
  onSelectWorkspace: (workspacePath: string) => void | Promise<void>
  onOpenHarnessDrawer?: (taskId?: string | null) => void, onOpenControlPlane?: () => void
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
const getAuthCenterProfiles = () => { try { return loadCenterProfiles().profiles.filter((p) => Boolean(p.accessToken?.trim())) } catch { return [] } }
const makeCenterClient = (p: ReturnType<typeof getAuthCenterProfiles>[number]) =>
  new HarnessCenterClient({ baseUrl: p.baseUrl, basePath: p.basePath, accessToken: p.accessToken, tenantId: p.tenantId })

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
  onRefreshHarnessOverview, onSelectWorkspace, onOpenHarnessDrawer, onOpenControlPlane,
}: UseIcebergWorkbenchOptions) {
  const [globalInbox, setGlobalInbox] = useState<IcebergGlobalInboxResponse>(EMPTY_INBOX)
  const [globalInboxLoading, setGlobalInboxLoading] = useState(false)
  const [selectedDrawerTaskId, setSelectedDrawerTaskId] = useState<string | null>(null)
  const [showSecretEntryCard, setShowSecretEntryCard] = useState(false)
  const inboxAbortRef = useRef<AbortController | null>(null)
  const pendingInspectRef = useRef<{ workspacePath: string, taskId: string } | null>(null)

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
      const [localInbox, remoteSettled] = await Promise.all([
        getGlobalHarnessInbox(client, ctrl.signal).catch(() => null),
        Promise.allSettled(getAuthCenterProfiles().map(async (p) => {
          const cc = makeCenterClient(p)
          const [agendaRes, tasksRes] = await Promise.allSettled([cc.getAgenda(), cc.listTasks({ limit: 50 })])
          return extractCenterInboxItems({
            centerProfileId: p.id, centerName: p.name,
            agenda: agendaRes.status === "fulfilled" ? agendaRes.value : null,
            tasks: tasksRes.status === "fulfilled" ? tasksRes.value.items : [],
          })
        })),
      ])
      if (!ctrl.signal.aborted) setGlobalInbox(mergeGlobalInboxSources(localInbox, remoteSettled.flatMap((r) => (r.status === "fulfilled" ? r.value : []))))
    } finally { if (!ctrl.signal.aborted) setGlobalInboxLoading(false) }
  }, [client])

  const syncKey = buildIcebergInboxSyncKey(harnessOverview)
  useEffect(() => {
    void refreshGlobalInbox()
    return () => { inboxAbortRef.current?.abort() }
  }, [activeWorkspacePath, syncKey, refreshGlobalInbox])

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
  const runInboxAction = useCallback(async (
    item: IcebergInboxItem,
    handlers: { center?: (cc: HarnessCenterClient) => Promise<unknown>, local: (scoped: DesktopDaemonClient) => Promise<unknown>, centerError?: string },
  ) => {
    if (item.source === "center") {
      if (handlers.centerError) throw new Error(handlers.centerError)
      const profile = item.centerProfileId ? getAuthCenterProfiles().find((p) => p.id === item.centerProfileId) : null
      if (!profile) throw new Error("Center profile not connected")
      await handlers.center?.(makeCenterClient(profile))
    } else await withScopedLocalClient(client, item.workspacePath, handlers.local)
    await refreshAll()
  }, [client, refreshAll])

  const inboxHandlers = useMemo(() => ({
    handleApproveItem: (item: IcebergInboxItem, rationale?: string) => runInboxAction(item, {
      center: async (cc) => {
        if (!item.taskId || !item.submissionId) throw new Error("Missing Center session or submissionId")
        await cc.grantReviewConsent(item.submissionId, { approved: true, submissionDigest: item.submissionDigest || undefined, rationale })
        await cc.completeTask(item.taskId, { submissionId: item.submissionId })
      },
      local: (scoped) => approveAndCompleteTaskAsOwner(scoped, { taskId: item.taskId || "", submissionId: item.submissionId || "", submissionDigest: item.submissionDigest, rationale }),
    }),
    handleRejectItem: (item: IcebergInboxItem, reason: string) => runInboxAction(item, {
      center: async (cc) => {
        if (!item.taskId) throw new Error("Missing Center session or taskId")
        if (item.submissionId) try { await cc.grantReviewConsent(item.submissionId, { approved: false, submissionDigest: item.submissionDigest || undefined, rationale: reason }) } catch { /* proceed */ }
        await cc.transitionTask(item.taskId, { targetStatus: "ACTIVE", reason })
      },
      local: (scoped) => rejectTaskForRework(scoped, { taskId: item.taskId || "", submissionId: item.submissionId, submissionDigest: item.submissionDigest, reason }),
    }),
    handleAnswerEscalation: (item: IcebergInboxItem, answer: string, selectedOption?: string) =>
      !item.escalationId ? Promise.reject(new Error("escalationId is required")) : runInboxAction(item, {
        center: (cc) => cc.answerEscalation(item.escalationId!, { answer, selectedOption }),
        local: (scoped) => scoped.answerEscalation({ escalationId: item.escalationId!, answer, selectedOption }),
      }),
    handleResolveDecision: (item: IcebergInboxItem, status: "ACCEPTED" | "REJECTED", rationale?: string) =>
      item.source !== "center" && !item.decisionId ? Promise.reject(new Error("decisionId is required")) : runInboxAction(item, {
        centerError: "Remote Center decisions must be resolved in the Center Control Plane",
        local: (scoped) => scoped.resolveHarnessDecision(item.decisionId!, status, rationale),
      }),
    handleSteerItem: (item: IcebergInboxItem, instructions: string) =>
      !item.executionId ? Promise.reject(new Error("executionId is required")) : runInboxAction(item, {
        center: (cc) => cc.steerExecution(item.executionId!, { expectedTaskId: item.taskId || undefined, instructions }),
        local: (scoped) => scoped.steerExecution(item.executionId!, instructions),
      }),
    handleCancelItem: (item: IcebergInboxItem) => runInboxAction(item, {
      centerError: "Remote Center worker cancellation must be triggered from the Center Control Plane",
      local: (scoped) => cancelHarnessWorker(scoped, { executionId: item.executionId || undefined, taskId: item.taskId || undefined, reason: "Cancelled by human:owner from Global Inbox" }),
    }),
  }), [runInboxAction])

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

  return {
    globalInbox, syncConflicts: globalInbox.syncConflicts ?? [], globalInboxLoading, refreshGlobalInbox, selectedDrawerTaskId, setSelectedDrawerTaskId,
    showSecretEntryCard, setShowSecretEntryCard, localMicroCards, resumableTasks, archivedOriginTaskCount,
    getTaskRecoveryContext, formatTaskResumePrompt, ambientRunningCount, ambientPendingCount: localMicroCards.length,
    ...inboxHandlers, handleApproveTask, handleSaveSecretLocally, handleInspectTask,
  }
}

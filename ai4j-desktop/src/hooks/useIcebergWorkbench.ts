import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { HarnessCenterClient } from "@/api/centerClient"
import { DesktopDaemonClient } from "@/api/client"
import {
  approveAndCompleteTaskAsOwner, cancelHarnessWorker, getGlobalHarnessInbox,
  rejectTaskForRework, saveRuntimeSecretLocally,
} from "@/api/icebergClient"
import { loadCenterProfiles } from "@/lib/centerStore"
import {
  deriveLocalWorkspaceMicroCards, emptyInboxCounts, extractCenterInboxItems, mergeGlobalInboxSources,
} from "@/lib/icebergInbox"
import type { HarnessOverview } from "@/types"
import type {
  IcebergEnrichedTask, IcebergGlobalInboxResponse, IcebergInboxItem,
  IcebergSecretDraft, IcebergTaskInspectTarget,
} from "@/types/iceberg"

export interface UseIcebergWorkbenchOptions {
  client: DesktopDaemonClient
  activeWorkspacePath: string | null
  activeWorkspaceName?: string | null
  harnessOverview: HarnessOverview | null
  onRefreshHarnessOverview: () => void | Promise<void>
  onSelectWorkspace: (workspacePath: string) => void | Promise<void>
  onOpenHarnessDrawer?: (taskId?: string | null) => void
  onOpenControlPlane?: () => void
}

const EMPTY_INBOX: IcebergGlobalInboxResponse = {
  workspacesScanned: 0, totalCount: 0, counts: emptyInboxCounts(), items: [],
}

function getAuthCenterProfiles() {
  try { return loadCenterProfiles().profiles.filter((p) => Boolean(p.accessToken?.trim())) }
  catch { return [] }
}

function centerClientFor(profileId?: string | null): HarnessCenterClient | null {
  const p = profileId ? getAuthCenterProfiles().find((item) => item.id === profileId) : null
  if (!p) return null
  return new HarnessCenterClient({ baseUrl: p.baseUrl, basePath: p.basePath, accessToken: p.accessToken, tenantId: p.tenantId })
}

async function withScopedLocalClient<T>(
  baseClient: DesktopDaemonClient,
  targetWorkspace: string | null | undefined,
  fn: (scoped: DesktopDaemonClient) => Promise<T>,
): Promise<T> {
  const currentWs = typeof baseClient.getWorkspace === "function" ? baseClient.getWorkspace() : null
  const trimmed = (targetWorkspace || "").trim()
  if (!trimmed || trimmed === (currentWs || "").trim()) return fn(baseClient)
  if (baseClient instanceof DesktopDaemonClient) {
    return fn(new DesktopDaemonClient(baseClient.getTarget().baseUrl, baseClient.getAuthToken(), trimmed))
  }
  const fallback = baseClient as DesktopDaemonClient
  fallback.setWorkspace(trimmed)
  try { return await fn(fallback) } finally { fallback.setWorkspace(currentWs) }
}

export function useIcebergWorkbench({
  client, activeWorkspacePath, activeWorkspaceName, harnessOverview,
  onRefreshHarnessOverview, onSelectWorkspace, onOpenHarnessDrawer, onOpenControlPlane,
}: UseIcebergWorkbenchOptions) {
  const [globalInbox, setGlobalInbox] = useState<IcebergGlobalInboxResponse>(EMPTY_INBOX)
  const [globalInboxLoading, setGlobalInboxLoading] = useState(false)
  const [selectedDrawerTaskId, setSelectedDrawerTaskId] = useState<string | null>(null)
  const [showSecretEntryCard, setShowSecretEntryCard] = useState(false)

  const inboxAbortRef = useRef<AbortController | null>(null)
  const pendingInspectRef = useRef<{ workspacePath: string; taskId: string } | null>(null)

  // DEF-UI-11: reset drawer task selection & secret card on workspace switch
  useEffect(() => {
    const pending = pendingInspectRef.current
    if (pending && pending.workspacePath === activeWorkspacePath) {
      setSelectedDrawerTaskId(pending.taskId)
      pendingInspectRef.current = null
    } else {
      setSelectedDrawerTaskId(null)
    }
    setShowSecretEntryCard(false)
  }, [activeWorkspacePath])

  const refreshGlobalInbox = useCallback(async () => {
    inboxAbortRef.current?.abort()
    const ctrl = new AbortController()
    inboxAbortRef.current = ctrl
    setGlobalInboxLoading(true)
    try {
      const localPromise = getGlobalHarnessInbox(client, ctrl.signal).catch(() => null)
      const remotePromise = Promise.allSettled(
        getAuthCenterProfiles().map(async (p) => {
          const cc = new HarnessCenterClient({ baseUrl: p.baseUrl, basePath: p.basePath, accessToken: p.accessToken, tenantId: p.tenantId })
          const [agendaRes, tasksRes] = await Promise.allSettled([cc.getAgenda(), cc.listTasks({ limit: 50 })])
          return extractCenterInboxItems({
            centerProfileId: p.id, centerName: p.name,
            agenda: agendaRes.status === "fulfilled" ? agendaRes.value : null,
            tasks: tasksRes.status === "fulfilled" ? tasksRes.value.items : [],
          })
        }),
      )
      const [localInbox, remoteSettled] = await Promise.all([localPromise, remotePromise])
      if (ctrl.signal.aborted) return
      const remoteItems: IcebergInboxItem[] = []
      for (const r of remoteSettled) if (r.status === "fulfilled") remoteItems.push(...r.value)
      setGlobalInbox(mergeGlobalInboxSources(localInbox, remoteItems))
    } finally {
      if (!ctrl.signal.aborted) setGlobalInboxLoading(false)
    }
  }, [client])

  const syncKey = `${harnessOverview?.stats?.stateVersion ?? 0}:${harnessOverview?.tasks?.length ?? 0}:${harnessOverview?.escalations?.length ?? 0}:${harnessOverview?.decisions?.length ?? 0}:${harnessOverview?.consents?.length ?? 0}`

  useEffect(() => {
    void refreshGlobalInbox()
    return () => { inboxAbortRef.current?.abort() }
  }, [activeWorkspacePath, syncKey, refreshGlobalInbox])

  const localMicroCards = useMemo(
    () => deriveLocalWorkspaceMicroCards(harnessOverview, activeWorkspacePath, activeWorkspaceName || "Current Workspace"),
    [harnessOverview, activeWorkspacePath, activeWorkspaceName],
  )

  const ambientRunningCount = useMemo(() => {
    const a = harnessOverview?.agents
    if (!a) return 0
    const sum = (a.workerRunning || 0) + (a.subagentRunning || 0) + (a.teamRunning || 0)
    return sum > 0 ? sum : (a.activities || []).filter((x) => (x.status || "").toLowerCase() === "running").length
  }, [harnessOverview?.agents])

  const ambientPendingCount = localMicroCards.length

  const refreshAll = useCallback(async () => {
    await Promise.all([Promise.resolve(onRefreshHarnessOverview()), refreshGlobalInbox()])
  }, [onRefreshHarnessOverview, refreshGlobalInbox])

  const handleApproveItem = useCallback(async (item: IcebergInboxItem, rationale?: string) => {
    if (item.source === "center") {
      const cc = centerClientFor(item.centerProfileId)
      if (!cc || !item.taskId || !item.submissionId) throw new Error("Missing Center session or submissionId")
      await cc.grantReviewConsent(item.submissionId, { approved: true, submissionDigest: item.submissionDigest || undefined, rationale })
      await cc.completeTask(item.taskId, { submissionId: item.submissionId })
    } else {
      await withScopedLocalClient(client, item.workspacePath, (scoped) =>
        approveAndCompleteTaskAsOwner(scoped, {
          taskId: item.taskId || "", submissionId: item.submissionId || "", submissionDigest: item.submissionDigest, rationale,
        }),
      )
    }
    await refreshAll()
  }, [client, refreshAll])

  const handleApproveTask = useCallback(async (task: IcebergEnrichedTask, rationale?: string) => {
    const fallbackSub = (harnessOverview?.submissions || []).filter((s) => s.taskId === task.taskId).slice(-1)[0]
    await approveAndCompleteTaskAsOwner(client, {
      taskId: task.taskId,
      submissionId: task.submissionId || fallbackSub?.submissionId || "",
      submissionDigest: task.submissionDigest || fallbackSub?.submissionDigest || null,
      rationale,
    })
    await refreshAll()
  }, [client, harnessOverview?.submissions, refreshAll])

  const handleRejectItem = useCallback(async (item: IcebergInboxItem, reason: string) => {
    if (item.source === "center") {
      const cc = centerClientFor(item.centerProfileId)
      if (!cc || !item.taskId) throw new Error("Missing Center session or taskId")
      if (item.submissionId) {
        try { await cc.grantReviewConsent(item.submissionId, { approved: false, submissionDigest: item.submissionDigest || undefined, rationale: reason }) } catch { /* proceed */ }
      }
      await cc.transitionTask(item.taskId, { targetStatus: "ACTIVE", reason })
    } else {
      await withScopedLocalClient(client, item.workspacePath, (scoped) =>
        rejectTaskForRework(scoped, { taskId: item.taskId || "", submissionId: item.submissionId, submissionDigest: item.submissionDigest, reason }),
      )
    }
    await refreshAll()
  }, [client, refreshAll])

  const handleAnswerEscalation = useCallback(async (item: IcebergInboxItem, answer: string, selectedOption?: string) => {
    if (!item.escalationId) throw new Error("escalationId is required")
    if (item.source === "center") {
      const cc = centerClientFor(item.centerProfileId)
      if (!cc) throw new Error("Center profile not connected")
      await cc.answerEscalation(item.escalationId, { answer, selectedOption })
    } else {
      await withScopedLocalClient(client, item.workspacePath, (scoped) =>
        scoped.answerEscalation({ escalationId: item.escalationId!, answer, selectedOption }),
      )
    }
    await refreshAll()
  }, [client, refreshAll])

  const handleResolveDecision = useCallback(async (item: IcebergInboxItem, status: "ACCEPTED" | "REJECTED", rationale?: string) => {
    if (item.source === "center") {
      throw new Error("Remote Center decisions must be resolved in the Center Control Plane")
    }
    if (!item.decisionId) throw new Error("decisionId is required")
    await withScopedLocalClient(client, item.workspacePath, (scoped) =>
      scoped.resolveHarnessDecision(item.decisionId!, status, rationale),
    )
    await refreshAll()
  }, [client, refreshAll])

  const handleSteerItem = useCallback(async (item: IcebergInboxItem, instructions: string) => {
    if (!item.executionId) throw new Error("executionId is required")
    if (item.source === "center") {
      const cc = centerClientFor(item.centerProfileId)
      if (!cc) throw new Error("Center profile not connected")
      await cc.steerExecution(item.executionId, { expectedTaskId: item.taskId || undefined, instructions })
    } else {
      await withScopedLocalClient(client, item.workspacePath, (scoped) => scoped.steerExecution(item.executionId!, instructions))
    }
    await refreshAll()
  }, [client, refreshAll])

  const handleCancelItem = useCallback(async (item: IcebergInboxItem) => {
    if (item.source === "center") {
      throw new Error("Remote Center worker cancellation must be triggered from the Center Control Plane")
    }
    await withScopedLocalClient(client, item.workspacePath, (scoped) =>
      cancelHarnessWorker(scoped, {
        executionId: item.executionId || undefined, taskId: item.taskId || undefined,
        reason: "Cancelled by human:owner from Global Inbox",
      }),
    )
    await refreshAll()
  }, [client, refreshAll])

  const handleSaveSecretLocally = useCallback(async (draft: IcebergSecretDraft) => {
    await saveRuntimeSecretLocally(
      {
        createRuntimeInstance: (input) => client.createRuntimeInstance(input),
        saveProvider: (input) => client.saveProvider({
          provider: input.id || input.name || "openai", profileName: input.name,
          baseUrl: input.apiHost, apiKey: input.apiKey, model: input.model || "gpt-4o-mini", protocol: input.protocol,
        }),
      },
      draft,
    )
  }, [client])

  const handleInspectTask = useCallback(async (target: IcebergTaskInspectTarget) => {
    if (target.source === "center") {
      onOpenControlPlane?.()
      return
    }
    if (target.workspacePath && target.workspacePath !== activeWorkspacePath) {
      pendingInspectRef.current = { workspacePath: target.workspacePath, taskId: target.taskId }
      await onSelectWorkspace(target.workspacePath)
    }
    setSelectedDrawerTaskId(target.taskId)
    onOpenHarnessDrawer?.(target.taskId)
  }, [activeWorkspacePath, onSelectWorkspace, onOpenHarnessDrawer, onOpenControlPlane])

  return {
    globalInbox, globalInboxLoading, refreshGlobalInbox,
    selectedDrawerTaskId, setSelectedDrawerTaskId,
    showSecretEntryCard, setShowSecretEntryCard,
    localMicroCards, ambientRunningCount, ambientPendingCount,
    handleApproveItem, handleApproveTask, handleRejectItem, handleAnswerEscalation,
    handleResolveDecision, handleSteerItem, handleCancelItem, handleSaveSecretLocally, handleInspectTask,
  }
}

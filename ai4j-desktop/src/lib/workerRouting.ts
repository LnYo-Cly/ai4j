import { matchesWorkspacePath } from "@/lib/workbenchOverview"
import type { AgentActivityItem, AgentsSnapshot, HarnessExecution, HarnessOverview, RuntimeInstanceItem } from "@/types"
import type { IcebergInboxItem, IcebergWorkspaceInboxSummary } from "@/types/iceberg"

export type NormalizedWorkerStatus = "running" | "completed" | "failed"
export interface SessionRoutingState {
  hasRunningWorker: boolean; runningCount: number; hasPendingDecision: boolean; pendingCount: number
}

const ACTIVE_EXEC_STATUSES = new Set(["RUNNING", "LEASED", "CLAIMED", "ACTIVE", "READY"])
const PENDING_TASK_STATUSES = new Set(["IN_REVIEW", "BLOCKED", "WAITING"])
const RUNNING_STATUSES = new Set(["running", "in_progress", "active", "pending"])
const FAILED_STATUSES = new Set(["failed", "error", "cancelled", "rejected"])
const SYNTHETIC_LEASE_SESSION_RE = /^session_[0-9a-f]{32}$/i

export function normalizePrimarySessionId(raw: string | null | undefined): string | null {
  const s = (raw || "").trim()
  return !s || SYNTHETIC_LEASE_SESSION_RE.test(s) ? null : s
}

export function normalizeWorkerStatus(status: string | undefined | null): NormalizedWorkerStatus {
  const s = (status || "").trim().toLowerCase()
  return RUNNING_STATUSES.has(s) ? "running" : FAILED_STATUSES.has(s) ? "failed" : "completed"
}

export function resolveWorkerExecution(
  activity: AgentActivityItem | null | undefined, overview?: HarnessOverview | null,
): { executionId: string | null; version?: number; execution?: HarnessExecution | null } {
  if (!activity) return { executionId: null }
  const executions = overview?.executions ?? []
  const byId = (id: string) => {
    const execution = executions.find((ex) => ex.executionId === id) ?? null
    return { executionId: id, version: execution?.version, execution }
  }
  const directId = (activity.executionId || activity.refId || "").trim()
  if (directId) return byId(directId)
  if (activity.taskId) {
    const active = executions.find((ex) => ex.taskId === activity.taskId && ACTIVE_EXEC_STATUSES.has((ex.status || "").toUpperCase()))
    if (active?.executionId) return { executionId: active.executionId, version: active.version, execution: active }
    const lastId = (overview?.tasks ?? []).find((t) => t.taskId === activity.taskId)?.lastExecutionId
    if (lastId) return byId(lastId)
  }
  return { executionId: null }
}

export function resolveWorkerLockedModel(
  activity: AgentActivityItem | null | undefined, runtimes: RuntimeInstanceItem[] = [], fallbackModel?: string | null,
): { label: string; runtimeName: string | null; modelName: string | null } {
  const fb = (fallbackModel || "").trim()
  if (!activity) return { label: fb || "ai4j-sdk", runtimeName: null, modelName: fb || null }
  const rtId = (activity.runtimeInstanceId || "").trim()
  const matchedRt = rtId ? runtimes.find((r) => r.id === rtId || r.name === rtId) ?? null : null
  const modelName = (activity.model || matchedRt?.model || "").trim() || null
  const runtimeName = (matchedRt?.name || rtId || activity.runtimeType || "").trim() || null
  if (modelName && runtimeName && modelName.toLowerCase() !== runtimeName.toLowerCase()) {
    return { label: `${modelName} · ${runtimeName}`, runtimeName, modelName }
  }
  if (modelName) return { label: modelName, runtimeName, modelName }
  if (runtimeName) {
    return runtimeName === "sdk-default" && fb
      ? { label: `${fb} · sdk-default`, runtimeName, modelName: fb }
      : { label: runtimeName, runtimeName, modelName: null }
  }
  return { label: fb || "ai4j-sdk", runtimeName: null, modelName: fb || null }
}

export function resolveActivityPrimarySessionId(
  activity: AgentActivityItem | null | undefined, overview?: HarnessOverview | null,
): string | null {
  if (!activity) return null
  const direct = (activity.primarySessionId || "").trim()
  if (direct) return direct
  const tasks = overview?.tasks ?? []
  const sessionOfTask = (tid?: string | null) => {
    const tk = tid ? tasks.find((t) => t.taskId === tid) : undefined
    return (tk?.primarySessionId || (tk?.metadata?.primarySessionId as string | undefined) || "").trim() || null
  }
  const fromTask = sessionOfTask(activity.taskId)
  if (fromTask) return fromTask
  const execId = (activity.executionId || activity.refId || "").trim()
  const exec = execId ? (overview?.executions ?? []).find((ex) => ex.executionId === execId) : undefined
  return normalizePrimarySessionId(exec?.sessionId) || sessionOfTask(exec?.taskId)
}

export function computeSessionRoutingMap(input: {
  workspacePath?: string | null; harnessOverview?: HarnessOverview | null; agents?: AgentsSnapshot | null
  pendingDecisions?: IcebergInboxItem[]; workspaceSummaries?: IcebergWorkspaceInboxSummary[]
}): Record<string, SessionRoutingState> {
  const { workspacePath, harnessOverview, agents, pendingDecisions = [], workspaceSummaries = [] } = input
  const map: Record<string, SessionRoutingState> = {}
  const taskSessionById = new Map<string, string>()

  for (const tk of harnessOverview?.tasks ?? []) {
    const sid = normalizePrimarySessionId(tk?.primarySessionId || (tk?.metadata?.primarySessionId as string | undefined))
    if (tk?.taskId && sid) taskSessionById.set(tk.taskId, sid)
  }
  for (const ex of harnessOverview?.executions ?? []) {
    const sid = normalizePrimarySessionId(ex?.sessionId)
    if (ex?.taskId && sid && !taskSessionById.has(ex.taskId)) taskSessionById.set(ex.taskId, sid)
  }

  const seen = { run: new Set<string>(), pend: new Set<string>() }
  const addMarker = (kind: "run" | "pend", sid: string | null | undefined, key: string) => {
    const clean = normalizePrimarySessionId(sid)
    if (!clean || seen[kind].has(`${clean}:${key}`)) return
    seen[kind].add(`${clean}:${key}`)
    const row = (map[clean] ??= { hasRunningWorker: false, runningCount: 0, hasPendingDecision: false, pendingCount: 0 })
    if (kind === "run") {
      row.hasRunningWorker = true
      row.runningCount += 1
    } else {
      row.hasPendingDecision = true
      row.pendingCount += 1
    }
  }

  for (const act of agents?.activities ?? harnessOverview?.agents?.activities ?? []) {
    if (normalizeWorkerStatus(act.status) === "running") {
      addMarker("run", resolveActivityPrimarySessionId(act, harnessOverview), act.taskId ? `task:${act.taskId}` : `act:${act.id}`)
    }
  }
  for (const ex of harnessOverview?.executions ?? []) {
    if (ACTIVE_EXEC_STATUSES.has((ex.status || "").toUpperCase())) {
      addMarker("run", normalizePrimarySessionId(ex.sessionId) || (ex.taskId ? taskSessionById.get(ex.taskId) : undefined), ex.taskId ? `task:${ex.taskId}` : `exec:${ex.executionId}`)
    }
  }
  for (const tk of harnessOverview?.tasks ?? []) {
    const st = (tk.status || "").toUpperCase()
    if (st === "ACTIVE") addMarker("run", taskSessionById.get(tk.taskId), `task:${tk.taskId}`)
    else if (PENDING_TASK_STATUSES.has(st)) addMarker("pend", taskSessionById.get(tk.taskId), `${st === "IN_REVIEW" ? "approval" : "exception"}:${tk.submissionId || tk.taskId}`)
  }
  for (const item of pendingDecisions) {
    if (workspacePath && item.workspacePath && !matchesWorkspacePath(item.workspacePath, workspacePath)) continue
    addMarker("pend", (item.primarySessionId || "").trim() || (item.taskId ? taskSessionById.get(item.taskId) : undefined), `${item.category}:${item.escalationId || item.decisionId || item.submissionId || item.taskId || item.id}`)
  }
  for (const sm of workspaceSummaries) {
    if (workspacePath && sm.workspacePath && !matchesWorkspacePath(sm.workspacePath, workspacePath)) continue
    for (const sid of sm.runningSessionIds ?? []) if (sid.trim() && !map[sid.trim()]?.hasRunningWorker) addMarker("run", sid, `sm:run:${sid}`)
    for (const sid of sm.pendingSessionIds ?? []) if (sid.trim() && !map[sid.trim()]?.hasPendingDecision) addMarker("pend", sid, `sm:pend:${sid}`)
  }
  return map
}

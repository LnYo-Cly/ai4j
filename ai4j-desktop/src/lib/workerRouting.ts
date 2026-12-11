import { matchesWorkspacePath } from "@/lib/workbenchOverview"
import type { AgentActivityItem, AgentsSnapshot, HarnessExecution, HarnessOverview, RuntimeInstanceItem } from "@/types"
import type { IcebergInboxItem, IcebergWorkspaceInboxSummary } from "@/types/iceberg"

export type NormalizedWorkerStatus = "running" | "completed" | "failed"
export type UnifiedActivityState = "working" | "needs_you" | "blocked" | "done"
export type AgentEntityKind = "worker" | "subagent" | "squad"
export interface AgentEntityKindMeta {
  kind: AgentEntityKind
  labelKey: string
  isolatedWorktree: boolean
}
export interface CollaborationMessageItem {
  id: string
  sender: string
  recipient: string
  kind: "steer" | "handoff" | "update" | "escalation"
  text: string
  timestamp?: string
  workerId?: string | null
  taskId?: string | null
}
export interface SessionRoutingState {
  hasRunningWorker: boolean; runningCount: number; hasPendingDecision: boolean; pendingCount: number
}

const ACTIVE_EXEC_STATUSES = new Set(["RUNNING", "LEASED", "CLAIMED", "ACTIVE", "READY"])
const PENDING_TASK_STATUSES = new Set(["IN_REVIEW", "BLOCKED", "WAITING"])
const RUNNING_STATUSES = new Set(["running", "in_progress", "active", "pending", "leased", "working"])
const NEEDS_YOU_STATUSES = new Set(["waiting", "waiting_input", "needs_input", "needs_you", "awaiting_approval", "in_review"])
const FAILED_STATUSES = new Set(["failed", "error", "cancelled", "rejected", "blocked"])
const SYNTHETIC_LEASE_SESSION_RE = /^session_[0-9a-f]{32}$/i

export function normalizePrimarySessionId(raw: string | null | undefined): string | null {
  const s = (raw || "").trim()
  return !s || SYNTHETIC_LEASE_SESSION_RE.test(s) ? null : s
}

export function normalizeWorkerStatus(status: string | undefined | null): NormalizedWorkerStatus {
  const s = (status || "").trim().toLowerCase()
  return RUNNING_STATUSES.has(s) ? "running" : FAILED_STATUSES.has(s) ? "failed" : "completed"
}

/**
 * Normalizes SDK Workers, SubAgents, ACP CLIs, and remote executions into 4 Rex-style states:
 * working | needs_you | blocked | done
 */
export function normalizeActivityQuadState(
  activity: AgentActivityItem | null | undefined,
  overview?: HarnessOverview | null,
): UnifiedActivityState {
  if (!activity) return "done"
  const raw = (activity.status || "").trim().toLowerCase()
  if (NEEDS_YOU_STATUSES.has(raw)) return "needs_you"
  if (activity.steps?.some((st) => (st.status || "").toLowerCase() === "awaiting_approval")) return "needs_you"
  if (activity.taskId && overview) {
    const hasOpenEsc = (overview.escalations ?? []).some(
      (esc) => esc.taskId === activity.taskId && (esc.status || "").toUpperCase() === "OPEN",
    )
    if (hasOpenEsc) return "needs_you"
    const tk = (overview.tasks ?? []).find((t) => t.taskId === activity.taskId)
    const tkStatus = (tk?.status || "").toUpperCase()
    if (tkStatus === "IN_REVIEW" || tkStatus === "WAITING") return "needs_you"
    if (tkStatus === "BLOCKED") return "blocked"
  }
  if (FAILED_STATUSES.has(raw) || Boolean(activity.error?.trim())) return "blocked"
  if (RUNNING_STATUSES.has(raw)) return "working"
  return "done"
}

export function resolveAgentEntityKind(activity: AgentActivityItem | null | undefined): AgentEntityKindMeta {
  const cat = (activity?.category || "worker").toLowerCase()
  if (cat === "subagent") {
    return { kind: "subagent", labelKey: "overviewPanel.entitySubagent", isolatedWorktree: false }
  }
  if (cat === "team") {
    return { kind: "squad", labelKey: "overviewPanel.entitySquad", isolatedWorktree: Boolean(activity?.taskId) }
  }
  const isolated = Boolean(activity?.taskId || activity?.executionId || activity?.refId)
  return {
    kind: "worker",
    labelKey: isolated ? "overviewPanel.entityWorkerWorktree" : "overviewPanel.entityWorker",
    isolatedWorktree: isolated,
  }
}

export function buildCollaborationChannelFeed(input: {
  activities: AgentActivityItem[]
  sentSteers?: Record<string, Array<{ id: string; text: string; timestamp: string }>>
  overview?: HarnessOverview | null
  youLabel?: string
  leadLabel?: string
}): CollaborationMessageItem[] {
  const { activities, sentSteers = {}, overview, youLabel = "You", leadLabel = "Main Session" } = input
  const items: CollaborationMessageItem[] = []
  for (const act of activities) {
    const name = act.label || act.role || act.id
    if (act.summary?.trim()) {
      items.push({
        id: `dispatch:${act.id}`,
        sender: leadLabel,
        recipient: name,
        kind: "handoff",
        text: act.summary.trim(),
        workerId: act.id,
        taskId: act.taskId,
      })
    }
    for (const [idx, st] of (act.steps ?? []).entries()) {
      const k = (st.kind || "").toLowerCase()
      if ((k === "steer" || k === "handoff" || k === "message" || k === "peer") && st.summary?.trim()) {
        items.push({
          id: `step:${act.id}:${idx}`,
          sender: k === "steer" ? youLabel : name,
          recipient: k === "steer" ? name : leadLabel,
          kind: k === "steer" ? "steer" : "handoff",
          text: st.summary.trim(),
          workerId: act.id,
          taskId: act.taskId,
        })
      }
    }
    for (const st of sentSteers[act.id] ?? []) {
      items.push({
        id: st.id,
        sender: youLabel,
        recipient: name,
        kind: "steer",
        text: st.text,
        timestamp: st.timestamp,
        workerId: act.id,
        taskId: act.taskId,
      })
    }
    const preview = (act.outputPreview || act.liveOutput || "").trim()
    if (preview) {
      items.push({
        id: `out:${act.id}`,
        sender: name,
        recipient: leadLabel,
        kind: "update",
        text: preview.length > 260 ? `${preview.slice(0, 260)}…` : preview,
        workerId: act.id,
        taskId: act.taskId,
      })
    }
  }
  const activeTaskIds = new Set(activities.map((a) => a.taskId).filter(Boolean))
  for (const esc of overview?.escalations ?? []) {
    if ((esc.status || "").toUpperCase() !== "OPEN") continue
    if (activeTaskIds.size > 0 && esc.taskId && !activeTaskIds.has(esc.taskId)) continue
    const escExecId = ((esc as { executionId?: string | null }).executionId || "").trim()
    const owner =
      (escExecId
        ? activities.find((a) => a.executionId === escExecId || a.refId === escExecId)
        : undefined) ??
      (esc.taskId ? activities.find((a) => a.taskId === esc.taskId) : undefined) ??
      null
    items.push({
      id: `esc:${esc.escalationId}`,
      sender: owner ? (owner.label || owner.role || owner.id) : (esc.taskId || leadLabel),
      recipient: youLabel,
      kind: "escalation",
      text: esc.question || esc.reason || esc.escalationId,
      workerId: owner?.id ?? null,
      taskId: esc.taskId,
    })
  }
  return items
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

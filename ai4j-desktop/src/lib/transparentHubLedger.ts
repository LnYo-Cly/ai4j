import { DEFAULT_CENTER_BASE_PATH, HarnessCenterClient } from "@/api/centerClient"
import type { HttpTransport } from "@/api/http"
import type {
  CenterDecisionRecord, CenterEvidenceRecord, CenterFactRecord,
  CenterAgendaItem, CenterExecutionRecord, CenterProfile, CenterSupervisoryAgenda, CenterTaskRecord, CenterWorkRecord,
} from "@/api/centerTypes"
import {
  resolveWorkspaceBinding, type CenterConnectivityStatus, type ProjectBindingEntry,
} from "@/lib/centerIsolation"
import { loadCenterProfiles } from "@/lib/centerProfiles"
import type {
  HarnessEscalation, HarnessExecution, HarnessOverview, HarnessSubmission, HarnessTask, HarnessWork,
} from "@/types"

export type TransparentHubMode = "local" | "center" | "center_disconnected"

export interface TransparentHubRoute {
  mode: TransparentHubMode
  binding: ProjectBindingEntry | null
  centerId?: string
  projectId?: string
  tenantId?: string
  centerName?: string
  localFallbackAllowed: boolean
  failClosed: boolean
}

/**
 * Decides whether a workspace is served by the local ledger or transparently routed to a bound Hub
 * project. A remote-bound workspace NEVER falls back to local reads when the Hub is unreachable.
 */
export function resolveTransparentHubRoute(input: {
  workspacePath?: string | null
  bindings?: ReadonlyArray<ProjectBindingEntry> | null
  connectivity?: Record<string, CenterConnectivityStatus> | null
}): TransparentHubRoute {
  const binding = resolveWorkspaceBinding(input.workspacePath, input.bindings ?? undefined)
  if (!binding || binding.authority !== "REMOTE_CENTER_REQUIRED" || !binding.centerId) {
    return { mode: "local", binding: null, localFallbackAllowed: true, failClosed: false }
  }
  const status = input.connectivity?.[binding.centerId] ?? "unknown"
  const disconnected = status === "disconnected"
  return {
    mode: disconnected ? "center_disconnected" : "center",
    binding,
    centerId: binding.centerId,
    projectId: binding.projectId,
    tenantId: binding.tenantId,
    centerName: binding.centerName || binding.centerId,
    localFallbackAllowed: false,
    failClosed: disconnected,
  }
}

export interface HubLedgerSnapshotInput {
  binding: ProjectBindingEntry
  works: CenterWorkRecord[]
  tasks: CenterTaskRecord[]
  executions: CenterExecutionRecord[]
  facts?: CenterFactRecord[]
  decisions?: CenterDecisionRecord[]
  evidence?: CenterEvidenceRecord[]
  agenda: CenterSupervisoryAgenda | null
}

const asExecutionStatus = (status?: string | null): string => (status || "UNKNOWN").toUpperCase()

export function mapHubLedgerToOverview(input: HubLedgerSnapshotInput): HarnessOverview {
  const { binding, decisions = [], evidence = [] } = input
  const facts = (input.facts ?? []).map(fact => ({ ...fact, status: fact.valid ? "VALID" : "INVALIDATED" }))
  const scope = binding.scopeKey || binding.projectId || ""
  const tasks: HarnessTask[] = input.tasks.map((task) => ({
    taskId: task.taskId,
    scopeKey: task.scopeKey ?? binding.projectId ?? undefined,
    title: task.title || task.taskId,
    goal: task.goal ?? undefined,
    plan: task.plan ?? undefined,
    status: (task.status || "PLANNED").toUpperCase(),
    blockedReason: task.blockedReason ?? null,
    lastExecutionId: task.lastExecutionId ?? null,
    submissionId: task.submissionId ?? null,
    workId: task.workId ?? null,
    verticalKind: task.verticalKind ?? null,
    targetNodeId: task.targetNodeId ?? null,
    requiredTags: Array.isArray(task.requiredTags) ? [...task.requiredTags] : undefined,
    assignedAgentId: task.assignedAgentId ?? null,
    createdBy: task.createdBy ?? null,
    createdAtEpochMs: task.createdAtEpochMs,
    updatedAtEpochMs: task.updatedAtEpochMs,
    version: task.version,
    tags: Array.isArray(task.tags) ? [...task.tags] : undefined,
    metadata: task.metadata ?? undefined,
  }))

  const works: HarnessWork[] = input.works.map((work) => ({
    workId: work.workId,
    title: work.title || work.workId,
    goal: work.goal ?? undefined,
    status: work.status || "ACTIVE",
    taskIds: input.tasks.filter((task) => task.workId === work.workId).map((task) => task.taskId),
    metadata: work.metadata ?? undefined,
  }))

  const executions: HarnessExecution[] = input.executions.map((exec) => ({
    executionId: exec.executionId,
    taskId: exec.taskId ?? null,
    sessionId: exec.sessionId ?? null,
    status: asExecutionStatus(exec.status),
    attempt: exec.attempt,
    workerId: exec.workerId ?? exec.assignedNodeId ?? null,
    leaseId: exec.leaseId ?? null,
    fencingToken: exec.fencingToken,
    targetNodeId: exec.targetNodeId ?? exec.assignedNodeId ?? null,
    inputSummary: exec.inputSummary ?? null,
    updatedAtEpochMs: exec.updatedAtEpochMs,
    version: exec.version,
  }))

  const submissions: HarnessSubmission[] = input.tasks
    .filter((task) => Boolean(task.submissionId))
    .map((task) => ({
      submissionId: task.submissionId as string,
      taskId: task.taskId,
      executionId: task.lastExecutionId ?? null,
      createdAtEpochMs: task.updatedAtEpochMs,
    }))

  const escalations: HarnessEscalation[] = (input.agenda?.awaitingRuling ?? [])
    .filter((item) => (item.kind || "").toUpperCase() === "ESCALATION" || Boolean(item.escalationId))
    .map((item) => mapAgendaEscalation(item))

  const agenda = {
    awaitingRuling: (input.agenda?.awaitingRuling ?? []).map(mapAgendaItem),
    answeredPendingFollowUp: (input.agenda?.answeredPendingFollowUp ?? []).map(mapAgendaItem),
  }

  const counts = {
    active: tasks.filter((t) => t.status === "ACTIVE").length,
    inReview: tasks.filter((t) => t.status === "IN_REVIEW").length,
    done: tasks.filter((t) => t.status === "DONE").length,
    blocked: tasks.filter((t) => t.status === "BLOCKED").length,
  }

  return {
    harnessId: `hub:${binding.centerId}:${binding.projectId || "default"}`,
    scopeKey: scope,
    ledgerBackend: "center-hub",
    verticals: [],
    closeoutSettings: { profile: "standard", effectiveReview: true, effectiveConsent: true, autoReviewer: true },
    activeGoal: null,
    agents: { subagentTotal: 0, subagentRunning: 0, teamTotal: 0, teamRunning: 0, workerTotal: 0, workerRunning: 0, activities: [] },
    runtimes: [],
    runtimePool: null,
    acpPresets: [],
    stats: {
      totalTasks: tasks.length, activeTasks: counts.active, inReviewTasks: counts.inReview, doneTasks: counts.done,
      awaitingRuling: agenda.awaitingRuling.length, openEscalations: escalations.filter((e) => e.status === "OPEN").length,
      facts: facts.length, decisions: decisions.length, evidence: evidence.length, fleetNodes: 0, remoteConnections: 0,
      blueprints: 0, squadRuns: 0, stateVersion: 0, writerEpoch: 0,
    },
    agenda,
    tasks, executions, submissions,
    executionReviews: [], consents: [], escalations,
    facts, decisions, evidence, relations: [], works,
    todos: [], agentBlueprints: [], squadRuns: [],
    fleetNodes: [], remoteNodes: [], events: [],
    surfaceOverlaps: input.agenda?.surfaceOverlaps ?? [],
    surfaceOverlapsTruncated: input.agenda?.surfaceOverlapsTruncated,
  }
}

function mapAgendaItem(item: CenterAgendaItem): NonNullable<NonNullable<HarnessOverview["agenda"]>["awaitingRuling"]>[number] {
  return {
    itemId: item.itemId,
    kind: item.kind,
    entityId: item.submissionId || item.taskId || item.escalationId || item.itemId,
    taskId: item.taskId ?? undefined,
    submissionId: item.submissionId ?? undefined,
    title: item.title ?? undefined,
    summary: item.reason || item.question || undefined,
  }
}

function mapAgendaEscalation(item: CenterAgendaItem): HarnessEscalation {
  return {
    escalationId: item.escalationId || item.itemId,
    taskId: item.taskId ?? null,
    executionId: item.executionId ?? null,
    question: item.question || item.title || item.itemId,
    options: item.options,
    recommend: item.recommend ?? null,
    reason: item.reason ?? null,
    status: item.status || "OPEN",
    answer: item.answer ?? null,
    selectedOption: item.selectedOption ?? null,
    createdAtEpochMs: item.createdAtEpochMs,
  }
}

export interface ResolvedHubClientForBinding {
  client: HarnessCenterClient
  profile: CenterProfile | null
  error?: string
}

export function resolveHubProfileForBinding(binding: ProjectBindingEntry, profiles?: CenterProfile[]): CenterProfile | null {
  const list = profiles ?? loadCenterProfiles().profiles
  const centerId = (binding.centerId || "").trim()
  const centerUrl = (binding.centerUrl || "").trim().replace(/\/+$/, "").toLowerCase()
  return (
    list.find((p) => centerId && p.id === centerId) ??
    list.find((p) => centerUrl && (p.baseUrl || "").trim().replace(/\/+$/, "").toLowerCase() === centerUrl) ??
    null
  )
}

export function createHubClientForBinding(binding: ProjectBindingEntry, profiles?: CenterProfile[]): ResolvedHubClientForBinding {
  const profile = resolveHubProfileForBinding(binding, profiles)
  const baseUrl = (profile?.baseUrl || binding.centerUrl || "").trim()
  const accessToken = (profile?.accessToken || "").trim()
  if (!baseUrl && !profile?.isSameOrigin) {
    return { client: new HarnessCenterClient(), profile, error: "HUB_PROFILE_MISSING" }
  }
  if (!accessToken && !profile?.isSameOrigin) {
    return { client: new HarnessCenterClient({ baseUrl, basePath: profile?.basePath, tenantId: binding.tenantId || profile?.tenantId }), profile, error: "HUB_AUTH_REQUIRED" }
  }
  return {
    client: new HarnessCenterClient({
      profileId: profile?.id,
      baseUrl: profile?.isSameOrigin ? "" : baseUrl,
      basePath: profile?.basePath,
      accessToken,
      tenantId: binding.tenantId || profile?.tenantId,
    }),
    profile,
  }
}

export async function createBoundHubTask(
  binding: ProjectBindingEntry,
  input: { title: string; goal: string; idempotencyKey: string },
  profiles?: CenterProfile[],
): Promise<CenterTaskRecord> {
  const { client, profile, error } = createHubClientForBinding(binding, profiles)
  if (error) throw new Error(error)
  if (!profile) throw new Error("HUB_PROFILE_MISSING")
  // A URL fallback is useful for legacy reads, but cannot authorize a write from a different profile.
  const scopeKey = binding.projectId?.trim()
  const boundUrl = binding.centerUrl?.trim().replace(/\/+$/, "")
  if (binding.authority !== "REMOTE_CENTER_REQUIRED" || !scopeKey || !binding.tenantId
    || binding.centerId !== profile.id || (profile.tenantId && profile.tenantId !== binding.tenantId)
    || (boundUrl && boundUrl !== profile.baseUrl.trim().replace(/\/+$/, ""))) {
    throw new Error("HUB_BINDING_MISMATCH")
  }
  const { task } = await client.createTask({ scopeKey, title: input.title.trim(), goal: input.goal.trim() }, input.idempotencyKey)
  if (!task?.taskId?.trim() || task.scopeKey !== scopeKey) throw new Error("HUB_TASK_UNCONFIRMED")
  return task
}

export function syncHubSessionToDaemon(
  daemonClient: Pick<HttpTransport, "request"> | null | undefined,
  profile: CenterProfile | null | undefined,
  opts?: { discoveryOnly?: boolean; clear?: boolean },
): void {
  if (!daemonClient || typeof daemonClient.request !== "function" || !profile?.id) return
  const token = opts?.clear || opts?.discoveryOnly ? undefined : profile.accessToken?.trim()
  const baseUrl = (profile.baseUrl || "").trim()
  if (!token || !/^https?:\/\//i.test(baseUrl)) {
    void daemonClient.request("POST", "/harness/center/session", { centerId: profile.id }).catch(() => undefined)
    return
  }
  void daemonClient.request("POST", "/harness/center/session", {
    centerId: profile.id,
    baseUrl,
    basePath: profile.basePath || DEFAULT_CENTER_BASE_PATH,
    tenantId: profile.tenantId || profile.principal?.tenantId || "default",
    accessToken: token,
    principalId: profile.principal?.principalId,
  }).catch(() => undefined)
}

export async function fetchHubLedgerOverview(binding: ProjectBindingEntry, profiles?: CenterProfile[]): Promise<HarnessOverview> {
  const resolved = createHubClientForBinding(binding, profiles)
  if (resolved.error) throw new Error(resolved.error)
  const scope = (binding.projectId || "").trim()
  if (!scope) throw new Error("HUB_PROJECT_REQUIRED")
  const [works, tasks, executions, agenda, facts, decisions, evidence] = await Promise.all([
    resolved.client.listWorks({ scope, limit: 100 }),
    resolved.client.listTasks({ scope, limit: 100 }),
    resolved.client.listExecutions({ scope, limit: 100 }),
    resolved.client.getAgenda({ scope }),
    resolved.client.listFacts(scope),
    resolved.client.listDecisions(scope),
    resolved.client.listEvidence(scope),
  ])
  return mapHubLedgerToOverview({
    binding,
    works: works?.items ?? [],
    tasks: tasks?.items ?? [],
    executions: executions?.items ?? [],
    facts: facts.items,
    decisions: decisions.items,
    evidence: evidence.items,
    agenda: agenda ?? null,
  })
}

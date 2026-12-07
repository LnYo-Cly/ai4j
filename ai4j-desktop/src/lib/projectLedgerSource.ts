import type {
  ChatToolCall,
  ChatTurn,
  HarnessOverview,
  SessionListItem,
  SessionSnapshot,
} from "@/types"
import type {
  DecisionEnvelope,
  DelegationOwnership,
  DelegationStatus,
  DelegationView,
  LedgerEntryRecord,
  PreviewBotRecord,
  PreviewConversationTurn,
  PreviewGroupChat,
  PreviewProjectRecord,
  PreviewSessionItem,
  ProjectSyncBinding,
  SourceHealthAlert,
  TrustGrantRecord,
} from "@/types/nextGenPreview"
import {
  buildPreviewDaReportHtml,
  buildPreviewExplainerHtml,
  buildScenarioPack,
} from "./projectLedgerScenarios"

export { buildPreviewDaReportHtml, buildPreviewExplainerHtml }

export interface AggregatedPreviewWorkspace {
  projects: PreviewProjectRecord[]
  delegations: DelegationView[]
  decisions: DecisionEnvelope[]
  turns: PreviewConversationTurn[]
  bots: PreviewBotRecord[]
  groups: PreviewGroupChat[]
  ledgerEntries: LedgerEntryRecord[]
  trustGrants: TrustGrantRecord[]
  healthAlerts: SourceHealthAlert[]
}

export interface LiveGovernanceClient {
  answerEscalation: (payload: { escalationId: string; answer: string }) => Promise<unknown>
  resolveHarnessDecision: (decisionId: string, status: "ACCEPTED" | "REJECTED") => Promise<unknown>
  completeHarnessTask: (taskId: string, submissionId: string, actor?: string) => Promise<unknown>
}

export interface PreviewOverlayState {
  projectSyncOverrides: Record<string, ProjectSyncBinding>
  localSessionsByProject: Record<string, PreviewSessionItem[]>
  localDelegations: DelegationView[]
  delegationOverrides: Record<string, Partial<DelegationView>>
  decisionStatusOverrides: Record<string, DecisionEnvelope["status"]>
  localTurns: PreviewConversationTurn[]
  l0TurnOverrides: Record<string, { undone?: boolean; promotedTaskId?: string }>
}

export async function dispatchLiveDecisionAction(
  decision: DecisionEnvelope,
  action: "approve" | "reject",
  client: LiveGovernanceClient | null | undefined,
  opts?: { replyText?: string },
): Promise<boolean> {
  if (!decision.liveRef) return false
  if (!client) {
    throw new Error("Harness daemon client is not connected")
  }
  const ref = decision.liveRef
  if (ref.kind === "escalation") {
    const customAnswer = opts?.replyText?.trim()
    await client.answerEscalation({
      escalationId: ref.id,
      answer: customAnswer || (action === "approve" ? "Approved" : "Rejected"),
    })
    return true
  }
  if (ref.kind === "decision") {
    await client.resolveHarnessDecision(ref.id, action === "approve" ? "ACCEPTED" : "REJECTED")
    return true
  }
  if (ref.kind === "task") {
    if (action !== "approve") {
      throw new Error("Live in-review tasks must use rework instead of direct rejection")
    }
    if (!ref.submissionId) {
      throw new Error(`Missing submissionId for live task ${ref.id}`)
    }
    await client.completeHarnessTask(ref.id, ref.submissionId, "agent:ceo")
    return true
  }
  return false
}

export function mergeLiveWithOverlays(
  base: AggregatedPreviewWorkspace,
  overlays: PreviewOverlayState,
): {
  projects: PreviewProjectRecord[]
  delegations: DelegationView[]
  decisions: DecisionEnvelope[]
  turns: PreviewConversationTurn[]
} {
  const decisions = base.decisions.map((item) => {
    const override = overlays.decisionStatusOverrides[item.id]
    return override ? { ...item, status: override } : item
  })

  const projects = base.projects.map((project) => {
    const extraLocalSessions = project.live
      ? []
      : (overlays.localSessionsByProject[project.id] ?? [])
    const existingIds = new Set(extraLocalSessions.map((s) => s.sessionId))
    const mergedSessions = [
      ...extraLocalSessions,
      ...project.sessions.filter((s) => !existingIds.has(s.sessionId)),
    ]
    return {
      ...project,
      sync: overlays.projectSyncOverrides[project.id] ?? project.sync,
      sessions: mergedSessions,
      unreadDecisions: decisions.filter(
        (d) => d.projectId === project.id && d.status === "pending",
      ).length,
    }
  })

  const localIds = new Set(overlays.localDelegations.map((d) => d.id))
  const delegations = [
    ...overlays.localDelegations,
    ...base.delegations.filter((d) => !localIds.has(d.id)),
  ].map((task) => {
    const patch = overlays.delegationOverrides[task.id]
    return patch ? { ...task, ...patch } : task
  })

  const baseTurnIds = new Set(base.turns.map((t) => t.id))
  const combinedTurns = [
    ...base.turns,
    ...overlays.localTurns.filter((t) => !baseTurnIds.has(t.id)),
  ]
  const latestLocalBySession = new Map<string, string>()
  for (const turn of overlays.localTurns) {
    latestLocalBySession.set(`${turn.projectId}::${turn.sessionId}`, turn.id)
  }

  const turns = combinedTurns.map((turn) => {
    const key = `${turn.projectId}::${turn.sessionId}`
    const latestLocalId = latestLocalBySession.get(key)
    const completed = latestLocalId ? turn.id !== latestLocalId : turn.completed
    const l0Patch = overlays.l0TurnOverrides[turn.id]
    if (!l0Patch && completed === turn.completed) return turn
    return {
      ...turn,
      completed,
      ...(turn.l0QuickEdit && l0Patch
        ? { l0QuickEdit: { ...turn.l0QuickEdit, ...l0Patch } }
        : {}),
    }
  })

  return { projects, delegations, decisions, turns }
}

export function isValidBotProjectBinding(
  boundProjectId: string | string[] | null | undefined,
): boolean {
  if (boundProjectId === null || boundProjectId === undefined) return true
  if (Array.isArray(boundProjectId)) return boundProjectId.length <= 1
  return typeof boundProjectId === "string"
}

function mapHarnessTaskStatus(status?: string | null): DelegationStatus {
  switch ((status || "").toUpperCase()) {
    case "ACTIVE":
    case "RUNNING":
      return "active"
    case "BLOCKED":
    case "WAITING":
      return "blocked"
    case "IN_REVIEW":
    case "SUBMITTED":
      return "in_review"
    case "DONE":
    case "COMPLETED":
      return "done"
    default:
      return "planned"
  }
}

function formatEpochShort(epochMs?: number): string {
  if (!epochMs) return "刚刚"
  try {
    return new Date(epochMs).toTimeString().slice(0, 5)
  } catch {
    return "刚刚"
  }
}

export function filterDelegations(
  delegations: DelegationView[],
  opts: {
    projectId?: string | null
    status?: DelegationStatus | "all"
    ownership?: DelegationOwnership | "all"
    query?: string
  },
): DelegationView[] {
  const q = (opts.query || "").trim().toLowerCase()
  return delegations.filter((item) => {
    if (opts.projectId && item.projectId !== opts.projectId) return false
    if (opts.status && opts.status !== "all" && item.status !== opts.status) return false
    if (opts.ownership && opts.ownership !== "all" && item.ownership !== opts.ownership) return false
    if (q) {
      const hay = `${item.id} ${item.title} ${item.accountableCeo} ${item.executorIdentity} ${item.projectName}`.toLowerCase()
      if (!hay.includes(q)) return false
    }
    return true
  })
}

export function filterDecisions(
  decisions: DecisionEnvelope[],
  opts: {
    projectId?: string | "all"
    kind?: DecisionEnvelope["kind"] | "all"
    includeResolved?: boolean
    query?: string
  },
): DecisionEnvelope[] {
  const q = (opts.query || "").trim().toLowerCase()
  return decisions.filter((item) => {
    if (!opts.includeResolved && item.status !== "pending") return false
    if (opts.projectId && opts.projectId !== "all" && item.projectId !== opts.projectId) return false
    if (opts.kind && opts.kind !== "all" && item.kind !== opts.kind) return false
    if (q) {
      const hay = `${item.title} ${item.summary} ${item.projectName} ${item.peerRequest?.requesterName ?? ""}`.toLowerCase()
      if (!hay.includes(q)) return false
    }
    return true
  })
}

export function computeSourceHealthAlerts(projects: PreviewProjectRecord[]): SourceHealthAlert[] {
  const grouped = new Map<string, SourceHealthAlert>()
  for (const project of projects) {
    if (project.sync.mode !== "company_hub" || project.sync.health === "online") continue
    const key = `${project.sync.hubUrl}|${project.sync.health}`
    const existing = grouped.get(key)
    if (existing) {
      if (!existing.affectedProjects.includes(project.name)) {
        existing.affectedProjects.push(project.name)
      }
      continue
    }
    grouped.set(key, {
      sourceId: key,
      hubLabel: project.sync.hubLabel || project.sync.hubUrl,
      hubUrl: project.sync.hubUrl,
      state: project.sync.health,
      affectedProjects: [project.name],
      message:
        project.sync.healthDetail ||
        (project.sync.health === "auth_expired"
          ? "登录凭证已过期，部分团队项目的待拍板可能未同步"
          : "暂时无法连接该中心节点，当前仅展示本地与可达项目"),
    })
  }
  return Array.from(grouped.values())
}

export function mapLiveTurnsToPreviewTurns(
  turns: ChatTurn[],
  projectId: string,
  sessionId: string,
): PreviewConversationTurn[] {
  const pairs: PreviewConversationTurn[] = []
  let pendingUser: ChatTurn | null = null

  const pushPair = (user: ChatTurn | null, assistant: ChatTurn | null, isLast: boolean) => {
    const tools: ChatToolCall[] = assistant?.tools ?? []
    const actionRail = tools.map((tool) => {
      const toolName = (tool.rawName || tool.verb || "tool").toLowerCase()
      return {
        kind:
          toolName.includes("edit") || toolName.includes("write")
            ? ("edit" as const)
            : toolName.includes("bash") || toolName.includes("shell")
              ? ("command" as const)
              : ("read" as const),
        label: tool.target ? `${tool.verb} ${tool.target}` : tool.rawName || tool.verb,
        detail: tool.summary || tool.arguments || "",
      }
    })
    pairs.push({
      id: assistant?.id || user?.id || `turn-live-${pairs.length}`,
      projectId,
      sessionId,
      userText: user?.text || "",
      timestamp: assistant?.timestamp || user?.timestamp || "",
      completed: !assistant?.streaming && !isLast,
      stepCount: Math.max(1, tools.length + (assistant?.thinking ? 1 : 0)),
      durationSec: Math.max(1, Math.round((assistant?.turnUsage?.durationMs ?? 1200) / 1000)),
      thinkingSummary: assistant?.thinking || "",
      actionRail,
      conclusion: assistant?.text || (assistant?.streaming ? "正在生成回复…" : ""),
    })
  }

  for (let i = 0; i < turns.length; i++) {
    const item = turns[i]
    if (item.role === "user") {
      if (pendingUser) pushPair(pendingUser, null, false)
      pendingUser = item
    } else if (item.role === "assistant") {
      pushPair(pendingUser, item, i === turns.length - 1)
      pendingUser = null
    }
  }
  if (pendingUser) pushPair(pendingUser, null, true)
  return pairs
}

export function aggregateProjectWorkspace(opts: {
  workspaceName: string
  activeWorkspacePath: string | null
  workspaces: SessionSnapshot[]
  sessions: SessionListItem[]
  activeSessionId: string | null
  liveTurns: ChatTurn[]
  harnessOverview: HarnessOverview | null
  includePreviewScenarios?: boolean
}): AggregatedPreviewWorkspace {
  const primaryId = opts.activeWorkspacePath || "local-primary"
  const primaryName = opts.workspaceName || "ai4j-sdk"
  const liveProjects: PreviewProjectRecord[] = []
  const seenIds = new Set<string>()

  const pushProject = (id: string, name: string, path?: string) => {
    if (!id || seenIds.has(id)) return
    seenIds.add(id)
    const projectSessions: PreviewSessionItem[] =
      id === primaryId
        ? opts.sessions.map((s) => ({
            sessionId: s.sessionId,
            projectId: id,
            title: s.summary?.trim() || `会话 ${s.sessionId.slice(0, 8)}`,
            updatedAt: formatEpochShort(s.updatedAt),
            active: s.sessionId === opts.activeSessionId,
            running: s.running,
            live: true,
          }))
        : []
    if (projectSessions.length === 0) {
      projectSessions.push({
        sessionId: opts.activeSessionId && id === primaryId ? opts.activeSessionId : `sess-default-${id}`,
        projectId: id,
        title: "主对话会话",
        updatedAt: "刚刚",
        active: id === primaryId,
        live: id === primaryId,
      })
    }
    liveProjects.push({
      id,
      name,
      path,
      live: true,
      unreadDecisions: 0,
      sync: {
        mode: "local_only",
        hubUrl: "",
        hubLabel: "仅本地台账",
        projectKey: name,
        governanceMode: "strict_ha",
        isolatePersonalMemory: true,
        health: "online",
      },
      sessions: projectSessions,
    })
  }

  pushProject(primaryId, primaryName, opts.activeWorkspacePath ?? undefined)
  for (const ws of opts.workspaces) {
    const wsPath = ws.workspace || ws.sessionId || ""
    if (!wsPath) continue
    const wsName =
      ws.workspaceName ||
      ws.workspace?.split(/[\\/]/).filter(Boolean).pop() ||
      wsPath
    pushProject(wsPath, wsName, ws.workspace)
  }

  const liveDelegations: DelegationView[] = (opts.harnessOverview?.tasks ?? []).map((task) => ({
    id: task.taskId,
    projectId: primaryId,
    projectName: primaryName,
    title: task.title,
    status: mapHarnessTaskStatus(task.status),
    ownership: "mine",
    accountableCeo: "我 (Main CEO)",
    executorIdentity: task.assignedAgentId || "local-worker",
    executorRuntime: task.targetNodeId || "Local Runtime",
    updatedAt: formatEpochShort(task.updatedAtEpochMs),
    commitsCount: task.submissionId ? 1 : 0,
    changedFilesCount: task.artifactNames?.length ?? 0,
    testsPassed: 0,
    testsTotal: 0,
    premiseChallenge: task.blockedReason || null,
    contractSummary: task.goal || task.title,
    reviewSummary: task.status === "IN_REVIEW" ? "等待 CEO 审阅并拍板" : "按 Harness 契约推进中",
    evidenceArtifacts: [],
    diffFiles: [],
    liveTaskId: task.taskId,
  }))

  const submissionsById = new Map(
    (opts.harnessOverview?.submissions ?? []).map((s) => [s.submissionId, s]),
  )

  const liveDecisions: DecisionEnvelope[] = [
    ...(opts.harnessOverview?.escalations ?? [])
      .filter((e) => e.status === "OPEN")
      .map((e) => ({
        id: `live-esc-${e.escalationId}`,
        kind: "escalation" as const,
        projectId: primaryId,
        projectName: primaryName,
        taskId: e.taskId ?? undefined,
        title: e.question || `升级决策 ${e.escalationId}`,
        summary: e.reason || e.recommend || "Worker 请求 CEO 裁决",
        createdAt: formatEpochShort(e.createdAtEpochMs),
        status: "pending" as const,
        liveRef: { kind: "escalation" as const, id: e.escalationId },
      })),
    ...(opts.harnessOverview?.decisions ?? [])
      .filter((d) => d.status === "PROPOSED")
      .map((d) => ({
        id: `live-dec-${d.decisionId}`,
        kind: "decision_proposal" as const,
        projectId: primaryId,
        projectName: primaryName,
        title: d.question,
        summary: d.rationale || d.chosenOption || "待裁决架构/方向方案",
        createdAt: formatEpochShort(d.createdAtEpochMs),
        status: "pending" as const,
        liveRef: { kind: "decision" as const, id: d.decisionId },
      })),
    ...(opts.harnessOverview?.tasks ?? [])
      .filter((task) => task.status === "IN_REVIEW" && Boolean(task.submissionId))
      .map((task) => {
        const sub = task.submissionId ? submissionsById.get(task.submissionId) : undefined
        return {
          id: `live-task-${task.taskId}`,
          kind: "acceptance" as const,
          projectId: primaryId,
          projectName: primaryName,
          taskId: task.taskId,
          title: `${task.taskId} · ${task.title}`,
          summary: sub?.completionClaim || task.goal || "任务已提交等待 CEO 验收",
          createdAt: formatEpochShort(task.updatedAtEpochMs),
          submissionDigest: sub?.submissionDigest,
          status: "pending" as const,
          liveRef: {
            kind: "task" as const,
            id: task.taskId,
            submissionId: task.submissionId ?? null,
          },
        }
      }),
  ]

  const liveLedgerEntries: LedgerEntryRecord[] = (opts.harnessOverview?.decisions ?? []).map((d) => ({
    id: d.decisionId,
    projectId: primaryId,
    kind: "decision" as const,
    title: d.question,
    status: d.status,
    detail: d.rationale || d.chosenOption || "",
    source: "Live Harness",
    timestamp: formatEpochShort(d.createdAtEpochMs),
  }))

  const liveSessionKey =
    opts.activeSessionId || liveProjects[0]?.sessions[0]?.sessionId || "sess-live"
  const livePreviewTurns = mapLiveTurnsToPreviewTurns(opts.liveTurns, primaryId, liveSessionKey)

  const scenario =
    opts.includePreviewScenarios !== false ? buildScenarioPack(primaryId, primaryName) : null

  const projects = scenario
    ? [...liveProjects, ...scenario.extraProjects.filter((p) => !seenIds.has(p.id))]
    : liveProjects

  const decisions = scenario ? [...liveDecisions, ...scenario.decisions] : liveDecisions
  for (const project of projects) {
    project.unreadDecisions = decisions.filter(
      (d) => d.projectId === project.id && d.status === "pending",
    ).length
  }

  return {
    projects,
    delegations: scenario ? [...liveDelegations, ...scenario.delegations] : liveDelegations,
    decisions,
    turns: scenario ? [...livePreviewTurns, ...scenario.turns] : livePreviewTurns,
    bots: scenario ? scenario.bots : [],
    groups: scenario ? scenario.groups : [],
    ledgerEntries: scenario ? [...liveLedgerEntries, ...scenario.ledgerEntries] : liveLedgerEntries,
    trustGrants: scenario ? scenario.trustGrants : [],
    healthAlerts: computeSourceHealthAlerts(projects),
  }
}

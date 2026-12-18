import type { CenterConflictAlert, CenterPeerMessageRecord, CenterSupervisoryAgenda, CenterTaskRecord } from "@/api/centerTypes"
import { isResidentCeoProposalPending, RESIDENT_CEO_PROPOSAL_CODE, type ResidentCeoProposal } from "@/lib/residentCeoTypes"
import type { HarnessOverview } from "@/types"
import type {
  IcebergEnrichedTask, IcebergGlobalInboxResponse, IcebergInboxCategory, IcebergInboxCounts, IcebergInboxItem,
} from "@/types/iceberg"

const SYNTHETIC_SESSION_RE = /^session_[0-9a-f]{32}$/i

export const emptyInboxCounts = (): IcebergInboxCounts => ({ escalation: 0, decision: 0, approval: 0, exception: 0 })

export function computeInboxCounts(items: IcebergInboxItem[]): IcebergInboxCounts {
  const counts = emptyInboxCounts()
  for (const item of items) {
    if (item.category in counts) counts[item.category] += 1
  }
  return counts
}

export function mergeGlobalInboxSources(
  localInbox: IcebergGlobalInboxResponse | null, remoteItems: IcebergInboxItem[] = [],
): IcebergGlobalInboxResponse {
  const byId = new Map<string, IcebergInboxItem>()
  for (const item of localInbox?.items || []) if (item?.id) byId.set(item.id, item)
  for (const item of remoteItems) if (item?.id && !byId.has(item.id)) byId.set(item.id, item)
  const merged = Array.from(byId.values()).sort(
    (a, b) => (b.updatedAtEpochMs || b.createdAtEpochMs || 0) - (a.updatedAtEpochMs || a.createdAtEpochMs || 0),
  )
  const syncConflicts = Array.isArray(localInbox?.syncConflicts)
    ? localInbox.syncConflicts.filter((c) => Boolean(c?.id))
    : []
  return {
    workspacesScanned: localInbox?.workspacesScanned || 0, totalCount: merged.length,
    counts: computeInboxCounts(merged), items: merged, syncConflicts, workspaceSummaries: localInbox?.workspaceSummaries,
  }
}

export function filterInboxItems(
  items: IcebergInboxItem[], category: IcebergInboxCategory | "all", workspacePath?: string | null,
): IcebergInboxItem[] {
  const normalizedWs = (workspacePath || "").trim().toLowerCase()
  return items.filter(
    (item) => (category === "all" || item.category === category) && (!normalizedWs || (item.workspacePath || "").trim().toLowerCase() === normalizedWs),
  )
}

export function extractCenterInboxItems(input: {
  centerProfileId: string; centerName: string; projectKey?: string | null
  agenda?: CenterSupervisoryAgenda | null; tasks?: CenterTaskRecord[]
}): IcebergInboxItem[] {
  const items: IcebergInboxItem[] = []
  const seen = new Set<string>()
  const seenApprovalTasks = new Set<string>()
  const seenApprovalSubs = new Set<string>()
  const seenExceptionTasks = new Set<string>()
  const projectKey = (input.projectKey || "").trim() || null
  const matchesProject = (scopeKey?: string | null) =>
    !projectKey || Boolean(scopeKey && (scopeKey === projectKey || scopeKey.startsWith(`${projectKey}:`) || scopeKey.startsWith(`${projectKey}/`)))

  const pushCenter = (
    category: IcebergInboxCategory, key: string, scopeKey: string | null | undefined,
    fields: Omit<IcebergInboxItem, "id" | "category" | "source" | "workspaceName" | "scopeKey" | "centerProfileId" | "centerName" | "projectKey">,
  ): boolean => {
    const id = `center::${input.centerProfileId}::${category}::${key}`
    if (seen.has(id)) return false
    seen.add(id)
    items.push({
      id, category, source: "center", workspaceName: input.centerName, scopeKey: scopeKey || projectKey,
      centerProfileId: input.centerProfileId, centerName: input.centerName, projectKey, ...fields,
    })
    return true
  }

  for (const a of input.agenda?.awaitingRuling || []) {
    if (!a || !matchesProject(a.scopeKey)) continue
    const kindUpper = (a.kind || "").toUpperCase()
    const category: IcebergInboxCategory =
      /UNKNOWN|BLOCK|FAIL/.test(kindUpper) ? "exception"
        : /ESCALATION|USER_INPUT_WAIT|WAIT/.test(kindUpper) ? "escalation"
          : kindUpper.includes("DECISION") ? "decision" : "approval"
    const derivedSubId = a.submissionId || (a.itemId?.startsWith("consent_pending:") ? a.itemId.slice("consent_pending:".length) : null)
    const added = pushCenter(category, a.itemId || a.escalationId || derivedSubId || a.taskId || "", a.scopeKey, {
      title: a.title || a.question || a.taskId || a.itemId, summary: a.reason || a.question || null,
      status: a.status || "AWAITING_RULING", createdAtEpochMs: a.createdAtEpochMs, updatedAtEpochMs: a.updatedAtEpochMs || a.createdAtEpochMs,
      taskId: a.taskId || null, executionId: a.executionId || null, submissionId: derivedSubId,
      escalationId: a.escalationId || null, decisionId: (a as unknown as { decisionId?: string | null }).decisionId || null,
      question: a.question || null, options: Array.isArray(a.options) ? a.options : undefined,
      recommendedOption: a.recommend || null, blockedReason: category === "exception" ? a.reason || null : null,
      code: kindUpper.includes("PENDING_CONSENT") ? "PENDING_CONSENT" : kindUpper.includes("UNKNOWN") ? "UNKNOWN_EXECUTION" : category === "escalation" ? "ESCALATION" : null,
    })
    if (!added) continue
    if (category === "approval") {
      if (a.taskId) seenApprovalTasks.add(a.taskId)
      if (derivedSubId) seenApprovalSubs.add(derivedSubId)
    } else if (category === "exception" && a.taskId) {
      seenExceptionTasks.add(a.taskId)
    }
  }

  for (const task of input.tasks || []) {
    if (!task || !matchesProject(task.scopeKey)) continue
    const st = (task.status || "").toUpperCase()
    if (st !== "IN_REVIEW" && st !== "BLOCKED") continue
    const isReview = st === "IN_REVIEW"
    if (isReview ? seenApprovalTasks.has(task.taskId) || Boolean(task.submissionId && seenApprovalSubs.has(task.submissionId)) : seenExceptionTasks.has(task.taskId)) continue
    const added = pushCenter(isReview ? "approval" : "exception", task.taskId, task.scopeKey, {
      title: task.title || task.taskId, summary: isReview ? task.goal || null : task.blockedReason || task.goal || null,
      status: task.status, createdAtEpochMs: task.createdAtEpochMs, updatedAtEpochMs: task.updatedAtEpochMs || task.createdAtEpochMs,
      taskId: task.taskId, executionId: task.lastExecutionId || null,
      ...(isReview ? { submissionId: task.submissionId || null } : { blockedReason: task.blockedReason || null }),
    })
    if (!added) continue
    if (isReview) {
      seenApprovalTasks.add(task.taskId)
      if (task.submissionId) seenApprovalSubs.add(task.submissionId)
    } else {
      seenExceptionTasks.add(task.taskId)
    }
  }
  return items
}

/**
 * Aggregates teammate PeerRequest / proposal messages from a Hub center into the unified
 * "需要你" inbox. Worker-to-worker chatter is never included; only structured requests/proposals
 * addressed to the current actor surface here.
 */
export function extractCenterPeerInboxItems(input: {
  centerProfileId: string; centerName: string; projectKey?: string | null
  messages?: CenterPeerMessageRecord[] | null
}): IcebergInboxItem[] {
  const items: IcebergInboxItem[] = []
  const projectKey = (input.projectKey || "").trim() || null
  for (const msg of input.messages || []) {
    if (!msg || !msg.messageId) continue
    const status = (msg.status || "").toUpperCase()
    if (status && status !== "UNREAD" && status !== "OPEN") continue
    const typeRaw = (msg.messageType || "").toUpperCase()
    const payloadKind = String(msg.payload?.kind || msg.payload?.requestType || "").toUpperCase()
    const isRequest = typeRaw === "REQUEST" || typeRaw === "PROPOSAL" || payloadKind.includes("REQUEST") || payloadKind.includes("PROPOSAL")
    if (!isRequest) continue
    const scopeKey = typeof msg.metadata?.scopeKey === "string" ? msg.metadata.scopeKey : typeof msg.payload?.scopeKey === "string" ? msg.payload.scopeKey : null
    if (projectKey && scopeKey && scopeKey !== projectKey && !scopeKey.startsWith(`${projectKey}:`) && !scopeKey.startsWith(`${projectKey}/`)) continue
    const id = `center::${input.centerProfileId}::peer::${msg.messageId}`
    const title = (typeof msg.payload?.title === "string" && msg.payload.title.trim())
      || (msg.topic && msg.topic.trim())
      || (msg.body ? msg.body.trim().slice(0, 80) : `PeerRequest ${msg.messageId}`)
    items.push({
      id, category: "decision", source: "center",
      workspaceName: input.centerName, scopeKey: scopeKey || projectKey,
      centerProfileId: input.centerProfileId, centerName: input.centerName, projectKey,
      title, summary: msg.body || null, status: msg.status || "UNREAD",
      createdAtEpochMs: msg.createdAtEpochMs, updatedAtEpochMs: msg.updatedAtEpochMs || msg.createdAtEpochMs,
      taskId: typeof msg.payload?.taskId === "string" ? msg.payload.taskId : null,
      question: msg.body || null,
      recommendedOption: typeof msg.payload?.recommendation === "string" ? msg.payload.recommendation : null,
      code: "PEER_REQUEST",
      rationale: typeof msg.senderActorId === "string" ? msg.senderActorId : null,
    })
  }
  return items
}

/**
 * Surfaces Hub EPOCH_FENCED (and stale read-set) conflict alerts as exception inbox items so
 * fenced fences / lease epochs never get lost outside the Center Control Plane.
 */
export function extractCenterConflictInboxItems(input: {
  centerProfileId: string; centerName: string; projectKey?: string | null
  conflicts?: CenterConflictAlert[] | null
}): IcebergInboxItem[] {
  const items: IcebergInboxItem[] = []
  const projectKey = (input.projectKey || "").trim() || null
  for (const alert of input.conflicts || []) {
    if (!alert || !alert.id) continue
    const code = (alert.code || "").toUpperCase()
    if (code !== "EPOCH_FENCED" && code !== "STALE_READ_SET" && code !== "ZERO_CREDENTIAL_VIOLATION") continue
    items.push({
      id: `center::${input.centerProfileId}::conflict::${alert.id}`,
      category: "exception", source: "center",
      workspaceName: input.centerName, scopeKey: projectKey,
      centerProfileId: input.centerProfileId, centerName: input.centerName, projectKey,
      title: `${code}${alert.entityId ? ` · ${alert.entityId}` : ""}`,
      summary: alert.message || alert.upgradeGuidance || null,
      status: "BLOCKED", code,
      blockedReason: alert.message || code,
      error: alert.message || null,
      createdAtEpochMs: alert.occurredAtEpochMs, updatedAtEpochMs: alert.occurredAtEpochMs,
    })
  }
  return items
}

export function isHighPriorityNeedsYouItem(item: IcebergInboxItem): boolean {
  if (item.category === "escalation") return true
  if (item.category === "exception") return true
  if (item.category === "approval") return true
  const code = (item.code || "").toUpperCase()
  return code === "EPOCH_FENCED" || code === "PEER_REQUEST" || code === RESIDENT_CEO_PROPOSAL_CODE
}

/**
 * Merges pending Resident CEO Tier 1 proposals into the unified Needs You inbox so proposal
 * approvals share scope counts, sidebar badges and red-dot notifications with other decisions.
 */
export function extractResidentCeoProposalInboxItems(input: {
  proposals?: ResidentCeoProposal[] | null
  workspacePath?: string | null
  workspaceName?: string | null
}): IcebergInboxItem[] {
  const items: IcebergInboxItem[] = []
  for (const proposal of input.proposals || []) {
    if (!proposal?.proposalId || !isResidentCeoProposalPending(proposal)) continue
    items.push({
      id: `resident-ceo::proposal::${proposal.proposalId}`,
      category: "approval",
      source: "local",
      workspacePath: proposal.workspacePath || input.workspacePath || null,
      workspaceName: input.workspaceName || "Current Workspace",
      title: proposal.title || proposal.intent || `Proposal ${proposal.proposalId}`,
      summary: proposal.intent || proposal.title || null,
      status: proposal.status || "OPEN",
      createdAtEpochMs: proposal.createdAtEpochMs ?? undefined,
      updatedAtEpochMs: proposal.updatedAtEpochMs ?? proposal.createdAtEpochMs ?? undefined,
      taskId: proposal.taskId ?? null,
      code: RESIDENT_CEO_PROPOSAL_CODE,
      question: proposal.intent || null,
      rationale: proposal.senderId || null,
      proposal,
    })
  }
  return items
}

export function selectNewHighPriorityNeedsYouItems(
  previousIds: ReadonlySet<string>,
  items: ReadonlyArray<IcebergInboxItem>,
): IcebergInboxItem[] {
  const seen = new Set<string>()
  const out: IcebergInboxItem[] = []
  for (const item of items) {
    if (!item?.id || previousIds.has(item.id) || seen.has(item.id)) continue
    seen.add(item.id)
    if (isHighPriorityNeedsYouItem(item)) out.push(item)
  }
  return out
}

export function deriveLocalWorkspaceMicroCards(
  overview: HarnessOverview | null, workspacePath: string | null, workspaceName = "Current Workspace",
): IcebergInboxItem[] {
  if (!overview) return []
  const items: IcebergInboxItem[] = []
  const wsKey = workspacePath || "local"
  const submissionsById = new Map((overview.submissions || []).filter((s) => s?.submissionId).map((s) => [s.submissionId, s] as const))
  const approvedSubIds = new Set((overview.consents || []).filter((c) => c?.approved && c.submissionId).map((c) => c.submissionId))
  const reviewsBySub = new Map((overview.executionReviews || []).filter((r) => r?.submissionId).map((r) => [r.submissionId, r] as const))
  const taskSessionById = new Map<string, string>()
  const realSession = (raw?: string | null) => {
    const s = (raw || "").trim()
    return s && !SYNTHETIC_SESSION_RE.test(s) ? s : null
  }
  for (const tk of overview.tasks || []) {
    const sid = realSession(tk?.primarySessionId || (tk?.metadata?.primarySessionId as string | undefined))
    if (tk?.taskId && sid) taskSessionById.set(tk.taskId, sid)
  }
  for (const ex of overview.executions || []) {
    const sid = realSession(ex?.sessionId)
    if (ex?.taskId && sid && !taskSessionById.has(ex.taskId)) taskSessionById.set(ex.taskId, sid)
  }

  const pushLocal = (
    category: IcebergInboxCategory, key: string,
    fields: Omit<IcebergInboxItem, "id" | "category" | "source" | "workspacePath" | "workspaceName" | "scopeKey">,
  ) => items.push({
    id: `local::${wsKey}::${category}::${key}`, category, source: "local",
    workspacePath, workspaceName, scopeKey: overview.scopeKey || null, ...fields,
  })
  const resolveSession = (primary?: string | null, taskId?: string | null) =>
    (primary || "").trim() || (taskId ? taskSessionById.get(taskId) ?? null : null)

  for (const esc of overview.escalations || []) {
    if (!esc || (esc.status || "").toUpperCase() !== "OPEN") continue
    pushLocal("escalation", esc.escalationId, {
      title: esc.question, summary: esc.reason || null, status: esc.status,
      createdAtEpochMs: esc.createdAtEpochMs, updatedAtEpochMs: esc.createdAtEpochMs,
      taskId: esc.taskId || null, executionId: esc.executionId || null, primarySessionId: resolveSession(esc.primarySessionId, esc.taskId),
      escalationId: esc.escalationId, question: esc.question, options: esc.options, recommendedOption: esc.recommend || null,
    })
  }

  for (const rawTask of (overview.tasks || []) as IcebergEnrichedTask[]) {
    if (!rawTask || (rawTask.status || "").toUpperCase() !== "IN_REVIEW") continue
    const subId = rawTask.submissionId || null
    if (subId && approvedSubIds.has(subId)) continue
    const sub = subId ? submissionsById.get(subId) : undefined
    const rev = subId ? reviewsBySub.get(subId) : undefined
    pushLocal("approval", rawTask.taskId, {
      title: rawTask.title, summary: sub?.completionClaim || rawTask.goal || null, status: rawTask.status,
      createdAtEpochMs: rawTask.createdAtEpochMs, updatedAtEpochMs: rawTask.updatedAtEpochMs || rawTask.createdAtEpochMs,
      taskId: rawTask.taskId, executionId: rawTask.lastExecutionId || null, primarySessionId: resolveSession(rawTask.primarySessionId, rawTask.taskId),
      submissionId: subId, submissionDigest: rawTask.submissionDigest || sub?.submissionDigest || null,
      commitSha: rawTask.commitSha || null, treeHash: rawTask.treeHash || null,
      evidenceCount: typeof rawTask.evidenceCount === "number" ? rawTask.evidenceCount : Array.isArray(sub?.evidenceIds) ? sub.evidenceIds.length : 0,
      reviewVerdict: rawTask.reviewVerdict || rev?.verdict || null,
      blockingFindingsCount: typeof rawTask.blockingFindingsCount === "number" ? rawTask.blockingFindingsCount : Array.isArray(rev?.findings) ? rev.findings.filter((f) => f?.blocking).length : 0,
      diffStat: rawTask.diffStat || null, completionClaim: sub?.completionClaim || null,
    })
  }

  for (const dec of overview.decisions || []) {
    if (!dec || (dec.status || "").toUpperCase() !== "PROPOSED") continue
    pushLocal("decision", dec.decisionId, {
      title: dec.question, summary: dec.chosenOption || dec.rationale || null, status: dec.status,
      createdAtEpochMs: dec.createdAtEpochMs, updatedAtEpochMs: dec.createdAtEpochMs,
      taskId: dec.taskId || null, primarySessionId: resolveSession(dec.primarySessionId, dec.taskId),
      decisionId: dec.decisionId, question: dec.question, chosenOption: dec.chosenOption || null, rationale: dec.rationale || null,
    })
  }
  return items
}

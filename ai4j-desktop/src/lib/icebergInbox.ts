/**
 * Pure aggregation, filtering, and micro-card derivation helpers for AI4J Studio Desktop
 * Iceberg GUI (global multi-workspace + remote Center inbox; zero demo/fake entries).
 */

import type { CenterSupervisoryAgenda, CenterTaskRecord } from "@/api/centerTypes"
import type { HarnessOverview } from "@/types"
import type {
  IcebergEnrichedTask,
  IcebergGlobalInboxResponse,
  IcebergInboxCategory,
  IcebergInboxCounts,
  IcebergInboxItem,
} from "@/types/iceberg"

export function emptyInboxCounts(): IcebergInboxCounts {
  return { escalation: 0, decision: 0, approval: 0, exception: 0 }
}

export function computeInboxCounts(items: IcebergInboxItem[]): IcebergInboxCounts {
  const counts = emptyInboxCounts()
  for (const item of items) {
    if (item.category === "escalation") counts.escalation += 1
    else if (item.category === "decision") counts.decision += 1
    else if (item.category === "approval") counts.approval += 1
    else if (item.category === "exception") counts.exception += 1
  }
  return counts
}

export function mergeGlobalInboxSources(
  localInbox: IcebergGlobalInboxResponse | null,
  remoteItems: IcebergInboxItem[] = [],
): IcebergGlobalInboxResponse {
  const byId = new Map<string, IcebergInboxItem>()
  for (const item of localInbox?.items || []) {
    if (item && item.id) {
      byId.set(item.id, item)
    }
  }
  for (const item of remoteItems) {
    if (item && item.id && !byId.has(item.id)) {
      byId.set(item.id, item)
    }
  }
  const merged = Array.from(byId.values()).sort(
    (a, b) => (b.updatedAtEpochMs || b.createdAtEpochMs || 0) - (a.updatedAtEpochMs || a.createdAtEpochMs || 0),
  )
  return {
    workspacesScanned: localInbox?.workspacesScanned || 0,
    totalCount: merged.length,
    counts: computeInboxCounts(merged),
    items: merged,
    workspaceSummaries: localInbox?.workspaceSummaries,
  }
}

export function filterInboxItems(
  items: IcebergInboxItem[],
  category: IcebergInboxCategory | "all",
  workspacePath?: string | null,
): IcebergInboxItem[] {
  const normalizedWs = (workspacePath || "").trim().toLowerCase()
  return items.filter((item) => {
    if (category !== "all" && item.category !== category) {
      return false
    }
    if (normalizedWs) {
      const itemWs = (item.workspacePath || "").trim().toLowerCase()
      if (itemWs !== normalizedWs) {
        return false
      }
    }
    return true
  })
}

export function extractCenterInboxItems(input: {
  centerProfileId: string
  centerName: string
  projectKey?: string | null
  agenda?: CenterSupervisoryAgenda | null
  tasks?: CenterTaskRecord[]
}): IcebergInboxItem[] {
  const items: IcebergInboxItem[] = []
  const seen = new Set<string>()
  const seenApprovalTasks = new Set<string>()
  const seenApprovalSubs = new Set<string>()
  const seenExceptionTasks = new Set<string>()
  const projectKey = (input.projectKey || "").trim() || null
  const matchesProject = (scopeKey?: string | null) => {
    if (!projectKey) return true
    if (!scopeKey) return false
    return scopeKey === projectKey || scopeKey.startsWith(`${projectKey}:`) || scopeKey.startsWith(`${projectKey}/`)
  }

  for (const a of input.agenda?.awaitingRuling || []) {
    if (!a || !matchesProject(a.scopeKey)) continue
    const kindUpper = (a.kind || "").toUpperCase()
    const category: IcebergInboxCategory =
      kindUpper.includes("UNKNOWN") || kindUpper.includes("BLOCK") || kindUpper.includes("FAIL")
        ? "exception"
        : kindUpper.includes("ESCALATION") || kindUpper.includes("USER_INPUT_WAIT") || kindUpper.includes("WAIT")
          ? "escalation"
          : kindUpper.includes("DECISION")
            ? "decision"
            : "approval"
    const derivedSubId =
      a.submissionId ||
      (a.itemId && a.itemId.startsWith("consent_pending:") ? a.itemId.slice("consent_pending:".length) : null)
    const id = `center::${input.centerProfileId}::${category}::${a.itemId || a.escalationId || derivedSubId || a.taskId}`
    if (seen.has(id)) continue
    seen.add(id)
    if (category === "approval") {
      if (a.taskId) seenApprovalTasks.add(a.taskId)
      if (derivedSubId) seenApprovalSubs.add(derivedSubId)
    } else if (category === "exception" && a.taskId) {
      seenExceptionTasks.add(a.taskId)
    }
    const rawDecisionId = (a as unknown as { decisionId?: string | null }).decisionId || null
    items.push({
      id,
      category,
      source: "center",
      workspaceName: input.centerName,
      scopeKey: a.scopeKey || projectKey,
      centerProfileId: input.centerProfileId,
      centerName: input.centerName,
      projectKey,
      title: a.title || a.question || a.taskId || a.itemId,
      summary: a.reason || a.question || null,
      status: a.status || "AWAITING_RULING",
      createdAtEpochMs: a.createdAtEpochMs,
      updatedAtEpochMs: a.updatedAtEpochMs || a.createdAtEpochMs,
      taskId: a.taskId || null,
      executionId: a.executionId || null,
      submissionId: derivedSubId,
      escalationId: a.escalationId || null,
      decisionId: rawDecisionId,
      question: a.question || null,
      options: Array.isArray(a.options) ? a.options : undefined,
      recommendedOption: a.recommend || null,
      blockedReason: category === "exception" ? a.reason || null : null,
    })
  }

  for (const task of input.tasks || []) {
    if (!task || !matchesProject(task.scopeKey)) continue
    const st = (task.status || "").toUpperCase()
    if (st === "IN_REVIEW") {
      if (seenApprovalTasks.has(task.taskId) || (task.submissionId && seenApprovalSubs.has(task.submissionId))) {
        continue
      }
      const id = `center::${input.centerProfileId}::approval::${task.taskId}`
      if (seen.has(id)) continue
      seen.add(id)
      seenApprovalTasks.add(task.taskId)
      if (task.submissionId) seenApprovalSubs.add(task.submissionId)
      items.push({
        id,
        category: "approval",
        source: "center",
        workspaceName: input.centerName,
        scopeKey: task.scopeKey || projectKey,
        centerProfileId: input.centerProfileId,
        centerName: input.centerName,
        projectKey,
        title: task.title || task.taskId,
        summary: task.goal || null,
        status: task.status,
        createdAtEpochMs: task.createdAtEpochMs,
        updatedAtEpochMs: task.updatedAtEpochMs || task.createdAtEpochMs,
        taskId: task.taskId,
        executionId: task.lastExecutionId || null,
        submissionId: task.submissionId || null,
      })
    } else if (st === "BLOCKED") {
      if (seenExceptionTasks.has(task.taskId)) continue
      const id = `center::${input.centerProfileId}::exception::${task.taskId}`
      if (seen.has(id)) continue
      seen.add(id)
      seenExceptionTasks.add(task.taskId)
      items.push({
        id,
        category: "exception",
        source: "center",
        workspaceName: input.centerName,
        scopeKey: task.scopeKey || projectKey,
        centerProfileId: input.centerProfileId,
        centerName: input.centerName,
        projectKey,
        title: task.title || task.taskId,
        summary: task.blockedReason || task.goal || null,
        status: task.status,
        createdAtEpochMs: task.createdAtEpochMs,
        updatedAtEpochMs: task.updatedAtEpochMs || task.createdAtEpochMs,
        taskId: task.taskId,
        executionId: task.lastExecutionId || null,
        blockedReason: task.blockedReason || null,
      })
    }
  }

  return items
}

/**
 * Derives real, non-mock inline chat micro-cards for the active workspace directly
 * from `HarnessOverview` (open escalations, IN_REVIEW tasks pending owner consent,
 * and PROPOSED decisions).
 */
export function deriveLocalWorkspaceMicroCards(
  overview: HarnessOverview | null,
  workspacePath: string | null,
  workspaceName = "Current Workspace",
): IcebergInboxItem[] {
  if (!overview) return []
  const items: IcebergInboxItem[] = []
  const wsKey = workspacePath || "local"

  const submissionsById = new Map<string, HarnessOverview["submissions"][number]>()
  for (const sub of overview.submissions || []) {
    if (sub?.submissionId) submissionsById.set(sub.submissionId, sub)
  }
  const approvedSubIds = new Set<string>()
  for (const consent of overview.consents || []) {
    if (consent?.approved && consent.submissionId) {
      approvedSubIds.add(consent.submissionId)
    }
  }
  const reviewsBySub = new Map<string, HarnessOverview["executionReviews"][number]>()
  for (const rev of overview.executionReviews || []) {
    if (rev?.submissionId) reviewsBySub.set(rev.submissionId, rev)
  }
  const taskSessionById = new Map<string, string>()
  const isRealSession = (raw?: string | null) => { const s = (raw || "").trim(); return s && !/^session_[0-9a-f]{32}$/i.test(s) ? s : null }
  for (const tk of overview.tasks || []) {
    const sid = isRealSession(tk?.primarySessionId || (tk?.metadata?.primarySessionId as string | undefined))
    if (tk?.taskId && sid) taskSessionById.set(tk.taskId, sid)
  }
  for (const ex of overview.executions || []) {
    const sid = isRealSession(ex?.sessionId)
    if (ex?.taskId && sid && !taskSessionById.has(ex.taskId)) taskSessionById.set(ex.taskId, sid)
  }

  for (const esc of overview.escalations || []) {
    if (!esc || (esc.status || "").toUpperCase() !== "OPEN") continue
    const primarySessionId = (esc.primarySessionId || "").trim() || (esc.taskId ? taskSessionById.get(esc.taskId) ?? null : null)
    items.push({
      id: `local::${wsKey}::escalation::${esc.escalationId}`,
      category: "escalation",
      source: "local",
      workspacePath,
      workspaceName,
      scopeKey: overview.scopeKey || null,
      title: esc.question,
      summary: esc.reason || null,
      status: esc.status,
      createdAtEpochMs: esc.createdAtEpochMs,
      updatedAtEpochMs: esc.createdAtEpochMs,
      taskId: esc.taskId || null,
      executionId: esc.executionId || null,
      primarySessionId,
      escalationId: esc.escalationId,
      question: esc.question,
      options: esc.options,
      recommendedOption: esc.recommend || null,
    })
  }

  for (const rawTask of (overview.tasks || []) as IcebergEnrichedTask[]) {
    if (!rawTask || (rawTask.status || "").toUpperCase() !== "IN_REVIEW") continue
    const subId = rawTask.submissionId || null
    if (subId && approvedSubIds.has(subId)) continue
    const sub = subId ? submissionsById.get(subId) : undefined
    const rev = subId ? reviewsBySub.get(subId) : undefined
    const primarySessionId = (rawTask.primarySessionId || "").trim() || taskSessionById.get(rawTask.taskId) || null
    items.push({
      id: `local::${wsKey}::approval::${rawTask.taskId}`,
      category: "approval",
      source: "local",
      workspacePath,
      workspaceName,
      scopeKey: overview.scopeKey || null,
      title: rawTask.title,
      summary: sub?.completionClaim || rawTask.goal || null,
      status: rawTask.status,
      createdAtEpochMs: rawTask.createdAtEpochMs,
      updatedAtEpochMs: rawTask.updatedAtEpochMs || rawTask.createdAtEpochMs,
      taskId: rawTask.taskId,
      executionId: rawTask.lastExecutionId || null,
      primarySessionId,
      submissionId: subId,
      submissionDigest: rawTask.submissionDigest || sub?.submissionDigest || null,
      commitSha: rawTask.commitSha || null,
      treeHash: rawTask.treeHash || null,
      evidenceCount:
        typeof rawTask.evidenceCount === "number"
          ? rawTask.evidenceCount
          : Array.isArray(sub?.evidenceIds)
            ? sub.evidenceIds.length
            : 0,
      reviewVerdict: rawTask.reviewVerdict || rev?.verdict || null,
      blockingFindingsCount:
        typeof rawTask.blockingFindingsCount === "number"
          ? rawTask.blockingFindingsCount
          : Array.isArray(rev?.findings)
            ? rev.findings.filter((f) => f?.blocking).length
            : 0,
      diffStat: rawTask.diffStat || null,
      completionClaim: sub?.completionClaim || null,
    })
  }

  for (const dec of overview.decisions || []) {
    if (!dec || (dec.status || "").toUpperCase() !== "PROPOSED") continue
    const primarySessionId = (dec.primarySessionId || "").trim() || (dec.taskId ? taskSessionById.get(dec.taskId) ?? null : null)
    items.push({
      id: `local::${wsKey}::decision::${dec.decisionId}`,
      category: "decision",
      source: "local",
      workspacePath,
      workspaceName,
      scopeKey: overview.scopeKey || null,
      title: dec.question,
      summary: dec.chosenOption || dec.rationale || null,
      status: dec.status,
      createdAtEpochMs: dec.createdAtEpochMs,
      updatedAtEpochMs: dec.createdAtEpochMs,
      taskId: dec.taskId || null,
      primarySessionId,
      decisionId: dec.decisionId,
      question: dec.question,
      chosenOption: dec.chosenOption || null,
      rationale: dec.rationale || null,
    })
  }

  return items
}

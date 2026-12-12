import { deriveSubmissionDeliverables, normalizeSubmissionVersion, type NormalizedDeliverableView } from "@/lib/deliverableHonesty"
import type {
  HarnessDecision,
  HarnessEvidence,
  HarnessExecutionReview,
  HarnessFact,
  HarnessOverview,
  HarnessSubmission,
  HarnessTask,
  SessionListItem,
} from "@/types"

export interface TaskRecoveryContextView {
  taskId: string
  title: string
  status: string
  goal?: string
  plan?: string
  originSessionId?: string
  originSessionTitle?: string
  originSessionArchived: boolean
  originSessionArchivedAt?: number
  linkedSessionIds: string[]
  latestSubmissionVersion?: string
  results: string[]
  constraints: string[]
  evidence: HarnessEvidence[]
  deliverables: NormalizedDeliverableView[]
  unfinishedItems: string[]
  resumableAcrossSessions: boolean
}

function trimToUndefined(raw: unknown): string | undefined {
  if (typeof raw !== "string") return undefined
  const t = raw.trim()
  return t.length > 0 ? t : undefined
}

function addUnique(set: Set<string>, raw: unknown) {
  if (typeof raw === "string") {
    const clean = raw.trim()
    if (clean) set.add(clean)
    return
  }
  if (Array.isArray(raw)) {
    for (const item of raw) {
      if (typeof item === "string" && item.trim()) set.add(item.trim())
    }
  }
}

function extractUncheckedPlanItems(plan?: string | null): string[] {
  if (!plan) return []
  const out: string[] = []
  for (const line of plan.replace(/\r/g, "\n").split("\n")) {
    const trimmed = line.trim()
    if (trimmed.startsWith("- [ ] ") || trimmed.startsWith("* [ ] ")) {
      const text = trimmed.slice(6).trim()
      if (text) out.push(text)
    }
  }
  return out
}

function sortSubmissionsChronological(subs: HarnessSubmission[]): HarnessSubmission[] {
  return [...subs].sort((a, b) => {
    const cmp = (a.createdAtEpochMs || 0) - (b.createdAtEpochMs || 0)
    if (cmp !== 0) return cmp
    return (a.submissionId || "").localeCompare(b.submissionId || "")
  })
}

export function deriveTaskRecoveryContext(
  task: HarnessTask,
  overview: HarnessOverview | null | undefined,
  sessions: SessionListItem[] = [],
): TaskRecoveryContextView {
  const tid = task.taskId
  const sessionById = new Map(sessions.map((s) => [s.sessionId, s]))
  const linkedSet = new Set<string>()
  const primarySid = trimToUndefined(task.primarySessionId) || trimToUndefined(task.resumableContext?.originSessionId)
  if (primarySid) linkedSet.add(primarySid)
  for (const sid of task.linkedSessionIds || []) {
    const clean = trimToUndefined(sid)
    if (clean) linkedSet.add(clean)
  }
  for (const s of sessions) {
    if (s.lastTaskId === tid || (s.linkedTaskIds || []).includes(tid)) {
      linkedSet.add(s.sessionId)
    }
  }

  const originMeta = primarySid ? sessionById.get(primarySid) : undefined
  const originArchived = Boolean(
    task.primarySessionArchived
    || task.resumableContext?.originSessionArchived
    || originMeta?.archived,
  )
  const originArchivedAt = task.primarySessionArchivedAt
    || task.resumableContext?.originSessionArchivedAt
    || originMeta?.archivedAt
  const originTitle = trimToUndefined(task.primarySessionTitle)
    || trimToUndefined(task.resumableContext?.originSessionTitle)
    || trimToUndefined(originMeta?.summary)

  const taskSubs = sortSubmissionsChronological((overview?.submissions || []).filter((s) => s.taskId === tid))
  const versionedSubs = taskSubs.map((s, idx) => ({
    sub: s,
    version: normalizeSubmissionVersion(s.submissionVersion) || `v${idx + 1}`,
  }))
  const latestEntry =
    (task.submissionId ? versionedSubs.find((x) => x.sub.submissionId === task.submissionId) : undefined)
    || versionedSubs[versionedSubs.length - 1]
    || null
  const latestSubmissionVersion =
    normalizeSubmissionVersion(task.latestSubmissionVersion)
    || normalizeSubmissionVersion(task.resumableContext?.latestSubmissionVersion)
    || latestEntry?.version

  // Results
  const resultsSet = new Set<string>()
  addUnique(resultsSet, task.resumableContext?.results)
  if (latestEntry?.sub.completionClaim) addUnique(resultsSet, latestEntry.sub.completionClaim)
  for (const fact of (overview?.facts || []) as HarnessFact[]) {
    if (fact.taskId === tid) addUnique(resultsSet, fact.statement)
  }

  // Constraints / restrictions + task decisions
  const constraintsSet = new Set<string>()
  addUnique(constraintsSet, task.resumableContext?.constraints)
  const meta = task.metadata || {}
  addUnique(constraintsSet, meta.constraints)
  addUnique(constraintsSet, meta.restrictions)
  for (const dec of (overview?.decisions || []) as HarnessDecision[]) {
    if (dec.taskId !== tid) continue
    const q = trimToUndefined(dec.question)
    const chosen = trimToUndefined(dec.chosenOption)
    const st = trimToUndefined(dec.status)?.toUpperCase()
    if (q || chosen) {
      const prefix = st && st !== "PROPOSED" ? `[${st}] ` : ""
      const label = q && chosen ? `${prefix}${q}: ${chosen}` : `${prefix}${q || chosen}`
      constraintsSet.add(label)
    }
  }

  // Evidence
  const evidenceById = new Map<string, HarnessEvidence>()
  for (const ev of task.resumableContext?.evidence || []) {
    if (ev?.evidenceId) evidenceById.set(ev.evidenceId, ev)
  }
  const latestSubEvIds = new Set(latestEntry?.sub.evidenceIds || [])
  for (const ev of overview?.evidence || []) {
    if (ev.taskId === tid || (ev.evidenceId && latestSubEvIds.has(ev.evidenceId))) {
      evidenceById.set(ev.evidenceId, ev)
    }
  }

  // Deliverables: latest version first, then earlier submission versions
  const delivById = new Map<string, NormalizedDeliverableView>()
  const orderedSubs = latestEntry
    ? [latestEntry, ...versionedSubs.filter((x) => x !== latestEntry).reverse()]
    : [...versionedSubs].reverse()
  for (const entry of orderedSubs) {
    for (const d of deriveSubmissionDeliverables(entry.sub, entry.version)) {
      if (!delivById.has(d.id)) delivById.set(d.id, d)
    }
  }
  for (const raw of task.deliverableItems || task.resumableContext?.deliverables || []) {
    if (!raw?.id || delivById.has(raw.id)) continue
    const [norm] = deriveSubmissionDeliverables(
      { submissionId: raw.submissionId || "sub-recovered", taskId: tid, deliverableItems: [raw] },
      raw.submissionVersion || latestSubmissionVersion,
    )
    if (norm) delivById.set(norm.id, norm)
  }

  // Unfinished items
  const unfinishedSet = new Set<string>()
  addUnique(unfinishedSet, task.resumableContext?.unfinishedItems)
  addUnique(unfinishedSet, task.blockedReason)
  if (latestEntry) {
    addUnique(unfinishedSet, latestEntry.sub.uncoveredItems)
    addUnique(unfinishedSet, latestEntry.sub.knownGaps)
    addUnique(unfinishedSet, latestEntry.sub.residualRisks)
  }
  const latestSubId = latestEntry?.sub.submissionId
  for (const rev of (overview?.executionReviews || []) as HarnessExecutionReview[]) {
    if (rev.taskId !== tid && (!latestSubId || rev.submissionId !== latestSubId)) continue
    for (const f of rev.findings || []) {
      if (f?.blocking || (f?.severity || "").toUpperCase() === "BLOCKER") {
        addUnique(unfinishedSet, f.summary)
      }
    }
  }
  for (const item of extractUncheckedPlanItems(task.plan)) {
    unfinishedSet.add(item)
  }

  return {
    taskId: tid,
    title: task.title,
    status: task.status,
    goal: trimToUndefined(task.goal),
    plan: trimToUndefined(task.plan),
    originSessionId: primarySid,
    originSessionTitle: originTitle,
    originSessionArchived: originArchived,
    originSessionArchivedAt: originArchivedAt,
    linkedSessionIds: Array.from(linkedSet),
    latestSubmissionVersion,
    results: Array.from(resultsSet),
    constraints: Array.from(constraintsSet),
    evidence: Array.from(evidenceById.values()),
    deliverables: Array.from(delivById.values()),
    unfinishedItems: Array.from(unfinishedSet),
    resumableAcrossSessions: (task.status || "").toUpperCase() !== "CANCELLED",
  }
}

export function deriveResumableTasks(
  overview: HarnessOverview | null | undefined,
  sessions: SessionListItem[] = [],
  activeSessionId?: string | null,
): TaskRecoveryContextView[] {
  const tasks = overview?.tasks || []
  if (!tasks.length) return []
  const list = tasks
    .filter((tk) => (tk.status || "").toUpperCase() !== "CANCELLED")
    .map((tk) => deriveTaskRecoveryContext(tk, overview, sessions))
  const curSid = trimToUndefined(activeSessionId)
  return list.sort((a, b) => {
    const rank = (x: TaskRecoveryContextView) => {
      const upper = (x.status || "").toUpperCase()
      const open = upper !== "DONE" ? 0 : 10
      const archivedBoost = x.originSessionArchived ? 0 : (curSid && x.originSessionId && x.originSessionId !== curSid ? 1 : 2)
      return open + archivedBoost
    }
    return rank(a) - rank(b)
  })
}

export function buildTaskResumePrompt(ctx: TaskRecoveryContextView): string {
  const lines: string[] = [`Continue task ${ctx.taskId}: ${ctx.title} (${ctx.status})`]
  if (ctx.goal) lines.push(`Goal: ${ctx.goal}`)
  if (ctx.results.length > 0) lines.push(`Preserved results: ${ctx.results.slice(0, 3).join("; ")}`)
  if (ctx.constraints.length > 0) lines.push(`Constraints: ${ctx.constraints.slice(0, 3).join("; ")}`)
  if (ctx.unfinishedItems.length > 0) lines.push(`Unfinished items: ${ctx.unfinishedItems.slice(0, 4).join("; ")}`)
  if (ctx.evidence.length > 0) lines.push(`Evidence count: ${ctx.evidence.length}`)
  if (ctx.deliverables.length > 0) {
    const summary = ctx.deliverables
      .slice(0, 4)
      .map((d) => `${d.title}${d.submissionVersion ? ` (${d.submissionVersion})` : ""} [${d.availabilityScope}]`)
      .join(", ")
    lines.push(`Deliverables: ${summary}`)
  }
  return lines.join("\n")
}

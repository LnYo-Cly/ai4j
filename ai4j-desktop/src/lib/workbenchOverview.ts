import type { ChatToolCall, ChatTurn, DeliverableItem, SkillItem } from "@/types"
import type { IcebergInboxItem } from "@/types/iceberg"
import type { DatasetView, KnowledgeCitationItem } from "@/types/knowledge"

export type CoreSidePanelTarget =
  | "changes" | "files" | "preview" | "deliverables" | "task"
  | "jobs" | "decisions" | "agents" | "side-question" | "worker"
export type SidePanelTarget = CoreSidePanelTarget | "knowledge" | `file:${string}` | string
export type SyncConflictResolution = "keep-local" | "adopt-remote" | "branch-resolve" | "merge-fields"
export type SyncConflictState = "pending" | "accepted_syncing" | "resolved" | "failed"
export type SyncConflictResolutionStatus = "resolved" | "accepted_syncing" | "failed"

export interface SyncFieldConflict {
  field: string
  fieldLabel?: string
  baseValue?: string | null
  localValue?: string | null
  remoteValue?: string | null
  centerValue?: string | null
  localAuthor?: string | null
  remoteAuthor?: string | null
  diffSummary?: string | null
  diffLines?: string[]
  baseVersion?: number
  localVersion?: number
  remoteVersion?: number
}

export interface SyncFieldDecision {
  choice: "local" | "remote" | "custom"
  value: string
}

export interface ConflictResolutionOptions {
  fieldDecisions?: Record<string, SyncFieldDecision>
}

export interface SyncConflictResolutionResult {
  handled: boolean
  status: SyncConflictResolutionStatus
  branch?: string
  error?: string
  acceptedEventSeq?: number
}

export interface AsyncSyncConflictItem {
  id: string; code: "EPOCH_FENCED" | "STALE_READ_SET" | "FIELD_CONFLICT" | string; title: string; summary?: string | null
  workspacePath?: string | null; workspaceName?: string; taskId?: string | null; primarySessionId?: string | null
  localBranch?: string | null; remoteBranch?: string | null; centerName?: string | null; occurredAtEpochMs?: number
  takenOverBy?: string | null; staleLeaseEpoch?: number | null; currentLeaseEpoch?: number | null
  localWorkPreserved?: boolean; hasLocalChanges?: boolean; fieldConflicts?: SyncFieldConflict[]
  syncState?: SyncConflictState; error?: string | null
}
export interface SessionSkillUsage { name: string; description?: string; count: number }
export interface DiffTotals { fileCount: number; added: number; removed: number }
export interface AutoRevealSnapshot { deliverableIds: Set<string>; diffSignatureByPath: Map<string, string> }
export interface ConflictResolutionDeps {
  gitClient?: {
    getGitState(): Promise<{ isGitRepo: boolean }>
    createWorktree(branch: string, baseBranch?: string): Promise<{ worktree?: { branch?: string; path?: string } }>
    checkoutBranch(branch: string, create?: boolean): Promise<{ checkedOut?: string }>
  }
  daemonClient?: {
    transitionHarnessTask?(taskId: string, status: string, reason?: string): Promise<unknown>
    steerExecution?(executionId: string, instructions: string): Promise<unknown>
    resolveSyncConflict?(conflictId: string, payload: Record<string, unknown>): Promise<unknown>
  }
  activeExecutionId?: string | null
  refreshAll: () => Promise<void> | void
  openControlPlane: () => void
  inspectTask?: (taskId: string) => void
  showToast: (msg: string) => void
  messages: {
    branchCreated: (branch: string) => string
    branchFallback: string
    adoptedRemote: string
    keptLocal: string
    acceptedSyncing?: string
    fieldsMerged?: string
    resolutionFailed?: (error: string) => string
  }
}

type DiffEntry = { path: string; added: number; removed: number }

export function normalizeSidePanelTarget(raw: string | null | undefined): SidePanelTarget {
  const key = (raw || "").trim()
  if (!key || key === "overview") return "changes"
  return key === "harness" ? "task" : key
}

export function computeDiffTotals(modifiedFiles: DiffEntry[]): DiffTotals {
  let added = 0
  let removed = 0
  for (const f of modifiedFiles) {
    added += Math.max(0, Number(f.added) || 0)
    removed += Math.max(0, Number(f.removed) || 0)
  }
  return { fileCount: modifiedFiles.length, added, removed }
}

export function isHtmlDeliverable(item: DeliverableItem): boolean {
  const ext = (item.extension || "").toLowerCase()
  return item.kind === "html" || ext === "html" || ext === "htm" || /\.html?$/i.test(item.path || "")
}

export const createAutoRevealSnapshot = (deliverables: DeliverableItem[], modifiedFiles: DiffEntry[]): AutoRevealSnapshot => ({
  deliverableIds: new Set(deliverables.map((d) => d.id)),
  diffSignatureByPath: new Map(modifiedFiles.map((mf) => [mf.path, `${mf.added}:${mf.removed}`])),
})

export function detectAutoRevealTarget(
  prev: AutoRevealSnapshot, deliverables: DeliverableItem[], modifiedFiles: DiffEntry[],
): { target: "deliverables" | "changes"; deliverable?: DeliverableItem } | null {
  const newHtml = deliverables.find((d) => !prev.deliverableIds.has(d.id) && isHtmlDeliverable(d))
  if (newHtml) return { target: "deliverables", deliverable: newHtml }
  return modifiedFiles.some((mf) => prev.diffSignatureByPath.get(mf.path) !== `${mf.added}:${mf.removed}`)
    ? { target: "changes" }
    : null
}

function parseSkillNameFromTool(tool: ChatToolCall): string | null {
  const rawName = (tool.rawName || "").toLowerCase()
  if (rawName !== "skill" && (tool.verb || "").toLowerCase() !== "skill" && !rawName.startsWith("skill:")) return null
  if (rawName.startsWith("skill:") && rawName.slice(6).trim()) return rawName.slice(6).trim()
  if (tool.arguments) {
    try {
      const parsed = JSON.parse(tool.arguments) as Record<string, unknown>
      const fromArgs = parsed.name ?? parsed.skill ?? parsed.skillName
      if (typeof fromArgs === "string" && fromArgs.trim()) return fromArgs.trim()
    } catch {
      // fall through
    }
  }
  return (tool.target || "").trim() || null
}

export function deriveSessionSkillsUsed(turns: ChatTurn[], availableSkills: SkillItem[] = []): SessionSkillUsage[] {
  const skillMeta = new Map(availableSkills.filter((sk) => sk?.name).map((sk) => [sk.name.toLowerCase(), sk]))
  const counts = new Map<string, SessionSkillUsage>()
  const record = (rawName: string | null | undefined) => {
    const clean = (rawName || "").trim()
    if (!clean) return
    const key = clean.toLowerCase()
    const existing = counts.get(key)
    if (existing) existing.count += 1
    else {
      const meta = skillMeta.get(key)
      counts.set(key, { name: meta?.name || clean, description: meta?.description, count: 1 })
    }
  }
  for (const turn of turns) {
    if (turn.role === "user") {
      const m = turn.text.trim().match(/^\/([A-Za-z0-9_.:-]+)/)
      if (m && skillMeta.has(m[1].toLowerCase())) record(m[1])
    }
    const seenToolIds = new Set<string>()
    const recordTool = (tool: ChatToolCall) => {
      if (seenToolIds.has(tool.id)) return
      seenToolIds.add(tool.id)
      record(parseSkillNameFromTool(tool))
    }
    for (const tool of turn.tools || []) recordTool(tool)
    for (const block of turn.timeline || []) {
      if (block.kind === "tool") recordTool(block.tool)
      else if (block.kind === "context" && block.context.source.toLowerCase().startsWith("skill:")) record(block.context.source.slice(6))
    }
    for (const ctx of turn.contexts || []) {
      if (ctx.source.toLowerCase().startsWith("skill:")) record(ctx.source.slice(6))
    }
  }
  return Array.from(counts.values())
}

export function deriveSessionKnowledgeCitations(
  citationsByTurn: Record<string, KnowledgeCitationItem[]> = {}, datasets: DatasetView[] = [],
): KnowledgeCitationItem[] {
  const datasetNames = new Map(datasets.map((ds) => [ds.id, ds.name]))
  const seen = new Set<string>()
  const result: KnowledgeCitationItem[] = []
  for (const list of Object.values(citationsByTurn)) {
    for (const c of list || []) {
      if (!c?.datasetId || !c?.documentId) continue
      const key = `${c.datasetId}::${c.documentId}::${c.chunkId || ""}`
      if (seen.has(key)) continue
      seen.add(key)
      result.push({ ...c, datasetName: c.datasetName || datasetNames.get(c.datasetId) || c.datasetId })
    }
  }
  return result
}

export const isSyncConflictInboxItem = (item: IcebergInboxItem): boolean =>
  Boolean(
    (Array.isArray(item.fieldConflicts) && item.fieldConflicts.length > 0)
    || /EPOCH_FENCED|STALE_READ_SET|SYNC_CONFLICT|FIELD_CONFLICT|DETECT_AND_REPORT/i.test(
      `${item.code || ""} ${item.status || ""} ${item.blockedReason || ""} ${item.error || ""} ${item.title || ""}`,
    ),
  )

export function inboxItemToSyncConflict(item: IcebergInboxItem): AsyncSyncConflictItem {
  const probe = `${item.code || ""} ${item.status || ""} ${item.blockedReason || ""} ${item.error || ""} ${item.title || ""}`
  const inferredCode = (item.code || "").trim()
    || ((Array.isArray(item.fieldConflicts) && item.fieldConflicts.length > 0) || /FIELD_CONFLICT|DETECT_AND_REPORT/i.test(probe)
      ? "FIELD_CONFLICT"
      : /STALE_READ_SET/i.test(probe) ? "STALE_READ_SET" : "EPOCH_FENCED")
  return {
    id: item.id,
    code: inferredCode,
    title: item.title,
    summary: item.summary || item.blockedReason || item.error || null,
    workspacePath: item.workspacePath,
    workspaceName: item.workspaceName,
    taskId: item.taskId,
    primarySessionId: item.primarySessionId,
    localBranch: item.localBranch ?? null,
    remoteBranch: item.remoteBranch ?? null,
    centerName: item.centerName ?? null,
    occurredAtEpochMs: item.updatedAtEpochMs ?? item.createdAtEpochMs,
    takenOverBy: item.takenOverBy ?? null,
    staleLeaseEpoch: item.staleLeaseEpoch ?? null,
    currentLeaseEpoch: item.currentLeaseEpoch ?? null,
    localWorkPreserved: item.localWorkPreserved ?? (inferredCode === "EPOCH_FENCED"),
    hasLocalChanges: item.hasLocalChanges,
    fieldConflicts: Array.isArray(item.fieldConflicts) ? item.fieldConflicts : undefined,
    syncState: item.syncState,
    error: item.error ?? null,
  }
}

export function matchesWorkspacePath(candidatePath?: string | null, activeWorkspacePath?: string | null): boolean {
  const a = (candidatePath || "").replace(/\\/g, "/").trim().toLowerCase()
  const b = (activeWorkspacePath || "").replace(/\\/g, "/").trim().toLowerCase()
  return !b || (Boolean(a) && a === b)
}

export function mergeInboxItems(localItems: IcebergInboxItem[], globalItems: IcebergInboxItem[]): IcebergInboxItem[] {
  const byKey = new Map<string, IcebergInboxItem>()
  const logicalKey = (it: IcebergInboxItem) =>
    `${it.source}:${it.category}:${(it.workspacePath || "").replace(/\\/g, "/").toLowerCase()}:${it.escalationId || it.decisionId || it.submissionId || it.taskId || it.id}`
  for (const it of globalItems) {
    if (it?.id) byKey.set(logicalKey(it), it)
  }
  for (const it of localItems) {
    if (!it?.id) continue
    const key = logicalKey(it)
    const existing = byKey.get(key)
    if (!existing) byKey.set(key, it)
    else if (!existing.primarySessionId && it.primarySessionId) byKey.set(key, { ...existing, primarySessionId: it.primarySessionId })
  }
  return Array.from(byKey.values()).sort(
    (a, b) => (b.updatedAtEpochMs || b.createdAtEpochMs || 0) - (a.updatedAtEpochMs || a.createdAtEpochMs || 0),
  )
}

export const buildConflictBranchName = (conflict: AsyncSyncConflictItem): string =>
  `resolve/${(conflict.taskId || conflict.id || "conflict").replace(/[^A-Za-z0-9._-]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 40) || "sync-conflict"}`

export function requiresLocalDiscardConfirmation(
  conflict: AsyncSyncConflictItem,
  resolution: SyncConflictResolution,
): boolean {
  if (resolution !== "adopt-remote") return false
  if (conflict.hasLocalChanges === false) return false
  return Boolean(
    conflict.hasLocalChanges
    || conflict.localBranch
    || conflict.localWorkPreserved
    || (conflict.fieldConflicts && conflict.fieldConflicts.length > 0),
  )
}

function inspectAcceptedSyncing(res: unknown): { syncing: boolean; acceptedEventSeq?: number } {
  if (!res || typeof res !== "object") return { syncing: false }
  const rec = res as Record<string, unknown>
  const statusStr = String(rec.syncState ?? rec.status ?? rec.state ?? "").toLowerCase()
  const seq = typeof rec.acceptedEventSeq === "number"
    ? rec.acceptedEventSeq
    : (typeof rec.durableEventSeq === "number" ? rec.durableEventSeq : undefined)
  if (
    statusStr === "accepted_syncing"
    || rec.acceptedSyncing === true
    || rec.pendingProjection === true
    || rec.projectionCaughtUp === false
    || rec.projectionSynced === false
  ) {
    return { syncing: true, acceptedEventSeq: seq }
  }
  return { syncing: false }
}

function formatErrorMessage(err: unknown): string {
  if (err instanceof Error && err.message.trim()) return err.message.trim()
  if (typeof err === "string" && err.trim()) return err.trim()
  return "Sync conflict resolution failed"
}

export async function executeSyncConflictResolution(
  conflict: AsyncSyncConflictItem,
  resolution: SyncConflictResolution,
  deps: ConflictResolutionDeps,
  options?: ConflictResolutionOptions,
): Promise<SyncConflictResolutionResult> {
  const fail = (err: unknown): SyncConflictResolutionResult => {
    const error = formatErrorMessage(err)
    if (deps.messages.resolutionFailed) deps.showToast(deps.messages.resolutionFailed(error))
    return { handled: false, status: "failed", error }
  }

  try {
    if (resolution === "branch-resolve") {
      const branch = buildConflictBranchName(conflict)
      if (deps.gitClient) {
        const gitState = await deps.gitClient.getGitState()
        if (gitState.isGitRepo) {
          try {
            await deps.gitClient.createWorktree(branch, conflict.localBranch || undefined)
          } catch (worktreeErr) {
            try {
              await deps.gitClient.checkoutBranch(branch, true)
            } catch (checkoutErr) {
              throw checkoutErr instanceof Error ? checkoutErr : worktreeErr
            }
          }
          await deps.refreshAll()
          deps.showToast(deps.messages.branchCreated(branch))
          return { handled: true, status: "resolved", branch }
        }
      }
      await deps.refreshAll()
      deps.showToast(deps.messages.branchFallback)
      deps.openControlPlane()
      return { handled: true, status: "resolved" }
    }

    let serverResponse: unknown
    if (resolution === "merge-fields") {
      const fieldDecisions = options?.fieldDecisions ?? {}
      const mergedKeys = Object.keys(fieldDecisions)
      if (deps.daemonClient?.resolveSyncConflict) {
        serverResponse = await deps.daemonClient.resolveSyncConflict(conflict.id, {
          conflictId: conflict.id,
          resolution: "merge-fields",
          taskId: conflict.taskId ?? undefined,
          fieldDecisions,
          branch: conflict.localBranch ?? undefined,
        })
      } else if (conflict.taskId && deps.daemonClient?.transitionHarnessTask) {
        const summary = mergedKeys.length > 0
          ? `Merged conflicting fields (${mergedKeys.join(", ")}) for ${conflict.taskId}`
          : `Resolved field conflict for ${conflict.taskId}`
        serverResponse = await deps.daemonClient.transitionHarnessTask(conflict.taskId, "ACTIVE", summary)
      } else {
        throw new Error("No server handler available to apply merged fields")
      }
      const syncCheck = inspectAcceptedSyncing(serverResponse)
      await deps.refreshAll()
      if (syncCheck.syncing) {
        if (deps.messages.acceptedSyncing) deps.showToast(deps.messages.acceptedSyncing)
        return { handled: false, status: "accepted_syncing", acceptedEventSeq: syncCheck.acceptedEventSeq }
      }
      deps.showToast(deps.messages.fieldsMerged || deps.messages.keptLocal)
      return { handled: true, status: "resolved" }
    }

    if (resolution === "adopt-remote") {
      if (conflict.taskId && deps.daemonClient?.transitionHarnessTask) {
        serverResponse = await deps.daemonClient.transitionHarnessTask(
          conflict.taskId,
          "ACTIVE",
          "Adopted remote state after EPOCH_FENCED conflict",
        )
      } else if (deps.daemonClient?.resolveSyncConflict) {
        serverResponse = await deps.daemonClient.resolveSyncConflict(conflict.id, {
          conflictId: conflict.id,
          resolution: "adopt-remote",
          taskId: conflict.taskId ?? undefined,
          branch: conflict.remoteBranch ?? undefined,
        })
      } else {
        throw new Error("No server handler available to adopt remote state")
      }
      const syncCheck = inspectAcceptedSyncing(serverResponse)
      await deps.refreshAll()
      if (syncCheck.syncing) {
        if (deps.messages.acceptedSyncing) deps.showToast(deps.messages.acceptedSyncing)
        return { handled: false, status: "accepted_syncing", acceptedEventSeq: syncCheck.acceptedEventSeq }
      }
      deps.showToast(deps.messages.adoptedRemote)
      deps.openControlPlane()
      return { handled: true, status: "resolved" }
    }

    // resolution === "keep-local"
    if (deps.activeExecutionId && deps.daemonClient?.steerExecution) {
      serverResponse = await deps.daemonClient.steerExecution(
        deps.activeExecutionId,
        `Preserve local branch for ${conflict.taskId || conflict.id} after EPOCH_FENCED conflict`,
      )
    } else if (conflict.taskId && deps.daemonClient?.transitionHarnessTask) {
      serverResponse = await deps.daemonClient.transitionHarnessTask(
        conflict.taskId,
        "ACTIVE",
        "Preserved local branch after EPOCH_FENCED conflict",
      )
    } else if (deps.daemonClient?.resolveSyncConflict) {
      serverResponse = await deps.daemonClient.resolveSyncConflict(conflict.id, {
        conflictId: conflict.id,
        resolution: "keep-local",
        taskId: conflict.taskId ?? undefined,
        branch: conflict.localBranch ?? undefined,
      })
    } else {
      throw new Error("No server handler available to preserve local branch")
    }

    const syncCheck = inspectAcceptedSyncing(serverResponse)
    await deps.refreshAll()
    if (syncCheck.syncing) {
      if (deps.messages.acceptedSyncing) deps.showToast(deps.messages.acceptedSyncing)
      return { handled: false, status: "accepted_syncing", acceptedEventSeq: syncCheck.acceptedEventSeq }
    }
    if (conflict.taskId) deps.inspectTask?.(conflict.taskId)
    deps.showToast(deps.messages.keptLocal)
    return { handled: true, status: "resolved" }
  } catch (err) {
    return fail(err)
  }
}

export function resolveLivePreviewSource(
  raw: string, resolveRawFileUrl: (path: string, download?: boolean) => string,
): { src: string; isWorkspaceFile: boolean; displayLabel: string } | null {
  const trimmed = raw.trim()
  if (!trimmed) return null
  if (/^https?:\/\//i.test(trimmed)) return { src: trimmed, isWorkspaceFile: false, displayLabel: trimmed }
  if (/^(localhost|127\.0\.0\.1|0\.0\.0\.0|\[::1\])(:\d+)?(\/.*)?$/i.test(trimmed)) {
    const normalized = `http://${trimmed}`
    return { src: normalized, isWorkspaceFile: false, displayLabel: normalized }
  }
  const normalizedPath = trimmed.replace(/^\.\/+/, "")
  return { src: resolveRawFileUrl(normalizedPath, false), isWorkspaceFile: true, displayLabel: normalizedPath }
}

import type { ChatToolCall, ChatTurn, DeliverableItem, SkillItem } from "@/types"
import type { IcebergInboxItem } from "@/types/iceberg"
import type { DatasetView, KnowledgeCitationItem } from "@/types/knowledge"

export type CoreSidePanelTarget =
  | "changes" | "files" | "preview" | "deliverables" | "task"
  | "jobs" | "decisions" | "agents" | "side-question" | "worker"
export type SidePanelTarget = CoreSidePanelTarget | "knowledge" | `file:${string}` | string
export type SyncConflictResolution = "keep-local" | "adopt-remote" | "branch-resolve"

export interface AsyncSyncConflictItem {
  id: string; code: "EPOCH_FENCED" | "STALE_READ_SET" | string; title: string; summary?: string | null
  workspacePath?: string | null; workspaceName?: string; taskId?: string | null; primarySessionId?: string | null
  localBranch?: string | null; remoteBranch?: string | null; centerName?: string | null; occurredAtEpochMs?: number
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
  }
  activeExecutionId?: string | null
  refreshAll: () => Promise<void> | void
  openControlPlane: () => void
  inspectTask?: (taskId: string) => void
  showToast: (msg: string) => void
  messages: { branchCreated: (branch: string) => string; branchFallback: string; adoptedRemote: string; keptLocal: string }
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
  /EPOCH_FENCED|STALE_READ_SET|SYNC_CONFLICT/i.test(`${item.status || ""} ${item.blockedReason || ""} ${item.error || ""} ${item.title || ""}`)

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

export async function executeSyncConflictResolution(
  conflict: AsyncSyncConflictItem, resolution: SyncConflictResolution, deps: ConflictResolutionDeps,
): Promise<{ handled: boolean; branch?: string }> {
  const transitionActive = (reason: string) =>
    conflict.taskId && deps.daemonClient?.transitionHarnessTask
      ? deps.daemonClient.transitionHarnessTask(conflict.taskId, "ACTIVE", reason).catch(() => {})
      : undefined

  if (resolution === "branch-resolve") {
    const branch = buildConflictBranchName(conflict)
    if (deps.gitClient && (await deps.gitClient.getGitState().catch(() => ({ isGitRepo: false }))).isGitRepo) {
      try {
        await deps.gitClient.createWorktree(branch, conflict.localBranch || undefined)
      } catch {
        await deps.gitClient.checkoutBranch(branch, true)
      }
      deps.showToast(deps.messages.branchCreated(branch))
      await deps.refreshAll()
      return { handled: true, branch }
    }
    deps.showToast(deps.messages.branchFallback)
    deps.openControlPlane()
  } else if (resolution === "adopt-remote") {
    await transitionActive("Adopted remote state after EPOCH_FENCED conflict")
    deps.showToast(deps.messages.adoptedRemote)
    deps.openControlPlane()
  } else {
    if (deps.activeExecutionId && deps.daemonClient?.steerExecution) {
      await deps.daemonClient.steerExecution(deps.activeExecutionId, `Preserve local branch for ${conflict.taskId || conflict.id} after EPOCH_FENCED conflict`).catch(() => {})
    } else {
      await transitionActive("Preserved local branch after EPOCH_FENCED conflict")
    }
    if (conflict.taskId) deps.inspectTask?.(conflict.taskId)
    deps.showToast(deps.messages.keptLocal)
  }
  await deps.refreshAll()
  return { handled: true }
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

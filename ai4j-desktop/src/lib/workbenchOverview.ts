/**
 * Pure domain helpers for SessionOverviewCard, SidePanelHost, and AsyncDecisionList.
 * Pure module: MUST NOT import `@/components/*` or `@/App`.
 */
import type { ChatToolCall, ChatTurn, DeliverableItem, SkillItem } from "@/types"
import type { IcebergInboxItem } from "@/types/iceberg"
import type { DatasetView, KnowledgeCitationItem } from "@/types/knowledge"

export type CoreSidePanelTarget =
  | "changes" | "files" | "preview" | "deliverables" | "task"
  | "jobs" | "decisions" | "agents" | "side-question" | "worker"

export type SidePanelTarget = CoreSidePanelTarget | "knowledge" | `file:${string}` | string
export type SyncConflictResolution = "keep-local" | "adopt-remote" | "branch-resolve"

export interface AsyncSyncConflictItem {
  id: string
  code: "EPOCH_FENCED" | "STALE_READ_SET" | string
  title: string
  summary?: string | null
  workspacePath?: string | null
  workspaceName?: string
  taskId?: string | null
  localBranch?: string | null
  remoteBranch?: string | null
  centerName?: string | null
  occurredAtEpochMs?: number
}

export interface SessionSkillUsage { name: string; description?: string; count: number }
export interface DiffTotals { fileCount: number; added: number; removed: number }
export interface AutoRevealSnapshot { deliverableIds: Set<string>; diffSignatureByPath: Map<string, string> }

export function normalizeSidePanelTarget(raw: string | null | undefined): SidePanelTarget {
  const key = (raw || "").trim()
  if (!key || key === "overview") return "changes"
  if (key === "harness") return "task"
  return key
}

export function computeDiffTotals(modifiedFiles: Array<{ path: string; added: number; removed: number }>): DiffTotals {
  let added = 0
  let removed = 0
  for (const f of modifiedFiles) {
    added += Math.max(0, Number(f.added) || 0)
    removed += Math.max(0, Number(f.removed) || 0)
  }
  return { fileCount: modifiedFiles.length, added, removed }
}

export function isHtmlDeliverable(item: DeliverableItem): boolean {
  const pathLower = (item.path || "").toLowerCase()
  const extLower = (item.extension || "").toLowerCase()
  return Boolean(item.kind === "html" || extLower === "html" || extLower === "htm" || pathLower.endsWith(".html") || pathLower.endsWith(".htm"))
}

export function createAutoRevealSnapshot(
  deliverables: DeliverableItem[],
  modifiedFiles: Array<{ path: string; added: number; removed: number }>,
): AutoRevealSnapshot {
  const deliverableIds = new Set<string>(deliverables.map((d) => d.id))
  const diffSignatureByPath = new Map<string, string>()
  for (const mf of modifiedFiles) diffSignatureByPath.set(mf.path, `${mf.added}:${mf.removed}`)
  return { deliverableIds, diffSignatureByPath }
}

export function detectAutoRevealTarget(
  prev: AutoRevealSnapshot,
  deliverables: DeliverableItem[],
  modifiedFiles: Array<{ path: string; added: number; removed: number }>,
): { target: "deliverables" | "changes"; deliverable?: DeliverableItem } | null {
  for (const d of deliverables) {
    if (!prev.deliverableIds.has(d.id) && isHtmlDeliverable(d)) return { target: "deliverables", deliverable: d }
  }
  for (const mf of modifiedFiles) {
    const prevSig = prev.diffSignatureByPath.get(mf.path)
    if (prevSig === undefined || prevSig !== `${mf.added}:${mf.removed}`) return { target: "changes" }
  }
  return null
}

function parseSkillNameFromTool(tool: ChatToolCall): string | null {
  const rawName = (tool.rawName || "").toLowerCase()
  const verb = (tool.verb || "").toLowerCase()
  if (rawName !== "skill" && verb !== "skill" && !rawName.startsWith("skill:")) return null
  if (rawName.startsWith("skill:")) {
    const suffix = rawName.slice(6).trim()
    if (suffix) return suffix
  }
  if (tool.arguments) {
    try {
      const parsed = JSON.parse(tool.arguments) as Record<string, unknown>
      const fromArgs = parsed.name ?? parsed.skill ?? parsed.skillName
      if (typeof fromArgs === "string" && fromArgs.trim()) return fromArgs.trim()
    } catch { /* fall through */ }
  }
  return (tool.target || "").trim() || null
}

export function deriveSessionSkillsUsed(turns: ChatTurn[], availableSkills: SkillItem[] = []): SessionSkillUsage[] {
  const skillMeta = new Map<string, SkillItem>()
  for (const sk of availableSkills) if (sk?.name) skillMeta.set(sk.name.toLowerCase(), sk)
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
    for (const tool of turn.tools || []) { seenToolIds.add(tool.id); record(parseSkillNameFromTool(tool)) }
    for (const block of turn.timeline || []) {
      if (block.kind === "tool" && !seenToolIds.has(block.tool.id)) {
        seenToolIds.add(block.tool.id); record(parseSkillNameFromTool(block.tool))
      } else if (block.kind === "context" && block.context.source.toLowerCase().startsWith("skill:")) {
        record(block.context.source.slice(6))
      }
    }
    for (const ctx of turn.contexts || []) {
      if (ctx.source.toLowerCase().startsWith("skill:")) record(ctx.source.slice(6))
    }
  }
  return Array.from(counts.values())
}

export function deriveSessionKnowledgeCitations(
  citationsByTurn: Record<string, KnowledgeCitationItem[]> = {},
  datasets: DatasetView[] = [],
): KnowledgeCitationItem[] {
  const datasetNames = new Map<string, string>(datasets.map((ds) => [ds.id, ds.name]))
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

export function isSyncConflictInboxItem(item: IcebergInboxItem): boolean {
  const hay = `${item.status || ""} ${item.blockedReason || ""} ${item.error || ""} ${item.title || ""}`.toUpperCase()
  return hay.includes("EPOCH_FENCED") || hay.includes("STALE_READ_SET") || hay.includes("SYNC_CONFLICT")
}

export function matchesWorkspacePath(candidatePath: string | null | undefined, activeWorkspacePath: string | null | undefined): boolean {
  const a = (candidatePath || "").replace(/\\/g, "/").trim().toLowerCase()
  const b = (activeWorkspacePath || "").replace(/\\/g, "/").trim().toLowerCase()
  if (!b) return true
  if (!a) return false
  return a === b
}

export function resolveLivePreviewSource(
  raw: string,
  resolveRawFileUrl: (path: string, download?: boolean) => string,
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

import type {
  DatasetScope,
  KnowledgeDatasetView,
  KnowledgeSearchHitView,
} from "../client/knowledgeClient.js"
import { clipDisplayWidth } from "./displayWidth.js"

export interface KbProgressState {
  operation: string
  datasetLabel: string
  stage: string
  current: number
  total: number
  item?: string
  message?: string
}

export interface DatasetScopeBucket {
  scope: DatasetScope
  label: string
  items: KnowledgeDatasetView[]
}

const SCOPE_ORDER: Array<{ scope: DatasetScope; label: string }> = [
  { scope: "PERSONAL", label: "Personal / 个人" },
  { scope: "WORKSPACE", label: "Workspace / 项目" },
  { scope: "REMOTE", label: "Remote Shared / 远端共享" },
]

export function groupDatasetsByScope(datasets: KnowledgeDatasetView[]): DatasetScopeBucket[] {
  return SCOPE_ORDER.map((group) => ({
    scope: group.scope,
    label: group.label,
    items: datasets.filter((d) => d.scope === group.scope),
  })).filter((b) => b.items.length > 0)
}

export function isDatasetReadOnly(ds: KnowledgeDatasetView): boolean {
  if (ds.readOnly) return true
  if (ds.scope === "REMOTE" && ds.remote?.readOnly !== false) return true
  return false
}

export function resolveDatasetByRef(
  datasets: KnowledgeDatasetView[],
  rawRef: string,
): KnowledgeDatasetView | null {
  const q = rawRef.trim().toLowerCase()
  if (!q) return null
  const exactId = datasets.find((d) => d.id.toLowerCase() === q)
  if (exactId) return exactId
  const exactName = datasets.find((d) => d.name.toLowerCase() === q)
  if (exactName) return exactName
  const prefix = datasets.filter(
    (d) => d.id.toLowerCase().startsWith(q) || d.name.toLowerCase().startsWith(q),
  )
  return prefix.length === 1 ? prefix[0] : null
}

export function formatPipelineChain(ds: KnowledgeDatasetView): string {
  if (ds.scope === "REMOTE") {
    const rw = isDatasetReadOnly(ds) ? "🔒 Read-Only" : "Read/Write"
    return `Remote (/api/rag) → ${rw}`
  }
  const profile = ds.profile ?? ds.indexedProfile
  const chunkerRaw = (profile?.chunker ?? profile?.preset ?? "AUTO_ROUTING").toUpperCase()
  const chunkerLabel =
    chunkerRaw === "AUTO_ROUTING"
      ? "Routing"
      : chunkerRaw === "PARENT_CHILD"
        ? "ParentChild"
        : chunkerRaw === "TABULAR_SCHEMA"
          ? "TabularSchema"
          : chunkerRaw === "MARKDOWN_STRUCTURE"
            ? "Markdown"
            : chunkerRaw
  const modeRaw = (ds.effectiveRetrievalMode ?? profile?.retrievalMode ?? "LEXICAL_ONLY").toUpperCase()
  const retrievalLabel =
    modeRaw === "HYBRID"
      ? "Hybrid(Vec+BM25)"
      : modeRaw === "VECTOR_ONLY"
        ? "LocalVector"
        : "LocalBM25"
  const stages: string[] = [chunkerLabel, retrievalLabel]
  if (profile?.enableQueryPlanner) stages.push("QueryPlan")
  if (profile?.enableReranker) stages.push("Rerank")
  else if (profile?.topK) stages.push(`Top${profile.topK}`)
  return stages.join(" → ")
}

export function formatRetrieverBadge(
  hit: KnowledgeSearchHitView,
  degradedToLexical?: boolean,
): string {
  const src = (hit.retrieverSource ?? "").trim().toLowerCase()
  if (src) {
    if (src.includes("hybrid") || (src.includes("vec") && src.includes("bm25"))) return "Vec / BM25"
    if (src.includes("lexical") || src.includes("bm25")) return "BM25"
    if (src.includes("vector") || src.includes("dense")) return "Vec"
    if (src.includes("remote")) return "Remote"
    return hit.retrieverSource!
  }
  if (hit.scope === "REMOTE") return "Remote"
  if (degradedToLexical) return "BM25"
  if (hit.rerankScore != null) return "Vec / BM25 · Rerank"
  if (hit.fusionScore != null) return "Vec / BM25"
  return "BM25"
}

export function formatSearchHitHeader(
  hit: KnowledgeSearchHitView,
  degradedToLexical?: boolean,
): string {
  const scoreVal = hit.rerankScore ?? hit.score ?? hit.fusionScore ?? hit.retrievalScore ?? 0
  const scoreText = Number.isFinite(scoreVal) ? scoreVal.toFixed(2) : "0.00"
  const modeBadge = formatRetrieverBadge(hit, degradedToLexical)
  const docLabel = hit.sourceName || hit.documentId || hit.datasetName || "document"
  const section = hit.sectionTitle?.trim() ? `#${hit.sectionTitle.trim()}` : ""
  const page = hit.pageNumber != null ? ` (p.${hit.pageNumber})` : ""
  return `[${scoreText} | ${modeBadge}] ${docLabel}${section}${page}`
}

export function formatCitationInsertText(hit: KnowledgeSearchHitView): string {
  const doc = hit.sourceName || hit.documentId || hit.datasetName || "source"
  const sec = hit.sectionTitle?.trim() ? `#${hit.sectionTitle.trim()}` : ""
  const page = hit.pageNumber != null ? ` p.${hit.pageNumber}` : ""
  const snippet = (hit.displayContent || hit.content || "").replace(/\s+/g, " ").trim().slice(0, 120)
  return `[${hit.citationId || "S1"} ${doc}${sec}${page}]${snippet ? ` "${snippet}"` : ""}`
}

export function formatInlineProgressBar(progress: KbProgressState, barWidth = 14): string {
  const total = Math.max(0, progress.total)
  const current = Math.max(0, Math.min(total > 0 ? total : progress.current, progress.current))
  const ratio = total > 0 ? current / total : progress.stage === "completed" ? 1 : 0.25
  const filled = Math.max(ratio > 0 ? 1 : 0, Math.round(ratio * barWidth))
  const bar = "█".repeat(filled) + "░".repeat(Math.max(0, barWidth - filled))
  const pct = total > 0 ? `${Math.round(ratio * 100)}%` : progress.stage
  const countPart = total > 0 ? ` (${current}/${total})` : ""
  const itemPart = progress.item ? ` · ${progress.item}` : progress.message ? ` · ${progress.message}` : ""
  return `[KB ${progress.operation}] ${progress.datasetLabel} ${bar} ${pct}${countPart}${itemPart}`
}

export function formatTopBarKbBadge(
  datasets: KnowledgeDatasetView[],
  mountedIds: string[],
  maxNameLen = 18,
): string | null {
  if (!mountedIds || mountedIds.length === 0) return null
  const firstId = mountedIds[0]
  const first = datasets.find((d) => d.id === firstId)
  const rawName = first?.name ?? firstId
  const clipped = clipDisplayWidth(rawName, maxNameLen)
  return `[KB: ${clipped} (${mountedIds.length})]`
}

export const KB_HELP_MESSAGE =
  "KB commands: /kb · /kb use <ds> · /kb off [ds] · /kb add <path> · /kb sync [ds] · /kb reindex [ds] · /kb inspect [ds] · /kb delete <ds> · /kb search <q> · /kb wiki [index|page|compile|mirror] · /kb models [apply <preset>] · /kb automount <ds> on|off · /kb tune · /kb distill · /kb mcp · /kb status"

export const KB_HELP_LINES: string[] = [
  "Mount & Inspect: /kb · /kb use <ds> · /kb off [ds] · /kb status · /kb inspect [ds] · /kb delete <ds>",
  "Ingest & Index:  /kb add <path> [--dataset <id>] [--preset <name>] · /kb sync [ds] · /kb reindex [ds] · /kb automount <ds> on|off",
  "Search & Wiki:   /kb search <query> [--top-k=N] · /kb wiki [index|page <slug>|compile|mirror]",
  "Optimize & MCP:  /kb models [apply <preset>] · /kb tune [ds] [--deep] [--yes] · /kb distill · /kb mcp [--copy <target>]",
]

export function formatPlainRetrievalBadge(ds: KnowledgeDatasetView): string {
  if (ds.scope === "REMOTE") return "Remote Shared"
  const modeRaw = (ds.effectiveRetrievalMode ?? ds.profile?.retrievalMode ?? "").trim().toUpperCase()
  if (modeRaw === "HYBRID" || modeRaw === "VECTOR_ONLY" || (ds.vectorCount ?? 0) > 0) {
    return "Semantic Enhanced"
  }
  if (
    ds.hasWiki ||
    (ds.wikiRevision ?? 0) > 0 ||
    (ds.recommendedStrategy ?? "").trim().toUpperCase() === "WIKI_INDEX"
  ) {
    return "Knowledge Wiki"
  }
  return "Local Fast"
}

export function formatDatasetV3Badges(ds: KnowledgeDatasetView): string[] {
  const badges: string[] = [formatPlainRetrievalBadge(ds)]
  if ((ds.hasWiki || (ds.wikiRevision ?? 0) > 0) && badges[0] !== "Knowledge Wiki") {
    badges.push("Knowledge Wiki")
  }
  if (ds.hasWiki || (ds.wikiRevision ?? 0) > 0) {
    badges.push(`wiki r${ds.wikiRevision ?? 0}`)
  }
  if (ds.obsidianVault) {
    badges.push("Obsidian Vault")
  }
  if (ds.autoMountWorkspace) {
    badges.push("auto-mount")
  }
  return badges
}

export function formatKbStatusDatasetEntry(ds: KnowledgeDatasetView): string {
  const rawMode = ds.effectiveRetrievalMode ?? "LEXICAL_ONLY"
  const plainMode = formatPlainRetrievalBadge(ds)
  const parts: string[] = [`${plainMode} · ${rawMode}`, `${ds.documentCount}d`]
  if (ds.dirtyCount > 0) parts.push(`↻${ds.dirtyCount}`)
  if (ds.hasWiki || (ds.wikiRevision ?? 0) > 0) parts.push(`wiki r${ds.wikiRevision ?? 0}`)
  if (ds.obsidianVault) parts.push("Obsidian Vault")
  if (ds.autoMountWorkspace) parts.push("auto-mount")
  return `${ds.name}[${parts.join(", ")}]`
}

export function normalizeSessionKey(sessionId?: string | null): string {
  return sessionId && sessionId.trim() ? sessionId.trim() : "_default"
}

export interface SlidingWindowResult<T> {
  items: T[]
  start: number
  end: number
  total: number
}

export function sliceSlidingWindow<T>(
  items: T[],
  activeIdx: number,
  windowSize = 6,
): SlidingWindowResult<T> {
  const total = items.length
  if (total <= windowSize) {
    return { items, start: 0, end: total, total }
  }
  const clamped = Math.max(0, Math.min(total - 1, activeIdx))
  const half = Math.floor(windowSize / 2)
  let start = Math.max(0, clamped - half)
  if (start + windowSize > total) {
    start = Math.max(0, total - windowSize)
  }
  const end = Math.min(total, start + windowSize)
  return { items: items.slice(start, end), start, end, total }
}

import type { DatasetView, RagPresetId } from "../types/knowledge"
import type { AutoTuneReport, DistillCandidateView, DistillCommitRequest } from "../types/knowledgeV2"
import type { PlainRetrievalMode, WikiPageSummary, WikiSourceCitation } from "../types/knowledgeV3"
import { createDatasetChannelGuard, trimStr, type DatasetRequestToken } from "./knowledgeUtils"

const TABULAR_EXTENSIONS = new Set(["csv", "tsv", "xlsx", "xls"])
const TECH_DOC_EXTENSIONS = new Set(["md", "markdown", "mdx", "rst", "org", "txt"])
const MULTIMODAL_EXTENSIONS = new Set(["pdf", "ppt", "pptx", "doc", "docx"])
const KNOWLEDGE_DROP_EXTENSIONS = new Set([
  ...TABULAR_EXTENSIONS, ...TECH_DOC_EXTENSIONS, ...MULTIMODAL_EXTENSIONS,
  "rtf", "html", "htm", "json", "yaml", "yml", "xml",
])

export const WIKI_CODE_SEGMENT_RE = /(```[\s\S]*?```|~~~[\s\S]*?~~~|`+[^`\n]+`+)/g
export const WIKI_LINK_RE = /\[\[([^[\]|#]+)(?:#[^[\]|]*)?(?:\|([^[\]]+))?\]\]/g

export function resolvePlainRetrievalMode(dataset: DatasetView | null | undefined): PlainRetrievalMode {
  if (!dataset) return "LOCAL_FAST"
  const eff = (dataset.effectiveRetrievalMode || "").toUpperCase()
  if (eff === "HYBRID" || eff === "DENSE_ONLY" || (dataset.vectorCount ?? 0) > 0) return "SEMANTIC_ENHANCED"
  const strat = (dataset.recommendedStrategy || "").toUpperCase()
  return dataset.hasWiki || (dataset.wikiPageCount ?? 0) > 0 || strat === "WIKI_INDEX" ? "WIKI_INDEX" : "LOCAL_FAST"
}

export type ParsedWikiLink = { raw: string; target: string; alias: string; slug: string }

export function slugifyWikiTarget(raw: string): string {
  const trimmed = trimStr(raw)
  if (!trimmed) return ""
  const withoutExt = trimmed.replace(/#.*$/, "").replace(/\.md$/i, "").trim()
  const slug = withoutExt.toLowerCase().replace(/[\s_]+/g, "-").replace(/[^\p{L}\p{N}-]+/gu, "-").replace(/-+/g, "-").replace(/^-|-$/g, "")
  return slug || withoutExt.toLowerCase()
}

export function parseWikiLinks(markdown: string): ParsedWikiLink[] {
  if (!markdown) return []
  const out: ParsedWikiLink[] = []
  const seen = new Set<string>()
  const segments = markdown.split(WIKI_CODE_SEGMENT_RE)
  for (let i = 0; i < segments.length; i += 2) {
    for (const match of segments[i].matchAll(WIKI_LINK_RE)) {
      const target = trimStr(match[1])
      if (!target) continue
      const alias = trimStr(match[2] || target)
      const slug = slugifyWikiTarget(target)
      const key = `${slug}::${alias}`
      if (!seen.has(key)) {
        seen.add(key)
        out.push({ raw: match[0], target, alias, slug })
      }
    }
  }
  return out
}

export function resolveWikiPageSlug(target: string, pages: WikiPageSummary[]): string {
  const trimmed = trimStr(target)
  if (!trimmed) return ""
  const lower = trimmed.toLowerCase()
  const candidateSlug = slugifyWikiTarget(trimmed)
  const bySlug = pages.find((p) => p.slug.toLowerCase() === lower || p.slug.toLowerCase() === candidateSlug)
  if (bySlug) return bySlug.slug
  const byTitleOrAlias = pages.find(
    (p) => trimStr(p.title).toLowerCase() === lower || (Array.isArray(p.aliases) && p.aliases.some((a) => a.trim().toLowerCase() === lower)),
  )
  return byTitleOrAlias?.slug ?? (candidateSlug || trimmed)
}

export type WikiMarkdownBlock =
  | { kind: "callout"; calloutType: "warning" | "note" | "tip" | "caution"; title: string; body: string }
  | { kind: "prose"; markdown: string }

export function splitWikiCalloutBlocks(markdown: string): WikiMarkdownBlock[] {
  if (!markdown) return []
  const lines = markdown.split(/\r?\n/)
  const blocks: WikiMarkdownBlock[] = []
  let proseBuf: string[] = []
  let inFence = false
  const flushProse = () => {
    const joined = proseBuf.join("\n")
    if (joined.trim()) blocks.push({ kind: "prose", markdown: joined })
    proseBuf = []
  }

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    const trimmed = line.trim()
    if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
      inFence = !inFence
      proseBuf.push(line)
      continue
    }
    const m = !inFence ? /^\s*>\s*\[!(warning|caution|note|tip)\]\s*(.*)$/i.exec(line) : null
    if (!m) {
      proseBuf.push(line)
      continue
    }
    flushProse()
    const bodyLines: string[] = []
    while (i + 1 < lines.length && /^\s*>/.test(lines[i + 1])) {
      i += 1
      bodyLines.push(lines[i].replace(/^\s*>\s?/, ""))
    }
    blocks.push({
      kind: "callout",
      calloutType: m[1].toLowerCase() as "warning" | "note" | "tip" | "caution",
      title: trimStr(m[2]),
      body: bodyLines.join("\n").trim(),
    })
  }
  flushProse()
  return blocks
}

export function resolveCitationForTag(
  citationTag: string, citations: WikiSourceCitation[] | undefined, fallbackSourceDocIds?: string[],
): { citationId: string; documentId: string; sourceName?: string | null; startOffset?: number | null; endOffset?: number | null } | null {
  const normalized = citationTag.trim().toUpperCase()
  const found = Array.isArray(citations) ? citations.find((c) => trimStr(c.citationId).toUpperCase() === normalized) : undefined
  if (found?.documentId) {
    const { citationId, documentId, sourceName, startOffset, endOffset } = found
    return { citationId, documentId, sourceName, startOffset, endOffset }
  }
  const m = /^S(\d+)$/.exec(normalized)
  const fallbackDocId = m && Array.isArray(fallbackSourceDocIds) ? fallbackSourceDocIds[Number(m[1]) - 1] : undefined
  return fallbackDocId ? { citationId: normalized, documentId: fallbackDocId } : null
}

export type DroppedFileDescriptor = { name: string; relativePath?: string }

export interface DropAnalysisResult {
  isObsidianVault: boolean
  recommendedPreset: RagPresetId
  suggestedDatasetName: string
  fileCount: number
  visibleFiles: DroppedFileDescriptor[]
  ignoredObsidianCount: number
}

const getFileExt = (name: string): string => {
  const idx = name.lastIndexOf(".")
  return idx > 0 && idx < name.length - 1 ? name.slice(idx + 1).toLowerCase() : ""
}

export function analyzeDroppedKnowledgeFiles(
  files: DroppedFileDescriptor[], fallbackName = "My Knowledge Base",
): DropAnalysisResult {
  let isObsidianVault = false
  let ignoredObsidianCount = 0
  let tabularCount = 0
  let techDocCount = 0
  let multimodalCount = 0
  const visibleFiles: DroppedFileDescriptor[] = []
  const topFolders = new Set<string>()

  for (const f of files) {
    const segments = (f.relativePath || f.name || "").replace(/\\/g, "/").split("/").filter(Boolean)
    if (segments.length > 1) topFolders.add(segments[0])
    const lower = segments.map((s) => s.toLowerCase())
    if (lower.includes(".obsidian")) {
      isObsidianVault = true
      ignoredObsidianCount += 1
      continue
    }
    if (lower.some((s) => s === ".git" || s === ".trash" || s === ".ds_store")) continue
    visibleFiles.push(f)
    const ext = getFileExt(f.name)
    if (TABULAR_EXTENSIONS.has(ext)) tabularCount += 1
    else if (TECH_DOC_EXTENSIONS.has(ext)) techDocCount += 1
    else if (MULTIMODAL_EXTENSIONS.has(ext)) multimodalCount += 1
  }

  const total = visibleFiles.length
  const recommendedPreset: RagPresetId = isObsidianVault ? "TECH_DOC"
    : total > 0 && tabularCount / total >= 0.5 ? "TABULAR_DATA"
    : total > 0 && multimodalCount / total >= 0.5 ? "MULTIMODAL_DOC"
    : total > 0 && techDocCount / total >= 0.6 ? "TECH_DOC" : "AUTO_ROUTING"

  const suggestedDatasetName = topFolders.size === 1
    ? Array.from(topFolders)[0]
    : total === 1 ? visibleFiles[0].name.replace(/\.[^.]+$/, "") || fallbackName : fallbackName

  return { isObsidianVault, recommendedPreset, suggestedDatasetName, fileCount: total, visibleFiles, ignoredObsidianCount }
}

export const hasKnowledgeDocumentFiles = (files: Array<{ name: string }>): boolean =>
  files.some((f) => KNOWLEDGE_DROP_EXTENSIONS.has(getFileExt(f.name || "")))

export const buildDistillCommitPayload = (params: {
  datasetId: string; sourceSessionId?: string | null; candidates: DistillCandidateView[]; mergeToWiki: boolean
}): DistillCommitRequest => ({
  datasetId: params.datasetId, sourceSessionId: params.sourceSessionId || undefined,
  approvedBy: "user", mergeToWiki: params.mergeToWiki, candidates: params.candidates,
})

export function buildPlainHealthCheckSummary(report: AutoTuneReport | null | undefined, locale: string): string {
  if (!report) return ""
  const isEn = (locale || "").toLowerCase().startsWith("en")
  const recall = Math.round((report.recommendedMetrics?.avgRecallAtK ?? 0) * 100)
  const delta = Math.round((report.recommendedDiff?.recallAtKDelta ?? 0) * 100)
  if (delta > 0) {
    return isEn
      ? `Found a better search setup (+${delta}% accuracy, reaching ${recall}% recall across ${report.caseCount} checks). Ready to apply in 1 click.`
      : `已找到更优检索方案（命中准确率提升 +${delta}%，${report.caseCount} 项体检综合命中率达 ${recall}%），可一键应用。`
  }
  return isEn
    ? `Health check complete across ${report.caseCount} checks (${recall}% recall). Your current setup is already well tuned.`
    : `已完成 ${report.caseCount} 项检索体检（综合命中率 ${recall}%），当前配置已处于良好状态。`
}

export type EmbeddingReuseProfileInput = {
  initialProvider: string; initialBaseUrl: string; currentReuseProfile: string
  provider: string; model: string; baseUrl: string; apiKeyRef: string; apiKey?: string
}

export function resolveEmbeddingReuseProfile(input: EmbeddingReuseProfileInput): string {
  const active = trimStr(input.currentReuseProfile)
  if (!active || !trimStr(input.model) || trimStr(input.apiKeyRef) || trimStr(input.apiKey)) return ""
  const initProvider = (input.initialProvider || "openai").trim().toLowerCase()
  if (trimStr(input.provider).toLowerCase() !== initProvider) return ""
  return trimStr(input.baseUrl) === trimStr(input.initialBaseUrl) ? active : ""
}

export type WikiGuardChannel = "index" | "page" | "estimate" | "save"
export type WikiRequestToken = DatasetRequestToken

export interface WikiRequestGuard {
  getDatasetId: () => string
  setDatasetId: (nextDatasetId: string) => void
  activate: () => void
  dispose: () => void
  invalidate: (channel?: WikiGuardChannel) => void
  begin: (channel: WikiGuardChannel, datasetId?: string) => WikiRequestToken
  isDatasetCurrent: (datasetId: string) => boolean
  canSavePage: (datasetId: string, pageDatasetId?: string | null) => boolean
}

export function createWikiRequestGuard(initialDatasetId: string): WikiRequestGuard {
  const g = createDatasetChannelGuard<WikiGuardChannel>(initialDatasetId, ["index", "page", "estimate", "save"])
  const { getDatasetId, invalidate, begin, isDatasetCurrent } = g
  return {
    getDatasetId, invalidate, begin, isDatasetCurrent,
    setDatasetId: (next) => g.setDatasetId(next),
    activate: () => g.setDisposed(false),
    dispose: () => g.setDisposed(true),
    canSavePage: (datasetId, pageDatasetId) => isDatasetCurrent(datasetId) && (!pageDatasetId || pageDatasetId === datasetId),
  }
}

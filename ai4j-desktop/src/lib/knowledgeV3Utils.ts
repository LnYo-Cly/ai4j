import type { DatasetView, RagPresetId } from "../types/knowledge"
import type { AutoTuneReport, DistillCandidateView, DistillCommitRequest } from "../types/knowledgeV2"
import type {
  PlainRetrievalMode,
  WikiPageSummary,
  WikiSourceCitation,
} from "../types/knowledgeV3"

const KNOWLEDGE_DROP_EXTENSIONS = new Set([
  "md",
  "markdown",
  "mdx",
  "txt",
  "pdf",
  "doc",
  "docx",
  "csv",
  "tsv",
  "xlsx",
  "xls",
  "ppt",
  "pptx",
  "rtf",
  "html",
  "htm",
  "json",
  "yaml",
  "yml",
  "xml",
  "rst",
  "org",
])

const TABULAR_EXTENSIONS = new Set(["csv", "tsv", "xlsx", "xls"])
const TECH_DOC_EXTENSIONS = new Set(["md", "markdown", "mdx", "rst", "org", "txt"])
const MULTIMODAL_EXTENSIONS = new Set(["pdf", "ppt", "pptx", "doc", "docx"])

/**
 * Resolves a plain-language user-facing mode from dataset retrieval + Wiki metadata,
 * shielding non-engineers from raw `BM25 / LEXICAL_ONLY / HYBRID` jargon.
 */
export function resolvePlainRetrievalMode(
  dataset: DatasetView | null | undefined,
): PlainRetrievalMode {
  if (!dataset) return "LOCAL_FAST"
  const eff = (dataset.effectiveRetrievalMode || "").toUpperCase()
  if (eff === "HYBRID" || eff === "DENSE_ONLY" || (dataset.vectorCount ?? 0) > 0) {
    return "SEMANTIC_ENHANCED"
  }
  const strat = (dataset.recommendedStrategy || "").toUpperCase()
  if (dataset.hasWiki || (dataset.wikiPageCount ?? 0) > 0 || strat === "WIKI_INDEX") {
    return "WIKI_INDEX"
  }
  return "LOCAL_FAST"
}

export interface ParsedWikiLink {
  raw: string
  target: string
  alias: string
  slug: string
}

/**
 * Mirrors Java `KnowledgeWikiMarkdownCodec.slugify` for deterministic client-side navigation.
 */
export function slugifyWikiTarget(raw: string): string {
  const trimmed = (raw || "").trim()
  if (!trimmed) return ""
  const withoutExt = trimmed.replace(/#.*$/, "").replace(/\.md$/i, "").trim()
  const lower = withoutExt.toLowerCase()
  const slug = lower
    .replace(/[\s_]+/g, "-")
    .replace(/[^\p{L}\p{N}-]+/gu, "-")
    .replace(/-+/g, "-")
    .replace(/^-|-$/g, "")
  return slug || withoutExt.toLowerCase()
}

/**
 * Extracts Obsidian-style `[[Target]]` and `[[Target|Display]]` wikilinks outside code spans.
 */
export function parseWikiLinks(markdown: string): ParsedWikiLink[] {
  if (!markdown) return []
  const out: ParsedWikiLink[] = []
  const seen = new Set<string>()
  const segments = markdown.split(/(```[\s\S]*?```|~~~[\s\S]*?~~~|`[^`\n]+`)/g)
  for (let i = 0; i < segments.length; i += 2) {
    const seg = segments[i]
    const re = /\[\[([^[\]|#]+)(?:#[^[\]|]*)?(?:\|([^[\]]+))?\]\]/g
    let match: RegExpExecArray | null
    while ((match = re.exec(seg)) !== null) {
      const target = (match[1] || "").trim()
      if (!target) continue
      const alias = (match[2] || target).trim()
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

/**
 * Resolves a wikilink target string to the best matching known Wiki page slug (by slug, title, or alias).
 */
export function resolveWikiPageSlug(
  target: string,
  pages: WikiPageSummary[],
): string {
  const trimmed = (target || "").trim()
  if (!trimmed) return ""
  const lower = trimmed.toLowerCase()
  const candidateSlug = slugifyWikiTarget(trimmed)
  for (const p of pages) {
    if (p.slug.toLowerCase() === lower || p.slug.toLowerCase() === candidateSlug) {
      return p.slug
    }
  }
  for (const p of pages) {
    if ((p.title || "").trim().toLowerCase() === lower) {
      return p.slug
    }
    if (Array.isArray(p.aliases) && p.aliases.some((a) => a.trim().toLowerCase() === lower)) {
      return p.slug
    }
  }
  return candidateSlug || trimmed
}

export type WikiMarkdownBlock =
  | { kind: "callout"; calloutType: "warning" | "note" | "tip" | "caution"; title: string; body: string }
  | { kind: "prose"; markdown: string }

/**
 * Splits Wiki Markdown into prose blocks and Obsidian callouts (`> [!warning] ...`)
 * so conflict warnings render with prominent semantic styling.
 */
export function splitWikiCalloutBlocks(markdown: string): WikiMarkdownBlock[] {
  if (!markdown) return []
  const lines = markdown.split(/\r?\n/)
  const blocks: WikiMarkdownBlock[] = []
  let proseBuf: string[] = []
  let i = 0

  const flushProse = () => {
    const joined = proseBuf.join("\n")
    if (joined.trim()) {
      blocks.push({ kind: "prose", markdown: joined })
    }
    proseBuf = []
  }

  let inFence = false
  while (i < lines.length) {
    const line = lines[i]
    const trimmedLine = line.trim()
    if (trimmedLine.startsWith("```") || trimmedLine.startsWith("~~~")) {
      inFence = !inFence
      proseBuf.push(line)
      i += 1
      continue
    }
    const calloutMatch = !inFence ? /^\s*>\s*\[!(warning|caution|note|tip)\]\s*(.*)$/i.exec(line) : null
    if (calloutMatch) {
      flushProse()
      const calloutType = calloutMatch[1].toLowerCase() as "warning" | "note" | "tip" | "caution"
      const title = (calloutMatch[2] || "").trim()
      const bodyLines: string[] = []
      i += 1
      while (i < lines.length && /^\s*>/.test(lines[i])) {
        bodyLines.push(lines[i].replace(/^\s*>\s?/, ""))
        i += 1
      }
      blocks.push({
        kind: "callout",
        calloutType,
        title,
        body: bodyLines.join("\n").trim(),
      })
      continue
    }
    proseBuf.push(line)
    i += 1
  }
  flushProse()
  return blocks
}

/**
 * Extracts `[S1]`, `[S2]` provenance IDs mentioned in Wiki prose and maps them to citations.
 */
export function resolveCitationForTag(
  citationTag: string,
  citations: WikiSourceCitation[] | undefined,
  fallbackSourceDocIds?: string[],
): { citationId: string; documentId: string; sourceName?: string | null; startOffset?: number | null; endOffset?: number | null } | null {
  const normalized = citationTag.trim().toUpperCase()
  if (Array.isArray(citations)) {
    const found = citations.find((c) => (c.citationId || "").trim().toUpperCase() === normalized)
    if (found && found.documentId) {
      return {
        citationId: found.citationId,
        documentId: found.documentId,
        sourceName: found.sourceName,
        startOffset: found.startOffset,
        endOffset: found.endOffset,
      }
    }
  }
  const idxMatch = /^S(\d+)$/.exec(normalized)
  if (idxMatch && Array.isArray(fallbackSourceDocIds)) {
    const idx = Number(idxMatch[1]) - 1
    if (idx >= 0 && idx < fallbackSourceDocIds.length && fallbackSourceDocIds[idx]) {
      return {
        citationId: normalized,
        documentId: fallbackSourceDocIds[idx],
      }
    }
  }
  return null
}

export interface DroppedFileDescriptor {
  name: string
  relativePath?: string
}

export interface DropAnalysisResult {
  isObsidianVault: boolean
  recommendedPreset: RagPresetId
  suggestedDatasetName: string
  fileCount: number
  visibleFiles: DroppedFileDescriptor[]
  ignoredObsidianCount: number
}

function getFileExt(name: string): string {
  const idx = name.lastIndexOf(".")
  if (idx <= 0 || idx === name.length - 1) return ""
  return name.slice(idx + 1).toLowerCase()
}

/**
 * Analyzes dropped files or folder entries to detect Obsidian Vaults (`.obsidian/`),
 * strip internal `.obsidian/` metadata files, recommend the optimal RAG preset, and
 * propose a clean dataset name.
 */
export function analyzeDroppedKnowledgeFiles(
  files: DroppedFileDescriptor[],
  fallbackName = "My Knowledge Base",
): DropAnalysisResult {
  let isObsidianVault = false
  let ignoredObsidianCount = 0
  const visibleFiles: DroppedFileDescriptor[] = []
  const topFolders = new Set<string>()
  let tabularCount = 0
  let techDocCount = 0
  let multimodalCount = 0

  for (const f of files) {
    const rel = (f.relativePath || f.name || "").replace(/\\/g, "/")
    const segments = rel.split("/").filter(Boolean)
    if (segments.length > 1) {
      topFolders.add(segments[0])
    }
    const lowerSegments = segments.map((s) => s.toLowerCase())
    if (lowerSegments.includes(".obsidian")) {
      isObsidianVault = true
      ignoredObsidianCount += 1
      continue
    }
    if (lowerSegments.some((s) => s === ".git" || s === ".trash" || s === ".ds_store")) {
      continue
    }
    visibleFiles.push(f)
    const ext = getFileExt(f.name)
    if (TABULAR_EXTENSIONS.has(ext)) tabularCount += 1
    else if (TECH_DOC_EXTENSIONS.has(ext)) techDocCount += 1
    else if (MULTIMODAL_EXTENSIONS.has(ext)) multimodalCount += 1
  }

  let recommendedPreset: RagPresetId = "AUTO_ROUTING"
  const totalVisible = visibleFiles.length
  if (isObsidianVault) {
    recommendedPreset = "TECH_DOC"
  } else if (totalVisible > 0 && tabularCount / totalVisible >= 0.5) {
    recommendedPreset = "TABULAR_DATA"
  } else if (totalVisible > 0 && multimodalCount / totalVisible >= 0.5) {
    recommendedPreset = "MULTIMODAL_DOC"
  } else if (totalVisible > 0 && techDocCount / totalVisible >= 0.6) {
    recommendedPreset = "TECH_DOC"
  }

  let suggestedDatasetName = fallbackName
  if (topFolders.size === 1) {
    suggestedDatasetName = Array.from(topFolders)[0]
  } else if (visibleFiles.length === 1) {
    suggestedDatasetName = visibleFiles[0].name.replace(/\.[^.]+$/, "") || fallbackName
  }

  return {
    isObsidianVault,
    recommendedPreset,
    suggestedDatasetName,
    fileCount: visibleFiles.length,
    visibleFiles,
    ignoredObsidianCount,
  }
}

/**
 * Returns true if the dropped files contain at least one knowledge document
 * (Markdown, PDF, DOCX, TXT, CSV, etc.) so the chat composer can offer the
 * lightweight "This chat only" vs "Save to Knowledge Base" routing dialog.
 */
export function hasKnowledgeDocumentFiles(files: Array<{ name: string }>): boolean {
  return files.some((f) => KNOWLEDGE_DROP_EXTENSIONS.has(getFileExt(f.name || "")))
}

/**
 * Builds the `DistillCommitRequest` payload including the optional V3 `mergeToWiki` toggle.
 */
export function buildDistillCommitPayload(params: {
  datasetId: string
  sourceSessionId?: string | null
  candidates: DistillCandidateView[]
  mergeToWiki: boolean
}): DistillCommitRequest {
  return {
    datasetId: params.datasetId,
    sourceSessionId: params.sourceSessionId || undefined,
    approvedBy: "user",
    mergeToWiki: params.mergeToWiki,
    candidates: params.candidates,
  }
}

/**
 * Formats a concise, jargon-free health check summary from an Auto-Tune report.
 */
export function buildPlainHealthCheckSummary(
  report: AutoTuneReport | null | undefined,
  locale: string,
): string {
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

export interface EmbeddingReuseProfileInput {
  initialProvider: string
  initialBaseUrl: string
  currentReuseProfile: string
  provider: string
  model: string
  baseUrl: string
  apiKeyRef: string
  apiKey?: string
}

/**
 * Computes the effective `reuseProviderProfile` to persist when saving RAG Models settings.
 * Automatically clears inherited Chat Provider auth (`""`) if:
 * - the user changed `provider` or `baseUrl` from the loaded values (prevents sending an
 *   inherited Chat Provider secret key to a different provider/host), OR
 * - an explicit `apiKeyRef` or `apiKey` is provided (so explicit credentials are never shadowed), OR
 * - `model` is cleared (embedding disabled).
 */
export function resolveEmbeddingReuseProfile(input: EmbeddingReuseProfileInput): string {
  const active = (input.currentReuseProfile || "").trim()
  if (!active) return ""
  if (!(input.model || "").trim()) return ""
  if ((input.apiKeyRef || "").trim().length > 0) return ""
  if ((input.apiKey || "").trim().length > 0) return ""
  const initProvider = (input.initialProvider || "openai").trim().toLowerCase()
  const nextProvider = (input.provider || "").trim().toLowerCase()
  if (nextProvider !== initProvider) return ""
  const initBaseUrl = (input.initialBaseUrl || "").trim()
  const nextBaseUrl = (input.baseUrl || "").trim()
  if (nextBaseUrl !== initBaseUrl) return ""
  return active
}

export type WikiGuardChannel = "index" | "page" | "estimate" | "save"

export interface WikiRequestToken {
  datasetId: string
  seq: number
  isCurrent: () => boolean
}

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

/**
 * Monotonic request-sequence + active-dataset guard for `KnowledgeWikiTab` async operations
 * (`loadIndex`, `loadPage`, `estimateWikiCompile`, `handleSavePage`). Switching datasets or
 * starting a newer request on the same channel immediately invalidates prior in-flight tokens
 * so late-resolving responses never overwrite current state or save into another dataset.
 */
export function createWikiRequestGuard(initialDatasetId: string): WikiRequestGuard {
  let activeDatasetId = initialDatasetId
  let disposed = false
  const seqs: Record<WikiGuardChannel, number> = {
    index: 0,
    page: 0,
    estimate: 0,
    save: 0,
  }

  const invalidate = (channel?: WikiGuardChannel) => {
    if (channel) {
      seqs[channel] += 1
      return
    }
    seqs.index += 1
    seqs.page += 1
    seqs.estimate += 1
    seqs.save += 1
  }

  return {
    getDatasetId: () => activeDatasetId,
    setDatasetId: (nextDatasetId: string) => {
      if (nextDatasetId !== activeDatasetId) {
        activeDatasetId = nextDatasetId
        invalidate()
      }
    },
    activate: () => {
      disposed = false
    },
    dispose: () => {
      disposed = true
      invalidate()
    },
    invalidate,
    begin: (channel, datasetId) => {
      const targetDatasetId = datasetId ?? activeDatasetId
      const seq = ++seqs[channel]
      return {
        datasetId: targetDatasetId,
        seq,
        isCurrent: () =>
          !disposed &&
          activeDatasetId === targetDatasetId &&
          seqs[channel] === seq,
      }
    },
    isDatasetCurrent: (datasetId: string) => !disposed && activeDatasetId === datasetId,
    canSavePage: (datasetId: string, pageDatasetId?: string | null) => {
      if (disposed || activeDatasetId !== datasetId) return false
      if (pageDatasetId && pageDatasetId !== datasetId) return false
      return true
    },
  }
}

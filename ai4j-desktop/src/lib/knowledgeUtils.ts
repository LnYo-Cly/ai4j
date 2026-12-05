import type {
  DatasetView,
  KnowledgeChunkItem,
  KnowledgeDocumentSummary,
  KnowledgeProgressEvent,
  RagModelsSettings,
  RagPipelineProfile,
  RagPresetId,
} from "../types/knowledge"

export interface HashTriggerMatch {
  query: string
  start: number
  end: number
}

/**
 * Matches `#` dataset autocomplete strictly before the caret.
 *
 * Guard rules:
 * - `#` MUST be at start of string or immediately preceded by whitespace (blocks `foo#bar`, `C#`, URLs).
 * - `#` followed by space (e.g. `# `, `# 标题`, `# Heading`) returns `null` so Markdown headings NEVER misfire.
 * - Multiple `#` (e.g. `##`, `###`) returns `null` so H2/H3 Markdown headings NEVER misfire.
 */
export function matchHashKnowledgeTrigger(textBeforeCaret: string): HashTriggerMatch | null {
  if (!textBeforeCaret) return null
  const m = /(?:^|[\s\u00A0])(#[^\s\u00A0#]*)$/.exec(textBeforeCaret)
  if (!m) return null
  const token = m[1]
  // Double-check against stray `#` directly preceded by another `#` (e.g. `##arch`)
  const start = m.index + m[0].length - token.length
  if (start > 0 && textBeforeCaret[start - 1] === "#") {
    return null
  }
  return {
    query: token.slice(1),
    start,
    end: textBeforeCaret.length,
  }
}

export function shouldOpenHashKnowledgePopup(
  textBeforeCaret: string,
  datasetCount: number,
  otherPopupActive = false,
): boolean {
  if (otherPopupActive || datasetCount <= 0) return false
  return matchHashKnowledgeTrigger(textBeforeCaret) !== null
}

export function filterDatasetsByHashQuery(datasets: DatasetView[], query: string): DatasetView[] {
  const q = query.trim().toLowerCase()
  if (!q) return datasets
  return datasets.filter(
    (ds) =>
      ds.name.toLowerCase().includes(q) ||
      ds.id.toLowerCase().includes(q) ||
      (ds.description || "").toLowerCase().includes(q),
  )
}

export function canMutateDataset(dataset: DatasetView | null | undefined): boolean {
  if (!dataset) return false
  if (dataset.readOnly) return false
  if (dataset.scope === "REMOTE" && dataset.remote?.readOnly !== false) return false
  return true
}

function normalizeBlank(val: string | null | undefined): string | null {
  if (typeof val !== "string") return null
  const trimmed = val.trim()
  return trimmed ? trimmed : null
}

function boolOrFalse(val: boolean | null | undefined): boolean {
  return val === true
}

/**
 * Mirrors Java `RagPipelineProfile.requiresReindex`:
 * returns `true` ONLY when ingestion-side or embedding fields differ.
 * Pure retrieval-side changes (topK, searchTopK, hybridVectorWeight, queryPlanner,
 * reranker, confidenceThreshold, autoAbstain, retrievalMode) hot-apply immediately.
 */
export function profileRequiresReindex(
  baseline: RagPipelineProfile | null | undefined,
  next: RagPipelineProfile | null | undefined,
): boolean {
  if (!baseline || !next) return Boolean(baseline !== next)
  if ((baseline.preset ?? null) !== (next.preset ?? null)) return true
  if ((baseline.chunker ?? null) !== (next.chunker ?? null)) return true
  if ((baseline.chunkSize ?? null) !== (next.chunkSize ?? null)) return true
  if ((baseline.chunkOverlap ?? null) !== (next.chunkOverlap ?? null)) return true
  if (normalizeBlank(baseline.embeddingModel) !== normalizeBlank(next.embeddingModel)) return true
  if ((baseline.embeddingDimensions ?? null) !== (next.embeddingDimensions ?? null)) return true
  if (boolOrFalse(baseline.enableVisionDescription) !== boolOrFalse(next.enableVisionDescription)) {
    return true
  }
  return boolOrFalse(baseline.enableRedactor) !== boolOrFalse(next.enableRedactor)
}

export interface SliceOverlayBlock {
  id: string
  chunkId?: string
  parentChunkId?: string | null
  chunkRole: "PARENT" | "CHILD" | "STANDALONE" | "GAP"
  indexLabel: string
  sectionTitle?: string | null
  strategy?: string | null
  startOffset: number
  endOffset: number
  text: string
  colorSlot: number
  children: SliceOverlayBlock[]
}

function resolveChunkBounds(
  chunk: KnowledgeChunkItem,
  contentLength: number,
): { start: number; end: number } | null {
  const rawStart = chunk.startOffset ?? chunk.charStart
  const rawEnd = chunk.endOffset ?? chunk.charEnd
  if (
    typeof rawStart === "number" &&
    typeof rawEnd === "number" &&
    Number.isFinite(rawStart) &&
    Number.isFinite(rawEnd) &&
    rawEnd > rawStart &&
    rawStart >= 0
  ) {
    const start = Math.max(0, Math.min(contentLength, Math.floor(rawStart)))
    const end = Math.max(start, Math.min(contentLength, Math.floor(rawEnd)))
    if (end > start) return { start, end }
  }
  return null
}

/**
 * Maps document chunks onto `normalizedContent` using deterministic `startOffset`/`endOffset`
 * ranges so the Slice X-Ray canvas can draw left-edge boundary bars and parent-contains-child
 * nesting without losing source text.
 */
export function buildSliceOverlayBlocks(
  normalizedContent: string,
  chunks: KnowledgeChunkItem[],
): SliceOverlayBlock[] {
  const source = normalizedContent || ""
  if (!chunks || chunks.length === 0) {
    if (!source) return []
    return [
      {
        id: "gap-0",
        chunkRole: "GAP",
        indexLabel: "",
        startOffset: 0,
        endOffset: source.length,
        text: source,
        colorSlot: 0,
        children: [],
      },
    ]
  }

  const parents: KnowledgeChunkItem[] = []
  const childrenByParent = new Map<string, KnowledgeChunkItem[]>()
  const standalones: KnowledgeChunkItem[] = []

  for (const chunk of chunks) {
    const role = (chunk.chunkRole || "STANDALONE").toUpperCase()
    if (role === "PARENT") {
      parents.push(chunk)
    } else if (role === "CHILD" && chunk.parentChunkId) {
      const list = childrenByParent.get(chunk.parentChunkId) || []
      list.push(chunk)
      childrenByParent.set(chunk.parentChunkId, list)
    } else {
      standalones.push(chunk)
    }
  }

  const sortByOffset = (a: KnowledgeChunkItem, b: KnowledgeChunkItem) => {
    const as = a.startOffset ?? a.charStart ?? a.chunkIndex ?? 0
    const bs = b.startOffset ?? b.charStart ?? b.chunkIndex ?? 0
    return as - bs
  }

  // If parent-child hierarchy exists, group children under their parent blocks
  const topLevel = parents.length > 0 ? [...parents, ...standalones] : [...chunks]
  topLevel.sort(sortByOffset)

  const out: SliceOverlayBlock[] = []
  let cursor = 0
  let visualIdx = 0

  for (const chunk of topLevel) {
    const roleRaw = (chunk.chunkRole || "STANDALONE").toUpperCase()
    const role: "PARENT" | "CHILD" | "STANDALONE" =
      roleRaw === "PARENT" ? "PARENT" : roleRaw === "CHILD" ? "CHILD" : "STANDALONE"
    const bounds = resolveChunkBounds(chunk, source.length)
    const start = bounds ? bounds.start : cursor
    const end = bounds ? bounds.end : Math.min(source.length, cursor + (chunk.content?.length || 0))

    if (bounds && bounds.start > cursor) {
      const gapText = source.slice(cursor, bounds.start)
      if (gapText.trim().length > 0) {
        out.push({
          id: `gap-${cursor}-${bounds.start}`,
          chunkRole: "GAP",
          indexLabel: "",
          startOffset: cursor,
          endOffset: bounds.start,
          text: gapText,
          colorSlot: 0,
          children: [],
        })
      }
    }

    visualIdx += 1
    const rawChildren =
      role === "PARENT" ? (childrenByParent.get(chunk.chunkId) || []).sort(sortByOffset) : []
    const mappedChildren: SliceOverlayBlock[] = rawChildren.map((child, ci) => {
      const cb = resolveChunkBounds(child, source.length)
      const cs = cb ? cb.start : start
      const ce = cb ? cb.end : Math.min(end, cs + (child.content?.length || 0))
      return {
        id: child.chunkId,
        chunkId: child.chunkId,
        parentChunkId: child.parentChunkId,
        chunkRole: "CHILD",
        indexLabel: `P${visualIdx}.${ci + 1}`,
        sectionTitle: child.sectionTitle,
        strategy: child.chunkStrategy,
        startOffset: cs,
        endOffset: ce,
        text: cb ? source.slice(cb.start, cb.end) : child.displayContent || child.content,
        colorSlot: (visualIdx + ci) % 5,
        children: [],
      }
    })

    const blockText = bounds ? source.slice(bounds.start, bounds.end) : chunk.displayContent || chunk.content
    out.push({
      id: chunk.chunkId,
      chunkId: chunk.chunkId,
      parentChunkId: chunk.parentChunkId,
      chunkRole: role,
      indexLabel: role === "PARENT" ? `P${visualIdx}` : `#${visualIdx}`,
      sectionTitle: chunk.sectionTitle,
      strategy: chunk.chunkStrategy,
      startOffset: start,
      endOffset: end,
      text: blockText,
      colorSlot: (visualIdx - 1) % 5,
      children: mappedChildren,
    })

    if (bounds && bounds.end > cursor) {
      cursor = bounds.end
    }
  }

  if (source.length > 0 && cursor > 0 && cursor < source.length) {
    const tail = source.slice(cursor)
    if (tail.trim().length > 0) {
      out.push({
        id: `gap-${cursor}-${source.length}`,
        chunkRole: "GAP",
        indexLabel: "",
        startOffset: cursor,
        endOffset: source.length,
        text: tail,
        colorSlot: 0,
        children: [],
      })
    }
  }

  return out
}

export interface DocumentTreeNode {
  id: string
  name: string
  path: string
  isDir: boolean
  document?: KnowledgeDocumentSummary
  children: DocumentTreeNode[]
}

/**
 * Rebuilds a nested folder tree from `sourcePath` / `sourceName` so linked folders
 * keep their exact directory hierarchy inside the Knowledge Tree Sidebar.
 */
export function buildDocumentFolderTree(docs: KnowledgeDocumentSummary[]): DocumentTreeNode[] {
  const root: DocumentTreeNode = { id: "__root__", name: "", path: "", isDir: true, children: [] }

  for (const doc of docs) {
    const rawPath = (doc.sourcePath || doc.sourceName || doc.title || doc.documentId)
      .replace(/\\/g, "/")
      .replace(/^\/+/, "")
    const parts = rawPath.split("/").filter(Boolean)
    if (parts.length === 0) parts.push(doc.documentId)

    let current = root
    for (let i = 0; i < parts.length; i++) {
      const part = parts[i]
      const isLast = i === parts.length - 1
      const currentPath = parts.slice(0, i + 1).join("/")
      if (isLast) {
        current.children.push({
          id: `doc:${doc.documentId}`,
          name: doc.title || part,
          path: currentPath,
          isDir: false,
          document: doc,
          children: [],
        })
      } else {
        let dir = current.children.find((c) => c.isDir && c.name === part)
        if (!dir) {
          dir = { id: `dir:${currentPath}`, name: part, path: currentPath, isDir: true, children: [] }
          current.children.push(dir)
        }
        current = dir
      }
    }
  }

  const sortNodes = (nodes: DocumentTreeNode[]) => {
    nodes.sort((a, b) => {
      if (a.isDir !== b.isDir) return a.isDir ? -1 : 1
      return a.name.localeCompare(b.name, undefined, { sensitivity: "base" })
    })
    for (const node of nodes) {
      if (node.isDir) sortNodes(node.children)
    }
  }
  sortNodes(root.children)
  return root.children
}

export function extractRagModelsSettings(
  settingsValues: Record<string, Record<string, unknown>> | undefined,
): RagModelsSettings {
  const raw = settingsValues?.ragModels as Record<string, unknown> | undefined
  const emb = (raw?.embedding as Record<string, unknown> | undefined) ?? {}
  const rr = (raw?.reranker as Record<string, unknown> | undefined) ?? {}
  const rawDim = emb.dimensions
  const dim =
    typeof rawDim === "number" && Number.isFinite(rawDim) && rawDim > 0
      ? Math.floor(rawDim)
      : typeof rawDim === "string" && /^\d+$/.test(rawDim.trim())
        ? Number(rawDim.trim())
        : null
  return {
    embedding: {
      provider: typeof emb.provider === "string" ? emb.provider : "",
      model: typeof emb.model === "string" ? emb.model : "",
      baseUrl: typeof emb.baseUrl === "string" ? emb.baseUrl : "",
      apiKeyRef: typeof emb.apiKeyRef === "string" ? emb.apiKeyRef : "",
      apiKey: typeof emb.apiKey === "string" ? emb.apiKey : "",
      dimensions: dim,
      reuseProviderProfile:
        typeof emb.reuseProviderProfile === "string" ? emb.reuseProviderProfile : "",
    },
    reranker: {
      enabled: Boolean(rr.enabled),
      provider: typeof rr.provider === "string" ? rr.provider : "",
      model: typeof rr.model === "string" ? rr.model : "",
      baseUrl: typeof rr.baseUrl === "string" ? rr.baseUrl : "",
      apiKeyRef: typeof rr.apiKeyRef === "string" ? rr.apiKeyRef : "",
      apiKey: typeof rr.apiKey === "string" ? rr.apiKey : "",
    },
    wikiCompilerModel: typeof raw?.wikiCompilerModel === "string" ? raw.wikiCompilerModel : "",
  }
}

export function getPresetDefaultProfile(preset: RagPresetId): RagPipelineProfile {
  switch (preset) {
    case "TECH_DOC":
      return {
        schemaVersion: 1,
        preset: "TECH_DOC",
        chunker: "PARENT_CHILD",
        chunkSize: 800,
        chunkOverlap: 120,
        enableVisionDescription: false,
        enableRedactor: false,
        retrievalMode: "HYBRID",
        topK: 6,
        searchTopK: 24,
        hybridVectorWeight: 0.55,
        enableQueryPlanner: true,
        enableReranker: true,
        confidenceThreshold: 0.3,
        autoAbstain: true,
      }
    case "TABULAR_DATA":
      return {
        schemaVersion: 1,
        preset: "TABULAR_DATA",
        chunker: "TABULAR_SCHEMA",
        chunkSize: 1200,
        chunkOverlap: 0,
        enableVisionDescription: false,
        enableRedactor: false,
        retrievalMode: "HYBRID",
        topK: 5,
        searchTopK: 20,
        hybridVectorWeight: 0.45,
        enableQueryPlanner: false,
        enableReranker: false,
        confidenceThreshold: 0.25,
        autoAbstain: false,
      }
    case "MULTIMODAL_DOC":
      return {
        schemaVersion: 1,
        preset: "MULTIMODAL_DOC",
        chunker: "MARKDOWN_STRUCTURE",
        chunkSize: 900,
        chunkOverlap: 150,
        enableVisionDescription: true,
        enableRedactor: false,
        retrievalMode: "HYBRID",
        topK: 6,
        searchTopK: 24,
        hybridVectorWeight: 0.65,
        enableQueryPlanner: true,
        enableReranker: true,
        confidenceThreshold: 0.3,
        autoAbstain: true,
      }
    case "AUTO_ROUTING":
    default:
      return {
        schemaVersion: 1,
        preset: "AUTO_ROUTING",
        chunker: "AUTO_ROUTING",
        chunkSize: 1000,
        chunkOverlap: 150,
        enableVisionDescription: false,
        enableRedactor: false,
        retrievalMode: "HYBRID",
        topK: 5,
        searchTopK: 20,
        hybridVectorWeight: 0.6,
        enableQueryPlanner: false,
        enableReranker: false,
        confidenceThreshold: 0.25,
        autoAbstain: false,
      }
  }
}

export function isInlineNoteDocument(doc: { metadata?: Record<string, unknown> } | null | undefined): boolean {
  return doc?.metadata?.sourceKind === "note"
}

export async function fileToBase64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      const res = typeof reader.result === "string" ? reader.result : ""
      const idx = res.indexOf("base64,")
      resolve(idx >= 0 ? res.slice(idx + 7) : res)
    }
    reader.onerror = () => reject(new Error("Failed to read file"))
    reader.readAsDataURL(file)
  })
}

export function resolveDrawerModeForDataset(
  current: "none" | "xray" | "pipeline" | "autotune",
  dataset: DatasetView | null | undefined,
): "none" | "xray" | "pipeline" | "autotune" {
  if (dataset?.scope === "REMOTE" && (current === "pipeline" || current === "autotune")) {
    return "xray"
  }
  return current
}

/**
 * Resolves the synchronous `activeDocumentId` when switching datasets so the previous
 * dataset's `documentId` is never carried over into a transient 404 detail request.
 */
export function resolveDocumentIdForDatasetSwitch(
  currentDatasetId: string | null,
  nextDatasetId: string,
  currentDocumentId: string | null,
  documentsByDataset: Record<string, KnowledgeDocumentSummary[]>,
): string | null {
  if (nextDatasetId === currentDatasetId) return currentDocumentId
  return documentsByDataset[nextDatasetId]?.[0]?.documentId ?? null
}

/**
 * Guards `getDocumentDetail(activeDatasetId, activeDocumentId)` so stale document IDs
 * that do not belong to `activeDatasetId` never trigger 404 fetches, while preserving
 * deep-link navigation (`initialDatasetId` + `initialDocumentId`) before list hydration.
 */
export function shouldFetchDocumentDetail(
  activeDatasetId: string | null,
  activeDocumentId: string | null,
  activeDatasetScope: string | undefined,
  documentsByDataset: Record<string, KnowledgeDocumentSummary[]>,
  initialDatasetId?: string | null,
  initialDocumentId?: string | null,
): boolean {
  if (!activeDatasetId || !activeDocumentId || activeDatasetScope === "REMOTE") {
    return false
  }
  const isInitialDeepLink =
    Boolean(initialDatasetId && initialDocumentId) &&
    initialDatasetId === activeDatasetId &&
    initialDocumentId === activeDocumentId
  const datasetDocs = documentsByDataset[activeDatasetId]
  if (datasetDocs !== undefined) {
    return isInitialDeepLink || datasetDocs.some((d) => d.documentId === activeDocumentId)
  }
  if (isInitialDeepLink) {
    return true
  }
  for (const [datasetId, docs] of Object.entries(documentsByDataset)) {
    if (datasetId !== activeDatasetId && docs.some((d) => d.documentId === activeDocumentId)) {
      return false
    }
  }
  return true
}

export interface ShadowReindexDeps {
  updateDataset: (
    datasetId: string,
    patch: { preset?: RagPresetId; profile: RagPipelineProfile },
  ) => Promise<unknown>
  reindexDatasetStream: (
    datasetId: string,
    onProgress: (ev: KnowledgeProgressEvent) => void,
    signal?: AbortSignal,
  ) => Promise<unknown>
  refreshDatasets: () => Promise<void>
  refreshDocuments: (datasetId: string) => Promise<void>
  refreshActiveDoc?: () => Promise<void>
}

export type ShadowReindexOutcome =
  | { status: "completed" }
  | { status: "cancelled" }
  | { status: "failed"; message: string }

/**
 * Executes a two-step shadow rebuild (`updateDataset` followed by `reindexDatasetStream`).
 * Guarantees `refreshDatasets()` ALWAYS runs whenever `updateDataset` succeeded even if
 * the stream is cancelled or fails, so `reindexRequired = true` stays synchronized in UI.
 */
export async function executeShadowReindex(
  deps: ShadowReindexDeps,
  datasetId: string,
  profile: RagPipelineProfile,
  onProgress: (ev: KnowledgeProgressEvent) => void,
  signal?: AbortSignal,
): Promise<ShadowReindexOutcome> {
  let profileUpdated = false
  try {
    await deps.updateDataset(datasetId, {
      preset: profile.preset ?? undefined,
      profile,
    })
    profileUpdated = true
    await deps.reindexDatasetStream(datasetId, onProgress, signal)
    await deps.refreshDatasets()
    await deps.refreshDocuments(datasetId)
    if (deps.refreshActiveDoc) {
      await deps.refreshActiveDoc()
    }
    return { status: "completed" }
  } catch (err) {
    if (profileUpdated) {
      await deps.refreshDatasets().catch(() => {})
    }
    const isAbort =
      Boolean(signal?.aborted) ||
      (typeof err === "object" && err !== null && (err as { name?: string }).name === "AbortError")
    if (isAbort) {
      return { status: "cancelled" }
    }
    return {
      status: "failed",
      message: err instanceof Error ? err.message : String(err),
    }
  }
}

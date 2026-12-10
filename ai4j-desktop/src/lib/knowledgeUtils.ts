import type {
  DatasetView, KnowledgeChunkItem, KnowledgeDocumentSummary, KnowledgeProgressEvent,
  RagModelsSettings, RagPipelineProfile, RagPresetId,
} from "../types/knowledge"

export const trimStr = (val: unknown): string => (typeof val === "string" ? val.trim() : "")
export const toErrorMessage = (err: unknown): string => (err instanceof Error ? err.message : String(err))

export const REINDEX_PROFILE_KEYS: readonly (keyof RagPipelineProfile)[] = [
  "preset", "chunker", "chunkSize", "chunkOverlap",
  "embeddingModel", "embeddingDimensions", "enableVisionDescription", "enableRedactor",
]

export type DatasetRequestToken = { readonly datasetId: string; readonly seq: number; isCurrent: () => boolean }

export function createDatasetChannelGuard<C extends string>(initialDatasetId: string, channels: readonly C[]) {
  let activeDatasetId = initialDatasetId
  let disposed = false
  const seqs = Object.fromEntries(channels.map((c) => [c, 0])) as Record<C, number>
  const invalidate = (channel?: C) => {
    if (channel) seqs[channel] += 1
    else for (const c of channels) seqs[c] += 1
  }
  return {
    getDatasetId: () => activeDatasetId,
    setDatasetId: (next: string, forceInvalidate = false) => {
      if (forceInvalidate || next !== activeDatasetId) {
        activeDatasetId = next
        invalidate()
      }
    },
    setDisposed: (flag: boolean) => {
      disposed = flag
      if (flag) invalidate()
    },
    invalidate,
    isDatasetCurrent: (datasetId: string) => !disposed && activeDatasetId === datasetId,
    begin: (channel: C, datasetId?: string): DatasetRequestToken => {
      const target = datasetId ?? activeDatasetId
      const seq = ++seqs[channel]
      return { datasetId: target, seq, isCurrent: () => !disposed && activeDatasetId === target && seqs[channel] === seq }
    },
  }
}

export type HashTriggerMatch = { query: string; start: number; end: number }

// Matches `#` dataset autocomplete before caret while ignoring Markdown headings (`# `, `##`).
export function matchHashKnowledgeTrigger(textBeforeCaret: string): HashTriggerMatch | null {
  if (!textBeforeCaret) return null
  const m = /(?:^|[\s\u00A0])(#[^\s\u00A0#]*)$/.exec(textBeforeCaret)
  if (!m) return null
  const start = m.index + m[0].length - m[1].length
  if (start > 0 && textBeforeCaret[start - 1] === "#") return null
  return { query: m[1].slice(1), start, end: textBeforeCaret.length }
}

export const shouldOpenHashKnowledgePopup = (
  textBeforeCaret: string, datasetCount: number, otherPopupActive = false,
): boolean => !otherPopupActive && datasetCount > 0 && matchHashKnowledgeTrigger(textBeforeCaret) !== null

export function filterDatasetsByHashQuery(datasets: DatasetView[], query: string): DatasetView[] {
  const q = query.trim().toLowerCase()
  return q
    ? datasets.filter((ds) => [ds.name, ds.id, ds.description || ""].some((s) => s.toLowerCase().includes(q)))
    : datasets
}

export const canMutateDataset = (dataset: DatasetView | null | undefined): boolean =>
  Boolean(dataset && !dataset.readOnly && !(dataset.scope === "REMOTE" && dataset.remote?.readOnly !== false))

const normProfileField = (k: keyof RagPipelineProfile, v: unknown) =>
  k === "embeddingModel"
    ? trimStr(v) || null
    : k === "enableVisionDescription" || k === "enableRedactor" ? v === true : (v ?? null)

// Mirrors Java `RagPipelineProfile.requiresReindex`: true only when ingestion/embedding fields differ.
export function profileRequiresReindex(
  baseline: RagPipelineProfile | null | undefined, next: RagPipelineProfile | null | undefined,
): boolean {
  if (!baseline || !next) return baseline !== next
  return REINDEX_PROFILE_KEYS.some((k) => normProfileField(k, baseline[k]) !== normProfileField(k, next[k]))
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

function resolveChunkBounds(chunk: KnowledgeChunkItem, len: number): { start: number; end: number } | null {
  const s = chunk.startOffset ?? chunk.charStart
  const e = chunk.endOffset ?? chunk.charEnd
  if (typeof s !== "number" || typeof e !== "number" || !Number.isFinite(s) || !Number.isFinite(e) || s < 0 || e <= s) {
    return null
  }
  const start = Math.max(0, Math.min(len, Math.floor(s)))
  const end = Math.max(start, Math.min(len, Math.floor(e)))
  return end > start ? { start, end } : null
}

const makeGapBlock = (id: string, startOffset: number, endOffset: number, text: string): SliceOverlayBlock => ({
  id, chunkRole: "GAP", indexLabel: "", startOffset, endOffset, text, colorSlot: 0, children: [],
})

const sortByOffset = (a: KnowledgeChunkItem, b: KnowledgeChunkItem) =>
  (a.startOffset ?? a.charStart ?? a.chunkIndex ?? 0) - (b.startOffset ?? b.charStart ?? b.chunkIndex ?? 0)

export function buildSliceOverlayBlocks(normalizedContent: string, chunks: KnowledgeChunkItem[]): SliceOverlayBlock[] {
  const source = normalizedContent || ""
  if (!chunks?.length) return source ? [makeGapBlock("gap-0", 0, source.length, source)] : []

  const parents: KnowledgeChunkItem[] = []
  const childrenByParent = new Map<string, KnowledgeChunkItem[]>()
  const standalones: KnowledgeChunkItem[] = []
  for (const chunk of chunks) {
    const role = (chunk.chunkRole || "STANDALONE").toUpperCase()
    if (role === "PARENT") parents.push(chunk)
    else if (role === "CHILD" && chunk.parentChunkId) {
      const list = childrenByParent.get(chunk.parentChunkId)
      if (list) list.push(chunk)
      else childrenByParent.set(chunk.parentChunkId, [chunk])
    } else standalones.push(chunk)
  }

  const toBlock = (
    chunk: KnowledgeChunkItem, chunkRole: "PARENT" | "CHILD" | "STANDALONE", indexLabel: string,
    colorSlot: number, bounds: { start: number; end: number } | null, fallbackStart: number, maxEnd: number,
    children: SliceOverlayBlock[] = [],
  ): SliceOverlayBlock => {
    const startOffset = bounds ? bounds.start : fallbackStart
    const endOffset = bounds ? bounds.end : Math.min(maxEnd, startOffset + (chunk.content?.length || 0))
    return {
      id: chunk.chunkId, chunkId: chunk.chunkId, parentChunkId: chunk.parentChunkId,
      chunkRole, indexLabel, sectionTitle: chunk.sectionTitle, strategy: chunk.chunkStrategy,
      startOffset, endOffset, colorSlot, children,
      text: bounds ? source.slice(bounds.start, bounds.end) : chunk.displayContent || chunk.content,
    }
  }

  const topLevel = (parents.length > 0 ? [...parents, ...standalones] : [...chunks]).sort(sortByOffset)
  const out: SliceOverlayBlock[] = []
  const pushGap = (from: number, to: number) => {
    const text = source.slice(from, to)
    if (text.trim().length > 0) out.push(makeGapBlock(`gap-${from}-${to}`, from, to, text))
  }

  let cursor = 0
  let visualIdx = 0
  for (const chunk of topLevel) {
    const rawRole = (chunk.chunkRole || "STANDALONE").toUpperCase()
    const role: "PARENT" | "CHILD" | "STANDALONE" =
      rawRole === "PARENT" || rawRole === "CHILD" ? rawRole : "STANDALONE"
    const bounds = resolveChunkBounds(chunk, source.length)
    if (bounds && bounds.start > cursor) pushGap(cursor, bounds.start)
    visualIdx += 1
    const start = bounds ? bounds.start : cursor
    const end = bounds ? bounds.end : Math.min(source.length, cursor + (chunk.content?.length || 0))
    const children = role === "PARENT"
      ? (childrenByParent.get(chunk.chunkId) || []).sort(sortByOffset).map((child, ci) =>
          toBlock(child, "CHILD", `P${visualIdx}.${ci + 1}`, (visualIdx + ci) % 5, resolveChunkBounds(child, source.length), start, end),
        )
      : []
    out.push(toBlock(chunk, role, role === "PARENT" ? `P${visualIdx}` : `#${visualIdx}`, (visualIdx - 1) % 5, bounds, cursor, source.length, children))
    if (bounds && bounds.end > cursor) cursor = bounds.end
  }
  if (source.length > 0 && cursor > 0 && cursor < source.length) pushGap(cursor, source.length)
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

export function buildDocumentFolderTree(docs: KnowledgeDocumentSummary[]): DocumentTreeNode[] {
  const root: DocumentTreeNode = { id: "__root__", name: "", path: "", isDir: true, children: [] }
  const dirMap = new Map<string, DocumentTreeNode>()
  for (const doc of docs) {
    const parts = (doc.sourcePath || doc.sourceName || doc.title || doc.documentId)
      .replace(/\\/g, "/").replace(/^\/+/, "").split("/").filter(Boolean)
    if (!parts.length) parts.push(doc.documentId)
    let parent = root
    for (let i = 0; i < parts.length - 1; i++) {
      const currentPath = parts.slice(0, i + 1).join("/")
      let dir = dirMap.get(currentPath)
      if (!dir) {
        dir = { id: `dir:${currentPath}`, name: parts[i], path: currentPath, isDir: true, children: [] }
        dirMap.set(currentPath, dir)
        parent.children.push(dir)
      }
      parent = dir
    }
    const leaf = parts[parts.length - 1]
    parent.children.push({
      id: `doc:${doc.documentId}`, name: doc.title || leaf, path: parts.join("/"),
      isDir: false, document: doc, children: [],
    })
  }
  const sortNodes = (nodes: DocumentTreeNode[]) => {
    nodes.sort((a, b) =>
      a.isDir !== b.isDir ? (a.isDir ? -1 : 1) : a.name.localeCompare(b.name, undefined, { sensitivity: "base" }),
    )
    for (const node of nodes) if (node.isDir) sortNodes(node.children)
  }
  sortNodes(root.children)
  return root.children
}

const strField = (obj: Record<string, unknown> | undefined, key: string): string =>
  typeof obj?.[key] === "string" ? (obj[key] as string) : ""

const readModelEndpoint = (obj: Record<string, unknown> | undefined) => ({
  provider: strField(obj, "provider"), model: strField(obj, "model"), baseUrl: strField(obj, "baseUrl"),
  apiKeyRef: strField(obj, "apiKeyRef"), apiKey: strField(obj, "apiKey"),
})

export function extractRagModelsSettings(
  settingsValues: Record<string, Record<string, unknown>> | undefined,
): RagModelsSettings {
  const raw = settingsValues?.ragModels as Record<string, unknown> | undefined
  const emb = raw?.embedding as Record<string, unknown> | undefined
  const rr = raw?.reranker as Record<string, unknown> | undefined
  const rawDim = emb?.dimensions
  const dimensions =
    typeof rawDim === "number" && Number.isFinite(rawDim) && rawDim > 0
      ? Math.floor(rawDim)
      : typeof rawDim === "string" && /^\d+$/.test(rawDim.trim()) ? Number(rawDim.trim()) : null
  return {
    embedding: { ...readModelEndpoint(emb), dimensions, reuseProviderProfile: strField(emb, "reuseProviderProfile") },
    reranker: { enabled: Boolean(rr?.enabled), ...readModelEndpoint(rr) },
    wikiCompilerModel: strField(raw, "wikiCompilerModel"),
  }
}

const BASE_PRESET_PROFILE: RagPipelineProfile = {
  schemaVersion: 1, preset: "AUTO_ROUTING", chunker: "AUTO_ROUTING", chunkSize: 1000, chunkOverlap: 150,
  enableVisionDescription: false, enableRedactor: false, retrievalMode: "HYBRID",
  topK: 5, searchTopK: 20, hybridVectorWeight: 0.6,
  enableQueryPlanner: false, enableReranker: false, confidenceThreshold: 0.25, autoAbstain: false,
}
const ENHANCED_RETRIEVAL: Partial<RagPipelineProfile> = {
  topK: 6, searchTopK: 24, enableQueryPlanner: true, enableReranker: true, confidenceThreshold: 0.3, autoAbstain: true,
}
const PRESET_OVERRIDES: Record<RagPresetId, Partial<RagPipelineProfile>> = {
  TECH_DOC: { ...ENHANCED_RETRIEVAL, preset: "TECH_DOC", chunker: "PARENT_CHILD", chunkSize: 800, chunkOverlap: 120, hybridVectorWeight: 0.55 },
  TABULAR_DATA: { preset: "TABULAR_DATA", chunker: "TABULAR_SCHEMA", chunkSize: 1200, chunkOverlap: 0, hybridVectorWeight: 0.45 },
  MULTIMODAL_DOC: { ...ENHANCED_RETRIEVAL, preset: "MULTIMODAL_DOC", chunker: "MARKDOWN_STRUCTURE", chunkSize: 900, chunkOverlap: 150, enableVisionDescription: true, hybridVectorWeight: 0.65 },
  AUTO_ROUTING: {},
}

export const getPresetDefaultProfile = (preset: RagPresetId): RagPipelineProfile => ({
  ...BASE_PRESET_PROFILE,
  ...(PRESET_OVERRIDES[preset] ?? PRESET_OVERRIDES.AUTO_ROUTING),
})

export const isInlineNoteDocument = (doc: { metadata?: Record<string, unknown> } | null | undefined): boolean =>
  doc?.metadata?.sourceKind === "note"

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

export const resolveDrawerModeForDataset = (
  current: "none" | "xray" | "pipeline" | "autotune", dataset: DatasetView | null | undefined,
): "none" | "xray" | "pipeline" | "autotune" =>
  dataset?.scope === "REMOTE" && (current === "pipeline" || current === "autotune") ? "xray" : current

export const resolveDocumentIdForDatasetSwitch = (
  currentDatasetId: string | null, nextDatasetId: string,
  currentDocumentId: string | null, documentsByDataset: Record<string, KnowledgeDocumentSummary[]>,
): string | null =>
  nextDatasetId === currentDatasetId ? currentDocumentId : (documentsByDataset[nextDatasetId]?.[0]?.documentId ?? null)

export function shouldFetchDocumentDetail(
  activeDatasetId: string | null, activeDocumentId: string | null, activeDatasetScope: string | undefined,
  documentsByDataset: Record<string, KnowledgeDocumentSummary[]>,
  initialDatasetId?: string | null, initialDocumentId?: string | null,
): boolean {
  if (!activeDatasetId || !activeDocumentId || activeDatasetScope === "REMOTE") return false
  const isInitialDeepLink = initialDatasetId === activeDatasetId && initialDocumentId === activeDocumentId
  const datasetDocs = documentsByDataset[activeDatasetId]
  if (datasetDocs !== undefined) return isInitialDeepLink || datasetDocs.some((d) => d.documentId === activeDocumentId)
  if (isInitialDeepLink) return true
  return !Object.entries(documentsByDataset).some(
    ([id, docs]) => id !== activeDatasetId && docs.some((d) => d.documentId === activeDocumentId),
  )
}

export interface ShadowReindexDeps {
  updateDataset: (datasetId: string, patch: { preset?: RagPresetId; profile: RagPipelineProfile }) => Promise<unknown>
  reindexDatasetStream: (datasetId: string, onProgress: (ev: KnowledgeProgressEvent) => void, signal?: AbortSignal) => Promise<unknown>
  refreshDatasets: () => Promise<void>
  refreshDocuments: (datasetId: string) => Promise<void>
  refreshActiveDoc?: () => Promise<void>
}

export type ShadowReindexOutcome = { status: "completed" } | { status: "cancelled" } | { status: "failed"; message: string }

export async function executeShadowReindex(
  deps: ShadowReindexDeps, datasetId: string, profile: RagPipelineProfile,
  onProgress: (ev: KnowledgeProgressEvent) => void, signal?: AbortSignal,
): Promise<ShadowReindexOutcome> {
  let profileUpdated = false
  try {
    await deps.updateDataset(datasetId, { preset: profile.preset ?? undefined, profile })
    profileUpdated = true
    await deps.reindexDatasetStream(datasetId, onProgress, signal)
    await deps.refreshDatasets()
    await deps.refreshDocuments(datasetId)
    await deps.refreshActiveDoc?.()
    return { status: "completed" }
  } catch (err) {
    if (profileUpdated) await deps.refreshDatasets().catch(() => {})
    const isAbort =
      Boolean(signal?.aborted) ||
      (typeof err === "object" && err !== null && (err as { name?: string }).name === "AbortError")
    return isAbort ? { status: "cancelled" } : { status: "failed", message: toErrorMessage(err) }
  }
}

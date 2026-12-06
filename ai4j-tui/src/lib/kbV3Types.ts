import type { KnowledgeDatasetView } from "../client/knowledgeClient.js"

export type WikiModalPhase = "loading" | "browse" | "confirm_compile" | "compiling" | "mirroring" | "error"

export interface WikiModalState {
  dataset: KnowledgeDatasetView
  phase: WikiModalPhase
  index: WikiIndexResponse | null
  selectedIdx: number // 0 = INDEX.md, 1..N = pages[selectedIdx - 1]
  selectedPage: WikiPageDetail | null
  pageLoading: boolean
  estimate: WikiCompileEstimate | null
  incremental: boolean
  progress: WikiCompileProgressEvent | null
  compileResult: WikiCompileResult | null
  mirrorResult: WikiMirrorSyncResult | null
  statusMsg: string | null
  statusError: boolean
}

export interface ModelsModalOption {
  id: string
  kind: "provider" | "ollama" | "clear"
  label: string
  detail: string
  badge: string
  active: boolean
  request: KnowledgeModelsApplyRequest
}

export interface ModelsModalState {
  loading: boolean
  applying: boolean
  reindexing?: boolean
  pendingReindexDatasetIds?: string[]
  discovered: KnowledgeModelsDiscoverResponse | null
  options: ModelsModalOption[]
  selectedIdx: number
  statusMsg: string | null
  statusError: boolean
}

export type WikiStrategy = "DIRECT_CONTEXT" | "WIKI_INDEX" | "HYBRID_OR_BM25"
export type WikiCompilePhase = "PLANNING" | "SYNTHESIZING" | "WRITING" | "DONE" | "CANCELLED" | "FAILED"

export interface WikiPageSummaryRow {
  slug: string
  title: string
  aliases: string[]
  tags: string[]
  summary?: string | null
  humanEdited: boolean
  conflictCount: number
  outboundLinks: string[]
  backlinks: string[]
  sourceDocIds: string[]
  updatedAt?: number | null
}

export interface WikiIndexResponse {
  datasetId: string
  datasetName: string
  hasWiki: boolean
  wikiRevision: number
  pageCount: number
  totalChars: number
  recommendedStrategy: WikiStrategy | string
  obsidianVault: boolean
  wikiMirrorDir?: string | null
  starterQuestions: string[]
  pages: WikiPageSummaryRow[]
  indexMarkdown: string
  directContextDigest?: string | null
}

export interface WikiPagesListResponse {
  datasetId: string
  datasetName: string
  hasWiki: boolean
  wikiRevision: number
  pageCount: number
  pages: WikiPageSummaryRow[]
}

export interface WikiSourceCitation {
  citationId: string
  documentId?: string | null
  sourceName?: string | null
  startOffset?: number | null
  endOffset?: number | null
  excerpt?: string | null
}

export interface WikiPageNeighbor {
  slug: string
  title: string
  summary?: string | null
  relation: "bidirectional" | "outbound" | "backlink" | string
}

export interface WikiPageDetail {
  datasetId: string
  wikiRevision: number
  slug: string
  title: string
  aliases: string[]
  tags: string[]
  summary?: string | null
  markdownBody: string
  renderedMarkdown: string
  humanEdited: boolean
  conflicts: string[]
  citations: WikiSourceCitation[]
  sourceDocIds: string[]
  outboundLinks: string[]
  backlinks: string[]
  contentSha256?: string | null
  updatedAt?: number | null
  neighbors?: WikiPageNeighbor[]
}

export interface WikiCompileEstimate {
  datasetId: string
  totalDocs: number
  docsToProcess: number
  docsSkipped: number
  estimatedLlmCalls: number
  estimatedInputTokens: number
  estimatedOutputTokens: number
  incremental: boolean
  totalSourceChars: number
  recommendedStrategy: WikiStrategy | string
  compilerModel?: string | null
  llmAvailable: boolean
}

export interface WikiCompileRequest {
  incremental?: boolean
  language?: string
}

export interface WikiCompileProgressEvent {
  runId: string
  datasetId: string
  phase: WikiCompilePhase | string
  processedDocs: number
  totalDocs: number
  skippedDocs: number
  compiledPages: number
  preservedHumanPages: number
  currentDocName?: string | null
  message?: string | null
  progressPercent: number
}

export interface WikiCompileResult {
  runId: string
  datasetId: string
  compilerModel?: string | null
  wikiRevision: number
  pageCount: number
  processedDocCount: number
  skippedDocCount: number
  createdPageCount: number
  updatedPageCount: number
  preservedHumanPageCount: number
  cancelled: boolean
  warnings: string[]
  mirrorSynced: boolean
  indexMarkdown?: string | null
}

export interface WikiCompileOptions {
  onProgress?: (event: WikiCompileProgressEvent) => void
  signal?: AbortSignal
}

export interface WikiMirrorSyncResult {
  datasetId: string
  mirrorDir: string
  sentinelPath: string
  pulledHumanEdits: string[]
  pushedPages: string[]
  wikiRevision: number
  managedStoreUpdated: boolean
}

export interface DiscoveredReusableProvider {
  id: string
  source: "provider_profile" | "env" | string
  profileName?: string
  reuseProviderProfile?: string
  provider: string
  recommendedModel: string
  dimensions?: number | null
  baseUrl?: string | null
  apiKeyRef?: string
  apiKeyConfigured: boolean
  secretMasked: string
  active: boolean
  label: string
}

export interface DiscoveredOllamaInfo {
  reachable: boolean
  baseUrl: string
  probeMs: number
  installedModels: string[]
  allModelCount: number
  suggestedPullModels: string[]
  recommendedModel: string
}

export interface SanitizedRagEmbeddingConfig {
  provider: string
  model: string
  baseUrl: string
  apiKeyRef: string
  reuseProviderProfile: string
  dimensions?: number | null
  apiKeyConfigured: boolean
  secretMasked: string
}

export interface SanitizedRagRerankerConfig {
  enabled: boolean
  provider: string
  model: string
  baseUrl: string
  apiKeyRef: string
  apiKeyConfigured: boolean
  secretMasked: string
}

export interface SanitizedRagModelsConfig {
  embedding: SanitizedRagEmbeddingConfig
  reranker: SanitizedRagRerankerConfig
  wikiCompilerModel?: string | null
}

export interface KnowledgeModelsDiscoverResponse {
  workspacePath?: string | null
  reusableProviders: DiscoveredReusableProvider[]
  ollama: DiscoveredOllamaInfo
  hasReusableOption: boolean
  current: SanitizedRagModelsConfig
}

/**
 * Intentionally omits plaintext `apiKey`: TUI only reuses configured provider profiles
 * (`reuseProviderProfile`), environment variable references (`apiKeyRef`), or local Ollama.
 */
export interface KnowledgeModelsApplyRequest {
  clearEmbedding?: boolean
  reuseProviderProfile?: string
  provider?: string
  model?: string
  baseUrl?: string
  apiKeyRef?: string
  dimensions?: number
  wikiCompilerModel?: string
}

export interface KnowledgeModelsApplyResponse {
  applied: boolean
  embeddingConfigured: boolean
  wikiCompilerModel?: string | null
  ragModels: SanitizedRagModelsConfig
  reindexRequired: boolean
  datasetsRequiringReindex: string[]
}

export interface UpdateKnowledgeDatasetV3Request {
  name?: string
  description?: string
  autoMountWorkspace?: boolean
  wikiMirrorDir?: string
  autoCompileWikiOnSync?: boolean
  autoSync?: boolean
  readOnly?: boolean
}

export interface KnowledgeV3ApiClient {
  getWikiIndex(datasetId: string): Promise<WikiIndexResponse>
  listWikiPages(datasetId: string): Promise<WikiPagesListResponse>
  getWikiPage(datasetId: string, slug: string, includeNeighbors?: boolean): Promise<WikiPageDetail>
  estimateWikiCompile(datasetId: string, incremental?: boolean): Promise<WikiCompileEstimate>
  compileWiki(
    datasetId: string,
    req?: WikiCompileRequest,
    opts?: WikiCompileOptions,
  ): Promise<WikiCompileResult>
  cancelWikiCompile(
    datasetId: string,
    runId: string,
  ): Promise<{ datasetId: string; runId: string; cancelled: boolean }>
  syncWikiMirror(datasetId: string, wikiMirrorDir?: string): Promise<WikiMirrorSyncResult>
  discoverModels(): Promise<KnowledgeModelsDiscoverResponse>
  applyModels(req: KnowledgeModelsApplyRequest): Promise<KnowledgeModelsApplyResponse>
  updateDataset(datasetId: string, req: UpdateKnowledgeDatasetV3Request): Promise<KnowledgeDatasetView>
}

export class WikiCompileCancelledError extends Error {
  readonly result?: WikiCompileResult
  constructor(message = "Wiki compile cancelled by user", result?: WikiCompileResult) {
    super(message)
    this.name = "WikiCompileCancelledError"
    this.result = result
  }
}

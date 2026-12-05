export type WikiStrategy = "DIRECT_CONTEXT" | "WIKI_INDEX" | "HYBRID_OR_BM25"

export type WikiCompilePhase =
  | "PLANNING"
  | "SYNTHESIZING"
  | "WRITING"
  | "DONE"
  | "CANCELLED"
  | "FAILED"

export type PlainRetrievalMode = "LOCAL_FAST" | "WIKI_INDEX" | "SEMANTIC_ENHANCED"

// ---------------------------------------------------------------------------
// Knowledge Wiki DTOs (KnowledgeWikiService.java + KnowledgeWikiViewSupport.java)
// ---------------------------------------------------------------------------

export interface WikiSourceCitation {
  citationId: string
  documentId: string
  sourceName?: string | null
  startOffset?: number | null
  endOffset?: number | null
  excerpt?: string | null
}

export interface WikiPageSummary {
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

export interface WikiPageNeighbor {
  slug: string
  title: string
  summary?: string | null
  relation: "outbound" | "backlink" | "bidirectional"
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
  pages: WikiPageSummary[]
  indexMarkdown: string
  directContextDigest?: string | null
}

export interface WikiPagesListResponse {
  datasetId: string
  datasetName: string
  hasWiki: boolean
  wikiRevision: number
  pageCount: number
  pages: WikiPageSummary[]
}

export interface UpdateWikiPageRequest {
  title?: string
  summary?: string | null
  aliases?: string[]
  tags?: string[]
  markdownBody?: string
  markdown?: string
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
  runId?: string
  datasetId?: string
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

export type WikiCompileStreamResult =
  | { status: "completed"; result: WikiCompileResult }
  | { status: "cancelled"; result?: WikiCompileResult; message?: string }

export interface WikiCancelResponse {
  datasetId: string
  runId: string
  cancelled: boolean
}

export interface WikiMirrorSyncRequest {
  wikiMirrorDir?: string
}

export interface WikiMirrorSyncResponse {
  datasetId: string
  mirrorDir: string
  sentinelPath: string
  pulledHumanEdits: string[]
  pushedPages: string[]
  wikiRevision: number
  managedStoreUpdated: boolean
}

// ---------------------------------------------------------------------------
// Embedding Discovery & 1-Click Apply (KnowledgeModelDiscoveryService.java)
// Note: Plaintext API keys are strictly excluded from UI discovery/apply DTOs.
// ---------------------------------------------------------------------------

export interface DiscoveredProviderOption {
  id: string
  source: "provider_profile" | "env" | string
  profileName?: string
  reuseProviderProfile?: string
  provider: string
  recommendedModel: string
  dimensions: number
  baseUrl?: string | null
  apiKeyRef?: string
  apiKeyConfigured: boolean
  secretMasked: string
  active: boolean
  label: string
}

export interface OllamaDiscoveryInfo {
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
  dimensions: number | null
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
  wikiCompilerModel: string
}

export interface ModelDiscoveryResponse {
  workspacePath?: string | null
  reusableProviders: DiscoveredProviderOption[]
  ollama: OllamaDiscoveryInfo
  hasReusableOption: boolean
  current: SanitizedRagModelsConfig
}

export interface ApplyDiscoveredModelRequest {
  clearEmbedding?: boolean
  reuseProviderProfile?: string
  provider?: string
  model?: string
  baseUrl?: string
  apiKeyRef?: string
  dimensions?: number | null
  wikiCompilerModel?: string
}

export interface ApplyDiscoveredModelResponse {
  applied: boolean
  embeddingConfigured: boolean
  wikiCompilerModel: string
  ragModels: SanitizedRagModelsConfig
  reindexRequired: boolean
  datasetsRequiringReindex: string[]
}

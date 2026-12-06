export type DatasetScope = "PERSONAL" | "WORKSPACE" | "REMOTE"

export type DatasetSourceType = "UPLOAD" | "LINKED_FOLDER" | "INLINE_NOTE" | "REMOTE"

export type SessionRetrievalMode = "TOOL_AUTO" | "PRE_RETRIEVE"

export type RagPresetId = "AUTO_ROUTING" | "TECH_DOC" | "TABULAR_DATA" | "MULTIMODAL_DOC"

export type ChunkerStrategy =
  | "AUTO_ROUTING"
  | "RECURSIVE"
  | "SENTENCE"
  | "MARKDOWN_STRUCTURE"
  | "PARENT_CHILD"
  | "TABLE_AWARE"
  | "TABULAR_SCHEMA"
  | "DELIMITER_QA"

export type RetrievalMode = "LEXICAL_ONLY" | "DENSE_ONLY" | "HYBRID"

export type RagConfidenceStatus = "SUFFICIENT" | "LOW_CONFIDENCE" | "AMBIGUOUS_ENTITIES" | string

export interface RagPipelineProfile {
  schemaVersion?: number
  // Ingestion-side (changes require shadow reindex)
  preset?: RagPresetId | null
  chunker?: ChunkerStrategy | null
  chunkSize?: number | null
  chunkOverlap?: number | null
  embeddingModel?: string | null
  embeddingDimensions?: number | null
  enableVisionDescription?: boolean | null
  enableRedactor?: boolean | null
  // Retrieval-side (hot-reloadable, instant apply)
  retrievalMode?: RetrievalMode | null
  topK?: number | null
  searchTopK?: number | null
  hybridVectorWeight?: number | null
  enableQueryPlanner?: boolean | null
  enableReranker?: boolean | null
  rerankerModel?: string | null
  confidenceThreshold?: number | null
  autoAbstain?: boolean | null
}

export interface RagPresetDescriptor {
  id: RagPresetId
  displayName: string
  description: string
  profile: RagPipelineProfile
}

export interface RagEmbeddingModelConfig {
  provider: string
  model: string
  baseUrl: string
  apiKeyRef: string
  apiKey: string
  dimensions: number | null
  reuseProviderProfile?: string
}

export interface RagRerankerModelConfig {
  enabled: boolean
  provider: string
  model: string
  baseUrl: string
  apiKeyRef: string
  apiKey: string
}

export interface RagModelsSettings {
  embedding: RagEmbeddingModelConfig
  reranker: RagRerankerModelConfig
  wikiCompilerModel?: string
}

export interface RemoteDatasetConfig {
  endpointUrl: string
  remoteDataset?: string
  authEnvVar?: string
  readOnly?: boolean
  timeoutMs?: number
}

export interface DatasetView {
  id: string
  name: string
  description?: string | null
  scope: DatasetScope
  sourceType: DatasetSourceType
  profile: RagPipelineProfile
  indexedProfile?: RagPipelineProfile | null
  linkedFolderPath?: string | null
  manifestRelativePath?: string | null
  persistToManifest: boolean
  autoSync: boolean
  readOnly: boolean
  reindexRequired: boolean
  obsidianVault?: boolean
  wikiMirrorDir?: string | null
  autoCompileWikiOnSync?: boolean
  autoMountWorkspace?: boolean
  totalChars?: number
  hasWiki?: boolean
  wikiRevision?: number
  wikiPageCount?: number
  recommendedStrategy?: string | null
  starterQuestions?: string[]
  dirtyCount: number
  documentCount: number
  chunkCount: number
  vectorCount: number
  vectorDimension?: number | null
  effectiveRetrievalMode?: RetrievalMode | string | null
  hasLocalCredential?: boolean
  remote?: RemoteDatasetConfig | null
  createdAt: number
  updatedAt: number
  lastSyncedAt?: number
}

export interface CreateDatasetInput {
  id?: string
  name: string
  description?: string
  scope?: DatasetScope
  sourceType?: DatasetSourceType
  preset?: RagPresetId
  profile?: RagPipelineProfile
  linkedFolderPath?: string
  manifestRelativePath?: string
  persistToManifest?: boolean
  autoSync?: boolean
  wikiMirrorDir?: string
  autoCompileWikiOnSync?: boolean
  autoMountWorkspace?: boolean
  readOnly?: boolean
  remote?: RemoteDatasetConfig
  remoteBearerToken?: string
}

export interface UpdateDatasetInput {
  name?: string
  description?: string
  preset?: RagPresetId
  profile?: RagPipelineProfile
  linkedFolderPath?: string
  manifestRelativePath?: string
  persistToManifest?: boolean
  autoSync?: boolean
  wikiMirrorDir?: string | null
  autoCompileWikiOnSync?: boolean
  autoMountWorkspace?: boolean
  readOnly?: boolean
  remote?: RemoteDatasetConfig
  remoteBearerToken?: string
}

export interface KnowledgeSyncStatus {
  datasetId: string
  linkedFolderPath?: string | null
  autoSync: boolean
  dirtyCount: number
  addedCount: number
  modifiedCount: number
  deletedCount: number
  unchangedCount: number
  skippedCount: number
  added: string[]
  modified: string[]
  deleted: string[]
  checkedAt: number
}

export interface KnowledgeProgressEvent {
  datasetId: string
  operation: "sync" | "reindex" | string
  stage: string
  current: number
  total: number
  currentItem?: string | null
  message?: string | null
  timestamp: number
}

export interface RagMediaRef {
  assetId: string
  kind?: string
  url?: string
  thumbnailUrl?: string
  mimeType?: string
  caption?: string
  visualDescription?: string
  pageNumber?: number
}

export interface RagScoreDetail {
  source?: string
  rank?: number
  retrievalScore?: number
  fusionContribution?: number
}

export interface KnowledgeDocumentSummary {
  dataset?: string
  documentId: string
  title?: string
  sourceName?: string
  sourcePath?: string
  sourceUri?: string
  chunkCount: number
  parentChunkCount?: number
  contentLength?: number
  updatedAt: number
  metadata?: Record<string, unknown>
}

export interface KnowledgeChunkItem {
  chunkId: string
  documentId: string
  parentChunkId?: string | null
  chunkRole?: "PARENT" | "CHILD" | "STANDALONE" | string
  chunkStrategy?: string | null
  chunkIndex?: number | null
  pageNumber?: number | null
  pageEnd?: number | null
  sectionTitle?: string | null
  startOffset?: number | null
  endOffset?: number | null
  charStart?: number | null
  charEnd?: number | null
  content: string
  displayContent?: string
  mediaRefs?: RagMediaRef[]
  metadata?: Record<string, unknown>
}

export interface KnowledgeTableItem {
  chunkId: string
  sectionTitle?: string | null
  startOffset?: number | null
  endOffset?: number | null
  content: string
}

export interface KnowledgeDocumentDetail {
  datasetId: string
  documentId: string
  title?: string
  sourceName?: string
  sourcePath?: string
  normalizedContent: string
  metadata?: Record<string, unknown>
  updatedAt: number
  chunks: KnowledgeChunkItem[]
  mediaAssets: RagMediaRef[]
  tables: KnowledgeTableItem[]
}

export interface ChunkPreviewResponse {
  datasetId: string
  documentId: string
  profile: RagPipelineProfile
  normalizedContent: string
  chunkCount: number
  parentChunkCount: number
  chunks: KnowledgeChunkItem[]
}

export interface KnowledgeSearchRequest {
  query: string
  datasetIds?: string[]
  datasetId?: string
  topK?: number
  minScore?: number
  confidenceThreshold?: number
  includeTrace?: boolean
  overrideProfile?: RagPipelineProfile
}

export interface KnowledgeSearchHit {
  citationId: string
  datasetId: string
  datasetName?: string
  scope?: DatasetScope
  chunkId: string
  documentId: string
  parentChunkId?: string | null
  sourceName?: string
  sourcePath?: string
  sectionTitle?: string | null
  pageNumber?: number | null
  pageEnd?: number | null
  chunkIndex?: number | null
  startOffset?: number | null
  endOffset?: number | null
  charStart?: number | null
  charEnd?: number | null
  score?: number | null
  retrievalScore?: number | null
  fusionScore?: number | null
  rerankScore?: number | null
  retrieverSource?: string | null
  content: string
  displayContent?: string
  mediaRefs?: RagMediaRef[]
  scoreDetails?: RagScoreDetail[]
  metadata?: Record<string, unknown>
}

export interface RagQueryPlanView {
  originalQuery?: string
  rewrittenQuery?: string
  expandedQueries?: string[]
  intent?: string
}

export interface RagTraceView {
  queryPlan?: RagQueryPlanView | null
  retrievedHits?: Array<Record<string, unknown>>
  rerankedHits?: Array<Record<string, unknown>>
  planningDurationMs?: number
  retrieveDurationMs?: number
  rerankDurationMs?: number
  assembleDurationMs?: number
  expandDurationMs?: number
  totalDurationMs?: number
  degradedSources?: string[]
  warnings?: string[]
  detectedEntities?: string[]
}

export interface KnowledgeSearchResponse {
  query: string
  searchedDatasetIds: string[]
  hits: KnowledgeSearchHit[]
  citations?: Array<Record<string, unknown>>
  mediaRefs?: RagMediaRef[]
  context?: string
  confidenceStatus?: RagConfidenceStatus
  candidateEntities?: string[]
  degradedToLexical?: boolean
  trace?: RagTraceView | null
  perDatasetTraces?: Record<string, RagTraceView>
  datasetErrors?: Record<string, string>
  elapsedMs: number
}

export interface SessionMountConfig {
  sessionId: string
  mountedDatasetIds: string[]
  retrievalMode: SessionRetrievalMode
  updatedAt?: number
}

export interface KnowledgeCitationItem {
  citationId: string
  datasetId: string
  datasetName?: string
  scope?: DatasetScope | string
  documentId: string
  chunkId?: string
  sourceName?: string
  sourcePath?: string
  sectionTitle?: string | null
  pageNumber?: number | null
  startOffset?: number | null
  endOffset?: number | null
  score?: number | null
  snippet?: string
  mediaRefs?: RagMediaRef[]
}

export interface KnowledgeCitationsEventPayload {
  sessionId?: string
  query?: string
  externalAcp?: boolean
  mode?: string
  confidenceStatus?: RagConfidenceStatus
  degradedToLexical?: boolean
  citations: KnowledgeCitationItem[]
  trace?: RagTraceView | null
  timestamp?: number
}

export interface KnowledgeCitationFocusTarget {
  citation: KnowledgeCitationItem
  allCitations?: KnowledgeCitationItem[]
}

export interface KnowledgeFocusTarget {
  datasetId: string
  documentId: string
  chunkId?: string | null
  startOffset?: number | null
  endOffset?: number | null
}

export interface InspectedLocalPathItem {
  path: string
  name: string
  exists: boolean
  isDir: boolean
  isObsidianVault: boolean
  sizeBytes: number
  supported: boolean
  reason?: string
}

export interface InspectLocalPathsResponse {
  items: InspectedLocalPathItem[]
}

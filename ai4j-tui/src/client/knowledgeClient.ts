import {
  buildWorkspaceHeaders,
  extractHttpError,
  loopbackFetch,
  parseJsonResponse,
} from "./httpClientUtils.js"

export type DatasetScope = "PERSONAL" | "WORKSPACE" | "REMOTE"
export type DatasetSourceType = "UPLOAD" | "LINKED_FOLDER" | "INLINE_NOTE" | "REMOTE"
export type SessionRetrievalMode = "TOOL_AUTO" | "PRE_RETRIEVE"

export interface RagPipelineProfile {
  schemaVersion?: number
  preset?: string
  chunker?: string
  chunkSize?: number
  chunkOverlap?: number
  embeddingModel?: string | null
  embeddingDimensions?: number | null
  enableVisionDescription?: boolean
  enableRedactor?: boolean
  retrievalMode?: string
  topK?: number
  searchTopK?: number
  hybridVectorWeight?: number
  enableQueryPlanner?: boolean
  enableReranker?: boolean
  rerankerModel?: string | null
  confidenceThreshold?: number
  autoAbstain?: boolean
}

export interface RemoteDatasetConfig {
  endpointUrl: string
  remoteDataset?: string
  authEnvVar?: string
  readOnly?: boolean
  timeoutMs?: number
}

export interface KnowledgeDatasetView {
  id: string
  name: string
  description?: string | null
  scope: DatasetScope
  sourceType: DatasetSourceType
  profile?: RagPipelineProfile | null
  indexedProfile?: RagPipelineProfile | null
  linkedFolderPath?: string | null
  manifestRelativePath?: string | null
  persistToManifest?: boolean
  autoSync?: boolean
  readOnly?: boolean
  reindexRequired?: boolean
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
  effectiveRetrievalMode?: string | null
  hasLocalCredential?: boolean
  remote?: RemoteDatasetConfig | null
  createdAt?: number
  updatedAt?: number
  lastSyncedAt?: number
}

export interface KnowledgeDocumentSummary {
  dataset?: string
  documentId: string
  title?: string | null
  sourceName?: string | null
  sourcePath?: string | null
  sourceUri?: string | null
  chunkCount: number
  parentChunkCount?: number
  contentLength?: number
  updatedAt?: number
  metadata?: Record<string, unknown>
}

export interface KnowledgePresetItem {
  id: string
  displayName: string
  description?: string
  profile: RagPipelineProfile
}

export interface KnowledgeSyncStatus {
  datasetId: string
  linkedFolderPath?: string | null
  autoSync?: boolean
  dirtyCount: number
  addedCount: number
  modifiedCount: number
  deletedCount: number
  unchangedCount: number
  skippedCount: number
  added: string[]
  modified: string[]
  deleted: string[]
  checkedAt?: number
}

export interface KnowledgeProgressEvent {
  datasetId: string
  operation: "sync" | "reindex" | "upload" | string
  stage: string
  current: number
  total: number
  currentItem?: string | null
  message?: string | null
  timestamp?: number
}

export interface KnowledgeSearchHitView {
  citationId: string
  datasetId: string
  datasetName?: string | null
  scope?: DatasetScope | string | null
  chunkId?: string | null
  documentId?: string | null
  parentChunkId?: string | null
  sourceName?: string | null
  sourcePath?: string | null
  sectionTitle?: string | null
  pageNumber?: number | null
  pageEnd?: number | null
  chunkIndex?: number | null
  startOffset?: number | null
  endOffset?: number | null
  score?: number | null
  retrievalScore?: number | null
  fusionScore?: number | null
  rerankScore?: number | null
  retrieverSource?: string | null
  content?: string | null
  displayContent?: string | null
  metadata?: Record<string, unknown>
}

export interface KnowledgeSearchResponse {
  query: string
  searchedDatasetIds: string[]
  hits: KnowledgeSearchHitView[]
  context?: string | null
  confidenceStatus?: string | null
  degradedToLexical?: boolean
  trace?: Record<string, unknown> | null
  datasetErrors?: Record<string, string>
  elapsedMs?: number
}

export interface KnowledgeSearchRequest {
  query: string
  datasetIds?: string[]
  topK?: number
  minScore?: number
  confidenceThreshold?: number
  includeTrace?: boolean
  overrideProfile?: RagPipelineProfile
}

export interface KnowledgeSessionMount {
  sessionId: string
  mountedDatasetIds: string[]
  retrievalMode: SessionRetrievalMode
  updatedAt?: number
}

export interface KnowledgeCitationItem {
  citationId: string
  datasetId?: string
  datasetName?: string
  scope?: string
  documentId?: string
  chunkId?: string
  sourceName?: string
  sourcePath?: string
  sectionTitle?: string
  pageNumber?: number
  score?: number
  snippet?: string
}

export interface CreateKnowledgeDatasetRequest {
  id?: string
  name: string
  description?: string
  scope?: DatasetScope
  sourceType?: DatasetSourceType
  preset?: string
  profile?: RagPipelineProfile
  linkedFolderPath?: string
  manifestRelativePath?: string
  persistToManifest?: boolean
  autoSync?: boolean
  readOnly?: boolean
  remote?: RemoteDatasetConfig
  remoteBearerToken?: string
}

export interface UploadKnowledgeDocumentRequest {
  fileName: string
  title?: string
  documentId?: string
  content?: string
  contentBase64?: string
  mimeType?: string
}

export interface SyncKnowledgeResult {
  datasetId: string
  indexedCount: number
  deletedCount: number
  unchangedCount: number
  skippedCount: number
  errors?: string[]
  syncedAt?: number
}

export interface ReindexKnowledgeResult {
  datasetId: string
  documentCount: number
  chunkCount: number
  hasVectors?: boolean
  reindexRequired?: boolean
}

export interface KnowledgeApiClient {
  listPresets(): Promise<KnowledgePresetItem[]>
  listDatasets(scope?: DatasetScope): Promise<KnowledgeDatasetView[]>
  getDataset(datasetId: string): Promise<KnowledgeDatasetView>
  createDataset(req: CreateKnowledgeDatasetRequest): Promise<KnowledgeDatasetView>
  deleteDataset?(datasetId: string): Promise<{ datasetId: string; deleted: boolean }>
  listDocuments(datasetId: string): Promise<KnowledgeDocumentSummary[]>
  uploadDocument(datasetId: string, req: UploadKnowledgeDocumentRequest): Promise<Record<string, unknown>>
  getSyncStatus(datasetId: string): Promise<KnowledgeSyncStatus>
  syncDataset(
    datasetId: string,
    onProgress?: (ev: KnowledgeProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<SyncKnowledgeResult>
  reindexDataset(
    datasetId: string,
    onProgress?: (ev: KnowledgeProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<ReindexKnowledgeResult>
  search(req: KnowledgeSearchRequest): Promise<KnowledgeSearchResponse>
  getSessionMount(sessionId?: string | null): Promise<KnowledgeSessionMount>
  setSessionMount(
    sessionId: string | null | undefined,
    mountedDatasetIds: string[],
    retrievalMode?: SessionRetrievalMode,
  ): Promise<KnowledgeSessionMount>
  getHttpConnection?(): KnowledgeHttpConnection | null
  getFetchImpl?(): typeof fetch
}

export interface KnowledgeHttpConnection {
  baseUrl: string
  workspace: string
  token?: string
}

export interface HttpKnowledgeClientOptions {
  getConnection: () => KnowledgeHttpConnection | null
  fetchImpl?: typeof fetch
}

export async function consumeKnowledgeSseStream<T>(
  res: Response,
  onProgress?: (ev: KnowledgeProgressEvent) => void,
  signal?: AbortSignal,
): Promise<T> {
  const ct = (res.headers.get("content-type") ?? "").toLowerCase()
  if (!ct.includes("text/event-stream") || !res.body) {
    return parseJsonResponse<T>(res)
  }

  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buf = ""
  let eventName = "message"
  let dataLines: string[] = []
  let receivedDone = false
  let finalResult: T | undefined

  const makeAbortError = () => {
    const err = new Error("Knowledge operation aborted")
    err.name = "AbortError"
    return err
  }

  const onAbort = () => {
    void reader.cancel().catch(() => {})
  }
  signal?.addEventListener("abort", onAbort, { once: true })

  const flushFrame = () => {
    if (dataLines.length === 0) return
    const raw = dataLines.join("\n")
    dataLines = []
    const currentEvent = eventName
    eventName = "message"
    let parsed: Record<string, unknown>
    try {
      parsed = JSON.parse(raw) as Record<string, unknown>
    } catch {
      return
    }
    if (currentEvent === "progress") {
      onProgress?.(parsed as unknown as KnowledgeProgressEvent)
    } else if (currentEvent === "done") {
      receivedDone = true
      finalResult = parsed as unknown as T
    } else if (currentEvent === "error") {
      const msg = typeof parsed.error === "string" ? parsed.error : "Knowledge operation failed"
      throw new Error(msg)
    }
  }

  try {
    while (true) {
      if (signal?.aborted) throw makeAbortError()
      const { done, value } = await reader.read()
      if (done) break
      buf += decoder.decode(value, { stream: true })
      const lines = buf.split(/\r?\n/)
      buf = lines.pop() ?? ""
      for (const line of lines) {
        if (line.startsWith(":")) continue
        if (line.startsWith("event:")) {
          eventName = line.slice(6).trim()
        } else if (line.startsWith("data:")) {
          dataLines.push(line.slice(5).trim())
        } else if (line === "") {
          flushFrame()
        }
      }
    }
    if (dataLines.length > 0) flushFrame()
    if (signal?.aborted) throw makeAbortError()
  } catch (err) {
    if (signal?.aborted || (err instanceof Error && err.name === "AbortError")) {
      throw makeAbortError()
    }
    throw err
  } finally {
    signal?.removeEventListener("abort", onAbort)
    try {
      reader.releaseLock()
    } catch {
      // ignore if already released
    }
  }

  if (!receivedDone) {
    throw new Error("Knowledge stream closed unexpectedly before completion (missing done event)")
  }
  return finalResult as T
}

export class HttpKnowledgeClient implements KnowledgeApiClient {
  private readonly getConnection: () => KnowledgeHttpConnection | null
  private readonly fetchImpl: typeof fetch

  constructor(options: HttpKnowledgeClientOptions) {
    this.getConnection = options.getConnection
    this.fetchImpl = options.fetchImpl ?? fetch
  }

  getHttpConnection(): KnowledgeHttpConnection | null {
    return this.getConnection()
  }

  getFetchImpl(): typeof fetch {
    return this.fetchImpl
  }

  private requireConnection(): KnowledgeHttpConnection {
    const conn = this.getConnection()
    if (!conn || !conn.baseUrl) {
      throw new Error("AI4J daemon is not connected")
    }
    return {
      ...conn,
      baseUrl: conn.baseUrl.replace(/\/+$/, ""),
    }
  }

  private buildHeaders(conn: KnowledgeHttpConnection, extra: Record<string, string> = {}): Record<string, string> {
    return buildWorkspaceHeaders(conn.workspace, conn.token, extra)
  }

  private async requestJson<T>(
    method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE",
    path: string,
    body?: unknown,
  ): Promise<T> {
    const conn = this.requireConnection()
    const extra: Record<string, string> = {}
    let bodyStr: string | undefined
    if (body !== undefined) {
      extra["Content-Type"] = "application/json; charset=UTF-8"
      bodyStr = JSON.stringify(body)
    }
    const res = await loopbackFetch(this.fetchImpl, `${conn.baseUrl}${path}`, {
      method,
      headers: this.buildHeaders(conn, extra),
      body: bodyStr,
    })
    return parseJsonResponse<T>(res)
  }

  private async requestSse<T>(
    path: string,
    onProgress?: (ev: KnowledgeProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<T> {
    const conn = this.requireConnection()
    const sep = path.includes("?") ? "&" : "?"
    const res = await loopbackFetch(this.fetchImpl, `${conn.baseUrl}${path}${sep}stream=true`, {
      method: "POST",
      headers: this.buildHeaders(conn, {
        Accept: "text/event-stream",
        "Content-Type": "application/json; charset=UTF-8",
      }),
      body: "{}",
      signal,
    })
    if (!res.ok) {
      throw await extractHttpError(res)
    }
    return consumeKnowledgeSseStream<T>(res, onProgress, signal)
  }

  async listPresets(): Promise<KnowledgePresetItem[]> {
    const res = await this.requestJson<{ presets?: KnowledgePresetItem[] }>("GET", "/api/knowledge/presets")
    return Array.isArray(res.presets) ? res.presets : []
  }

  async listDatasets(scope?: DatasetScope): Promise<KnowledgeDatasetView[]> {
    const qs = scope ? `?scope=${encodeURIComponent(scope)}` : ""
    const res = await this.requestJson<{ datasets?: KnowledgeDatasetView[] }>(
      "GET",
      `/api/knowledge/datasets${qs}`,
    )
    return Array.isArray(res.datasets) ? res.datasets : []
  }

  getDataset(datasetId: string): Promise<KnowledgeDatasetView> {
    return this.requestJson("GET", `/api/knowledge/datasets/${encodeURIComponent(datasetId)}`)
  }

  createDataset(req: CreateKnowledgeDatasetRequest): Promise<KnowledgeDatasetView> {
    return this.requestJson("POST", "/api/knowledge/datasets", req)
  }

  deleteDataset(datasetId: string): Promise<{ datasetId: string; deleted: boolean }> {
    return this.requestJson("DELETE", `/api/knowledge/datasets/${encodeURIComponent(datasetId)}`)
  }

  async listDocuments(datasetId: string): Promise<KnowledgeDocumentSummary[]> {
    const res = await this.requestJson<{ documents?: KnowledgeDocumentSummary[] }>(
      "GET",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/documents`,
    )
    return Array.isArray(res.documents) ? res.documents : []
  }

  uploadDocument(
    datasetId: string,
    req: UploadKnowledgeDocumentRequest,
  ): Promise<Record<string, unknown>> {
    return this.requestJson(
      "POST",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/documents/upload`,
      req,
    )
  }

  getSyncStatus(datasetId: string): Promise<KnowledgeSyncStatus> {
    return this.requestJson(
      "GET",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/sync/status`,
    )
  }

  syncDataset(
    datasetId: string,
    onProgress?: (ev: KnowledgeProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<SyncKnowledgeResult> {
    return this.requestSse<SyncKnowledgeResult>(
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/sync`,
      onProgress,
      signal,
    )
  }

  reindexDataset(
    datasetId: string,
    onProgress?: (ev: KnowledgeProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<ReindexKnowledgeResult> {
    return this.requestSse<ReindexKnowledgeResult>(
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/reindex`,
      onProgress,
      signal,
    )
  }

  search(req: KnowledgeSearchRequest): Promise<KnowledgeSearchResponse> {
    return this.requestJson("POST", "/api/knowledge/search", req)
  }

  getSessionMount(sessionId?: string | null): Promise<KnowledgeSessionMount> {
    const key = sessionId && sessionId.trim() ? sessionId.trim() : "_default"
    return this.requestJson("GET", `/api/knowledge/sessions/${encodeURIComponent(key)}/mount`)
  }

  setSessionMount(
    sessionId: string | null | undefined,
    mountedDatasetIds: string[],
    retrievalMode: SessionRetrievalMode = "TOOL_AUTO",
  ): Promise<KnowledgeSessionMount> {
    const key = sessionId && sessionId.trim() ? sessionId.trim() : "_default"
    return this.requestJson("PUT", `/api/knowledge/sessions/${encodeURIComponent(key)}/mount`, {
      mountedDatasetIds,
      retrievalMode,
    })
  }
}

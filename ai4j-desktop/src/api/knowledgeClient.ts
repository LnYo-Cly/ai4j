import type { FsBrowseResult } from "../types"
import type * as K from "../types/knowledge"
import type { DesktopDaemonClient } from "./client"
import { buildQuery, enc, HttpStatusError, type HttpTransport } from "./http"
import { buildKnowledgeStreamHeaders, runCancellableSsePost, type SseClientTarget } from "./knowledgeSse"

export type KnowledgeIndexStatus = "pending" | "indexing" | "ready" | "failed" | "access_denied"

export interface DocumentVersionPassage {
  passageId: string
  chunkIndex?: number | null
  heading?: string | null
  snippet: string
  startOffset?: number | null
  endOffset?: number | null
  pageNumber?: number | null
  metadata?: Record<string, unknown> | null
}

export interface DocumentVersionSnapshot {
  datasetId: string
  documentId: string
  version: number
  latestVersion?: number | null
  title?: string | null
  sourceName?: string | null
  content?: string | null
  passages: DocumentVersionPassage[]
  indexStatus: KnowledgeIndexStatus
  errorMessage?: string | null
  sha256?: string | null
  updatedAtEpochMs: number
  metadata?: Record<string, unknown> | null
  focusedPassage?: DocumentVersionPassage | null
}

export interface DocumentVersionListResponse {
  datasetId: string
  documentId: string
  latestVersion: number
  versions: DocumentVersionSnapshot[]
}

export interface VersionedCitation {
  citationId?: string
  datasetId: string
  documentId: string
  documentVersion: number
  passageId: string
  snippet: string
  startOffset?: number | null
  endOffset?: number | null
  heading?: string | null
}

export type VersionedDocumentSummary = K.KnowledgeDocumentSummary & {
  version?: number
  indexStatus?: KnowledgeIndexStatus
  sha256?: string | null
  errorMessage?: string | null
}

export type VersionedDocumentDetail = K.KnowledgeDocumentDetail & {
  version?: number
  latestVersion?: number
  indexStatus?: KnowledgeIndexStatus
  sha256?: string | null
}

export class KnowledgeAccessDeniedError extends Error {
  readonly status = 403
  readonly code = "KNOWLEDGE_ACCESS_DENIED"
  readonly datasetId?: string
  readonly documentId?: string

  constructor(message = "Knowledge access denied (403)", datasetId?: string, documentId?: string) {
    super(message)
    this.name = "KnowledgeAccessDeniedError"
    this.datasetId = datasetId
    this.documentId = documentId
  }
}

export function isKnowledgeAccessDeniedError(err: unknown): boolean {
  if (err instanceof KnowledgeAccessDeniedError) return true
  if (err instanceof HttpStatusError && err.status === 403) return true
  if (err && typeof err === "object") {
    const rec = err as { status?: unknown; code?: unknown; message?: unknown }
    if (rec.status === 403) return true
    if (rec.code === "KNOWLEDGE_ACCESS_DENIED" || rec.code === "PROJECT_SCOPE_ISOLATION_DENIED") return true
    if (typeof rec.message === "string" && /403|KNOWLEDGE_ACCESS_DENIED|forbidden|access[_ ]denied/i.test(rec.message)) {
      return true
    }
  }
  return false
}

export interface KnowledgeHttpClient extends HttpTransport, SseClientTarget {}
export const buildStreamHeaders = (client: KnowledgeHttpClient): Record<string, string> => buildKnowledgeStreamHeaders(client)

export class KnowledgeApiClient {
  private readonly client: KnowledgeHttpClient
  private readonly documentCache = new Map<string, VersionedDocumentDetail>()
  private readonly versionCache = new Map<string, DocumentVersionSnapshot>()
  private readonly revokedKeys = new Set<string>()

  constructor(client: DesktopDaemonClient | KnowledgeHttpClient) {
    this.client = client
  }

  private docKey(datasetId: string, documentId: string): string {
    return `${datasetId}::${documentId}`
  }

  private versionKey(datasetId: string, documentId: string, version: number): string {
    return `${datasetId}::${documentId}::v${version}`
  }

  purgeCachedContent(datasetId: string, documentId?: string): void {
    if (documentId) {
      const dk = this.docKey(datasetId, documentId)
      this.documentCache.delete(dk)
      this.revokedKeys.add(dk)
      const prefix = `${dk}::v`
      for (const k of Array.from(this.versionCache.keys())) {
        if (k.startsWith(prefix)) this.versionCache.delete(k)
      }
      return
    }
    this.revokedKeys.add(datasetId)
    const dsPrefix = `${datasetId}::`
    for (const k of Array.from(this.documentCache.keys())) {
      if (k.startsWith(dsPrefix)) this.documentCache.delete(k)
    }
    for (const k of Array.from(this.versionCache.keys())) {
      if (k.startsWith(dsPrefix)) this.versionCache.delete(k)
    }
  }

  getCachedDocument(datasetId: string, documentId: string): VersionedDocumentDetail | undefined {
    return this.documentCache.get(this.docKey(datasetId, documentId))
  }

  getCachedVersion(datasetId: string, documentId: string, version: number): DocumentVersionSnapshot | undefined {
    return this.versionCache.get(this.versionKey(datasetId, documentId, version))
  }

  isAccessRevoked(datasetId: string, documentId?: string): boolean {
    if (this.revokedKeys.has(datasetId)) return true
    return documentId ? this.revokedKeys.has(this.docKey(datasetId, documentId)) : false
  }

  private handleRevocation(err: unknown, datasetId: string, documentId?: string): never {
    if (isKnowledgeAccessDeniedError(err)) {
      this.purgeCachedContent(datasetId, documentId)
      throw new KnowledgeAccessDeniedError("Knowledge access denied (403)", datasetId, documentId)
    }
    throw err
  }

  listPresets = (): Promise<K.RagPresetDescriptor[]> =>
    this.client.request<{ presets?: K.RagPresetDescriptor[] }>("GET", "/knowledge/presets").then((r) => r.presets ?? [])
  listDatasets = (scope?: K.DatasetScope): Promise<K.DatasetView[]> =>
    this.client.request<{ datasets?: K.DatasetView[] }>("GET", `/knowledge/datasets${buildQuery({ scope })}`).then((r) => r.datasets ?? [])
  getDataset = (datasetId: string): Promise<K.DatasetView> =>
    this.client.request("GET", `/knowledge/datasets/${enc(datasetId)}`)
  createDataset = (input: K.CreateDatasetInput): Promise<K.DatasetView> =>
    this.client.request("POST", "/knowledge/datasets", input)
  updateDataset = (datasetId: string, patch: K.UpdateDatasetInput): Promise<K.DatasetView> =>
    this.client.request("PATCH", `/knowledge/datasets/${enc(datasetId)}`, patch)
  deleteDataset = (datasetId: string): Promise<{ datasetId: string; deleted: boolean }> =>
    this.client.request("DELETE", `/knowledge/datasets/${enc(datasetId)}`)

  listDocuments = async (datasetId: string): Promise<VersionedDocumentSummary[]> => {
    try {
      const r = await this.client.request<{ documents?: VersionedDocumentSummary[] }>(
        "GET",
        `/knowledge/datasets/${enc(datasetId)}/documents`,
      )
      this.revokedKeys.delete(datasetId)
      return r.documents ?? []
    } catch (err) {
      this.handleRevocation(err, datasetId)
    }
  }

  getDocumentDetail = async (datasetId: string, documentId: string): Promise<VersionedDocumentDetail> => {
    try {
      const detail = await this.client.request<VersionedDocumentDetail>(
        "GET",
        `/knowledge/datasets/${enc(datasetId)}/documents/${enc(documentId)}`,
      )
      this.revokedKeys.delete(this.docKey(datasetId, documentId))
      this.documentCache.set(this.docKey(datasetId, documentId), detail)
      return detail
    } catch (err) {
      this.handleRevocation(err, datasetId, documentId)
    }
  }

  listDocumentVersions = async (datasetId: string, documentId: string): Promise<DocumentVersionListResponse> => {
    try {
      const res = await this.client.request<DocumentVersionListResponse>(
        "GET",
        `/knowledge/datasets/${enc(datasetId)}/documents/${enc(documentId)}/versions`,
      )
      this.revokedKeys.delete(this.docKey(datasetId, documentId))
      return res
    } catch (err) {
      this.handleRevocation(err, datasetId, documentId)
    }
  }

  getDocumentVersion = async (
    datasetId: string,
    documentId: string,
    version: number,
    passageId?: string,
  ): Promise<DocumentVersionSnapshot> => {
    try {
      const snap = await this.client.request<DocumentVersionSnapshot>(
        "GET",
        `/knowledge/datasets/${enc(datasetId)}/documents/${enc(documentId)}/versions/${version}${buildQuery({ passageId })}`,
      )
      this.revokedKeys.delete(this.docKey(datasetId, documentId))
      this.versionCache.set(this.versionKey(datasetId, documentId, version), snap)
      return snap
    } catch (err) {
      this.handleRevocation(err, datasetId, documentId)
    }
  }

  inspectLocalPaths = (paths: string[]): Promise<K.InspectedLocalPathItem[]> =>
    this.client.request<K.InspectLocalPathsResponse>("POST", "/knowledge/paths/inspect", { paths }).then((r) => (Array.isArray(r?.items) ? r.items : []))
  browseDirectory = (path?: string): Promise<FsBrowseResult> =>
    this.client.request("GET", `/fs/browse${buildQuery({ path: path?.trim() || undefined })}`)
  uploadDocument = (
    datasetId: string,
    payload: { fileName?: string; title?: string; documentId?: string; content?: string; contentBase64?: string; localFilePath?: string; mimeType?: string },
  ): Promise<Record<string, unknown>> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/documents/upload`, payload)
  deleteDocument = (datasetId: string, documentId: string): Promise<{ datasetId: string; documentId: string; deleted: boolean }> =>
    this.client.request("DELETE", `/knowledge/datasets/${enc(datasetId)}/documents/${enc(documentId)}`)
  createInlineNote = (datasetId: string, payload: { title: string; content: string; tags?: string[]; documentId?: string }): Promise<Record<string, unknown>> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/notes`, payload)
  updateInlineNote = (datasetId: string, documentId: string, payload: { title: string; content: string; tags?: string[] }): Promise<Record<string, unknown>> =>
    this.client.request("PUT", `/knowledge/datasets/${enc(datasetId)}/notes/${enc(documentId)}`, payload)
  previewChunks = (
    datasetId: string,
    payload: { documentId?: string; fileName?: string; content?: string; contentBase64?: string; preset?: K.RagPresetId; profile?: K.RagPipelineProfile },
    signal?: AbortSignal,
  ): Promise<K.ChunkPreviewResponse> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/preview`, payload, signal ? { signal } : undefined)
  getSyncStatus = (datasetId: string): Promise<K.KnowledgeSyncStatus> =>
    this.client.request("GET", `/knowledge/datasets/${enc(datasetId)}/sync/status`)

  private async streamDatasetOp(
    datasetId: string,
    op: "sync" | "reindex",
    onProgress?: (ev: K.KnowledgeProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<Record<string, unknown>> {
    const res = await runCancellableSsePost<Record<string, unknown>, K.KnowledgeProgressEvent>(
      this.client,
      `/knowledge/datasets/${enc(datasetId)}/${op}`,
      {
        cancelMessage: "Operation aborted",
        missingDoneMessage: "Knowledge operation stream ended before receiving done event",
        throwOnAbort: true,
        onProgress,
        signal,
      },
    )
    return res.data ?? {}
  }

  syncDatasetStream = (datasetId: string, onProgress?: (ev: K.KnowledgeProgressEvent) => void, signal?: AbortSignal) =>
    this.streamDatasetOp(datasetId, "sync", onProgress, signal)
  reindexDatasetStream = (datasetId: string, onProgress?: (ev: K.KnowledgeProgressEvent) => void, signal?: AbortSignal) =>
    this.streamDatasetOp(datasetId, "reindex", onProgress, signal)

  search = async (req: K.KnowledgeSearchRequest): Promise<K.KnowledgeSearchResponse> => {
    try {
      return await this.client.request("POST", "/knowledge/search", req)
    } catch (err) {
      if (isKnowledgeAccessDeniedError(err)) {
        const ids = req.datasetIds ?? (req.datasetId ? [req.datasetId] : [])
        for (const id of ids) this.purgeCachedContent(id)
        throw new KnowledgeAccessDeniedError("Knowledge access denied (403)", ids[0])
      }
      throw err
    }
  }

  getSessionMount = (sessionId: string): Promise<K.SessionMountConfig> =>
    this.client.request("GET", `/knowledge/sessions/${enc(sessionId?.trim() || "_default")}/mount`)
  setSessionMount = (sessionId: string, mountedDatasetIds: string[], retrievalMode: K.SessionRetrievalMode): Promise<K.SessionMountConfig> =>
    this.client.request("PUT", `/knowledge/sessions/${enc(sessionId?.trim() || "_default")}/mount`, { mountedDatasetIds, retrievalMode })

  resolveAssetUrl(datasetId: string, assetId: string): string {
    return this.resolveMediaUrl(`/api/knowledge/assets/${enc(datasetId)}/${enc(assetId)}`)
  }

  resolveMediaUrl(rawUrl: string): string {
    if (!rawUrl) return ""
    if (/^(https?:|data:|blob:)/i.test(rawUrl)) return rawUrl
    const { baseUrl } = this.client.getTarget()
    const path = rawUrl.startsWith("/api/") ? `${baseUrl}${rawUrl.slice(4)}` : rawUrl.startsWith("/") ? `${baseUrl}${rawUrl}` : `${baseUrl}/${rawUrl}`
    const qs = buildQuery({ workspace: this.client.getWorkspace() || undefined, token: this.client.getAuthToken() || undefined })
    return qs ? `${path}${path.includes("?") ? "&" : "?"}${qs.slice(1)}` : path
  }
}

export function stripRevokedDatasetFromSearchResult(
  prev: K.KnowledgeSearchResponse | null,
  datasetId: string,
): K.KnowledgeSearchResponse | null {
  if (!prev) return null
  const remainingHits = prev.hits.filter((h) => h.datasetId !== datasetId)
  const remainingDocIds = new Set(
    remainingHits.map((h) => h.documentId).filter((id): id is string => typeof id === "string" && id.length > 0),
  )
  const remainingCitations = (prev.citations ?? []).filter((c) => {
    const rec = c as { datasetId?: string; documentId?: string }
    if (rec.datasetId && rec.datasetId === datasetId) return false
    if (!rec.datasetId && typeof rec.documentId === "string" && !remainingDocIds.has(rec.documentId)) return false
    return true
  })
  const hitsChanged = remainingHits.length !== prev.hits.length
  const remainingMedia = hitsChanged
    ? remainingHits.flatMap((h) => h.mediaRefs ?? [])
    : (prev.mediaRefs ?? [])
  const nextContext = hitsChanged
    ? remainingHits
        .map((h) => h.displayContent || h.content || "")
        .filter(Boolean)
        .join("\n\n")
    : prev.context
  return {
    ...prev,
    hits: remainingHits,
    citations: remainingCitations,
    mediaRefs: remainingMedia,
    context: nextContext,
  }
}

export const createKnowledgeClient = (client: DesktopDaemonClient): KnowledgeApiClient => new KnowledgeApiClient(client)

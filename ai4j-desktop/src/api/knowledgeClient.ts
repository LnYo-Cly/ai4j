import type { FsBrowseResult } from "../types"
import type { DesktopDaemonClient } from "./client"
import { consumeSseResponseBody, createAbortError, isStreamAbortError } from "./knowledgeSse"
import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"
import type {
  ChunkPreviewResponse,
  CreateDatasetInput,
  DatasetScope,
  DatasetView,
  InspectedLocalPathItem,
  InspectLocalPathsResponse,
  KnowledgeDocumentDetail,
  KnowledgeDocumentSummary,
  KnowledgeProgressEvent,
  KnowledgeSearchRequest,
  KnowledgeSearchResponse,
  KnowledgeSyncStatus,
  RagPipelineProfile,
  RagPresetDescriptor,
  RagPresetId,
  SessionMountConfig,
  SessionRetrievalMode,
  UpdateDatasetInput,
} from "../types/knowledge"

export interface KnowledgeHttpClient {
  request<T>(method: string, path: string, body?: unknown, options?: { signal?: AbortSignal }): Promise<T>
  getTarget(): { baseUrl: string; isLocal: boolean }
  getWorkspace(): string | null
  getAuthToken(): string
}

function enc(segment: string): string {
  return encodeURIComponent(segment)
}

export function buildStreamHeaders(client: KnowledgeHttpClient): Record<string, string> {
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    Accept: "text/event-stream",
  }
  const token = client.getAuthToken()
  if (token) headers.Authorization = `Bearer ${token}`
  return applyWorkspaceHeaders(headers, client.getWorkspace())
}

async function readSseOperationStream<TResult>(
  client: KnowledgeHttpClient,
  path: string,
  onProgress?: (ev: KnowledgeProgressEvent) => void,
  signal?: AbortSignal,
): Promise<TResult> {
  const { baseUrl } = client.getTarget()
  const sep = path.includes("?") ? "&" : "?"
  const url = appendWorkspaceQuery(`${baseUrl}${path}${sep}stream=true`, client.getWorkspace())
  const res = await fetch(url, {
    method: "POST",
    headers: buildStreamHeaders(client),
    body: "{}",
    signal,
  })
  if (!res.ok) {
    const errText = await res.text().catch(() => "")
    throw new Error(errText || `HTTP ${res.status}`)
  }

  const contentType = (res.headers.get("content-type") || "").toLowerCase()
  if (!contentType.includes("text/event-stream") || !res.body) {
    const text = await res.text()
    return (text.trim() ? JSON.parse(text) : {}) as TResult
  }

  let receivedDone = false
  let finalResult: TResult | null = null
  let streamError: string | null = null

  await consumeSseResponseBody(
    res.body,
    ({ eventName, rawData }) => {
      try {
        const parsed = JSON.parse(rawData) as Record<string, unknown>
        if (eventName === "progress") {
          onProgress?.(parsed as unknown as KnowledgeProgressEvent)
        } else if (eventName === "done") {
          receivedDone = true
          finalResult = parsed as unknown as TResult
        } else if (eventName === "error") {
          streamError = typeof parsed.error === "string" ? parsed.error : rawData
        }
      } catch {
        if (eventName === "error") streamError = rawData
      }
    },
    signal,
  )

  if (streamError) throw new Error(streamError)
  if (!receivedDone) {
    if (isStreamAbortError(null, signal)) {
      throw createAbortError()
    }
    throw new Error("Knowledge operation stream ended before receiving done event")
  }
  return (finalResult ?? ({} as TResult))
}

export class KnowledgeApiClient {
  private readonly client: KnowledgeHttpClient

  constructor(client: DesktopDaemonClient | KnowledgeHttpClient) {
    this.client = client
  }

  async listPresets(): Promise<RagPresetDescriptor[]> {
    const res = await this.client.request<{ presets?: RagPresetDescriptor[] }>(
      "GET",
      "/knowledge/presets",
    )
    return res.presets ?? []
  }

  async listDatasets(scope?: DatasetScope): Promise<DatasetView[]> {
    const qs = scope ? `?scope=${enc(scope)}` : ""
    const res = await this.client.request<{ datasets?: DatasetView[] }>(
      "GET",
      `/knowledge/datasets${qs}`,
    )
    return res.datasets ?? []
  }

  getDataset(datasetId: string): Promise<DatasetView> {
    return this.client.request<DatasetView>("GET", `/knowledge/datasets/${enc(datasetId)}`)
  }

  createDataset(input: CreateDatasetInput): Promise<DatasetView> {
    return this.client.request<DatasetView>("POST", "/knowledge/datasets", input)
  }

  updateDataset(datasetId: string, patch: UpdateDatasetInput): Promise<DatasetView> {
    return this.client.request<DatasetView>("PATCH", `/knowledge/datasets/${enc(datasetId)}`, patch)
  }

  deleteDataset(datasetId: string): Promise<{ datasetId: string; deleted: boolean }> {
    return this.client.request<{ datasetId: string; deleted: boolean }>(
      "DELETE",
      `/knowledge/datasets/${enc(datasetId)}`,
    )
  }

  async listDocuments(datasetId: string): Promise<KnowledgeDocumentSummary[]> {
    const res = await this.client.request<{ documents?: KnowledgeDocumentSummary[] }>(
      "GET",
      `/knowledge/datasets/${enc(datasetId)}/documents`,
    )
    return res.documents ?? []
  }

  getDocumentDetail(datasetId: string, documentId: string): Promise<KnowledgeDocumentDetail> {
    return this.client.request<KnowledgeDocumentDetail>(
      "GET",
      `/knowledge/datasets/${enc(datasetId)}/documents/${enc(documentId)}`,
    )
  }

  inspectLocalPaths(paths: string[]): Promise<InspectedLocalPathItem[]> {
    return this.client
      .request<InspectLocalPathsResponse>("POST", "/knowledge/paths/inspect", { paths })
      .then((res) => (Array.isArray(res?.items) ? res.items : []))
  }

  browseDirectory(path?: string): Promise<FsBrowseResult> {
    const qs = path?.trim() ? `?path=${enc(path.trim())}` : ""
    return this.client.request<FsBrowseResult>("GET", `/fs/browse${qs}`)
  }

  uploadDocument(
    datasetId: string,
    payload: {
      fileName?: string
      title?: string
      documentId?: string
      content?: string
      contentBase64?: string
      localFilePath?: string
      mimeType?: string
    },
  ): Promise<Record<string, unknown>> {
    return this.client.request<Record<string, unknown>>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/documents/upload`,
      payload,
    )
  }

  deleteDocument(
    datasetId: string,
    documentId: string,
  ): Promise<{ datasetId: string; documentId: string; deleted: boolean }> {
    return this.client.request<{ datasetId: string; documentId: string; deleted: boolean }>(
      "DELETE",
      `/knowledge/datasets/${enc(datasetId)}/documents/${enc(documentId)}`,
    )
  }

  createInlineNote(
    datasetId: string,
    payload: { title: string; content: string; tags?: string[]; documentId?: string },
  ): Promise<Record<string, unknown>> {
    return this.client.request<Record<string, unknown>>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/notes`,
      payload,
    )
  }

  updateInlineNote(
    datasetId: string,
    documentId: string,
    payload: { title: string; content: string; tags?: string[] },
  ): Promise<Record<string, unknown>> {
    return this.client.request<Record<string, unknown>>(
      "PUT",
      `/knowledge/datasets/${enc(datasetId)}/notes/${enc(documentId)}`,
      payload,
    )
  }

  previewChunks(
    datasetId: string,
    payload: {
      documentId?: string
      fileName?: string
      content?: string
      contentBase64?: string
      preset?: RagPresetId
      profile?: RagPipelineProfile
    },
    signal?: AbortSignal,
  ): Promise<ChunkPreviewResponse> {
    return this.client.request<ChunkPreviewResponse>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/preview`,
      payload,
      signal ? { signal } : undefined,
    )
  }

  getSyncStatus(datasetId: string): Promise<KnowledgeSyncStatus> {
    return this.client.request<KnowledgeSyncStatus>(
      "GET",
      `/knowledge/datasets/${enc(datasetId)}/sync/status`,
    )
  }

  syncDatasetStream(
    datasetId: string,
    onProgress?: (ev: KnowledgeProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<Record<string, unknown>> {
    return readSseOperationStream<Record<string, unknown>>(
      this.client,
      `/knowledge/datasets/${enc(datasetId)}/sync`,
      onProgress,
      signal,
    )
  }

  reindexDatasetStream(
    datasetId: string,
    onProgress?: (ev: KnowledgeProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<Record<string, unknown>> {
    return readSseOperationStream<Record<string, unknown>>(
      this.client,
      `/knowledge/datasets/${enc(datasetId)}/reindex`,
      onProgress,
      signal,
    )
  }

  search(req: KnowledgeSearchRequest): Promise<KnowledgeSearchResponse> {
    return this.client.request<KnowledgeSearchResponse>("POST", "/knowledge/search", req)
  }

  getSessionMount(sessionId: string): Promise<SessionMountConfig> {
    const sid = sessionId?.trim() || "_default"
    return this.client.request<SessionMountConfig>("GET", `/knowledge/sessions/${enc(sid)}/mount`)
  }

  setSessionMount(
    sessionId: string,
    mountedDatasetIds: string[],
    retrievalMode: SessionRetrievalMode,
  ): Promise<SessionMountConfig> {
    const sid = sessionId?.trim() || "_default"
    return this.client.request<SessionMountConfig>("PUT", `/knowledge/sessions/${enc(sid)}/mount`, {
      mountedDatasetIds,
      retrievalMode,
    })
  }

  resolveAssetUrl(datasetId: string, assetId: string): string {
    return this.resolveMediaUrl(`/api/knowledge/assets/${enc(datasetId)}/${enc(assetId)}`)
  }

  resolveMediaUrl(rawUrl: string): string {
    if (!rawUrl) return ""
    if (/^(https?:|data:|blob:)/i.test(rawUrl)) return rawUrl
    const { baseUrl } = this.client.getTarget()
    const path = rawUrl.startsWith("/api/")
      ? `${baseUrl}${rawUrl.slice(4)}`
      : rawUrl.startsWith("/")
        ? `${baseUrl}${rawUrl}`
        : `${baseUrl}/${rawUrl}`
    const params = new URLSearchParams()
    const ws = this.client.getWorkspace()
    const token = this.client.getAuthToken()
    if (ws) params.set("workspace", ws)
    if (token) params.set("token", token)
    const qs = params.toString()
    if (!qs) return path
    return `${path}${path.includes("?") ? "&" : "?"}${qs}`
  }
}

export function createKnowledgeClient(client: DesktopDaemonClient): KnowledgeApiClient {
  return new KnowledgeApiClient(client)
}

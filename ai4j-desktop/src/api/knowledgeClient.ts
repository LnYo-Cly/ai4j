import type { FsBrowseResult } from "../types"
import type * as K from "../types/knowledge"
import type { DesktopDaemonClient } from "./client"
import { buildQuery, enc, type HttpTransport } from "./http"
import { buildKnowledgeStreamHeaders, runCancellableSsePost, type SseClientTarget } from "./knowledgeSse"

export interface KnowledgeHttpClient extends HttpTransport, SseClientTarget {}
export const buildStreamHeaders = (client: KnowledgeHttpClient): Record<string, string> => buildKnowledgeStreamHeaders(client)

export class KnowledgeApiClient {
  private readonly client: KnowledgeHttpClient

  constructor(client: DesktopDaemonClient | KnowledgeHttpClient) {
    this.client = client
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

  listDocuments = (datasetId: string): Promise<K.KnowledgeDocumentSummary[]> =>
    this.client.request<{ documents?: K.KnowledgeDocumentSummary[] }>("GET", `/knowledge/datasets/${enc(datasetId)}/documents`).then((r) => r.documents ?? [])
  getDocumentDetail = (datasetId: string, documentId: string): Promise<K.KnowledgeDocumentDetail> =>
    this.client.request("GET", `/knowledge/datasets/${enc(datasetId)}/documents/${enc(documentId)}`)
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

  search = (req: K.KnowledgeSearchRequest): Promise<K.KnowledgeSearchResponse> =>
    this.client.request("POST", "/knowledge/search", req)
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

export const createKnowledgeClient = (client: DesktopDaemonClient): KnowledgeApiClient => new KnowledgeApiClient(client)

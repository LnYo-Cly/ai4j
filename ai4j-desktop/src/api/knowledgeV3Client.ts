import type * as V3 from "../types/knowledgeV3"
import type { DesktopDaemonClient } from "./client"
import { enc } from "./http"
import type { KnowledgeHttpClient } from "./knowledgeClient"
import { runCancellableSsePost } from "./knowledgeSse"

export function sanitizeApplyModelRequest(req: V3.ApplyDiscoveredModelRequest): V3.ApplyDiscoveredModelRequest {
  const out: V3.ApplyDiscoveredModelRequest = {}
  if (req.clearEmbedding !== undefined) out.clearEmbedding = Boolean(req.clearEmbedding)
  if (req.reuseProviderProfile) out.reuseProviderProfile = req.reuseProviderProfile.trim()
  if (req.provider) out.provider = req.provider.trim()
  if (req.model) out.model = req.model.trim()
  if (req.baseUrl) out.baseUrl = req.baseUrl.trim()
  if (req.apiKeyRef) out.apiKeyRef = req.apiKeyRef.trim()
  if (typeof req.dimensions === "number" && Number.isFinite(req.dimensions) && req.dimensions > 0) out.dimensions = Math.floor(req.dimensions)
  if (req.wikiCompilerModel !== undefined) out.wikiCompilerModel = req.wikiCompilerModel.trim()
  return out
}

export class KnowledgeV3ApiClient {
  private readonly client: KnowledgeHttpClient

  constructor(client: DesktopDaemonClient | KnowledgeHttpClient) {
    this.client = client
  }

  getWikiIndex = (datasetId: string): Promise<V3.WikiIndexResponse> =>
    this.client.request("GET", `/knowledge/datasets/${enc(datasetId)}/wiki/index`)
  listWikiPages = (datasetId: string): Promise<V3.WikiPagesListResponse> =>
    this.client.request("GET", `/knowledge/datasets/${enc(datasetId)}/wiki/pages`)
  getWikiPage = (datasetId: string, slug: string, includeNeighbors = true): Promise<V3.WikiPageDetail> =>
    this.client.request("GET", `/knowledge/datasets/${enc(datasetId)}/wiki/pages/${enc(slug)}${includeNeighbors ? "" : "?includeNeighbors=false"}`)
  updateWikiPage = (datasetId: string, slug: string, req: V3.UpdateWikiPageRequest): Promise<V3.WikiPageDetail> =>
    this.client.request("PUT", `/knowledge/datasets/${enc(datasetId)}/wiki/pages/${enc(slug)}`, req)
  estimateWikiCompile = (datasetId: string, incremental = true): Promise<V3.WikiCompileEstimate> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/wiki/estimate`, { incremental })

  async compileWikiStream(
    datasetId: string,
    req: V3.WikiCompileRequest = { incremental: true },
    onProgress?: (ev: V3.WikiCompileProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<V3.WikiCompileStreamResult> {
    const res = await runCancellableSsePost<V3.WikiCompileResult, V3.WikiCompileProgressEvent>(
      this.client,
      `/knowledge/datasets/${enc(datasetId)}/wiki/compile`,
      {
        body: req,
        unwrapDoneResult: true,
        cancelMessage: "Wiki compilation cancelled",
        missingDoneMessage: "Wiki compile stream ended before returning a result",
        onProgress,
        signal,
      },
    )
    return res.status === "completed"
      ? { status: "completed", result: res.data }
      : { status: "cancelled", result: res.data, message: res.message }
  }

  cancelWikiCompile = (datasetId: string, runId: string): Promise<V3.WikiCancelResponse> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/wiki/${enc(runId)}/cancel`, {})
  syncWikiMirror = (datasetId: string, req: V3.WikiMirrorSyncRequest = {}): Promise<V3.WikiMirrorSyncResponse> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/wiki/mirror/sync`, req)
  discoverModels = (): Promise<V3.ModelDiscoveryResponse> =>
    this.client.request("GET", "/knowledge/models/discover")
  applyDiscoveredModel = (req: V3.ApplyDiscoveredModelRequest): Promise<V3.ApplyDiscoveredModelResponse> =>
    this.client.request("POST", "/knowledge/models/apply", sanitizeApplyModelRequest(req))
}

export const createKnowledgeV3Client = (client: DesktopDaemonClient): KnowledgeV3ApiClient => new KnowledgeV3ApiClient(client)

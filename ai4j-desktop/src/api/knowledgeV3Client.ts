import type { DesktopDaemonClient } from "./client"
import { buildStreamHeaders, type KnowledgeHttpClient } from "./knowledgeClient"
import { appendWorkspaceQuery } from "./workspaceTransport"
import type {
  ApplyDiscoveredModelRequest,
  ApplyDiscoveredModelResponse,
  ModelDiscoveryResponse,
  UpdateWikiPageRequest,
  WikiCancelResponse,
  WikiCompileEstimate,
  WikiCompileProgressEvent,
  WikiCompileRequest,
  WikiCompileResult,
  WikiCompileStreamResult,
  WikiIndexResponse,
  WikiMirrorSyncRequest,
  WikiMirrorSyncResponse,
  WikiPageDetail,
  WikiPagesListResponse,
} from "../types/knowledgeV3"

function enc(segment: string): string {
  return encodeURIComponent(segment)
}

function parseErrorBody(raw: string, status: number): string {
  const trimmed = raw.trim()
  if (!trimmed) return `HTTP ${status}`
  try {
    const parsed = JSON.parse(trimmed) as { error?: unknown; message?: unknown }
    if (typeof parsed.error === "string" && parsed.error.trim()) return parsed.error.trim()
    if (typeof parsed.message === "string" && parsed.message.trim()) return parsed.message.trim()
  } catch {
    // keep raw text
  }
  return trimmed
}

function isAbortError(err: unknown, signal?: AbortSignal): boolean {
  if (signal?.aborted) return true
  return (
    typeof err === "object" &&
    err !== null &&
    (err as { name?: unknown }).name === "AbortError"
  )
}

/**
 * Strips any accidental raw secret fields before sending `POST /knowledge/models/apply`
 * so the Desktop client strictly uses `reuseProviderProfile` or env var `apiKeyRef`.
 */
export function sanitizeApplyModelRequest(
  req: ApplyDiscoveredModelRequest,
): ApplyDiscoveredModelRequest {
  const out: ApplyDiscoveredModelRequest = {}
  if (req.clearEmbedding !== undefined) out.clearEmbedding = Boolean(req.clearEmbedding)
  if (req.reuseProviderProfile) out.reuseProviderProfile = req.reuseProviderProfile.trim()
  if (req.provider) out.provider = req.provider.trim()
  if (req.model) out.model = req.model.trim()
  if (req.baseUrl) out.baseUrl = req.baseUrl.trim()
  if (req.apiKeyRef) out.apiKeyRef = req.apiKeyRef.trim()
  if (typeof req.dimensions === "number" && Number.isFinite(req.dimensions) && req.dimensions > 0) {
    out.dimensions = Math.floor(req.dimensions)
  }
  if (req.wikiCompilerModel !== undefined) out.wikiCompilerModel = req.wikiCompilerModel.trim()
  return out
}

/**
 * Streams `POST /knowledge/datasets/{id}/wiki/compile?stream=true` using `buildStreamHeaders`.
 * Parses backend SSE frames: `progress`, `done`, `cancelled`, and `error`.
 */
async function readWikiCompileSseStream(
  client: KnowledgeHttpClient,
  datasetId: string,
  req: WikiCompileRequest,
  onProgress?: (ev: WikiCompileProgressEvent) => void,
  signal?: AbortSignal,
): Promise<WikiCompileStreamResult> {
  const { baseUrl } = client.getTarget()
  const path = `/knowledge/datasets/${enc(datasetId)}/wiki/compile?stream=true`
  const url = appendWorkspaceQuery(`${baseUrl}${path}`, client.getWorkspace())

  let completedResult: WikiCompileResult | null = null
  let cancelledResult: WikiCompileResult | undefined
  let cancelledMsg: string | null = null
  let streamError: string | null = null
  let reader: ReadableStreamDefaultReader<Uint8Array> | null = null

  const processFrame = (frame: string) => {
    let eventName = "message"
    const dataLines: string[] = []
    for (const line of frame.split(/\r?\n/)) {
      if (line.startsWith("event:")) {
        eventName = line.slice(6).trim()
      } else if (line.startsWith("data:")) {
        dataLines.push(line.slice(5).trim())
      }
    }
    if (dataLines.length === 0) return
    const rawData = dataLines.join("\n")
    try {
      const parsed = JSON.parse(rawData) as Record<string, unknown>
      if (eventName === "progress") {
        onProgress?.(parsed as unknown as WikiCompileProgressEvent)
      } else if (eventName === "done") {
        const resultObj =
          parsed && typeof parsed.result === "object" && parsed.result !== null
            ? (parsed.result as WikiCompileResult)
            : (parsed as unknown as WikiCompileResult)
        completedResult = resultObj
      } else if (eventName === "cancelled") {
        if (parsed && typeof parsed.result === "object" && parsed.result !== null) {
          cancelledResult = parsed.result as WikiCompileResult
        }
        cancelledMsg =
          typeof parsed.message === "string" && parsed.message.trim()
            ? parsed.message.trim()
            : "Wiki compilation cancelled"
      } else if (eventName === "error") {
        streamError = typeof parsed.error === "string" ? parsed.error : rawData
      }
    } catch {
      if (eventName === "error") streamError = rawData
    }
  }

  try {
    const res = await fetch(url, {
      method: "POST",
      headers: buildStreamHeaders(client),
      body: JSON.stringify(req ?? {}),
      signal,
    })
    if (!res.ok) {
      const errText = await res.text().catch(() => "")
      throw new Error(parseErrorBody(errText, res.status))
    }

    const contentType = (res.headers.get("content-type") || "").toLowerCase()
    if (!contentType.includes("text/event-stream") || !res.body) {
      const text = await res.text()
      const parsed = (text.trim() ? JSON.parse(text) : {}) as WikiCompileResult
      if (parsed.cancelled) {
        return { status: "cancelled", result: parsed, message: "Wiki compilation cancelled" }
      }
      return { status: "completed", result: parsed }
    }

    reader = res.body.getReader()
    const decoder = new TextDecoder("utf-8")
    let buffer = ""

    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      let splitIdx = buffer.indexOf("\n\n")
      while (splitIdx !== -1) {
        const frame = buffer.slice(0, splitIdx)
        buffer = buffer.slice(splitIdx + 2)
        if (frame.trim()) processFrame(frame)
        splitIdx = buffer.indexOf("\n\n")
      }
    }
    if (buffer.trim()) processFrame(buffer)
  } catch (err) {
    if (isAbortError(err, signal)) {
      if (reader) {
        void reader.cancel().catch(() => {})
      }
      return { status: "cancelled", message: "Wiki compilation cancelled" }
    }
    throw err
  }

  if (streamError) throw new Error(streamError)
  if (cancelledMsg !== null) {
    return { status: "cancelled", result: cancelledResult, message: cancelledMsg }
  }
  if (!completedResult) {
    if (signal?.aborted) {
      return { status: "cancelled", message: "Wiki compilation cancelled" }
    }
    throw new Error("Wiki compile stream ended before returning a result")
  }
  return { status: "completed", result: completedResult }
}

export class KnowledgeV3ApiClient {
  private readonly client: KnowledgeHttpClient

  constructor(client: DesktopDaemonClient | KnowledgeHttpClient) {
    this.client = client
  }

  // ---- Knowledge Wiki ----

  getWikiIndex(datasetId: string): Promise<WikiIndexResponse> {
    return this.client.request<WikiIndexResponse>(
      "GET",
      `/knowledge/datasets/${enc(datasetId)}/wiki/index`,
    )
  }

  listWikiPages(datasetId: string): Promise<WikiPagesListResponse> {
    return this.client.request<WikiPagesListResponse>(
      "GET",
      `/knowledge/datasets/${enc(datasetId)}/wiki/pages`,
    )
  }

  getWikiPage(
    datasetId: string,
    slug: string,
    includeNeighbors = true,
  ): Promise<WikiPageDetail> {
    const qs = includeNeighbors ? "" : "?includeNeighbors=false"
    return this.client.request<WikiPageDetail>(
      "GET",
      `/knowledge/datasets/${enc(datasetId)}/wiki/pages/${enc(slug)}${qs}`,
    )
  }

  updateWikiPage(
    datasetId: string,
    slug: string,
    req: UpdateWikiPageRequest,
  ): Promise<WikiPageDetail> {
    return this.client.request<WikiPageDetail>(
      "PUT",
      `/knowledge/datasets/${enc(datasetId)}/wiki/pages/${enc(slug)}`,
      req,
    )
  }

  estimateWikiCompile(
    datasetId: string,
    incremental = true,
  ): Promise<WikiCompileEstimate> {
    return this.client.request<WikiCompileEstimate>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/wiki/estimate`,
      { incremental },
    )
  }

  compileWikiStream(
    datasetId: string,
    req: WikiCompileRequest = { incremental: true },
    onProgress?: (ev: WikiCompileProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<WikiCompileStreamResult> {
    return readWikiCompileSseStream(this.client, datasetId, req, onProgress, signal)
  }

  cancelWikiCompile(datasetId: string, runId: string): Promise<WikiCancelResponse> {
    return this.client.request<WikiCancelResponse>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/wiki/${enc(runId)}/cancel`,
      {},
    )
  }

  syncWikiMirror(
    datasetId: string,
    req: WikiMirrorSyncRequest = {},
  ): Promise<WikiMirrorSyncResponse> {
    return this.client.request<WikiMirrorSyncResponse>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/wiki/mirror/sync`,
      req,
    )
  }

  // ---- Zero-Friction Embedding Model Discovery & 1-Click Apply ----

  discoverModels(): Promise<ModelDiscoveryResponse> {
    return this.client.request<ModelDiscoveryResponse>("GET", "/knowledge/models/discover")
  }

  applyDiscoveredModel(req: ApplyDiscoveredModelRequest): Promise<ApplyDiscoveredModelResponse> {
    return this.client.request<ApplyDiscoveredModelResponse>(
      "POST",
      "/knowledge/models/apply",
      sanitizeApplyModelRequest(req),
    )
  }
}

export function createKnowledgeV3Client(client: DesktopDaemonClient): KnowledgeV3ApiClient {
  return new KnowledgeV3ApiClient(client)
}

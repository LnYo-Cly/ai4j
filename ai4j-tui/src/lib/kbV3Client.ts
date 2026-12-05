import type {
  KnowledgeApiClient,
  KnowledgeDatasetView,
  KnowledgeHttpConnection,
} from "../client/knowledgeClient.js"
import { createDemoKnowledgeV3Client, type DemoKnowledgeV3Options } from "./kbV3DemoClient.js"
import {
  WikiCompileCancelledError,
  type KnowledgeModelsApplyRequest,
  type KnowledgeModelsApplyResponse,
  type KnowledgeModelsDiscoverResponse,
  type KnowledgeV3ApiClient,
  type UpdateKnowledgeDatasetV3Request,
  type WikiCompileEstimate,
  type WikiCompileOptions,
  type WikiCompileProgressEvent,
  type WikiCompileRequest,
  type WikiCompileResult,
  type WikiIndexResponse,
  type WikiMirrorSyncResult,
  type WikiPageDetail,
  type WikiPagesListResponse,
} from "./kbV3Types.js"

export * from "./kbV3Types.js"
export { createDemoKnowledgeV3Client, type DemoKnowledgeV3Options }

export interface HttpKnowledgeV3ClientOptions {
  getConnection: () => KnowledgeHttpConnection | null
  fetchImpl?: typeof fetch
}

function loopbackFetch(
  fetchImpl: typeof fetch,
  url: string,
  init: RequestInit = {},
): Promise<Response> {
  return fetchImpl(url, {
    ...init,
    proxy: undefined,
  } as RequestInit)
}

function isIso88591(value: string): boolean {
  for (let i = 0; i < value.length; i++) {
    if (value.charCodeAt(i) > 0xff) return false
  }
  return true
}

export async function consumeWikiCompileSseStream(
  res: Response,
  onProgress?: (ev: WikiCompileProgressEvent) => void,
  signal?: AbortSignal,
): Promise<WikiCompileResult> {
  const ct = (res.headers.get("content-type") ?? "").toLowerCase()
  if (!ct.includes("text/event-stream") || !res.body) {
    const text = await res.text()
    const parsed = text ? (JSON.parse(text) as Record<string, unknown>) : {}
    if (!res.ok) {
      throw new Error(typeof parsed.error === "string" ? parsed.error : `HTTP ${res.status}`)
    }
    const result = (parsed.result as WikiCompileResult | undefined) ?? (parsed as unknown as WikiCompileResult)
    if (result.cancelled) {
      throw new WikiCompileCancelledError("Wiki compile cancelled by user", result)
    }
    return result
  }

  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buf = ""
  let eventName = "message"
  let dataLines: string[] = []
  let finalResult: WikiCompileResult | undefined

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
      onProgress?.(parsed as unknown as WikiCompileProgressEvent)
    } else if (currentEvent === "done") {
      finalResult =
        (parsed.result as WikiCompileResult | undefined) ?? (parsed as unknown as WikiCompileResult)
    } else if (currentEvent === "cancelled") {
      const partial = parsed.result as WikiCompileResult | undefined
      const msg = typeof parsed.message === "string" ? parsed.message : "Wiki compile cancelled by user"
      throw new WikiCompileCancelledError(msg, partial)
    } else if (currentEvent === "error") {
      const msg = typeof parsed.error === "string" ? parsed.error : "Wiki compile failed"
      throw new Error(msg)
    }
  }

  try {
    while (true) {
      if (signal?.aborted) throw new WikiCompileCancelledError()
      const { done, value } = await reader.read()
      if (done) break
      buf += decoder.decode(value, { stream: true })
      const lines = buf.split(/\r?\n/)
      buf = lines.pop() ?? ""
      for (const line of lines) {
        if (line.startsWith(":")) continue
        if (line.startsWith("event:")) eventName = line.slice(6).trim()
        else if (line.startsWith("data:")) dataLines.push(line.slice(5).trim())
        else if (line === "") flushFrame()
      }
    }
    if (dataLines.length > 0) flushFrame()
    if (signal?.aborted) throw new WikiCompileCancelledError()
  } catch (err) {
    if (signal?.aborted || (err instanceof Error && err.name === "AbortError")) {
      throw new WikiCompileCancelledError()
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

  if (!finalResult) {
    throw new Error("Wiki compile stream ended without a final result")
  }
  return finalResult
}

export class HttpKnowledgeV3Client implements KnowledgeV3ApiClient {
  private readonly getConnection: () => KnowledgeHttpConnection | null
  private readonly fetchImpl: typeof fetch

  constructor(options: HttpKnowledgeV3ClientOptions) {
    this.getConnection = options.getConnection
    this.fetchImpl = options.fetchImpl ?? fetch
  }

  private requireConnection(): KnowledgeHttpConnection {
    const conn = this.getConnection()
    if (!conn || !conn.baseUrl) {
      throw new Error("AI4J daemon is not connected")
    }
    return { ...conn, baseUrl: conn.baseUrl.replace(/\/+$/, "") }
  }

  private buildHeaders(
    conn: KnowledgeHttpConnection,
    extra: Record<string, string> = {},
  ): Record<string, string> {
    const headers: Record<string, string> = {
      "X-AI4J-Workspace-Utf8": encodeURIComponent(conn.workspace),
      ...extra,
    }
    if (isIso88591(conn.workspace)) {
      headers["X-AI4J-Workspace"] = conn.workspace
    }
    if (conn.token) {
      headers["Authorization"] = `Bearer ${conn.token}`
      headers["X-AI4J-Token"] = conn.token
    }
    return headers
  }

  private async requestJson<T>(
    method: "GET" | "POST" | "PUT" | "PATCH",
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
    const text = await res.text()
    const parsed = text ? (JSON.parse(text) as Record<string, unknown>) : {}
    if (!res.ok) {
      const msg = typeof parsed.error === "string" ? parsed.error : `HTTP ${res.status}`
      const err = new Error(msg) as Error & { status?: number }
      err.status = res.status
      throw err
    }
    return parsed as unknown as T
  }

  getWikiIndex(datasetId: string): Promise<WikiIndexResponse> {
    return this.requestJson("GET", `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/wiki/index`)
  }

  listWikiPages(datasetId: string): Promise<WikiPagesListResponse> {
    return this.requestJson("GET", `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/wiki/pages`)
  }

  getWikiPage(datasetId: string, slug: string, includeNeighbors = true): Promise<WikiPageDetail> {
    const qs = includeNeighbors ? "?includeNeighbors=true" : "?includeNeighbors=false"
    return this.requestJson(
      "GET",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/wiki/pages/${encodeURIComponent(slug)}${qs}`,
    )
  }

  estimateWikiCompile(datasetId: string, incremental = true): Promise<WikiCompileEstimate> {
    return this.requestJson(
      "POST",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/wiki/estimate`,
      { incremental },
    )
  }

  async compileWiki(
    datasetId: string,
    req: WikiCompileRequest = {},
    opts: WikiCompileOptions = {},
  ): Promise<WikiCompileResult> {
    const conn = this.requireConnection()
    let res: Response
    try {
      res = await loopbackFetch(
        this.fetchImpl,
        `${conn.baseUrl}/api/knowledge/datasets/${encodeURIComponent(datasetId)}/wiki/compile?stream=true`,
        {
          method: "POST",
          headers: this.buildHeaders(conn, {
            Accept: "text/event-stream",
            "Content-Type": "application/json; charset=UTF-8",
          }),
          body: JSON.stringify({
            incremental: req.incremental !== false,
            ...(req.language ? { language: req.language } : {}),
          }),
          signal: opts.signal,
        },
      )
    } catch (err) {
      if (opts.signal?.aborted || (err instanceof Error && err.name === "AbortError")) {
        throw new WikiCompileCancelledError()
      }
      throw err
    }
    if (!res.ok) {
      const text = await res.text()
      let msg = `HTTP ${res.status}`
      try {
        const parsed = JSON.parse(text) as { error?: string }
        if (parsed.error) msg = parsed.error
      } catch {
        // ignore parse failure
      }
      throw new Error(msg)
    }
    return consumeWikiCompileSseStream(res, opts.onProgress, opts.signal)
  }

  cancelWikiCompile(
    datasetId: string,
    runId: string,
  ): Promise<{ datasetId: string; runId: string; cancelled: boolean }> {
    return this.requestJson(
      "POST",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/wiki/${encodeURIComponent(runId)}/cancel`,
      {},
    )
  }

  syncWikiMirror(datasetId: string, wikiMirrorDir?: string): Promise<WikiMirrorSyncResult> {
    return this.requestJson(
      "POST",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/wiki/mirror/sync`,
      wikiMirrorDir ? { wikiMirrorDir } : {},
    )
  }

  discoverModels(): Promise<KnowledgeModelsDiscoverResponse> {
    return this.requestJson("GET", "/api/knowledge/models/discover")
  }

  applyModels(req: KnowledgeModelsApplyRequest): Promise<KnowledgeModelsApplyResponse> {
    return this.requestJson("POST", "/api/knowledge/models/apply", req)
  }

  updateDataset(
    datasetId: string,
    req: UpdateKnowledgeDatasetV3Request,
  ): Promise<KnowledgeDatasetView> {
    return this.requestJson(
      "PATCH",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}`,
      req,
    )
  }
}

export function resolveKnowledgeV3Client(
  kbApi: KnowledgeApiClient | null | undefined,
  opts: {
    override?: KnowledgeV3ApiClient | null
    demoOptions?: DemoKnowledgeV3Options
  } = {},
): KnowledgeV3ApiClient {
  if (opts.override) return opts.override
  if (kbApi?.getHttpConnection) {
    return new HttpKnowledgeV3Client({
      getConnection: () => kbApi.getHttpConnection!(),
      fetchImpl: kbApi.getFetchImpl?.(),
    })
  }
  return createDemoKnowledgeV3Client(opts.demoOptions)
}

import type { KnowledgeApiClient, KnowledgeHttpConnection } from "../client/knowledgeClient.js"
import { createDemoKnowledgeV2Client, type DemoKnowledgeV2Options } from "./kbV2DemoClient.js"
import {
  AutoTuneCancelledError,
  type ApplyTuneRequest,
  type ApplyTuneResponse,
  type AutoTuneEstimate,
  type AutoTuneProgressEvent,
  type AutoTuneReport,
  type AutoTuneRequest,
  type DistillCommitRequest,
  type DistillCommitResponse,
  type DistillPreviewRequest,
  type DistillPreviewResponse,
  type EvalDatasetRecord,
  type EvalDatasetSaveRequest,
  type GenerateEvalRequest,
  type GenerateEvalResult,
  type KnowledgeV2ApiClient,
  type LastAutoTuneResponse,
  type McpConfigPayload,
  type RunAutoTuneOptions,
} from "./kbV2Types.js"

export * from "./kbV2Types.js"
export { createDemoKnowledgeV2Client, type DemoKnowledgeV2Options }

export interface HttpKnowledgeV2ClientOptions {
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

export async function consumeAutoTuneSseStream(
  res: Response,
  onProgress?: (ev: AutoTuneProgressEvent) => void,
  signal?: AbortSignal,
): Promise<AutoTuneReport> {
  const ct = (res.headers.get("content-type") ?? "").toLowerCase()
  if (!ct.includes("text/event-stream") || !res.body) {
    const text = await res.text()
    const parsed = text ? (JSON.parse(text) as Record<string, unknown>) : {}
    if (!res.ok) {
      throw new Error(typeof parsed.error === "string" ? parsed.error : `HTTP ${res.status}`)
    }
    return (parsed.result as AutoTuneReport | undefined) ?? (parsed as unknown as AutoTuneReport)
  }

  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buf = ""
  let eventName = "message"
  let dataLines: string[] = []
  let finalReport: AutoTuneReport | undefined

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
      onProgress?.(parsed as unknown as AutoTuneProgressEvent)
    } else if (currentEvent === "done") {
      finalReport = (parsed.result as AutoTuneReport | undefined) ?? (parsed as unknown as AutoTuneReport)
    } else if (currentEvent === "cancelled") {
      const msg = typeof parsed.message === "string" ? parsed.message : "Auto-tune cancelled by user"
      throw new AutoTuneCancelledError(msg)
    } else if (currentEvent === "error") {
      const msg = typeof parsed.error === "string" ? parsed.error : "Auto-tune failed"
      throw new Error(msg)
    }
  }

  try {
    while (true) {
      if (signal?.aborted) throw new AutoTuneCancelledError()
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
    if (signal?.aborted) throw new AutoTuneCancelledError()
  } catch (err) {
    if (signal?.aborted || (err instanceof Error && err.name === "AbortError")) {
      throw new AutoTuneCancelledError()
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

  if (!finalReport) {
    throw new Error("Auto-tune stream ended without a final report")
  }
  return finalReport
}

export class HttpKnowledgeV2Client implements KnowledgeV2ApiClient {
  private readonly getConnection: () => KnowledgeHttpConnection | null
  private readonly fetchImpl: typeof fetch

  constructor(options: HttpKnowledgeV2ClientOptions) {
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
    method: "GET" | "POST" | "PUT",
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

  getEvalDataset(datasetId: string): Promise<EvalDatasetRecord> {
    return this.requestJson("GET", `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/eval-dataset`)
  }

  saveEvalDataset(datasetId: string, req: EvalDatasetSaveRequest): Promise<EvalDatasetRecord> {
    return this.requestJson("PUT", `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/eval-dataset`, req)
  }

  generateEvalDataset(datasetId: string, req: GenerateEvalRequest = {}): Promise<GenerateEvalResult> {
    return this.requestJson(
      "POST",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/eval-dataset/generate`,
      req,
    )
  }

  getLastAutoTune(datasetId: string): Promise<LastAutoTuneResponse> {
    return this.requestJson("GET", `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/auto-tune/last`)
  }

  estimateAutoTune(datasetId: string, req: AutoTuneRequest): Promise<AutoTuneEstimate> {
    return this.requestJson(
      "POST",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/auto-tune/estimate`,
      req,
    )
  }

  async runAutoTune(
    datasetId: string,
    req: AutoTuneRequest,
    opts: RunAutoTuneOptions = {},
  ): Promise<AutoTuneReport> {
    const conn = this.requireConnection()
    let res: Response
    try {
      res = await loopbackFetch(
        this.fetchImpl,
        `${conn.baseUrl}/api/knowledge/datasets/${encodeURIComponent(datasetId)}/auto-tune?stream=true`,
        {
          method: "POST",
          headers: this.buildHeaders(conn, {
            Accept: "text/event-stream",
            "Content-Type": "application/json; charset=UTF-8",
          }),
          body: JSON.stringify(req),
          signal: opts.signal,
        },
      )
    } catch (err) {
      if (opts.signal?.aborted || (err instanceof Error && err.name === "AbortError")) {
        throw new AutoTuneCancelledError()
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
        // ignore parse failures
      }
      throw new Error(msg)
    }
    return consumeAutoTuneSseStream(res, opts.onProgress, opts.signal)
  }

  cancelAutoTune(
    datasetId: string,
    runId: string,
  ): Promise<{ datasetId: string; runId: string; cancelled: boolean }> {
    return this.requestJson(
      "POST",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/auto-tune/${encodeURIComponent(runId)}/cancel`,
      {},
    )
  }

  applyAutoTune(datasetId: string, req: ApplyTuneRequest): Promise<ApplyTuneResponse> {
    return this.requestJson(
      "POST",
      `/api/knowledge/datasets/${encodeURIComponent(datasetId)}/auto-tune/apply`,
      req,
    )
  }

  previewDistill(req: DistillPreviewRequest): Promise<DistillPreviewResponse> {
    return this.requestJson("POST", "/api/knowledge/distill/preview", req)
  }

  commitDistill(req: DistillCommitRequest): Promise<DistillCommitResponse> {
    return this.requestJson("POST", "/api/knowledge/distill/commit", req)
  }

  getMcpConfig(opts: { sessionId?: string | null } = {}): Promise<McpConfigPayload> {
    const sid = opts.sessionId?.trim()
    const qs = sid && sid !== "_default" ? `?sessionId=${encodeURIComponent(sid)}` : ""
    return this.requestJson("GET", `/api/knowledge/mcp/config${qs}`)
  }
}

export function resolveKnowledgeV2Client(
  kbApi: KnowledgeApiClient | null | undefined,
  opts: {
    override?: KnowledgeV2ApiClient | null
    demoOptions?: DemoKnowledgeV2Options
  } = {},
): KnowledgeV2ApiClient {
  if (opts.override) return opts.override
  if (kbApi?.getHttpConnection) {
    return new HttpKnowledgeV2Client({
      getConnection: () => kbApi.getHttpConnection!(),
      fetchImpl: kbApi.getFetchImpl?.(),
    })
  }
  return createDemoKnowledgeV2Client(opts.demoOptions)
}

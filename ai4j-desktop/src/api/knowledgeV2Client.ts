import type { DesktopDaemonClient } from "./client"
import { buildStreamHeaders, type KnowledgeHttpClient } from "./knowledgeClient"
import { appendWorkspaceQuery } from "./workspaceTransport"
import type {
  ApplyTuneRequest,
  ApplyTuneResponse,
  AutoTuneCancelResponse,
  AutoTuneEstimate,
  AutoTuneLastReportResponse,
  AutoTuneProgressEvent,
  AutoTuneReport,
  AutoTuneRequest,
  AutoTuneStreamResult,
  DistillCommitRequest,
  DistillCommitResponse,
  DistillPreviewRequest,
  DistillPreviewResponse,
  EvalDatasetRecord,
  EvalDatasetSaveRequest,
  GenerateEvalRequest,
  GenerateEvalResult,
  McpClientConfigPayload,
} from "../types/knowledgeV2"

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
    // keep raw body text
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
 * Streams `POST /knowledge/datasets/{id}/auto-tune?stream=true` using `buildStreamHeaders`
 * (which exclusively propagates `client.getAuthToken()`, never leaking localStorage device tokens).
 * Parses backend SSE event frames: `progress`, `done`, `cancelled`, and `error`.
 */
async function readAutoTuneSseStream(
  client: KnowledgeHttpClient,
  datasetId: string,
  req: AutoTuneRequest,
  onProgress?: (ev: AutoTuneProgressEvent) => void,
  signal?: AbortSignal,
): Promise<AutoTuneStreamResult> {
  const { baseUrl } = client.getTarget()
  const path = `/knowledge/datasets/${enc(datasetId)}/auto-tune?stream=true`
  const url = appendWorkspaceQuery(`${baseUrl}${path}`, client.getWorkspace())

  let completedReport: AutoTuneReport | null = null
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
        onProgress?.(parsed as unknown as AutoTuneProgressEvent)
      } else if (eventName === "done") {
        const resultObj =
          parsed && typeof parsed.result === "object" && parsed.result !== null
            ? (parsed.result as AutoTuneReport)
            : (parsed as unknown as AutoTuneReport)
        completedReport = resultObj
      } else if (eventName === "cancelled") {
        cancelledMsg =
          typeof parsed.message === "string" && parsed.message.trim()
            ? parsed.message.trim()
            : "Auto-tune cancelled"
      } else if (eventName === "error") {
        streamError = typeof parsed.error === "string" ? parsed.error : rawData
      }
    } catch {
      if (eventName === "error") {
        streamError = rawData
      }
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
      const parsed = (text.trim() ? JSON.parse(text) : {}) as AutoTuneReport
      return { status: "completed", report: parsed }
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
      return { status: "cancelled", message: "Auto-tune cancelled" }
    }
    throw err
  }

  if (streamError) {
    throw new Error(streamError)
  }
  if (cancelledMsg !== null) {
    return { status: "cancelled", message: cancelledMsg }
  }
  if (!completedReport) {
    if (signal?.aborted) {
      return { status: "cancelled", message: "Auto-tune cancelled" }
    }
    throw new Error("Auto-tune stream ended before returning a comparison report")
  }
  return { status: "completed", report: completedReport }
}

export class KnowledgeV2ApiClient {
  private readonly client: KnowledgeHttpClient

  constructor(client: DesktopDaemonClient | KnowledgeHttpClient) {
    this.client = client
  }

  // ---- Golden Eval Dataset ----

  getEvalDataset(datasetId: string): Promise<EvalDatasetRecord> {
    return this.client.request<EvalDatasetRecord>(
      "GET",
      `/knowledge/datasets/${enc(datasetId)}/eval-dataset`,
    )
  }

  saveEvalDataset(datasetId: string, req: EvalDatasetSaveRequest): Promise<EvalDatasetRecord> {
    return this.client.request<EvalDatasetRecord>(
      "PUT",
      `/knowledge/datasets/${enc(datasetId)}/eval-dataset`,
      req,
    )
  }

  generateEvalDataset(
    datasetId: string,
    req: GenerateEvalRequest = {},
  ): Promise<GenerateEvalResult> {
    return this.client.request<GenerateEvalResult>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/eval-dataset/generate`,
      req,
    )
  }

  // ---- Two-Tier AI Auto-Tune ----

  getLastAutoTuneReport(datasetId: string): Promise<AutoTuneLastReportResponse> {
    return this.client.request<AutoTuneLastReportResponse>(
      "GET",
      `/knowledge/datasets/${enc(datasetId)}/auto-tune/last`,
    )
  }

  estimateAutoTune(datasetId: string, req: AutoTuneRequest = {}): Promise<AutoTuneEstimate> {
    return this.client.request<AutoTuneEstimate>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/auto-tune/estimate`,
      req,
    )
  }

  runAutoTuneStream(
    datasetId: string,
    req: AutoTuneRequest = {},
    onProgress?: (ev: AutoTuneProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<AutoTuneStreamResult> {
    return readAutoTuneSseStream(this.client, datasetId, req, onProgress, signal)
  }

  cancelAutoTune(datasetId: string, runId: string): Promise<AutoTuneCancelResponse> {
    return this.client.request<AutoTuneCancelResponse>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/auto-tune/${enc(runId)}/cancel`,
      {},
    )
  }

  applyAutoTune(datasetId: string, req: ApplyTuneRequest = {}): Promise<ApplyTuneResponse> {
    return this.client.request<ApplyTuneResponse>(
      "POST",
      `/knowledge/datasets/${enc(datasetId)}/auto-tune/apply`,
      req,
    )
  }

  // ---- Session-Level Knowledge Distillation ----

  previewDistill(req: DistillPreviewRequest): Promise<DistillPreviewResponse> {
    return this.client.request<DistillPreviewResponse>("POST", "/knowledge/distill/preview", req)
  }

  commitDistill(req: DistillCommitRequest): Promise<DistillCommitResponse> {
    return this.client.request<DistillCommitResponse>("POST", "/knowledge/distill/commit", req)
  }

  // ---- Local Read-Only MCP Config ----

  getMcpConfig(sessionId?: string | null): Promise<McpClientConfigPayload> {
    const trimmed = sessionId?.trim()
    const qs = trimmed ? `?sessionId=${enc(trimmed)}` : ""
    return this.client.request<McpClientConfigPayload>("GET", `/knowledge/mcp/config${qs}`)
  }
}

export function createKnowledgeV2Client(client: DesktopDaemonClient): KnowledgeV2ApiClient {
  return new KnowledgeV2ApiClient(client)
}

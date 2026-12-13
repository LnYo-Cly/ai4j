import type * as V2 from "../types/knowledgeV2"
import type { DesktopDaemonClient } from "./client"
import { buildQuery, enc } from "./http"
import type { KnowledgeHttpClient } from "./knowledgeClient"
import { runCancellableSsePost } from "./knowledgeSse"

export type DistillTargetScope = "PERSONAL" | "PROJECT" | "TEAM"

export interface DistillRedactedItem {
  category: string
  originalMasked: string
  replacement: string
  field: string
}

export type W11DistillPreviewResponse = V2.DistillPreviewResponse & {
  redactedItems?: DistillRedactedItem[]
  autoActivateDecision?: boolean
  effectType?: "REFERENCE_EVIDENCE_ONLY" | string
}

export type W11DistillCommitRequest = V2.DistillCommitRequest & {
  targetScope?: DistillTargetScope
  sourceScope?: string
  confirmed?: boolean
}

export type W11DistillCommitResponse = V2.DistillCommitResponse & {
  targetScope?: DistillTargetScope | string
  autoActivateDecision?: boolean
  decisionCreated?: boolean
  effectType?: "REFERENCE_EVIDENCE_ONLY" | string
}

export class KnowledgeV2ApiClient {
  private readonly client: KnowledgeHttpClient

  constructor(client: DesktopDaemonClient | KnowledgeHttpClient) {
    this.client = client
  }

  getEvalDataset = (datasetId: string): Promise<V2.EvalDatasetRecord> =>
    this.client.request("GET", `/knowledge/datasets/${enc(datasetId)}/eval-dataset`)
  saveEvalDataset = (datasetId: string, req: V2.EvalDatasetSaveRequest): Promise<V2.EvalDatasetRecord> =>
    this.client.request("PUT", `/knowledge/datasets/${enc(datasetId)}/eval-dataset`, req)
  generateEvalDataset = (datasetId: string, req: V2.GenerateEvalRequest = {}): Promise<V2.GenerateEvalResult> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/eval-dataset/generate`, req)
  getLastAutoTuneReport = (datasetId: string): Promise<V2.AutoTuneLastReportResponse> =>
    this.client.request("GET", `/knowledge/datasets/${enc(datasetId)}/auto-tune/last`)
  estimateAutoTune = (datasetId: string, req: V2.AutoTuneRequest = {}): Promise<V2.AutoTuneEstimate> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/auto-tune/estimate`, req)

  async runAutoTuneStream(
    datasetId: string,
    req: V2.AutoTuneRequest = {},
    onProgress?: (ev: V2.AutoTuneProgressEvent) => void,
    signal?: AbortSignal,
  ): Promise<V2.AutoTuneStreamResult> {
    const res = await runCancellableSsePost<V2.AutoTuneReport, V2.AutoTuneProgressEvent>(
      this.client,
      `/knowledge/datasets/${enc(datasetId)}/auto-tune`,
      {
        body: req,
        unwrapDoneResult: true,
        cancelMessage: "Auto-tune cancelled",
        missingDoneMessage: "Auto-tune stream ended before returning a comparison report",
        onProgress,
        signal,
      },
    )
    return res.status === "completed" ? { status: "completed", report: res.data } : { status: "cancelled", message: res.message }
  }

  cancelAutoTune = (datasetId: string, runId: string): Promise<V2.AutoTuneCancelResponse> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/auto-tune/${enc(runId)}/cancel`, {})
  applyAutoTune = (datasetId: string, req: V2.ApplyTuneRequest = {}): Promise<V2.ApplyTuneResponse> =>
    this.client.request("POST", `/knowledge/datasets/${enc(datasetId)}/auto-tune/apply`, req)
  previewDistill = (req: V2.DistillPreviewRequest): Promise<W11DistillPreviewResponse> =>
    this.client.request("POST", "/knowledge/distill/preview", req)
  commitDistill = (req: W11DistillCommitRequest): Promise<W11DistillCommitResponse> =>
    this.client.request("POST", "/knowledge/distill/commit", req)
  getMcpConfig = (sessionId?: string | null): Promise<V2.McpClientConfigPayload> =>
    this.client.request("GET", `/knowledge/mcp/config${buildQuery({ sessionId: sessionId?.trim() || undefined })}`)
}

export const createKnowledgeV2Client = (client: DesktopDaemonClient): KnowledgeV2ApiClient => new KnowledgeV2ApiClient(client)

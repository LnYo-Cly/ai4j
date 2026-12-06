import type { KnowledgeDatasetView, RagPipelineProfile } from "../client/knowledgeClient.js"

export type TuneModalPhase =
  | "loading"
  | "ready"
  | "running"
  | "report"
  | "confirm_reindex"
  | "applying"
  | "error"

export interface TuneModalState {
  dataset: KnowledgeDatasetView
  mode: TuneMode
  useLlmJudge: boolean
  generateQa: boolean
  phase: TuneModalPhase
  evalDataset: EvalDatasetRecord | null
  estimate: AutoTuneEstimate | null
  progress: AutoTuneProgressEvent | null
  report: AutoTuneReport | null
  selectedVariantIdx: number
  pendingApplyVariant: VariantOutcome | null
  pendingApplySaved: boolean
  applyResult: ApplyTuneResponse | null
  statusMsg: string | null
  statusError: boolean
}

export interface DistillModalState {
  dataset: KnowledgeDatasetView
  preview: DistillPreviewResponse
  candidates: DistillCandidateView[]
  selectedIdx: number
  mergeToWiki: boolean
  committing: boolean
  statusMsg: string | null
  statusError: boolean
}

export type TuneMode = "FAST_RETRIEVAL" | "DEEP_PIPELINE"
export type ConflictStatus = "NONE" | "DUPLICATE" | "CONFLICT"

export interface EvalCaseView {
  caseId?: string
  query: string
  dataset?: string
  expectedDocIds?: string[]
  expectedChunkIds?: string[]
  targetEntities?: string[]
  referenceAnswer?: string | null
  mustContain?: string[]
  mustNotContain?: string[]
  tags?: string[]
  difficulty?: string
  metadata?: Record<string, unknown>
}

export interface EvalDatasetRecord {
  datasetId: string
  name: string
  version: string
  description?: string | null
  cases: EvalCaseView[]
  updatedAt: number
}

export interface EvalDatasetSaveRequest {
  name?: string
  version?: string
  description?: string | null
  cases: EvalCaseView[]
}

export interface GenerateEvalRequest {
  maxCases?: number
  overwrite?: boolean
}

export interface GenerateEvalResult {
  datasetId: string
  generatedCount: number
  totalCases: number
  overwritten: boolean
  sampledChunkCount: number
  modelUsed?: string | null
  evalDataset: EvalDatasetRecord
}

export interface AutoTuneRequest {
  mode?: TuneMode
  useLlmJudge?: boolean
  autoGenerateEvalIfEmpty?: boolean
  maxVariants?: number
  locale?: string
}

export interface AutoTuneEstimate {
  datasetId: string
  datasetName: string
  mode: TuneMode
  useLlmJudge: boolean
  caseCount: number
  documentCount: number
  variantCount: number
  reindexedVariantCount: number
  estimatedEmbeddingCalls: number
  estimatedLlmCalls: number
  estimatedJudgeCalls: number
  embeddingConfigured: boolean
  rerankerConfigured: boolean
  llmConfigured: boolean
  restrictedToLexicalOnly: boolean
  candidateVariantNames: string[]
  warnings: string[]
}

export interface AutoTuneProgressEvent {
  runId: string
  datasetId: string
  mode: TuneMode
  stage: string
  variantName?: string | null
  variantIndex: number
  totalVariants: number
  completedCases: number
  totalCases: number
  percent: number
  message: string
  timestamp?: number
}

export interface VariantMetrics {
  totalCases: number
  passedCases: number
  passRate: number
  avgRecallAtK: number
  avgMrr: number
  avgNdcg: number
  avgPrecisionAtK: number
  crossEntityContaminationRate: number
  avgFaithfulness: number
  avgContextRelevance: number
  avgAnswerRelevance: number
  p50LatencyMs: number
  p95LatencyMs: number
  totalTokens: number
  attributionBreakdown?: Record<string, number>
}

export interface MetricDiff {
  passRateDelta: number
  recallAtKDelta: number
  mrrDelta: number
  ndcgDelta: number
  precisionAtKDelta: number
  faithfulnessDelta: number
  p50LatencyMsDelta: number
  p95LatencyMsDelta: number
  improvedCount: number
  regressedCount: number
  unchangedCount: number
}

export interface VariantOutcome {
  variantName: string
  label: string
  description?: string | null
  rank: number
  baseline: boolean
  recommended: boolean
  requiresReindex: boolean
  profile: RagPipelineProfile
  metrics: VariantMetrics
  diffVsBaseline?: MetricDiff | null
  attributionExplanation?: string | null
}

export interface AutoTuneReport {
  runId: string
  datasetId: string
  datasetName: string
  mode: TuneMode
  useLlmJudge: boolean
  embeddingConfigured: boolean
  restrictedToLexicalOnly: boolean
  caseCount: number
  variantCount: number
  baselineName: string
  recommendedVariantName: string
  recommendedProfile: RagPipelineProfile
  reindexRequired: boolean
  baselineMetrics: VariantMetrics
  recommendedMetrics: VariantMetrics
  recommendedDiff?: MetricDiff | null
  summaryZh?: string | null
  summaryEn?: string | null
  attributionInsights: string[]
  variants: VariantOutcome[]
  elapsedMs: number
  completedAt: number
}

export interface LastAutoTuneResponse {
  datasetId: string
  hasReport: boolean
  report: AutoTuneReport | null
}

export interface ApplyTuneRequest {
  profile?: RagPipelineProfile
  variantName?: string
}

export interface ApplyTuneResponse {
  datasetId: string
  appliedProfile: RagPipelineProfile
  reindexRequired: boolean
  hotApplied: boolean
  dataset?: KnowledgeDatasetView | null
  message: string
}

export interface DistillConversationTurn {
  role: string
  content: string
  text?: string
  timestamp?: string
}

export interface DistillPreviewRequest {
  sessionId?: string | null
  datasetId: string
  lastNTurns?: number
  maxCandidates?: number
  turns?: DistillConversationTurn[]
}

export interface DistillCandidateView {
  candidateId: string
  title: string
  question: string
  canonicalAnswer: string
  applicabilityEntities: string[]
  layer: string
  confidence?: number | null
  sourceSessionId?: string | null
  version?: string | null
  conflictStatus: ConflictStatus
  conflictScore: number
  matchedDocumentId?: string | null
  matchedDocumentTitle?: string | null
  matchedKnowledgeLayer?: string | null
  matchedSnippet?: string | null
  conflictReason?: string | null
  selected?: boolean
}

export interface DistillPreviewResponse {
  sessionId?: string | null
  datasetId: string
  datasetName: string
  analyzedTurnCount: number
  usedLlm: boolean
  modelUsed?: string | null
  candidates: DistillCandidateView[]
  generatedAt: number
}

export interface DistillCommitRequest {
  datasetId: string
  sourceSessionId?: string | null
  approvedBy?: string
  mergeToWiki?: boolean
  candidates: DistillCandidateView[]
}

export interface CommittedDistillDocument {
  documentId: string
  candidateId: string
  title: string
  layer: string
  version?: string | null
  sourceSessionId?: string | null
  distilledAt: number
  chunkCount: number
}

export interface DistillCommitResponse {
  datasetId: string
  committedCount: number
  skippedCount: number
  wikiMerged?: boolean
  wikiRevision?: number | null
  touchedWikiSlugs?: string[]
  preservedHumanPages?: string[]
  documents: CommittedDistillDocument[]
}

export interface McpToolSummary {
  name: string
  description: string
  readOnly: boolean
}

export interface McpClientConfigEntry {
  cliCommand?: string
  toml?: string
  config: Record<string, unknown>
}

export interface McpConfigPayload {
  serverName: string
  serverVersion: string
  protocolVersion: string
  daemonUrl: string
  endpointUrl: string
  workspace?: string | null
  sessionId?: string | null
  transport: string[]
  readOnly: boolean
  authRequired: boolean
  tokenHeader: string
  tokenEnvVar: string
  urlEnvVar: string
  stdioCommand: string
  stdioArgs: string[]
  tools: McpToolSummary[]
  clients: {
    claudeCode: { http: McpClientConfigEntry; stdio: McpClientConfigEntry }
    codex: { http: McpClientConfigEntry; stdio: McpClientConfigEntry }
    cursor: { http: McpClientConfigEntry; stdio: McpClientConfigEntry }
  }
}

export interface RunAutoTuneOptions {
  onProgress?: (event: AutoTuneProgressEvent) => void
  signal?: AbortSignal
}

export interface KnowledgeV2ApiClient {
  getEvalDataset(datasetId: string): Promise<EvalDatasetRecord>
  saveEvalDataset(datasetId: string, req: EvalDatasetSaveRequest): Promise<EvalDatasetRecord>
  generateEvalDataset(datasetId: string, req?: GenerateEvalRequest): Promise<GenerateEvalResult>
  getLastAutoTune(datasetId: string): Promise<LastAutoTuneResponse>
  estimateAutoTune(datasetId: string, req: AutoTuneRequest): Promise<AutoTuneEstimate>
  runAutoTune(
    datasetId: string,
    req: AutoTuneRequest,
    opts?: RunAutoTuneOptions,
  ): Promise<AutoTuneReport>
  cancelAutoTune(datasetId: string, runId: string): Promise<{ datasetId: string; runId: string; cancelled: boolean }>
  applyAutoTune(datasetId: string, req: ApplyTuneRequest): Promise<ApplyTuneResponse>
  previewDistill(req: DistillPreviewRequest): Promise<DistillPreviewResponse>
  commitDistill(req: DistillCommitRequest): Promise<DistillCommitResponse>
  getMcpConfig(opts?: { sessionId?: string | null }): Promise<McpConfigPayload>
}

export class AutoTuneCancelledError extends Error {
  constructor(message = "Auto-tune cancelled by user") {
    super(message)
    this.name = "AutoTuneCancelledError"
  }
}

export interface PairedDistillExchange {
  user: DistillConversationTurn
  assistants: DistillConversationTurn[]
}

export function pairDistillExchanges(
  turns: ReadonlyArray<DistillConversationTurn>,
  lastNTurns?: number,
): PairedDistillExchange[] {
  const exchanges: PairedDistillExchange[] = []
  let pendingUser: DistillConversationTurn | null = null
  let pendingAssistants: DistillConversationTurn[] = []

  for (const item of turns) {
    if (!item) continue
    const text = typeof item.content === "string" ? item.content.trim() : ""
    if (!text) continue
    const role = typeof item.role === "string" ? item.role.trim().toLowerCase() : ""
    if (role === "user") {
      if (pendingUser && pendingAssistants.length > 0) {
        exchanges.push({ user: pendingUser, assistants: pendingAssistants })
        pendingAssistants = []
      }
      pendingUser = { role: "user", content: text, timestamp: item.timestamp }
    } else if (role === "assistant" && pendingUser) {
      pendingAssistants.push({ role: "assistant", content: text, timestamp: item.timestamp })
    }
  }
  if (pendingUser && pendingAssistants.length > 0) {
    exchanges.push({ user: pendingUser, assistants: pendingAssistants })
  }
  if (lastNTurns && lastNTurns > 0 && exchanges.length > lastNTurns) {
    return exchanges.slice(-lastNTurns)
  }
  return exchanges
}

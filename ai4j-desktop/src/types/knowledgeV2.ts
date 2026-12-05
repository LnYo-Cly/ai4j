import type { DatasetView, RagPipelineProfile } from "./knowledge"

// ---------------------------------------------------------------------------
// Golden Evaluation Dataset (KnowledgeEvalDatasetStore.java + EvalCase.java)
// ---------------------------------------------------------------------------

export interface EvalCaseItem {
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
  difficulty?: "easy" | "medium" | "hard" | string
  metadata?: Record<string, unknown>
}

export interface EvalDatasetRecord {
  datasetId: string
  name: string
  version: string
  description?: string | null
  cases: EvalCaseItem[]
  updatedAt: number
}

export interface EvalDatasetSaveRequest {
  name?: string
  version?: string
  description?: string | null
  cases: EvalCaseItem[]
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

// ---------------------------------------------------------------------------
// Two-Tier AI Auto-Tuning (KnowledgeAutoTuneModels.java)
// ---------------------------------------------------------------------------

export type TuneMode = "FAST_RETRIEVAL" | "DEEP_PIPELINE"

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
  runId?: string
  datasetId?: string
  mode?: TuneMode
  stage: string
  variantName?: string | null
  variantIndex: number
  totalVariants: number
  completedCases: number
  totalCases: number
  percent: number
  message?: string | null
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
  attributionBreakdown: Record<string, number>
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
  label?: string | null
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
  baselineMetrics?: VariantMetrics | null
  recommendedMetrics?: VariantMetrics | null
  recommendedDiff?: MetricDiff | null
  summaryZh?: string | null
  summaryEn?: string | null
  attributionInsights: string[]
  variants: VariantOutcome[]
  elapsedMs: number
  completedAt: number
}

export interface AutoTuneLastReportResponse {
  datasetId: string
  hasReport: boolean
  report: AutoTuneReport | null
}

export interface AutoTuneCancelResponse {
  datasetId: string
  runId: string
  cancelled: boolean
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
  dataset?: DatasetView | null
  message?: string | null
}

export type AutoTuneStreamResult =
  | { status: "completed"; report: AutoTuneReport }
  | { status: "cancelled"; message?: string }

// ---------------------------------------------------------------------------
// Session-Level Knowledge Distillation (KnowledgeDistillModels.java)
// ---------------------------------------------------------------------------

export type ConflictStatus = "NONE" | "DUPLICATE" | "CONFLICT"

export type DistillLayer = "EXPERIENCE" | "VERIFIED_QA"

export interface DistillConversationTurn {
  role: "user" | "assistant" | string
  content: string
  text?: string
  timestamp?: string
}

export interface DistillPreviewRequest {
  sessionId?: string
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
  layer: DistillLayer | string
  confidence?: number | null
  sourceSessionId?: string | null
  version: string
  conflictStatus: ConflictStatus
  conflictScore: number
  matchedDocumentId?: string | null
  matchedDocumentTitle?: string | null
  matchedKnowledgeLayer?: string | null
  matchedSnippet?: string | null
  conflictReason?: string | null
  selected: boolean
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
  sourceSessionId?: string
  approvedBy?: string
  mergeToWiki?: boolean
  candidates: DistillCandidateView[]
}

export interface CommittedDocument {
  documentId: string
  candidateId: string
  title: string
  layer: string
  version: string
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
  documents: CommittedDocument[]
}

// ---------------------------------------------------------------------------
// Local Read-Only MCP Config (KnowledgeMcpConfigSupport.java)
// ---------------------------------------------------------------------------

export interface McpToolSummary {
  name: string
  description: string
  readOnly: boolean
}

export interface McpClientTransportConfig {
  cliCommand?: string
  toml?: string
  config: Record<string, unknown>
}

export interface McpClientDualTransport {
  http: McpClientTransportConfig
  stdio: McpClientTransportConfig
}

export interface McpClientConfigPayload {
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
    claudeCode: McpClientDualTransport
    codex: McpClientDualTransport
    cursor: McpClientDualTransport
  }
}

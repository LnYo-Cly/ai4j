import type { KnowledgeDatasetView, RagPipelineProfile } from "../client/knowledgeClient.js"
import { isDatasetReadOnly } from "./kbFormat.js"
import {
  AutoTuneCancelledError,
  pairDistillExchanges,
  type ApplyTuneRequest,
  type ApplyTuneResponse,
  type AutoTuneEstimate,
  type AutoTuneReport,
  type AutoTuneRequest,
  type CommittedDistillDocument,
  type DistillCandidateView,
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
  type MetricDiff,
  type RunAutoTuneOptions,
  type TuneMode,
  type VariantMetrics,
  type VariantOutcome,
} from "./kbV2Types.js"

export interface DemoKnowledgeV2Options {
  getDatasets?: () => KnowledgeDatasetView[]
  getWorkspacePath?: () => string
  stepDelayMs?: number
}

const BASE_METRICS: VariantMetrics = {
  totalCases: 4,
  passedCases: 3,
  passRate: 0.75,
  avgRecallAtK: 0.72,
  avgMrr: 0.68,
  avgNdcg: 0.7,
  avgPrecisionAtK: 0.65,
  crossEntityContaminationRate: 0.08,
  avgFaithfulness: 0.84,
  avgContextRelevance: 0.78,
  avgAnswerRelevance: 0.81,
  p50LatencyMs: 24,
  p95LatencyMs: 48,
  totalTokens: 0,
  attributionBreakdown: { RETRIEVAL_MISS: 1 },
}

function makeDiff(m: VariantMetrics): MetricDiff {
  return {
    passRateDelta: Number((m.passRate - BASE_METRICS.passRate).toFixed(3)),
    recallAtKDelta: Number((m.avgRecallAtK - BASE_METRICS.avgRecallAtK).toFixed(3)),
    mrrDelta: Number((m.avgMrr - BASE_METRICS.avgMrr).toFixed(3)),
    ndcgDelta: Number((m.avgNdcg - BASE_METRICS.avgNdcg).toFixed(3)),
    precisionAtKDelta: Number((m.avgPrecisionAtK - BASE_METRICS.avgPrecisionAtK).toFixed(3)),
    faithfulnessDelta: Number((m.avgFaithfulness - BASE_METRICS.avgFaithfulness).toFixed(3)),
    p50LatencyMsDelta: m.p50LatencyMs - BASE_METRICS.p50LatencyMs,
    p95LatencyMsDelta: m.p95LatencyMs - BASE_METRICS.p95LatencyMs,
    improvedCount: m.passedCases > BASE_METRICS.passedCases ? m.passedCases - BASE_METRICS.passedCases : 0,
    regressedCount: 0,
    unchangedCount: BASE_METRICS.passedCases,
  }
}

function buildDemoEvalCases(datasetId: string): EvalDatasetRecord {
  return {
    datasetId,
    name: `${datasetId} Golden Eval`,
    version: "1.0",
    description: "Demo golden QA benchmark cases",
    updatedAt: Date.now(),
    cases: [
      { caseId: "case-1", query: "How does hybrid retrieval fuse BM25 and dense vector scores?", dataset: datasetId, expectedDocIds: ["doc-3"], difficulty: "medium" },
      { caseId: "case-2", query: "How does shadow atomic swap protect live RAG queries during reindex?", dataset: datasetId, expectedDocIds: ["doc-3"], difficulty: "medium" },
      { caseId: "case-3", query: "What headers authenticate local HTTP daemon requests?", dataset: datasetId, expectedDocIds: ["doc-4"], difficulty: "easy" },
      { caseId: "case-4", query: "How do parent-child chunks preserve surrounding context?", dataset: datasetId, expectedDocIds: ["doc-1"], difficulty: "hard" },
    ],
  }
}

function buildDemoVariants(mode: TuneMode, baseProfile: RagPipelineProfile): VariantOutcome[] {
  const baselineOutcome: VariantOutcome = {
    variantName: "baseline",
    label: "Current Baseline",
    description: "Active dataset pipeline profile.",
    rank: 3,
    baseline: true,
    recommended: false,
    requiresReindex: false,
    profile: baseProfile,
    metrics: BASE_METRICS,
    diffVsBaseline: makeDiff(BASE_METRICS),
    attributionExplanation: "1 retrieval miss under baseline topK=5.",
  }

  if (mode === "DEEP_PIPELINE") {
    const m1: VariantMetrics = { ...BASE_METRICS, passedCases: 4, passRate: 1, avgRecallAtK: 0.94, avgMrr: 0.91, avgNdcg: 0.92, avgPrecisionAtK: 0.85, avgFaithfulness: 0.92, p50LatencyMs: 31, p95LatencyMs: 62, attributionBreakdown: {} }
    const m2: VariantMetrics = { ...BASE_METRICS, passedCases: 4, passRate: 0.95, avgRecallAtK: 0.88, avgMrr: 0.84, avgNdcg: 0.85, avgPrecisionAtK: 0.75, avgFaithfulness: 0.88, p50LatencyMs: 28, p95LatencyMs: 55 }
    return [
      {
        variantName: "deep-parent-child-512",
        label: "ParentChild 512 + Hybrid Rerank",
        description: "Isolated shadow index with Parent-Child chunking (512/96) and Hybrid Top6.",
        rank: 1,
        baseline: false,
        recommended: true,
        requiresReindex: true,
        profile: { ...baseProfile, chunker: "PARENT_CHILD", chunkSize: 512, chunkOverlap: 96, retrievalMode: "HYBRID", topK: 6, searchTopK: 18, hybridVectorWeight: 0.65, enableReranker: true },
        metrics: m1,
        diffVsBaseline: makeDiff(m1),
        attributionExplanation: "Eliminated chunk boundary split misses via Parent-Child 512/96.",
      },
      {
        variantName: "deep-markdown-400",
        label: "Markdown 400 + Hybrid Top6",
        description: "Markdown structure chunker (400/64) evaluated on temporary shadow index.",
        rank: 2,
        baseline: false,
        recommended: false,
        requiresReindex: true,
        profile: { ...baseProfile, chunker: "MARKDOWN_STRUCTURE", chunkSize: 400, chunkOverlap: 64, topK: 6 },
        metrics: m2,
        diffVsBaseline: makeDiff(m2),
        attributionExplanation: "Strong section alignment with moderate recall gain.",
      },
      baselineOutcome,
    ]
  }

  const f1: VariantMetrics = { ...BASE_METRICS, passedCases: 4, passRate: 1, avgRecallAtK: 0.89, avgMrr: 0.83, avgNdcg: 0.86, avgPrecisionAtK: 0.78, avgFaithfulness: 0.89, p50LatencyMs: 26, p95LatencyMs: 52, attributionBreakdown: {} }
  const f2: VariantMetrics = { ...BASE_METRICS, passedCases: 4, passRate: 0.9, avgRecallAtK: 0.85, avgMrr: 0.77, avgNdcg: 0.8, avgPrecisionAtK: 0.69, avgFaithfulness: 0.86, p50LatencyMs: 29, p95LatencyMs: 58 }
  return [
    {
      variantName: "fast-hybrid-top8-rerank",
      label: "Hybrid Top8 + Rerank (Hot)",
      description: "Wider recall candidate pool (searchTopK=24, topK=8) with zero reindex.",
      rank: 1,
      baseline: false,
      recommended: true,
      requiresReindex: false,
      profile: { ...baseProfile, topK: 8, searchTopK: 24, hybridVectorWeight: 0.65, enableReranker: true },
      metrics: f1,
      diffVsBaseline: makeDiff(f1),
      attributionExplanation: "Hot-applies retrieval recall improvements with zero index rebuild.",
    },
    {
      variantName: "fast-bm25-top10",
      label: "Wide Recall Top10",
      description: "Increases retrieval breadth without changing index chunks.",
      rank: 2,
      baseline: false,
      recommended: false,
      requiresReindex: false,
      profile: { ...baseProfile, topK: 10, searchTopK: 30 },
      metrics: f2,
      diffVsBaseline: makeDiff(f2),
      attributionExplanation: "Higher recall at slight P95 latency increase.",
    },
    baselineOutcome,
  ]
}

export function createDemoKnowledgeV2Client(opts: DemoKnowledgeV2Options = {}): KnowledgeV2ApiClient {
  const evalStore = new Map<string, EvalDatasetRecord>()
  const lastReports = new Map<string, AutoTuneReport>()
  const cancelledRuns = new Set<string>()
  const delayMs = opts.stepDelayMs ?? 12

  const findDataset = (datasetId: string): KnowledgeDatasetView | undefined =>
    opts.getDatasets?.().find((d) => d.id === datasetId)

  const assertLocalWritable = (datasetId: string, action: string): KnowledgeDatasetView | undefined => {
    const ds = findDataset(datasetId)
    if (ds && (ds.scope === "REMOTE" || isDatasetReadOnly(ds))) {
      throw new Error(`${action} is not supported for REMOTE read-only datasets: ${ds.id}`)
    }
    return ds
  }

  return {
    async getEvalDataset(datasetId: string): Promise<EvalDatasetRecord> {
      const existing = evalStore.get(datasetId)
      if (existing) return { ...existing, cases: [...existing.cases] }
      const seeded = buildDemoEvalCases(datasetId)
      evalStore.set(datasetId, seeded)
      return { ...seeded, cases: [...seeded.cases] }
    },

    async saveEvalDataset(datasetId: string, req: EvalDatasetSaveRequest): Promise<EvalDatasetRecord> {
      assertLocalWritable(datasetId, "Eval dataset update")
      const next: EvalDatasetRecord = {
        datasetId,
        name: req.name?.trim() || `${datasetId} Golden Eval`,
        version: req.version?.trim() || "1.0",
        description: req.description ?? null,
        cases: [...req.cases],
        updatedAt: Date.now(),
      }
      evalStore.set(datasetId, next)
      return next
    },

    async generateEvalDataset(datasetId: string, req: GenerateEvalRequest = {}): Promise<GenerateEvalResult> {
      assertLocalWritable(datasetId, "Eval QA generation")
      const seeded = buildDemoEvalCases(datasetId)
      const maxCases = req.maxCases && req.maxCases > 0 ? Math.min(12, req.maxCases) : seeded.cases.length
      const next: EvalDatasetRecord = { ...seeded, cases: seeded.cases.slice(0, maxCases), updatedAt: Date.now() }
      evalStore.set(datasetId, next)
      return {
        datasetId,
        generatedCount: next.cases.length,
        totalCases: next.cases.length,
        overwritten: Boolean(req.overwrite),
        sampledChunkCount: next.cases.length,
        modelUsed: "demo-synthetic-qa",
        evalDataset: next,
      }
    },

    async getLastAutoTune(datasetId: string): Promise<LastAutoTuneResponse> {
      const report = lastReports.get(datasetId) ?? null
      return { datasetId, hasReport: Boolean(report), report }
    },

    async estimateAutoTune(datasetId: string, req: AutoTuneRequest): Promise<AutoTuneEstimate> {
      const ds = assertLocalWritable(datasetId, "Auto-tune")
      const mode: TuneMode = req.mode === "DEEP_PIPELINE" ? "DEEP_PIPELINE" : "FAST_RETRIEVAL"
      const evalRec = await this.getEvalDataset(datasetId)
      const variants = buildDemoVariants(mode, ds?.profile ?? { topK: 5, retrievalMode: "HYBRID" })
      const reindexed = variants.filter((v) => v.requiresReindex).length
      const judgeCalls = req.useLlmJudge ? variants.length * evalRec.cases.length : 0
      return {
        datasetId,
        datasetName: ds?.name ?? datasetId,
        mode,
        useLlmJudge: Boolean(req.useLlmJudge),
        caseCount: evalRec.cases.length,
        documentCount: ds?.documentCount ?? 4,
        variantCount: variants.length,
        reindexedVariantCount: reindexed,
        estimatedEmbeddingCalls: mode === "DEEP_PIPELINE" ? 24 : 4,
        estimatedLlmCalls: judgeCalls,
        estimatedJudgeCalls: judgeCalls,
        embeddingConfigured: true,
        rerankerConfigured: true,
        llmConfigured: true,
        restrictedToLexicalOnly: false,
        candidateVariantNames: variants.map((v) => v.variantName),
        warnings:
          mode === "DEEP_PIPELINE"
            ? ["Deep mode builds isolated temporary shadow indexes and cleans them up after run."]
            : [],
      }
    },

    async runAutoTune(
      datasetId: string,
      req: AutoTuneRequest,
      runOpts: RunAutoTuneOptions = {},
    ): Promise<AutoTuneReport> {
      const ds = assertLocalWritable(datasetId, "Auto-tune")
      const mode: TuneMode = req.mode === "DEEP_PIPELINE" ? "DEEP_PIPELINE" : "FAST_RETRIEVAL"
      const runId = `tune-demo-${Date.now().toString(36)}`
      const variants = buildDemoVariants(mode, ds?.profile ?? { topK: 5, retrievalMode: "HYBRID" })
      const totalCases = 4

      const checkAbort = () => {
        if (runOpts.signal?.aborted || cancelledRuns.has(runId)) {
          throw new AutoTuneCancelledError(`Auto-tune run cancelled: ${runId}`)
        }
      }

      runOpts.onProgress?.({
        runId, datasetId, mode, stage: "preparing", variantName: null,
        variantIndex: 0, totalVariants: variants.length, completedCases: 0, totalCases,
        percent: 5, message: `Preparing ${mode} run for ${ds?.name ?? datasetId}`,
      })
      for (let i = 0; i < variants.length; i++) {
        if (delayMs > 0) await Bun.sleep(delayMs)
        checkAbort()
        const v = variants[i]
        runOpts.onProgress?.({
          runId, datasetId, mode, stage: v.requiresReindex ? "indexing_variant" : "evaluating",
          variantName: v.variantName, variantIndex: i + 1, totalVariants: variants.length,
          completedCases: totalCases, totalCases,
          percent: Math.min(95, Math.round(((i + 1) / variants.length) * 85) + 8),
          message: `Evaluating ${v.variantName} (${totalCases}/${totalCases})`,
        })
      }
      checkAbort()

      const rec = variants.find((v) => v.recommended) ?? variants[0]
      const base = variants.find((v) => v.baseline) ?? variants[variants.length - 1]
      const gain = ((rec.diffVsBaseline?.recallAtKDelta ?? 0) * 100).toFixed(1)
      const report: AutoTuneReport = {
        runId,
        datasetId,
        datasetName: ds?.name ?? datasetId,
        mode,
        useLlmJudge: Boolean(req.useLlmJudge),
        embeddingConfigured: true,
        restrictedToLexicalOnly: false,
        caseCount: totalCases,
        variantCount: variants.length,
        baselineName: base.variantName,
        recommendedVariantName: rec.variantName,
        recommendedProfile: rec.profile,
        reindexRequired: rec.requiresReindex,
        baselineMetrics: base.metrics,
        recommendedMetrics: rec.metrics,
        recommendedDiff: rec.diffVsBaseline,
        summaryEn: `${rec.label} improved Recall@K by +${gain}% over baseline.`,
        summaryZh: `推荐方案 ${rec.label} 较基线 Recall@K 提升 +${gain}%。`,
        attributionInsights: [
          "RETRIEVAL_MISS dropped from 1 to 0 after expanding candidate pool and hybrid weighting.",
          mode === "DEEP_PIPELINE"
            ? "Parent-Child 512/96 resolved multi-paragraph section boundary splits."
            : "Zero reindex required: retrieval parameters hot-apply immediately.",
        ],
        variants,
        elapsedMs: 42,
        completedAt: Date.now(),
      }
      lastReports.set(datasetId, report)
      runOpts.onProgress?.({
        runId, datasetId, mode, stage: "completed", variantName: rec.variantName,
        variantIndex: variants.length, totalVariants: variants.length,
        completedCases: totalCases, totalCases, percent: 100,
        message: `Auto-tune completed; recommended: ${rec.variantName}`,
      })
      return report
    },

    async cancelAutoTune(datasetId: string, runId: string) {
      cancelledRuns.add(runId)
      return { datasetId, runId, cancelled: true }
    },

    async applyAutoTune(datasetId: string, req: ApplyTuneRequest): Promise<ApplyTuneResponse> {
      const ds = assertLocalWritable(datasetId, "Auto-tune apply")
      const last = lastReports.get(datasetId)
      const chosenVariant = last?.variants.find((v) => v.variantName === req.variantName)
      const profile = req.profile ?? chosenVariant?.profile ?? last?.recommendedProfile ?? { topK: 8 }
      const reindexRequired = Boolean(
        chosenVariant?.requiresReindex ??
          (profile.chunker && ds?.profile?.chunker && profile.chunker !== ds.profile.chunker) ??
          last?.reindexRequired,
      )
      return {
        datasetId,
        appliedProfile: profile,
        reindexRequired,
        hotApplied: !reindexRequired,
        dataset: ds ? { ...ds, profile, reindexRequired } : null,
        message: reindexRequired
          ? "Ingestion/chunking parameters saved; reindexRequired=true. Confirm shadow reindex."
          : "Retrieval parameters hot-applied with zero reindexing cost.",
      }
    },

    async previewDistill(req: DistillPreviewRequest): Promise<DistillPreviewResponse> {
      const ds = assertLocalWritable(req.datasetId, "Knowledge distillation")
      const turns = req.turns ?? []
      if (turns.length === 0) throw new Error("No conversation turns found to distill.")
      const exchanges = pairDistillExchanges(turns, req.lastNTurns)
      if (exchanges.length === 0) {
        throw new Error("No valid user/assistant Q&A exchanges found in the selected turns.")
      }
      const primary = exchanges[0]
      const firstUser = primary.user.content
      const firstAsst = primary.assistants.map((a) => a.content).join("\n\n")

      const candidates: DistillCandidateView[] = [
        {
          candidateId: "kc-demo-1",
          title: firstUser.slice(0, 48).replace(/\s+/g, " ").trim() || "Session Troubleshooting Pattern",
          question: firstUser,
          canonicalAnswer: firstAsst.slice(0, 260),
          applicabilityEntities: ["ai4j-rag", "knowledge-v2"],
          layer: "EXPERIENCE",
          confidence: 0.91,
          sourceSessionId: req.sessionId ?? "demo-session",
          version: "1.0",
          conflictStatus: "NONE",
          conflictScore: 0.12,
          selected: true,
        },
        {
          candidateId: "kc-demo-2",
          title: "Loopback Daemon Auth Header Convention",
          question: "Which header carries the local daemon token?",
          canonicalAnswer: "Send X-AI4J-Token or Authorization: Bearer <token> on loopback requests.",
          applicabilityEntities: ["ai4j-cli", "daemon"],
          layer: "EXPERIENCE",
          confidence: 0.84,
          sourceSessionId: req.sessionId ?? "demo-session",
          version: "1.0",
          conflictStatus: "DUPLICATE",
          conflictScore: 0.86,
          matchedDocumentId: "doc-4",
          matchedDocumentTitle: "daemon-rpc.md",
          matchedKnowledgeLayer: "EXPERIENCE",
          matchedSnippet: "All /api/knowledge/* endpoints verify X-AI4J-Token against the loopback daemon secret.",
          conflictReason: "High lexical & semantic overlap with existing note daemon-rpc.md (0.86).",
          selected: false,
        },
        {
          candidateId: "kc-demo-3",
          title: "Override Official MCP Write Policy",
          question: "Can external MCP clients delete knowledge datasets?",
          canonicalAnswer: "Enable write tools on RagMcpServer for external agents.",
          applicabilityEntities: ["rag-mcp"],
          layer: "EXPERIENCE",
          confidence: 0.72,
          sourceSessionId: req.sessionId ?? "demo-session",
          version: "1.0",
          conflictStatus: "CONFLICT",
          conflictScore: 0.92,
          matchedDocumentId: "doc-3",
          matchedDocumentTitle: "rag-pipeline.md",
          matchedKnowledgeLayer: "OFFICIAL_DOC",
          matchedSnippet: "RagMcpServer strictly exposes 4 read-only tools and forbids write/delete mutations.",
          conflictReason: "Contradicts authoritative OFFICIAL_DOC rag-pipeline.md.",
          selected: true,
        },
      ]

      return {
        sessionId: req.sessionId ?? "demo-session",
        datasetId: req.datasetId,
        datasetName: ds?.name ?? req.datasetId,
        analyzedTurnCount: exchanges.length,
        usedLlm: false,
        modelUsed: null,
        candidates,
        generatedAt: Date.now(),
      }
    },

    async commitDistill(req: DistillCommitRequest): Promise<DistillCommitResponse> {
      assertLocalWritable(req.datasetId, "Knowledge distillation commit")
      const approved = req.candidates.filter((c) => c.selected !== false)
      const now = Date.now()
      const documents: CommittedDistillDocument[] = approved.map((c, idx) => ({
        documentId: `distill-${c.candidateId || `kc-${idx + 1}`}`,
        candidateId: c.candidateId || `kc-${idx + 1}`,
        title: c.title,
        layer: c.layer || "EXPERIENCE",
        version: c.version || "1.0",
        sourceSessionId: c.sourceSessionId ?? req.sourceSessionId ?? null,
        distilledAt: now,
        chunkCount: 1,
      }))
      const mergeToWiki = Boolean(req.mergeToWiki)
      return {
        datasetId: req.datasetId,
        committedCount: documents.length,
        skippedCount: req.candidates.length - approved.length,
        ...(mergeToWiki
          ? {
              wikiMerged: documents.length > 0,
              wikiRevision: 4,
              touchedWikiSlugs: documents.map((d) => d.title.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "") || "distilled-note"),
              preservedHumanPages: [],
            }
          : {}),
        documents,
      }
    },

    async getMcpConfig(mcpOpts = {}): Promise<McpConfigPayload> {
      const daemonUrl = "http://127.0.0.1:41234"
      const workspace = opts.getWorkspacePath?.() ?? process.cwd()
      const encodedWs = encodeURIComponent(workspace)
      const sid = mcpOpts.sessionId && mcpOpts.sessionId !== "_default" ? mcpOpts.sessionId : null
      const endpointUrl = `${daemonUrl}/api/knowledge/mcp?workspace=${encodedWs}${sid ? `&sessionId=${encodeURIComponent(sid)}` : ""}`
      const stdioArgs = ["kb-mcp", "--url", daemonUrl, "--token-env", "AI4J_DAEMON_TOKEN", "--workspace", workspace]
      if (sid) stdioArgs.push("--session-id", sid)

      const httpConfig = {
        mcpServers: {
          "ai4j-knowledge": {
            type: "http",
            url: endpointUrl,
            headers: {
              "X-AI4J-Token": "${AI4J_DAEMON_TOKEN}",
              "X-AI4J-Workspace-Utf8": encodedWs,
              ...(sid ? { "X-AI4J-Session-Id": sid } : {}),
            },
          },
        },
      }
      const stdioConfig = {
        mcpServers: {
          "ai4j-knowledge": {
            command: "ai4j-cli",
            args: stdioArgs,
            env: { AI4J_DAEMON_URL: daemonUrl, AI4J_DAEMON_TOKEN: "${AI4J_DAEMON_TOKEN}" },
          },
        },
      }
      return {
        serverName: "ai4j-knowledge",
        serverVersion: "2.8.2",
        protocolVersion: "2025-03-26",
        daemonUrl,
        endpointUrl,
        workspace,
        sessionId: sid,
        transport: ["http", "stdio"],
        readOnly: true,
        authRequired: true,
        tokenHeader: "X-AI4J-Token",
        tokenEnvVar: "AI4J_DAEMON_TOKEN",
        urlEnvVar: "AI4J_DAEMON_URL",
        stdioCommand: "ai4j-cli",
        stdioArgs,
        tools: [
          { name: "kb_list_datasets", description: "List readable knowledge datasets.", readOnly: true },
          { name: "kb_search", description: "Search datasets and return ranked snippets with [S1] citations.", readOnly: true },
          { name: "kb_grep", description: "Exact or regex grep across full normalized text of knowledge documents.", readOnly: true },
          { name: "kb_get_document", description: "Read normalized document text with offset pagination.", readOnly: true },
          { name: "kb_get_chunk", description: "Read a chunk with coordinates and adjacent neighbor chunks.", readOnly: true },
          { name: "kb_get_index", description: "Read compact Knowledge Wiki INDEX.md and small-corpus digest.", readOnly: true },
          { name: "kb_get_wiki_page", description: "Read a Knowledge Wiki page with [S1] citations and [[wikilink]] neighbors.", readOnly: true },
        ],
        clients: {
          claudeCode: {
            http: { cliCommand: `claude mcp add --transport http ai4j-knowledge "${endpointUrl}" --header "X-AI4J-Token: \${AI4J_DAEMON_TOKEN}"`, config: httpConfig },
            stdio: { cliCommand: `claude mcp add --transport stdio ai4j-knowledge -- ai4j-cli kb-mcp --url ${daemonUrl} --token-env AI4J_DAEMON_TOKEN`, config: stdioConfig },
          },
          codex: {
            http: { toml: `[mcp_servers.ai4j-knowledge]\nurl = "${endpointUrl}"\nhttp_headers = { "X-AI4J-Token" = "\${AI4J_DAEMON_TOKEN}" }\n`, config: httpConfig },
            stdio: { toml: `[mcp_servers.ai4j-knowledge]\ncommand = "ai4j-cli"\nargs = ["kb-mcp", "--url", "${daemonUrl}", "--token-env", "AI4J_DAEMON_TOKEN"]\n`, config: stdioConfig },
          },
          cursor: { http: { config: httpConfig }, stdio: { config: stdioConfig } },
        },
      }
    },
  }
}

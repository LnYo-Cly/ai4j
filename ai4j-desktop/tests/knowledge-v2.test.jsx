import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { DesktopDaemonClient, DEVICE_TOKEN_STORAGE_KEY } from "../src/api/client"
import { KnowledgeV2ApiClient } from "../src/api/knowledgeV2Client"
import { KnowledgeAutoTuneDrawer } from "../src/components/knowledge/KnowledgeAutoTuneDrawer"
import { KnowledgeAutoTuneResults } from "../src/components/knowledge/KnowledgeAutoTuneResults"
import { KnowledgeAutoTuneRunPanel } from "../src/components/knowledge/KnowledgeAutoTuneRunPanel"
import { KnowledgeDistillBody } from "../src/components/knowledge/KnowledgeDistillModal"
import { KnowledgeEvalEditor } from "../src/components/knowledge/KnowledgeEvalEditor"
import { KnowledgeHeaderBar } from "../src/components/knowledge/KnowledgeHeaderBar"
import { KnowledgeMcpBody } from "../src/components/knowledge/KnowledgeMcpModal"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import { viewsKnowledgeV2En } from "../src/i18n/locales/viewsKnowledgeV2En"
import { viewsKnowledgeV2Zh } from "../src/i18n/locales/viewsKnowledgeV2Zh"
import { getPresetDefaultProfile, resolveDrawerModeForDataset } from "../src/lib/knowledgeUtils"
import {
  canAutoTuneDataset,
  chatTurnsToDistillTurns,
  computeProfileDiffEntries,
  filterSelectedDistillCandidates,
  filterWritableDatasets,
  prepareDistillCandidatesForApproval,
  resolveAutoTuneApplyPlan,
} from "../src/lib/knowledgeV2Utils"

function collectLeafKeys(obj, prefix = "") {
  const keys = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) keys.push(...collectLeafKeys(v, next))
    else keys.push(next)
  }
  return keys.sort()
}

function makeMockWindow(bootstrap, initialStorage = {}) {
  const store = new Map(Object.entries(initialStorage))
  return {
    __AI4J_BOOTSTRAP__: bootstrap,
    localStorage: {
      getItem: (k) => (store.has(k) ? store.get(k) : null),
      setItem: (k, v) => { store.set(k, String(v)) },
      removeItem: (k) => { store.delete(k) },
    },
  }
}

function makeSseStream(chunks) {
  const enc = new TextEncoder()
  return new ReadableStream({
    start(ctrl) {
      for (const c of chunks) ctrl.enqueue(enc.encode(c))
      ctrl.close()
    },
  })
}

const makeDummyV2Client = (res = {}) =>
  new KnowledgeV2ApiClient({
    request: async () => res,
    getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
    getWorkspace: () => null,
    getAuthToken: () => "",
  })

const LOCAL_DATASET = {
  id: "kb-arch",
  name: "Architecture Specs",
  scope: "WORKSPACE",
  sourceType: "UPLOAD",
  profile: getPresetDefaultProfile("AUTO_ROUTING"),
  indexedProfile: getPresetDefaultProfile("AUTO_ROUTING"),
  persistToManifest: false,
  autoSync: false,
  readOnly: false,
  reindexRequired: false,
  dirtyCount: 0,
  documentCount: 4,
  chunkCount: 22,
  vectorCount: 22,
  effectiveRetrievalMode: "HYBRID",
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

const REMOTE_DATASET = {
  ...LOCAL_DATASET,
  id: "kb-remote",
  name: "Corp Shared KB",
  scope: "REMOTE",
  sourceType: "REMOTE",
  readOnly: true,
  documentCount: 0,
  chunkCount: 0,
  vectorCount: 0,
  remote: { endpointUrl: "https://rag.corp.internal/api/rag", remoteDataset: "shared", readOnly: true },
}

const METRICS_BASE = {
  totalCases: 6, passedCases: 4, passRate: 0.667, avgRecallAtK: 0.72, avgMrr: 0.61, avgNdcg: 0.65,
  avgPrecisionAtK: 0.55, crossEntityContaminationRate: 0.05, avgFaithfulness: 0, avgContextRelevance: 0,
  avgAnswerRelevance: 0, p50LatencyMs: 28, p95LatencyMs: 55, totalTokens: 0, attributionBreakdown: { LOW_RECALL: 2 },
}

const METRICS_BEST = {
  ...METRICS_BASE, passedCases: 6, passRate: 1.0, avgRecallAtK: 0.94, avgMrr: 0.88, avgNdcg: 0.91,
  avgPrecisionAtK: 0.75, crossEntityContaminationRate: 0, p50LatencyMs: 32, p95LatencyMs: 62,
  attributionBreakdown: { LOW_RECALL: 1, RANKING_DRIFT: 1 },
}

const DIFF_BEST = {
  passRateDelta: 0.333, recallAtKDelta: 0.22, mrrDelta: 0.27, ndcgDelta: 0.26, precisionAtKDelta: 0.2,
  faithfulnessDelta: 0, p50LatencyMsDelta: 4, p95LatencyMsDelta: 7, improvedCount: 2, regressedCount: 0, unchangedCount: 4,
}

const FAST_PROFILE = { ...LOCAL_DATASET.profile, topK: 8, searchTopK: 32, hybridVectorWeight: 0.7, enableReranker: true }

const SAMPLE_REPORT_FAST = {
  runId: "tune-fast-01",
  datasetId: "kb-arch",
  datasetName: "Architecture Specs",
  mode: "FAST_RETRIEVAL",
  useLlmJudge: false,
  embeddingConfigured: true,
  restrictedToLexicalOnly: false,
  caseCount: 6,
  variantCount: 2,
  baselineName: "baseline",
  recommendedVariantName: "hybrid-wide-rerank",
  recommendedProfile: FAST_PROFILE,
  reindexRequired: false,
  baselineMetrics: METRICS_BASE,
  recommendedMetrics: METRICS_BEST,
  recommendedDiff: DIFF_BEST,
  summaryZh: "推荐变体 hybrid-wide-rerank 将 Recall@K 提升 +22.0%，零重建热生效。",
  summaryEn: "Variant hybrid-wide-rerank improves Recall@K by +22.0% with zero reindex.",
  attributionInsights: ["Expanding searchTopK=32 eliminated missed tail hits."],
  variants: [
    {
      variantName: "hybrid-wide-rerank", label: "Hybrid Wide + Rerank", rank: 1, baseline: false,
      recommended: true, requiresReindex: false, profile: FAST_PROFILE, metrics: METRICS_BEST,
      diffVsBaseline: DIFF_BEST, attributionExplanation: "Higher searchTopK recovered missed chunks.",
    },
    {
      variantName: "baseline", label: "Baseline", rank: 2, baseline: true,
      recommended: false, requiresReindex: false, profile: LOCAL_DATASET.profile, metrics: METRICS_BASE,
    },
  ],
  elapsedMs: 412,
  completedAt: 1700000100000,
}

const SAMPLE_MCP_CONFIG = {
  serverName: "ai4j-knowledge",
  serverVersion: "2.8.2",
  protocolVersion: "2025-03-26",
  daemonUrl: "http://127.0.0.1:41234",
  endpointUrl: "http://127.0.0.1:41234/api/knowledge/mcp?workspace=%2Frepo%2Fdemo",
  workspace: "/repo/demo",
  transport: ["http", "stdio"],
  readOnly: true,
  authRequired: true,
  tokenHeader: "X-AI4J-Token",
  tokenEnvVar: "AI4J_DAEMON_TOKEN",
  urlEnvVar: "AI4J_DAEMON_URL",
  stdioCommand: "ai4j-cli",
  stdioArgs: ["kb-mcp", "--url", "http://127.0.0.1:41234", "--token-env", "AI4J_DAEMON_TOKEN"],
  tools: [
    { name: "kb_list_datasets", description: "List readable knowledge datasets.", readOnly: true },
    { name: "kb_search", description: "Search datasets and return [S1] snippets.", readOnly: true },
    { name: "kb_get_document", description: "Read normalized document text with pagination.", readOnly: true },
    { name: "kb_get_chunk", description: "Read target chunk coordinates and neighbors.", readOnly: true },
  ],
  clients: {
    claudeCode: {
      http: {
        cliCommand: 'claude mcp add --transport http ai4j-knowledge "http://127.0.0.1:41234/api/knowledge/mcp" --header "X-AI4J-Token: ${AI4J_DAEMON_TOKEN}"',
        config: { mcpServers: { "ai4j-knowledge": { type: "http", url: "http://127.0.0.1:41234/api/knowledge/mcp" } } },
      },
      stdio: {
        cliCommand: "claude mcp add --transport stdio ai4j-knowledge -- ai4j-cli kb-mcp --url http://127.0.0.1:41234 --token-env AI4J_DAEMON_TOKEN",
        config: { mcpServers: { "ai4j-knowledge": { command: "ai4j-cli", args: ["kb-mcp"] } } },
      },
    },
    codex: {
      http: {
        toml: '[mcp_servers.ai4j-knowledge]\nurl = "http://127.0.0.1:41234/api/knowledge/mcp"\n',
        config: { mcpServers: { "ai4j-knowledge": { type: "http" } } },
      },
      stdio: {
        toml: '[mcp_servers.ai4j-knowledge]\ncommand = "ai4j-cli"\nargs = ["kb-mcp"]\n',
        config: { mcpServers: { "ai4j-knowledge": { command: "ai4j-cli" } } },
      },
    },
    cursor: {
      http: { config: { mcpServers: { "ai4j-knowledge": { type: "http", url: "http://127.0.0.1:41234/api/knowledge/mcp" } } } },
      stdio: { config: { mcpServers: { "ai4j-knowledge": { command: "ai4j-cli", args: ["kb-mcp"] } } } },
    },
  },
}

test("1. KnowledgeV2ApiClient propagates getAuthToken(), blocks localStorage leak on remote targets, and handles SSE + cancel", async () => {
  const origWindow = globalThis.window
  const origFetch = globalThis.fetch
  const captured = []

  globalThis.window = makeMockWindow(
    { baseUrl: "http://127.0.0.1:18100/api", authMode: "cookie" },
    { [DEVICE_TOKEN_STORAGE_KEY]: "local-device-secret-do-not-leak" },
  )

  let sseMode = "done"
  globalThis.fetch = async (url, init) => {
    const u = String(url)
    captured.push({ url: u, method: init?.method || "GET", headers: init?.headers || {} })
    if (u.includes("/auto-tune?stream=true")) {
      const frames =
        sseMode === "done"
          ? [
              `event: progress\ndata: ${JSON.stringify({ runId: "tune-99", stage: "evaluating", variantName: "hybrid", variantIndex: 1, totalVariants: 4, completedCases: 3, totalCases: 6, percent: 50, message: "Halfway" })}\n\n`,
              `event: done\ndata: ${JSON.stringify({ stage: "completed", percent: 100, result: SAMPLE_REPORT_FAST })}\n\n`,
            ]
          : sseMode === "error"
            ? [`event: error\ndata: ${JSON.stringify({ stage: "failed", error: "Eval set empty" })}\n\n`]
            : [`event: cancelled\ndata: ${JSON.stringify({ stage: "cancelled", cancelled: true, message: "Cancelled by operator" })}\n\n`]
      return new Response(makeSseStream(frames), { status: 200, headers: { "content-type": "text/event-stream" } })
    }
    return new Response(JSON.stringify({ datasetId: "kb-arch", runId: "tune-99", cancelled: true }), {
      status: 200,
      headers: { "content-type": "application/json" },
    })
  }

  try {
    const daemon = new DesktopDaemonClient("http://127.0.0.1:18100/api", "boot-token-v2")
    daemon.setWorkspace("/repo/demo")
    const kbV2 = new KnowledgeV2ApiClient(daemon)

    const events = []
    const res = await kbV2.runAutoTuneStream("kb-arch", { mode: "FAST_RETRIEVAL" }, (ev) => events.push(ev))
    expect(res.status).toBe("completed")
    expect(res.status === "completed" && res.report.recommendedVariantName).toBe("hybrid-wide-rerank")
    expect(events[0].runId).toBe("tune-99")
    expect(captured[0].headers.Authorization).toBe("Bearer boot-token-v2")
    expect(captured[0].url).toContain("workspace=%2Frepo%2Fdemo")

    const cancelRes = await kbV2.cancelAutoTune("kb-arch", "tune-99")
    expect(cancelRes.cancelled).toBe(true)
    expect(captured[1].url).toContain("/knowledge/datasets/kb-arch/auto-tune/tune-99/cancel")

    sseMode = "cancelled"
    expect(await kbV2.runAutoTuneStream("kb-arch", { mode: "DEEP_PIPELINE" })).toEqual({
      status: "cancelled",
      message: "Cancelled by operator",
    })

    sseMode = "error"
    await expect(kbV2.runAutoTuneStream("kb-arch", { mode: "FAST_RETRIEVAL" })).rejects.toThrow("Eval set empty")

    // Unauthenticated remote target MUST NOT leak localStorage device token
    sseMode = "cancelled"
    daemon.setTarget("https://public-node.example/api")
    await kbV2.runAutoTuneStream("kb-arch", { mode: "FAST_RETRIEVAL" })
    const remoteCall = captured[captured.length - 1]
    expect(remoteCall.headers.Authorization).toBeUndefined()
    expect(JSON.stringify(remoteCall)).not.toContain("local-device-secret-do-not-leak")

    // F-04: Pre-header AbortError (cancel clicked before HTTP response headers arrive) MUST resolve cleanly as cancelled
    globalThis.fetch = (_url, init) =>
      new Promise((_resolve, reject) => {
        const sig = init?.signal
        const abortNow = () => {
          const err = new Error("The operation was aborted.")
          err.name = "AbortError"
          reject(err)
        }
        if (sig?.aborted) abortNow()
        else sig?.addEventListener("abort", abortNow, { once: true })
      })

    const preHeaderCtrl = new AbortController()
    const pendingStream = kbV2.runAutoTuneStream("kb-arch", { mode: "FAST_RETRIEVAL" }, undefined, preHeaderCtrl.signal)
    preHeaderCtrl.abort()
    expect(await pendingStream).toEqual({
      status: "cancelled",
      message: "Auto-tune cancelled",
    })
  } finally {
    globalThis.window = origWindow
    globalThis.fetch = origFetch
  }
})

test("2. Auto-Tune UI & helpers: eval editor, FAST vs DEEP estimate, SSE progress/cancel, hot-apply vs shadow-reindex, and REMOTE guard", () => {
  expect(canAutoTuneDataset(LOCAL_DATASET)).toBe(true)
  expect(canAutoTuneDataset(REMOTE_DATASET)).toBe(false)
  expect(resolveDrawerModeForDataset("autotune", REMOTE_DATASET)).toBe("xray")
  expect(resolveDrawerModeForDataset("autotune", LOCAL_DATASET)).toBe("autotune")

  const remoteHeaderHtml = renderToStaticMarkup(
    <KnowledgeHeaderBar
      activeDataset={REMOTE_DATASET} isMounted={false} rightDrawer="xray"
      syncingDatasetId={null} syncProgress={null}
      onToggleMount={() => {}} onRequestReindex={() => {}} onToggleDrawer={() => {}} onOpenMcpModal={() => {}}
    />,
  )
  expect(remoteHeaderHtml).toContain('data-testid="kb-header-tuning-menu-btn"')
  expect(remoteHeaderHtml).toContain('data-testid="kb-header-mount-btn"')
  expect(remoteHeaderHtml).toContain('data-testid="kb-header-xray-btn"')
  expect(remoteHeaderHtml).not.toContain("flex-wrap")
  const headerBarSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeHeaderBar.tsx"),
    "utf8",
  )
  expect(headerBarSrc).toContain('data-testid="kb-header-autotune-btn"')
  expect(headerBarSrc).toContain("disabled={!canAutoTune}")
  expect(headerBarSrc).toContain('data-testid="kb-header-mcp-btn"')

  const evalHtml = renderToStaticMarkup(
    <KnowledgeEvalEditor
      datasetId="kb-arch" loading={false} onSave={async () => {}} onGenerate={async () => {}}
      evalDataset={{
        datasetId: "kb-arch", name: "Arch Golden Eval", version: "1.0", updatedAt: 1700000000000,
        cases: [{ caseId: "case-1", query: "How does shadow reindex work?", referenceAnswer: "Atomic swap", expectedDocIds: ["doc-arch"], mustContain: ["atomic"], difficulty: "medium" }],
      }}
    />,
  )
  expect(evalHtml).toContain("kb-eval-editor")
  expect(evalHtml).toContain("How does shadow reindex work?")
  expect(evalHtml).toContain("doc-arch")

  const runHtml = renderToStaticMarkup(
    <KnowledgeAutoTuneRunPanel
      mode="DEEP_PIPELINE" useLlmJudge={true} autoGenerateEvalIfEmpty={false}
      estimate={{
        datasetId: "kb-arch", datasetName: "Architecture Specs", mode: "DEEP_PIPELINE", useLlmJudge: true,
        caseCount: 6, documentCount: 4, variantCount: 5, reindexedVariantCount: 3, estimatedEmbeddingCalls: 48,
        estimatedLlmCalls: 30, estimatedJudgeCalls: 30, embeddingConfigured: true, rerankerConfigured: true,
        llmConfigured: true, restrictedToLexicalOnly: false,
        candidateVariantNames: ["baseline", "chunk-parent-child"], warnings: [],
      }}
      estimateLoading={false} estimateError={null} running={true} cancelling={false}
      progress={{ runId: "tune-deep-1", stage: "indexing_variant", variantName: "chunk-parent-child", variantIndex: 2, totalVariants: 5, completedCases: 0, totalCases: 6, percent: 42, message: "Indexing shadow variant" }}
      runError={null} cancelledNotice={null}
      onChangeMode={() => {}} onChangeUseLlmJudge={() => {}} onChangeAutoGenerateEvalIfEmpty={() => {}}
      onStart={() => {}} onCancel={() => {}}
    />,
  )
  expect(runHtml).toContain("kb-autotune-estimate")
  expect(runHtml).toContain("48")
  expect(runHtml).toContain("chunk-parent-child")
  expect(runHtml).toContain("42%")
  expect(runHtml).toContain("kb-autotune-cancel-btn")

  // Hot-apply vs Shadow-reindex resolution
  const fastPlan = resolveAutoTuneApplyPlan(LOCAL_DATASET, SAMPLE_REPORT_FAST)
  expect(fastPlan.requiresReindex).toBe(false)

  const deepProfile = { ...LOCAL_DATASET.profile, chunker: "PARENT_CHILD", chunkSize: 600 }
  const deepReport = {
    ...SAMPLE_REPORT_FAST, mode: "DEEP_PIPELINE", recommendedVariantName: "chunk-parent-child",
    reindexRequired: true, recommendedProfile: deepProfile,
    variants: [{ ...SAMPLE_REPORT_FAST.variants[0], variantName: "chunk-parent-child", requiresReindex: true, profile: deepProfile }],
  }
  const deepPlan = resolveAutoTuneApplyPlan(LOCAL_DATASET, deepReport)
  expect(deepPlan.requiresReindex).toBe(true)
  expect(computeProfileDiffEntries(LOCAL_DATASET.profile, deepPlan.profile).some((d) => d.field === "chunker" && d.requiresReindex)).toBe(true)

  const resultsHtml = renderToStaticMarkup(
    <KnowledgeAutoTuneResults
      dataset={LOCAL_DATASET} report={SAMPLE_REPORT_FAST} applying={false} applyError={null}
      onApplyVariant={async () => {}} onGoToRun={() => {}}
    />,
  )
  expect(resultsHtml).toContain("94.0%")
  expect(resultsHtml).toContain("+22.0%")
  expect(resultsHtml).toContain("LOW_RECALL")
  expect(resultsHtml).toContain("kb-autotune-param-diff")
  expect(resultsHtml).toContain("kb-autotune-apply-btn")

  const remoteDrawerHtml = renderToStaticMarkup(
    <KnowledgeAutoTuneDrawer
      width={380} dataset={REMOTE_DATASET} kbV2Client={makeDummyV2Client()}
      onRefreshDatasets={async () => {}} onRequestShadowReindex={() => {}} onToast={() => {}} onClose={() => {}}
    />,
  )
  expect(remoteDrawerHtml).toContain('role="alert"')
})

test("3. KnowledgeDistillModal: DUPLICATE/CONFLICT OFFICIAL_DOC excerpts, selective commit, error banner, and CH3 zero message-footer button", () => {
  expect(filterWritableDatasets([LOCAL_DATASET, REMOTE_DATASET]).map((d) => d.id)).toEqual(["kb-arch"])
  expect(
    chatTurnsToDistillTurns([
      { id: "t1", role: "user", timestamp: "1", text: "Cache TTL?" },
      { id: "t2", role: "assistant", timestamp: "2", text: "5 minutes." },
      { id: "t3", role: "compact", timestamp: "3", text: "summary" },
    ]).length,
  ).toBe(2)

  const rawCandidates = [
    {
      candidateId: "kc-clean", title: "Token Cache TTL", question: "What is cache TTL?", canonicalAnswer: "5 minutes.",
      applicabilityEntities: ["auth"], layer: "EXPERIENCE", confidence: 0.92, version: "1.0",
      conflictStatus: "NONE", conflictScore: 0.1, selected: true,
    },
    {
      candidateId: "kc-dup", title: "Shadow Swap", question: "How does swap work?", canonicalAnswer: "Atomic rename.",
      applicabilityEntities: ["rag"], layer: "EXPERIENCE", confidence: 0.85, version: "1.0",
      conflictStatus: "DUPLICATE", conflictScore: 0.88, matchedDocumentId: "doc-1", matchedDocumentTitle: "RAG Guide",
      matchedKnowledgeLayer: "EXPERIENCE", matchedSnippet: "Shadow index swaps atomically.", conflictReason: "High overlap", selected: true,
    },
    {
      candidateId: "kc-conflict", title: "Retention Override", question: "Audit log retention?", canonicalAnswer: "7 days.",
      applicabilityEntities: ["compliance"], layer: "VERIFIED_QA", confidence: 0.78, version: "1.0",
      conflictStatus: "CONFLICT", conflictScore: 0.91, matchedDocumentId: "doc-official", matchedDocumentTitle: "Security Compliance Policy v3",
      matchedKnowledgeLayer: "OFFICIAL_DOC", matchedSnippet: "Audit logs MUST be retained for at least 180 days.",
      conflictReason: "Contradicts authoritative OFFICIAL_DOC policy", selected: true,
    },
  ]

  const prepared = prepareDistillCandidatesForApproval(rawCandidates)
  expect(prepared.map((c) => [c.candidateId, c.selected])).toEqual([
    ["kc-clean", true],
    ["kc-dup", false],
    ["kc-conflict", false],
  ])
  const selectedOnly = filterSelectedDistillCandidates(prepared)
  expect(selectedOnly.map((c) => c.candidateId)).toEqual(["kc-clean"])
  expect(selectedOnly.every((c) => c.selected === true)).toBe(true)

  const bodyHtml = renderToStaticMarkup(
    <KnowledgeDistillBody
      kbV2Client={makeDummyV2Client()} datasets={[LOCAL_DATASET, REMOTE_DATASET]} defaultDatasetId="kb-arch"
      sessionId="sess-1"
      turns={[{ id: "u1", role: "user", timestamp: "1", text: "Retention?" }, { id: "a1", role: "assistant", timestamp: "2", text: "7 days." }]}
      initialPreview={{ sessionId: "sess-1", datasetId: "kb-arch", datasetName: "Architecture Specs", analyzedTurnCount: 1, usedLlm: true, candidates: rawCandidates, generatedAt: 1700000000000 }}
      initialError="Commit failed: disk full"
      onCommitted={async () => {}} onClose={() => {}}
    />,
  )
  expect(bodyHtml).toContain('data-testid="distill-badge-duplicate-kc-dup"')
  expect(bodyHtml).toContain('data-testid="distill-badge-conflict-kc-conflict"')
  expect(bodyHtml).toContain("OFFICIAL_DOC")
  expect(bodyHtml).toContain("Security Compliance Policy v3")
  expect(bodyHtml).toContain("Audit logs MUST be retained for at least 180 days.")
  expect(bodyHtml).toContain('role="alert"')
  expect(bodyHtml).toContain("Commit failed: disk full")
  expect(bodyHtml).not.toContain("Corp Shared KB")

  const headerHtml = renderToStaticMarkup(
    <WorkbenchHeader
      navPage="workbench" workbenchTab="chat" showWorkbenchTabs={false} isEmptyLanding={false}
      isMobileViewport={false} isMac={false} workspaceName="demo" hasPairedDeviceToken={false}
      modeInfo={{ label: "Code", desc: "", icon: null }} agentsSnapshot={null}
      jobs={{ runningCount: 0, totalCount: 0, items: [] }} files={[]} deliverables={[]} activeGoal={null}
      enabledPluginCount={0} turnsCount={2} trajectoryCount={0} pluginConversationViews={[]}
      rightDockOpen={false} rightDockTab="files" filesDrawerOpen={false} overviewPopoverOpen={false}
      daemonReconnect={null} connectError={null}
      onOpenMobileDrawer={() => {}} onSelectNavPage={() => {}} onSelectWorkbenchTab={() => {}}
      onOpenRightDockTab={() => {}} onToggleRightDock={() => {}} onToggleFilesDrawer={() => {}}
      onCloseFilesDrawer={() => {}} onSetOverviewPopoverOpen={() => {}} onReconnectDaemon={() => {}}
      onExportMarkdown={() => {}} onOpenDistillKnowledge={() => {}} onOpenCommandPalette={() => {}}
      onUndo={() => {}} onSelectDeliverable={() => {}} onFocusGoal={() => {}}
    />,
  )
  expect(headerHtml).toContain('data-testid="header-session-actions"')
  const headerSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/WorkbenchHeader.tsx"), "utf8")
  expect(headerSrc).toContain('data-testid="workbench-distill-kb-btn"')
  expect(headerSrc).toContain("turnsCount > 0 && onOpenDistillKnowledge")

  const turnItemSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/ChatTurnItem.tsx"), "utf8")
  expect(turnItemSrc).not.toContain("Distill")
  expect(turnItemSrc).not.toContain("提炼知识")
})

test("4. KnowledgeMcpModal: renders 4 read-only tools, Claude Code / Codex / Cursor tabs, HTTP & Stdio snippets, and copied feedback", () => {
  const dummy = makeDummyV2Client(SAMPLE_MCP_CONFIG)
  const claudeHtml = renderToStaticMarkup(
    <KnowledgeMcpBody
      kbV2Client={dummy} initialConfig={SAMPLE_MCP_CONFIG}
      initialClientTab="claudeCode" initialTransportTab="http" initialCopiedKey="cli" onClose={() => {}}
    />,
  )
  for (const tool of ["kb_list_datasets", "kb_search", "kb_get_document", "kb_get_chunk"]) {
    expect(claudeHtml).toContain(tool)
  }
  expect(claudeHtml).toContain("claude mcp add --transport http ai4j-knowledge")
  expect(claudeHtml).toContain("AI4J_DAEMON_TOKEN")
  expect(claudeHtml).toContain('data-testid="kb-mcp-copy-cli"')
  expect(claudeHtml.includes("已复制") || claudeHtml.includes("Copied")).toBe(true)

  const codexHtml = renderToStaticMarkup(
    <KnowledgeMcpBody
      kbV2Client={dummy} initialConfig={SAMPLE_MCP_CONFIG}
      initialClientTab="codex" initialTransportTab="stdio" onClose={() => {}}
    />,
  )
  expect(codexHtml).toContain("[mcp_servers.ai4j-knowledge]")
  expect(codexHtml).toContain("kb-mcp")
  expect(codexHtml).toContain('data-testid="kb-mcp-copy-toml"')

  const cursorHtml = renderToStaticMarkup(
    <KnowledgeMcpBody
      kbV2Client={dummy} initialConfig={SAMPLE_MCP_CONFIG}
      initialClientTab="cursor" initialTransportTab="http" onClose={() => {}}
    />,
  )
  expect(cursorHtml).toContain("mcpServers")
  expect(cursorHtml).toContain('data-testid="kb-mcp-copy-json"')
})

test("5. Bilingual ZH/EN V2 i18n 1:1 key parity and semantic token / IME hygiene", () => {
  const zhKeys = collectLeafKeys(viewsKnowledgeV2Zh)
  const enKeys = collectLeafKeys(viewsKnowledgeV2En)
  expect(zhKeys.length).toBeGreaterThan(90)
  expect(zhKeys).toEqual(enKeys)

  const newUiFiles = [
    "../src/components/knowledge/KnowledgeEvalEditor.tsx",
    "../src/components/knowledge/KnowledgeAutoTuneRunPanel.tsx",
    "../src/components/knowledge/KnowledgeAutoTuneResults.tsx",
    "../src/components/knowledge/KnowledgeAutoTuneDrawer.tsx",
    "../src/components/knowledge/KnowledgeDistillModal.tsx",
    "../src/components/knowledge/KnowledgeMcpModal.tsx",
    "../src/components/knowledge/KnowledgeRightDrawerHost.tsx",
  ]
  for (const rel of newUiFiles) {
    const src = readFileSync(join(import.meta.dir, rel), "utf8")
    expect(src).not.toMatch(/#(?:0c0c0e|161619|18181c|121216|222228)/i)
  }
  for (const rel of [
    "../src/components/knowledge/KnowledgeEvalEditor.tsx",
    "../src/components/knowledge/KnowledgeDistillModal.tsx",
  ]) {
    expect(readFileSync(join(import.meta.dir, rel), "utf8")).toContain("useImeGuard")
  }
})

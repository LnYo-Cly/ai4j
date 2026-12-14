import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { KnowledgeApiClient } from "../src/api/knowledgeClient"
import { KnowledgeV2ApiClient } from "../src/api/knowledgeV2Client"
import { KnowledgeV3ApiClient, sanitizeApplyModelRequest } from "../src/api/knowledgeV3Client"
import { KnowledgeAutoTuneResults } from "../src/components/knowledge/KnowledgeAutoTuneResults"
import { KnowledgeAutoTuneRunPanel } from "../src/components/knowledge/KnowledgeAutoTuneRunPanel"
import { KnowledgeDistillBody } from "../src/components/knowledge/KnowledgeDistillModal"
import { KnowledgeDocCanvas } from "../src/components/knowledge/KnowledgeDocCanvas"
import { KnowledgeHeaderBar } from "../src/components/knowledge/KnowledgeHeaderBar"
import { KnowledgeMcpBody } from "../src/components/knowledge/KnowledgeMcpModal"
import {
  executeSemanticUpgradeApply,
  KnowledgeSemanticUpgradeContent,
} from "../src/components/knowledge/KnowledgeSemanticUpgradePopover"
import { KnowledgeWikiTab } from "../src/components/knowledge/KnowledgeWikiTab"
import {
  extractDroppedFiles,
  KnowledgeZeroFrictionWelcome,
  type DroppedDataTransferLike,
  type WebkitEntryLike,
} from "../src/components/knowledge/KnowledgeZeroFrictionWelcome"
import { RagModelsSection } from "../src/components/settings/RagModelsSection"
import { KnowledgeComposerDropBody } from "../src/components/workbench/KnowledgeComposerDropDialog"
import { viewsKnowledgeV3En } from "../src/i18n/locales/viewsKnowledgeV3En"
import { viewsKnowledgeV3Zh } from "../src/i18n/locales/viewsKnowledgeV3Zh"
import { extractRagModelsSettings, getPresetDefaultProfile } from "../src/lib/knowledgeUtils"
import {
  analyzeDroppedKnowledgeFiles,
  buildDistillCommitPayload,
  buildPlainHealthCheckSummary,
  createWikiRequestGuard,
  hasKnowledgeDocumentFiles,
  parseWikiLinks,
  resolveCitationForTag,
  resolveEmbeddingReuseProfile,
  resolvePlainRetrievalMode,
  resolveWikiPageSlug,
  slugifyWikiTarget,
  splitWikiCalloutBlocks,
} from "../src/lib/knowledgeV3Utils"
import type { DatasetView } from "../src/types/knowledge"
import type { AutoTuneReport, McpClientConfigPayload } from "../src/types/knowledgeV2"
import type {
  ModelDiscoveryResponse,
  WikiCompileEstimate,
  WikiCompileProgressEvent,
  WikiIndexResponse,
  WikiPageDetail,
} from "../src/types/knowledgeV3"

function collectLeafKeys(obj: Record<string, unknown>, prefix = ""): string[] {
  const keys: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v as Record<string, unknown>, next))
    } else {
      keys.push(next)
    }
  }
  return keys.sort()
}

function makeSseStream(chunks: string[]): ReadableStream<Uint8Array> {
  const enc = new TextEncoder()
  return new ReadableStream<Uint8Array>({
    start(ctrl) {
      for (const c of chunks) ctrl.enqueue(enc.encode(c))
      ctrl.close()
    },
  })
}

const BASE_DATASET: DatasetView = {
  id: "kb-v3-vault",
  name: "Product Obsidian Vault",
  scope: "WORKSPACE",
  sourceType: "LINKED_FOLDER",
  profile: getPresetDefaultProfile("TECH_DOC"),
  indexedProfile: getPresetDefaultProfile("TECH_DOC"),
  linkedFolderPath: "/vaults/product",
  persistToManifest: false,
  autoSync: true,
  readOnly: false,
  reindexRequired: false,
  obsidianVault: true,
  wikiMirrorDir: "/vaults/product/AI4J-Wiki",
  autoCompileWikiOnSync: true,
  autoMountWorkspace: true,
  totalChars: 18400,
  hasWiki: true,
  wikiRevision: 4,
  wikiPageCount: 2,
  recommendedStrategy: "WIKI_INDEX",
  starterQuestions: ["How does KV cache stay intact?", "What are the Obsidian mirror rules?"],
  dirtyCount: 0,
  documentCount: 5,
  chunkCount: 24,
  vectorCount: 0,
  effectiveRetrievalMode: "LEXICAL_ONLY",
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

const SAMPLE_INDEX: WikiIndexResponse = {
  datasetId: BASE_DATASET.id,
  datasetName: BASE_DATASET.name,
  hasWiki: true,
  wikiRevision: 4,
  pageCount: 2,
  totalChars: 18400,
  recommendedStrategy: "WIKI_INDEX",
  obsidianVault: true,
  wikiMirrorDir: "/vaults/product/AI4J-Wiki",
  starterQuestions: BASE_DATASET.starterQuestions || [],
  pages: [
    {
      slug: "kv-cache-hygiene",
      title: "KV Cache Hygiene",
      aliases: ["kv-hygiene"],
      tags: ["architecture"],
      summary: "Keep System Prompt static and load Wiki pages via read-only tools.",
      humanEdited: true,
      conflictCount: 1,
      outboundLinks: ["obsidian-mirror"],
      backlinks: [],
      sourceDocIds: ["doc-1"],
    },
    {
      slug: "obsidian-mirror",
      title: "Obsidian Mirror",
      aliases: ["mirror"],
      tags: ["obsidian"],
      summary: "Sentinel-guarded bidirectional sync.",
      humanEdited: false,
      conflictCount: 0,
      outboundLinks: [],
      backlinks: ["kv-cache-hygiene"],
      sourceDocIds: ["doc-2"],
    },
  ],
  indexMarkdown: "# Knowledge Index\n\n- [[KV Cache Hygiene]] — static prompt rules\n- [[Obsidian Mirror|Mirror Sync]]",
}

const SAMPLE_PAGE: WikiPageDetail = {
  datasetId: BASE_DATASET.id,
  wikiRevision: 4,
  slug: "kv-cache-hygiene",
  title: "KV Cache Hygiene",
  aliases: ["kv-hygiene"],
  tags: ["architecture"],
  summary: "Keep System Prompt static and load Wiki pages via read-only tools.",
  markdownBody:
    "System prompts stay immutable [S1]. See [[Obsidian Mirror|Mirror Sync]] for sync.\n\n> [!warning] Conflict\n> Older draft suggested injecting INDEX.md into System Prompt [S1].",
  renderedMarkdown: "",
  humanEdited: true,
  conflicts: ["Older draft suggested injecting INDEX.md into System Prompt"],
  citations: [
    {
      citationId: "S1",
      documentId: "doc-1",
      sourceName: "kv-design.md",
      startOffset: 10,
      endOffset: 120,
    },
  ],
  sourceDocIds: ["doc-1"],
  outboundLinks: ["obsidian-mirror"],
  backlinks: [],
  neighbors: [
    { slug: "obsidian-mirror", title: "Obsidian Mirror", relation: "outbound" },
  ],
}

const SAMPLE_ESTIMATE: WikiCompileEstimate = {
  datasetId: BASE_DATASET.id,
  totalDocs: 5,
  docsToProcess: 2,
  docsSkipped: 3,
  estimatedLlmCalls: 3,
  estimatedInputTokens: 4200,
  estimatedOutputTokens: 1600,
  incremental: true,
  totalSourceChars: 18400,
  recommendedStrategy: "WIKI_INDEX",
  compilerModel: "gpt-4o-mini",
  llmAvailable: true,
}

const SAMPLE_DISCOVERY: ModelDiscoveryResponse = {
  workspacePath: "/repo/demo",
  reusableProviders: [
    {
      id: "profile:default-openai",
      source: "provider_profile",
      profileName: "default-openai",
      reuseProviderProfile: "default-openai",
      provider: "openai",
      recommendedModel: "text-embedding-3-small",
      dimensions: 1536,
      baseUrl: "https://api.openai.com/",
      apiKeyConfigured: true,
      secretMasked: "sk-...9ab",
      active: true,
      label: "Reuse default-openai (openai / text-embedding-3-small)",
    },
  ],
  ollama: {
    reachable: true,
    baseUrl: "http://127.0.0.1:11434",
    probeMs: 18,
    installedModels: ["nomic-embed-text:latest", "bge-m3:latest"],
    allModelCount: 4,
    suggestedPullModels: ["nomic-embed-text", "bge-m3"],
    recommendedModel: "nomic-embed-text:latest",
  },
  hasReusableOption: true,
  current: {
    embedding: {
      provider: "",
      model: "",
      baseUrl: "",
      apiKeyRef: "",
      reuseProviderProfile: "",
      dimensions: null,
      apiKeyConfigured: false,
      secretMasked: "",
    },
    reranker: {
      enabled: false,
      provider: "",
      model: "",
      baseUrl: "",
      apiKeyRef: "",
      apiKeyConfigured: false,
      secretMasked: "",
    },
    wikiCompilerModel: "gpt-4o-mini",
  },
}

const SEVEN_TOOL_MCP_CONFIG: McpClientConfigPayload = {
  serverName: "ai4j-knowledge",
  serverVersion: "2.8.2",
  protocolVersion: "2025-03-26",
  daemonUrl: "http://127.0.0.1:41234",
  endpointUrl: "http://127.0.0.1:41234/api/knowledge/mcp",
  transport: ["http", "stdio"],
  readOnly: true,
  authRequired: true,
  tokenHeader: "X-AI4J-Token",
  tokenEnvVar: "AI4J_DAEMON_TOKEN",
  urlEnvVar: "AI4J_DAEMON_URL",
  stdioCommand: "ai4j-cli",
  stdioArgs: ["kb-mcp", "--url", "http://127.0.0.1:41234"],
  tools: [
    { name: "kb_list_datasets", description: "List datasets", readOnly: true },
    { name: "kb_search", description: "Search datasets", readOnly: true },
    { name: "kb_grep", description: "Exact/regex full-text grep", readOnly: true },
    { name: "kb_get_document", description: "Read full document", readOnly: true },
    { name: "kb_get_chunk", description: "Read chunk + neighbors", readOnly: true },
    { name: "kb_get_index", description: "Read Wiki INDEX.md", readOnly: true },
    { name: "kb_get_wiki_page", description: "Read Wiki page + neighbors", readOnly: true },
  ],
  clients: {
    claudeCode: {
      http: { cliCommand: "claude mcp add --transport http ai4j-knowledge ...", config: { mcpServers: {} } },
      stdio: { cliCommand: "claude mcp add --transport stdio ai4j-knowledge ...", config: { mcpServers: {} } },
    },
    codex: {
      http: { toml: "[mcp_servers.ai4j-knowledge]", config: { mcpServers: {} } },
      stdio: { toml: "[mcp_servers.ai4j-knowledge]", config: { mcpServers: {} } },
    },
    cursor: {
      http: { config: { mcpServers: {} } },
      stdio: { config: { mcpServers: {} } },
    },
  },
}

const makeDummyHttp = (responses: Record<string, unknown> = {}) => {
  const calls: Array<{ method: string; path: string; body?: unknown }> = []
  return {
    calls,
    http: {
      request: async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
        calls.push({ method, path, body })
        return (responses[`${method} ${path}`] ?? {}) as T
      },
      getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
      getWorkspace: () => "/repo/demo",
      getAuthToken: () => "tok-v3-test",
    },
  }
}

test("1. Plain-language mode resolution, [[wikilink]] parsing, callout splitting, and [S1] provenance", () => {
  expect(resolvePlainRetrievalMode(null)).toBe("LOCAL_FAST")
  expect(
    resolvePlainRetrievalMode({
      ...BASE_DATASET,
      hasWiki: false,
      wikiPageCount: 0,
      recommendedStrategy: "HYBRID_OR_BM25",
      effectiveRetrievalMode: "LEXICAL_ONLY",
      vectorCount: 0,
    }),
  ).toBe("LOCAL_FAST")
  expect(resolvePlainRetrievalMode(BASE_DATASET)).toBe("WIKI_INDEX")
  expect(
    resolvePlainRetrievalMode({
      ...BASE_DATASET,
      effectiveRetrievalMode: "HYBRID",
      vectorCount: 12,
    }),
  ).toBe("SEMANTIC_ENHANCED")

  const md = "Check [[KV Cache Hygiene]] and [[Obsidian Mirror|Mirror Sync]]. Ignore `[[InsideCode]]`."
  const links = parseWikiLinks(md)
  expect(links).toHaveLength(2)
  expect(links[0]).toMatchObject({ target: "KV Cache Hygiene", alias: "KV Cache Hygiene", slug: "kv-cache-hygiene" })
  expect(links[1]).toMatchObject({ target: "Obsidian Mirror", alias: "Mirror Sync", slug: "obsidian-mirror" })
  expect(slugifyWikiTarget("API_Design.md#section")).toBe("api-design")
  expect(resolveWikiPageSlug("kv-hygiene", SAMPLE_INDEX.pages)).toBe("kv-cache-hygiene")
  expect(resolveWikiPageSlug("Obsidian Mirror", SAMPLE_INDEX.pages)).toBe("obsidian-mirror")

  const blocks = splitWikiCalloutBlocks(SAMPLE_PAGE.markdownBody)
  expect(blocks).toHaveLength(2)
  expect(blocks[0].kind).toBe("prose")
  expect(blocks[1]).toMatchObject({
    kind: "callout",
    calloutType: "warning",
    title: "Conflict",
  })

  expect(resolveCitationForTag("S1", SAMPLE_PAGE.citations, SAMPLE_PAGE.sourceDocIds)).toMatchObject({
    citationId: "S1",
    documentId: "doc-1",
    startOffset: 10,
    endOffset: 120,
  })
  expect(resolveCitationForTag("S1", [], ["fallback-doc"])).toMatchObject({
    citationId: "S1",
    documentId: "fallback-doc",
  })
})

test("2. Zero-friction drop analysis detects Obsidian Vault, filters .obsidian/, recommends presets, and filters composer docs", () => {
  const obsidianDrop = analyzeDroppedKnowledgeFiles([
    { name: "app.json", relativePath: "MyVault/.obsidian/app.json" },
    { name: "workspace.json", relativePath: "MyVault/.obsidian/workspace.json" },
    { name: "Overview.md", relativePath: "MyVault/Overview.md" },
    { name: "Notes.md", relativePath: "MyVault/Notes.md" },
  ])
  expect(obsidianDrop.isObsidianVault).toBe(true)
  expect(obsidianDrop.ignoredObsidianCount).toBe(2)
  expect(obsidianDrop.fileCount).toBe(2)
  expect(obsidianDrop.recommendedPreset).toBe("TECH_DOC")
  expect(obsidianDrop.suggestedDatasetName).toBe("MyVault")

  const csvDrop = analyzeDroppedKnowledgeFiles([
    { name: "q1-revenue.csv" },
    { name: "q2-revenue.xlsx" },
  ])
  expect(csvDrop.isObsidianVault).toBe(false)
  expect(csvDrop.recommendedPreset).toBe("TABULAR_DATA")

  const pdfDrop = analyzeDroppedKnowledgeFiles([{ name: "Architecture_Manual.pdf" }])
  expect(pdfDrop.recommendedPreset).toBe("MULTIMODAL_DOC")
  expect(pdfDrop.suggestedDatasetName).toBe("Architecture_Manual")

  expect(hasKnowledgeDocumentFiles([{ name: "spec.md" }])).toBe(true)
  expect(hasKnowledgeDocumentFiles([{ name: "report.pdf" }])).toBe(true)
  expect(hasKnowledgeDocumentFiles([{ name: "screenshot.png" }])).toBe(false)
})

test("3. KnowledgeV3ApiClient REST calls, SSE compile streaming/cancel, and zero-secret apply sanitization", async () => {
  const { calls, http } = makeDummyHttp({
    "GET /knowledge/datasets/kb-v3-vault/wiki/index": SAMPLE_INDEX,
    "POST /knowledge/datasets/kb-v3-vault/wiki/estimate": SAMPLE_ESTIMATE,
    "GET /knowledge/models/discover": SAMPLE_DISCOVERY,
    "POST /knowledge/models/apply": {
      applied: true,
      embeddingConfigured: true,
      wikiCompilerModel: "gpt-4o-mini",
      ragModels: SAMPLE_DISCOVERY.current,
      reindexRequired: true,
      datasetsRequiringReindex: ["kb-v3-vault"],
    },
  })
  const v3 = new KnowledgeV3ApiClient(http)

  const idx = await v3.getWikiIndex("kb-v3-vault")
  expect(idx.wikiRevision).toBe(4)
  await v3.estimateWikiCompile("kb-v3-vault", true)
  await v3.discoverModels()

  // Security guard: raw apiKey MUST be stripped before transmission
  const poisoned = {
    reuseProviderProfile: "default-openai",
    provider: "openai",
    model: "text-embedding-3-small",
    apiKey: "sk-MUST-NEVER-BE-SENT",
  } as Record<string, unknown>
  const sanitized = sanitizeApplyModelRequest(poisoned)
  expect("apiKey" in sanitized).toBe(false)
  expect(sanitized.reuseProviderProfile).toBe("default-openai")

  await v3.applyDiscoveredModel(poisoned)
  const applyCall = calls.find((c) => c.path === "/knowledge/models/apply")
  expect(applyCall?.method).toBe("POST")
  expect(JSON.stringify(applyCall?.body)).not.toContain("sk-MUST-NEVER-BE-SENT")
  expect((applyCall?.body as Record<string, unknown>).reuseProviderProfile).toBe("default-openai")

  // SSE streaming: progress -> done, and cancelled event
  const origFetch = globalThis.fetch
  try {
    const progressEvents: WikiCompileProgressEvent[] = []
    globalThis.fetch = (async () =>
      new Response(
        makeSseStream([
          `event: progress\ndata: ${JSON.stringify({ runId: "wiki-1", phase: "SYNTHESIZING", processedDocs: 1, totalDocs: 2, skippedDocs: 0, compiledPages: 1, preservedHumanPages: 1, progressPercent: 50 })}\n\n`,
          `event: done\ndata: ${JSON.stringify({ phase: "DONE", progressPercent: 100, result: { runId: "wiki-1", datasetId: "kb-v3-vault", wikiRevision: 5, pageCount: 3, processedDocCount: 2, skippedDocCount: 0, createdPageCount: 1, updatedPageCount: 1, preservedHumanPageCount: 1, cancelled: false, warnings: [], mirrorSynced: false } })}\n\n`,
        ]),
        { status: 200, headers: { "content-type": "text/event-stream" } },
      )) as unknown as typeof fetch

    const doneRes = await v3.compileWikiStream("kb-v3-vault", { incremental: true }, (ev) =>
      progressEvents.push(ev),
    )
    expect(progressEvents).toHaveLength(1)
    expect(progressEvents[0].runId).toBe("wiki-1")
    expect(doneRes.status).toBe("completed")
    if (doneRes.status === "completed") {
      expect(doneRes.result.wikiRevision).toBe(5)
      expect(doneRes.result.preservedHumanPageCount).toBe(1)
    }

    globalThis.fetch = (async () =>
      new Response(
        makeSseStream([
          `event: cancelled\ndata: ${JSON.stringify({ phase: "CANCELLED", cancelled: true })}\n\n`,
        ]),
        { status: 200, headers: { "content-type": "text/event-stream" } },
      )) as unknown as typeof fetch
    const cancelRes = await v3.compileWikiStream("kb-v3-vault")
    expect(cancelRes.status).toBe("cancelled")
  } finally {
    globalThis.fetch = origFetch
  }
})

test("4. V3 UI components render required data-testids, zero raw secrets, humanEdited badge, 7-tool MCP, and Distill mergeToWiki", () => {
  const { http } = makeDummyHttp()
  const kbClient = new KnowledgeApiClient(http)
  const kbV2Client = new KnowledgeV2ApiClient(http)
  const kbV3Client = new KnowledgeV3ApiClient(http)

  // Header bar: plain-language mode badge, Obsidian badge, autoMountWorkspace toggle
  const headerHtml = renderToStaticMarkup(
    React.createElement(KnowledgeHeaderBar, {
      activeDataset: BASE_DATASET,
      isMounted: true,
      rightDrawer: "none",
      syncingDatasetId: null,
      syncProgress: null,
      kbV3Client,
      onToggleMount: () => {},
      onToggleAutoMountWorkspace: () => {},
      onRequestReindex: () => {},
      onToggleDrawer: () => {},
    }),
  )
  expect(headerHtml).toContain('data-testid="kb-mode-badge"')
  expect(headerHtml).toContain('data-plain-mode="WIKI_INDEX"')
  expect(headerHtml).toContain('data-testid="kb-obsidian-vault-badge"')
  expect(headerHtml).toContain('data-testid="kb-automount-toggle"')

  // Semantic Upgrade Popover content: reusable Chat Provider + local Ollama, masked only
  const upgradeHtml = renderToStaticMarkup(
    React.createElement(KnowledgeSemanticUpgradeContent, {
      activeDataset: BASE_DATASET,
      discovery: SAMPLE_DISCOVERY,
      loading: false,
      applyingId: null,
      errorMsg: null,
      reindexPrompt: false,
      onRefresh: () => {},
      onApplyOption: () => {},
      onOpenSettings: () => {},
    }),
  )
  expect(upgradeHtml).toContain('data-testid="kb-upgrade-popover"')
  expect(upgradeHtml).toContain("default-openai")
  expect(upgradeHtml).toContain("sk-...9ab")
  expect(upgradeHtml).toContain("nomic-embed-text:latest")

  // Zero-Friction Welcome + Starter Chips
  const welcomeHtml = renderToStaticMarkup(
    React.createElement(KnowledgeZeroFrictionWelcome, {
      starterQuestions: BASE_DATASET.starterQuestions,
      onDropAutoCreate: async () => {},
      onOpenLinkFolder: () => {},
      onOpenCreateDataset: () => {},
      onTestStarterQuestion: () => {},
      onAskStarterInChat: () => {},
    }),
  )
  expect(welcomeHtml).toContain('data-testid="kb-welcome-dropzone"')
  expect(welcomeHtml).toContain('data-testid="kb-starter-chip"')

  // Document Canvas with open doc: Wiki tab selector present, starter chips omitted above open document
  const canvasHtml = renderToStaticMarkup(
    React.createElement(KnowledgeDocCanvas, {
      dataset: BASE_DATASET,
      document: {
        datasetId: BASE_DATASET.id,
        documentId: "doc-1",
        title: "kv-design.md",
        normalizedContent: "Hello world",
        updatedAt: 1700000000000,
        chunks: [],
        mediaAssets: [],
        tables: [],
      },
      loading: false,
      activeTab: "source",
      onTabChange: () => {},
      livePreview: null,
      previewLoading: false,
      highlightedChunkId: null,
      kbClient,
      kbV3Client,
      resolveMediaUrl: (u) => u,
      onSaveInlineNote: async () => {},
      onOpenCreateNote: () => {},
      onTriggerUpload: () => {},
      onOpenCreateDataset: () => {},
    }),
  )
  expect(canvasHtml).toContain('data-testid="kb-tab-wiki"')
  expect(canvasHtml).not.toContain('data-testid="kb-starter-chip"')

  // Document Canvas empty-document state still surfaces starter chips
  const emptyDocCanvasHtml = renderToStaticMarkup(
    React.createElement(KnowledgeDocCanvas, {
      dataset: BASE_DATASET,
      document: null,
      loading: false,
      activeTab: "source",
      onTabChange: () => {},
      livePreview: null,
      previewLoading: false,
      highlightedChunkId: null,
      kbClient,
      kbV3Client,
      resolveMediaUrl: (u) => u,
      onSaveInlineNote: async () => {},
      onOpenCreateNote: () => {},
      onTriggerUpload: () => {},
      onOpenCreateDataset: () => {},
    }),
  )
  expect(emptyDocCanvasHtml).toContain('data-testid="kb-starter-chip"')

  // Wiki Workbench tab: Compile + Estimate + Mirror + Edit + humanEdited + conflict callout + [[wikilinks]] + [S1]
  const wikiHtml = renderToStaticMarkup(
    React.createElement(KnowledgeWikiTab, {
      dataset: BASE_DATASET,
      kbClient,
      kbV3Client,
      isLocalTarget: true,
      initialIndex: SAMPLE_INDEX,
      initialSelectedSlug: "kv-cache-hygiene",
      initialPageDetail: SAMPLE_PAGE,
      initialEstimate: SAMPLE_ESTIMATE,
      onJumpToSourceDoc: () => {},
      onRefreshDatasets: async () => {},
      onToast: () => {},
    }),
  )
  expect(wikiHtml).toContain('data-testid="kb-wiki-compile-btn"')
  expect(wikiHtml).toContain('data-testid="kb-wiki-mirror-btn"')
  expect(wikiHtml).toContain('data-testid="kb-wiki-edit-btn"')
  expect(wikiHtml).toContain('data-testid="kb-wiki-human-edited-badge"')
  expect(wikiHtml).toContain('data-testid="kb-wiki-conflict-callout"')
  expect(wikiHtml).toContain('data-wikilink-slug="obsidian-mirror"')
  expect(wikiHtml).toContain('data-wiki-citation="S1"')
  expect(wikiHtml).toContain('data-testid="kb-wiki-estimate-banner"')
  expect(wikiHtml).toContain("4200")

  // Auto-Tune 1-click Health Check + Plain-Language Summary
  const healthRunHtml = renderToStaticMarkup(
    React.createElement(KnowledgeAutoTuneRunPanel, {
      mode: "FAST_RETRIEVAL",
      useLlmJudge: false,
      autoGenerateEvalIfEmpty: true,
      estimate: null,
      estimateLoading: false,
      estimateError: null,
      running: false,
      cancelling: false,
      progress: null,
      runError: null,
      cancelledNotice: null,
      onChangeMode: () => {},
      onChangeUseLlmJudge: () => {},
      onChangeAutoGenerateEvalIfEmpty: () => {},
      onStart: () => {},
      onOneClickHealthCheck: () => {},
      onCancel: () => {},
    }),
  )
  expect(healthRunHtml).toContain('data-testid="kb-health-check-btn"')

  const sampleReport: AutoTuneReport = {
    runId: "at-1",
    datasetId: BASE_DATASET.id,
    datasetName: BASE_DATASET.name,
    mode: "FAST_RETRIEVAL",
    useLlmJudge: false,
    embeddingConfigured: false,
    restrictedToLexicalOnly: true,
    caseCount: 6,
    variantCount: 3,
    baselineName: "baseline",
    recommendedVariantName: "bm25-tuned",
    recommendedProfile: BASE_DATASET.profile,
    reindexRequired: false,
    recommendedMetrics: {
      totalCases: 6, passedCases: 6, passRate: 1, avgRecallAtK: 0.92, avgMrr: 0.85, avgNdcg: 0.88,
      avgPrecisionAtK: 0.7, crossEntityContaminationRate: 0, avgFaithfulness: 0,
      avgContextRelevance: 0, avgAnswerRelevance: 0, p50LatencyMs: 12, p95LatencyMs: 25,
      totalTokens: 0, attributionBreakdown: {},
    },
    recommendedDiff: {
      passRateDelta: 0.17, recallAtKDelta: 0.15, mrrDelta: 0.1, ndcgDelta: 0.1, precisionAtKDelta: 0.1,
      faithfulnessDelta: 0, p50LatencyMsDelta: 0, p95LatencyMsDelta: 0,
      improvedCount: 2, regressedCount: 0, unchangedCount: 4,
    },
    attributionInsights: [],
    variants: [],
    elapsedMs: 180,
    completedAt: 1700000000000,
  }
  expect(buildPlainHealthCheckSummary(sampleReport, "en")).toContain("+15%")
  expect(buildPlainHealthCheckSummary(sampleReport, "zh-CN")).toContain("+15%")

  const resultsHtml = renderToStaticMarkup(
    React.createElement(KnowledgeAutoTuneResults, {
      dataset: BASE_DATASET,
      report: sampleReport,
      applying: false,
      applyError: null,
      onApplyVariant: async () => {},
      onGoToRun: () => {},
    }),
  )
  expect(resultsHtml).toContain('data-testid="kb-autotune-plain-summary"')

  // Distill modal merge-to-wiki toggle + payload builder
  const distillPayload = buildDistillCommitPayload({
    datasetId: BASE_DATASET.id,
    sourceSessionId: "s-1",
    candidates: [],
    mergeToWiki: true,
  })
  expect(distillPayload.mergeToWiki).toBe(true)

  const distillHtml = renderToStaticMarkup(
    React.createElement(KnowledgeDistillBody, {
      kbV2Client,
      datasets: [BASE_DATASET],
      defaultDatasetId: BASE_DATASET.id,
      sessionId: "s-1",
      turns: [],
      onCommitted: async () => {},
      onClose: () => {},
    }),
  )
  expect(distillHtml).toContain('data-testid="kb-distill-merge-wiki-toggle"')

  // Chat Composer Drop Routing Dialog
  const dropHtml = renderToStaticMarkup(
    React.createElement(KnowledgeComposerDropBody, {
      files: [new File(["# Architecture"], "arch.md", { type: "text/markdown" })],
      datasets: [BASE_DATASET],
      mountedDatasetIds: [BASE_DATASET.id],
      onAttachChatOnly: () => {},
      onSaveToKnowledgeBase: async () => {},
      onClose: () => {},
    }),
  )
  expect(dropHtml).toContain('data-testid="kb-composer-drop-dialog"')
  expect(dropHtml).toContain('data-testid="kb-composer-drop-chat-only"')
  expect(dropHtml).toContain('data-testid="kb-composer-drop-save-kb"')

  // MCP Modal: all 7 strictly read-only tools + KV-cache-safe note
  const mcpHtml = renderToStaticMarkup(
    React.createElement(KnowledgeMcpBody, {
      kbV2Client,
      initialConfig: SEVEN_TOOL_MCP_CONFIG,
      onClose: () => {},
    }),
  )
  for (const tool of [
    "kb_list_datasets",
    "kb_search",
    "kb_grep",
    "kb_get_document",
    "kb_get_chunk",
    "kb_get_index",
    "kb_get_wiki_page",
  ]) {
    expect(mcpHtml).toContain(`data-testid="kb-mcp-tool-${tool}"`)
  }
  expect(mcpHtml).toContain("7")
  expect(mcpHtml).toContain('data-testid="kb-mcp-kv-cache-note"')

  // RagModelsSection: optional wikiCompilerModel + reuseProviderProfile preservation
  const extracted = extractRagModelsSettings({
    ragModels: {
      embedding: { provider: "openai", model: "text-embedding-3-small", reuseProviderProfile: "default-openai" },
      reranker: { enabled: false },
      wikiCompilerModel: "gpt-4o-mini",
    },
  })
  expect(extracted.wikiCompilerModel).toBe("gpt-4o-mini")
  expect(extracted.embedding.reuseProviderProfile).toBe("default-openai")

  const ragHtml = renderToStaticMarkup(
    React.createElement(RagModelsSection, {
      value: extracted,
      onSave: async () => {},
    }),
  )
  expect(ragHtml).toContain('data-testid="rag-wiki-compiler-model-input"')
  expect(ragHtml).toContain("gpt-4o-mini")
  expect(ragHtml).toContain("default-openai")
})

test("5. Bilingual ZH/EN V3 i18n 1:1 key parity, semantic token hygiene, and IME guard compliance", () => {
  const zhKeys = collectLeafKeys(viewsKnowledgeV3Zh as unknown as Record<string, unknown>)
  const enKeys = collectLeafKeys(viewsKnowledgeV3En as unknown as Record<string, unknown>)
  expect(zhKeys.length).toBeGreaterThan(80)
  expect(zhKeys).toEqual(enKeys)

  const newUiFiles = [
    "../src/components/knowledge/KnowledgeWikiTab.tsx",
    "../src/components/knowledge/KnowledgeWikiPageList.tsx",
    "../src/components/knowledge/KnowledgeWikiPagePane.tsx",
    "../src/components/knowledge/KnowledgeWikiCompileBar.tsx",
    "../src/components/knowledge/KnowledgeWikiMarkdown.tsx",
    "../src/components/knowledge/KnowledgeWikiMirrorModal.tsx",
    "../src/components/knowledge/KnowledgeZeroFrictionWelcome.tsx",
    "../src/components/knowledge/KnowledgeSemanticUpgradePopover.tsx",
    "../src/components/knowledge/KnowledgeStarterChipsBar.tsx",
    "../src/components/knowledge/KnowledgeDistillFooter.tsx",
    "../src/components/knowledge/KnowledgeDocAssetsTab.tsx",
    "../src/components/workbench/KnowledgeComposerDropDialog.tsx",
  ]
  for (const rel of newUiFiles) {
    const src = readFileSync(join(import.meta.dir, rel), "utf8")
    expect(src).not.toMatch(/#[0-9a-f]{3,8}\b/i)
  }

  for (const rel of [
    "../src/components/knowledge/KnowledgeWikiPagePane.tsx",
    "../src/components/knowledge/KnowledgeWikiMirrorModal.tsx",
  ]) {
    expect(readFileSync(join(import.meta.dir, rel), "utf8")).toContain("useImeGuard")
  }

  // Ensure KnowledgeWikiPagePane exposes kb-wiki-save-btn in edit mode source
  const wikiPaneSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeWikiPagePane.tsx"),
    "utf8",
  )
  expect(wikiPaneSrc).toContain('data-testid="kb-wiki-save-btn"')
})

test("6. B1 security-auth: resolveEmbeddingReuseProfile clears inherited Chat Provider auth on provider/baseUrl/apiKeyRef/model changes & Detach UI renders", () => {
  const base = {
    initialProvider: "openai",
    initialBaseUrl: "https://api.openai.com/",
    currentReuseProfile: "default-openai",
    provider: "openai",
    model: "text-embedding-3-small",
    baseUrl: "https://api.openai.com/",
    apiKeyRef: "",
    apiKey: "",
  }

  // Unchanged provider/baseUrl with non-empty model and no explicit key preserves reuseProviderProfile
  expect(resolveEmbeddingReuseProfile(base)).toBe("default-openai")

  // (1) Switching embedding provider clears reuseProviderProfile
  expect(resolveEmbeddingReuseProfile({ ...base, provider: "ollama" })).toBe("")
  expect(resolveEmbeddingReuseProfile({ ...base, provider: "siliconflow" })).toBe("")

  // (2) Changing baseUrl to a different host clears reuseProviderProfile
  expect(
    resolveEmbeddingReuseProfile({ ...base, baseUrl: "https://custom-host.example/v1/" }),
  ).toBe("")

  // (3) Providing explicit apiKeyRef or apiKey clears reuseProviderProfile so it is not shadowed
  expect(resolveEmbeddingReuseProfile({ ...base, apiKeyRef: "${SILICONFLOW_API_KEY}" })).toBe("")
  expect(resolveEmbeddingReuseProfile({ ...base, apiKey: "sk-explicit-override" })).toBe("")

  // (4) Clearing embedding model clears reuseProviderProfile
  expect(resolveEmbeddingReuseProfile({ ...base, model: "" })).toBe("")
  expect(resolveEmbeddingReuseProfile({ ...base, model: "   " })).toBe("")

  // (5) Explicit user Detach sets currentReuseProfile to ""
  expect(resolveEmbeddingReuseProfile({ ...base, currentReuseProfile: "" })).toBe("")

  // UI renders read-only pill + Detach button when active, and omits them when detached
  const activeSettings = extractRagModelsSettings({
    ragModels: {
      embedding: {
        provider: "openai",
        model: "text-embedding-3-small",
        baseUrl: "https://api.openai.com/",
        reuseProviderProfile: "default-openai",
      },
      reranker: { enabled: false },
      wikiCompilerModel: "gpt-4o-mini",
    },
  })
  const activeHtml = renderToStaticMarkup(
    React.createElement(RagModelsSection, { value: activeSettings, onSave: async () => {} }),
  )
  expect(activeHtml).toContain('data-testid="rag-reuse-profile-pill"')
  expect(activeHtml).toContain('data-testid="rag-reuse-profile-detach-btn"')

  const detachedHtml = renderToStaticMarkup(
    React.createElement(RagModelsSection, {
      value: {
        ...activeSettings,
        embedding: { ...activeSettings.embedding, reuseProviderProfile: "" },
      },
      onSave: async () => {},
    }),
  )
  expect(detachedHtml).not.toContain('data-testid="rag-reuse-profile-pill"')
  expect(detachedHtml).not.toContain('data-testid="rag-reuse-profile-detach-btn"')
})

test("7. B2 data-loss: 1-click semantic upgrade and Open Settings both refresh global App settings", async () => {
  let datasetRefreshCount = 0
  let settingsRefreshCount = 0

  const res = await executeSemanticUpgradeApply({
    kbV3Client: {
      applyDiscoveredModel: async (req) => ({
        applied: true,
        embeddingConfigured: true,
        wikiCompilerModel: "gpt-4o-mini",
        ragModels: {
          ...SAMPLE_DISCOVERY.current,
          embedding: {
            ...SAMPLE_DISCOVERY.current.embedding,
            provider: req.provider || "openai",
            model: req.model || "text-embedding-3-small",
            reuseProviderProfile: req.reuseProviderProfile || "",
          },
        },
        reindexRequired: true,
        datasetsRequiringReindex: [BASE_DATASET.id],
      }),
    },
    req: {
      reuseProviderProfile: "default-openai",
      provider: "openai",
      model: "text-embedding-3-small",
    },
    onRefreshDatasets: async () => {
      datasetRefreshCount += 1
    },
    onRefreshSettings: async () => {
      settingsRefreshCount += 1
    },
  })
  expect(res.applied).toBe(true)
  expect(datasetRefreshCount).toBe(1)
  expect(settingsRefreshCount).toBe(1)

  // Failed apply must NOT trigger stale refresh callbacks
  let failedSettingsRefresh = 0
  await expect(
    executeSemanticUpgradeApply({
      kbV3Client: {
        applyDiscoveredModel: async () => {
          throw new Error("Daemon rejected model")
        },
      },
      req: { provider: "ollama", model: "nomic-embed-text" },
      onRefreshSettings: async () => {
        failedSettingsRefresh += 1
      },
    }),
  ).rejects.toThrow("Daemon rejected model")
  expect(failedSettingsRefresh).toBe(0)

  // Verify App.tsx + AppSecondaryViews wire handleRefreshSettings into both KnowledgeView and onOpenRagModelsSettings
  const appSrc = readFileSync(join(import.meta.dir, "../src/App.tsx"), "utf8")
  const secondaryViewsSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/AppSecondaryViews.tsx"), "utf8")
  expect(appSrc).toContain("onRefreshSettings={chrome.handleRefreshSettings}")
  expect(secondaryViewsSrc).toContain("onRefreshSettings={onRefreshSettings}")
  expect(secondaryViewsSrc).toMatch(/onOpenRagModelsSettings=\{\(\) => \{\s*void onRefreshSettings\(\)/)
})

test("8. B3 data-loss: extractDroppedFiles snapshots all DataTransfer items/files synchronously before the first await", async () => {
  const makeMockFileEntry = (
    file: File,
    onReadStart?: () => void,
  ): WebkitEntryLike => ({
    isFile: true,
    isDirectory: false,
    name: file.name,
    file: (cb) => {
      onReadStart?.()
      void Promise.resolve().then(() => cb(file))
    },
  })

  const makeMockDirEntry = (
    name: string,
    children: WebkitEntryLike[],
    onReadStart?: () => void,
  ): WebkitEntryLike => ({
    isFile: false,
    isDirectory: true,
    name,
    createReader: () => {
      let emitted = false
      return {
        readEntries: (cb) => {
          onReadStart?.()
          void Promise.resolve().then(() => {
            if (emitted) {
              cb([])
            } else {
              emitted = true
              cb(children)
            }
          })
        },
      }
    },
  })

  // Case A: Multi-file drop where Chromium/WebView2 clears DataTransfer on the first microtask
  const f1 = new File(["alpha"], "alpha.md", { type: "text/markdown" })
  const f2 = new File(["beta"], "beta.md", { type: "text/markdown" })
  const f3 = new File(["gamma"], "gamma.pdf", { type: "application/pdf" })

  const liveItemsA: Array<{ webkitGetAsEntry: () => WebkitEntryLike | null; getAsFile: () => File | null }> = []
  const liveFilesA: File[] = [f1, f2, f3]
  const clearAfterYieldA = () => {
    void Promise.resolve().then(() => {
      liveItemsA.length = 0
      liveFilesA.length = 0
    })
  }
  liveItemsA.push(
    { webkitGetAsEntry: () => makeMockFileEntry(f1, clearAfterYieldA), getAsFile: () => f1 },
    { webkitGetAsEntry: () => makeMockFileEntry(f2, clearAfterYieldA), getAsFile: () => f2 },
    { webkitGetAsEntry: () => makeMockFileEntry(f3, clearAfterYieldA), getAsFile: () => f3 },
  )

  const dtA: DroppedDataTransferLike = { items: liveItemsA, files: liveFilesA }
  const extractedA = await extractDroppedFiles(dtA)
  expect(liveItemsA.length).toBe(0)
  expect(liveFilesA.length).toBe(0)
  expect(extractedA.map((d) => d.relativePath)).toEqual(["alpha.md", "beta.md", "gamma.pdf"])

  // Case B: Obsidian Vault directory + sibling file + non-entry getAsFile item survive DataTransfer clear
  const obsApp = new File(["{}"], "app.json", { type: "application/json" })
  const noteA = new File(["# Note A"], "NoteA.md", { type: "text/markdown" })
  const noteB = new File(["# Note B"], "NoteB.md", { type: "text/markdown" })
  const looseFile = new File(["# Loose"], "Loose.md", { type: "text/markdown" })

  const liveItemsB: Array<{ webkitGetAsEntry?: () => WebkitEntryLike | null; getAsFile: () => File | null }> = []
  const liveFilesB: File[] = [looseFile]
  const clearAfterYieldB = () => {
    void Promise.resolve().then(() => {
      liveItemsB.length = 0
      liveFilesB.length = 0
    })
  }
  const vaultDir = makeMockDirEntry(
    "WorkVault",
    [
      makeMockDirEntry(".obsidian", [makeMockFileEntry(obsApp)], clearAfterYieldB),
      makeMockFileEntry(noteA),
      makeMockDirEntry("Nested", [makeMockFileEntry(noteB)]),
    ],
    clearAfterYieldB,
  )
  liveItemsB.push(
    { webkitGetAsEntry: () => vaultDir, getAsFile: () => null },
    { webkitGetAsEntry: () => null, getAsFile: () => looseFile },
  )

  const extractedB = await extractDroppedFiles({ items: liveItemsB, files: liveFilesB })
  expect(extractedB.map((d) => d.relativePath)).toEqual([
    "WorkVault/.obsidian/app.json",
    "WorkVault/NoteA.md",
    "WorkVault/Nested/NoteB.md",
    "Loose.md",
  ])
  const analysisB = analyzeDroppedKnowledgeFiles(
    extractedB.map((d) => ({ name: d.file.name, relativePath: d.relativePath })),
  )
  expect(analysisB.isObsidianVault).toBe(true)
  expect(analysisB.ignoredObsidianCount).toBe(1)
  expect(analysisB.fileCount).toBe(3)

  // Case C: Failing WebKit entry falls back to synchronously snapshotted dataTransfer.files
  const fallbackF = new File(["fallback"], "fallback.txt", { type: "text/plain" })
  const liveFilesC: File[] = [fallbackF]
  const failingEntry: WebkitEntryLike = {
    isFile: true,
    isDirectory: false,
    name: "fallback.txt",
    file: (_cb, errCb) => {
      void Promise.resolve().then(() => {
        liveFilesC.length = 0
        errCb?.(new Error("read failed"))
      })
    },
  }
  const extractedC = await extractDroppedFiles({
    items: [{ webkitGetAsEntry: () => failingEntry, getAsFile: () => null }],
    files: liveFilesC,
  })
  expect(liveFilesC.length).toBe(0)
  expect(extractedC.map((d) => d.relativePath)).toEqual(["fallback.txt"])
})

test("9. B4 data-loss: KnowledgeDocCanvas keys KnowledgeWikiTab by dataset.id and WikiRequestGuard discards stale responses across dataset/slug switches", () => {
  // Verify KnowledgeDocCanvas mounts KnowledgeWikiTab with key={dataset.id}
  const canvasSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeDocCanvas.tsx"),
    "utf8",
  )
  expect(canvasSrc).toMatch(/<KnowledgeWikiTab[\s\S]*?key=\{dataset\.id\}/)

  // Verify KnowledgeWikiTab resets indexData on dataset switch & never leaks dataset A's initialIndex under dataset B
  const wikiTabSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeWikiTab.tsx"),
    "utf8",
  )
  expect(wikiTabSrc).toContain("setIndexData(null)")
  expect(wikiTabSrc).toContain("createWikiRequestGuard")

  const { http } = makeDummyHttp()
  const kbClient = new KnowledgeApiClient(http)
  const kbV3Client = new KnowledgeV3ApiClient(http)
  const datasetB: DatasetView = {
    ...BASE_DATASET,
    id: "kb-dataset-b",
    name: "Dataset B Empty",
    hasWiki: false,
    wikiRevision: 0,
    wikiPageCount: 0,
  }
  const leakedCheckHtml = renderToStaticMarkup(
    React.createElement(KnowledgeWikiTab, {
      dataset: datasetB,
      kbClient,
      kbV3Client,
      isLocalTarget: true,
      initialIndex: SAMPLE_INDEX, // belongs to BASE_DATASET ("kb-v3-vault"), NOT datasetB
      initialSelectedSlug: "kv-cache-hygiene",
      initialPageDetail: SAMPLE_PAGE,
      onRefreshDatasets: async () => {},
      onToast: () => {},
    }),
  )
  expect(leakedCheckHtml).toContain("Dataset B Empty")
  expect(leakedCheckHtml).not.toContain("KV Cache Hygiene")
  expect(leakedCheckHtml).not.toContain("Older draft suggested injecting INDEX.md")

  // Verify monotonic sequence + active dataset guard behavior across races
  const guard = createWikiRequestGuard("ds-a")

  // Race 1: loadIndex for ds-a resolves AFTER switching to ds-b -> discarded
  const idxA = guard.begin("index", "ds-a")
  const pageA = guard.begin("page", "ds-a")
  expect(idxA.isCurrent()).toBe(true)
  expect(pageA.isCurrent()).toBe(true)
  guard.setDatasetId("ds-b")
  expect(idxA.isCurrent()).toBe(false)
  expect(pageA.isCurrent()).toBe(false)
  expect(guard.isDatasetCurrent("ds-a")).toBe(false)
  expect(guard.isDatasetCurrent("ds-b")).toBe(true)

  const idxB = guard.begin("index", "ds-b")
  expect(idxB.isCurrent()).toBe(true)

  // Race 2: Rapid page clicks within ds-b: slug-1 resolves AFTER slug-2 -> slug-1 discarded
  const slug1 = guard.begin("page", "ds-b")
  const slug2 = guard.begin("page", "ds-b")
  expect(slug1.isCurrent()).toBe(false)
  expect(slug2.isCurrent()).toBe(true)

  // Race 3: Clicking back to INDEX.md invalidates in-flight page load
  guard.invalidate("page")
  expect(slug2.isCurrent()).toBe(false)

  // Race 4: Cross-dataset save guard blocks saving a ds-a page while viewing ds-b
  expect(guard.canSavePage("ds-b", "ds-a")).toBe(false)
  expect(guard.canSavePage("ds-a", "ds-a")).toBe(false)
  expect(guard.canSavePage("ds-b", "ds-b")).toBe(true)

  // Race 5: Dispose invalidates in-flight tokens; StrictMode re-activate allows new tokens
  guard.dispose()
  expect(idxB.isCurrent()).toBe(false)
  expect(guard.canSavePage("ds-b", "ds-b")).toBe(false)
  guard.activate()
  const idxBAfterRemount = guard.begin("index", "ds-b")
  expect(idxBAfterRemount.isCurrent()).toBe(true)
  expect(guard.canSavePage("ds-b", "ds-b")).toBe(true)
})

test("KnowledgeWikiMirrorModal does not wipe sync result when dataset.wikiMirrorDir refreshes while open", () => {
  const modalPath = join(import.meta.dir, "..", "src", "components", "knowledge", "KnowledgeWikiMirrorModal.tsx")
  const source = readFileSync(modalPath, "utf8")
  expect(source).toContain("}, [open, dataset.id])")
  expect(source).not.toContain("}, [open, dataset.id, dataset.wikiMirrorDir")
})

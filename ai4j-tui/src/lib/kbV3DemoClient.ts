import type { KnowledgeDatasetView } from "../client/knowledgeClient.js"
import { isDatasetReadOnly } from "./kbFormat.js"
import {
  WikiCompileCancelledError,
  type KnowledgeModelsApplyRequest,
  type KnowledgeModelsApplyResponse,
  type KnowledgeModelsDiscoverResponse,
  type KnowledgeV3ApiClient,
  type SanitizedRagModelsConfig,
  type UpdateKnowledgeDatasetV3Request,
  type WikiCompileEstimate,
  type WikiCompileOptions,
  type WikiCompileRequest,
  type WikiCompileResult,
  type WikiIndexResponse,
  type WikiMirrorSyncResult,
  type WikiPageDetail,
  type WikiPageSummaryRow,
  type WikiPagesListResponse,
} from "./kbV3Types.js"

export interface DemoKnowledgeV3Options {
  getDatasets?: () => KnowledgeDatasetView[]
  onDatasetUpdated?: (updated: KnowledgeDatasetView) => void
  getWorkspacePath?: () => string
  stepDelayMs?: number
}

interface DemoWikiState {
  revision: number
  obsidianVault: boolean
  wikiMirrorDir: string
  pages: WikiPageDetail[]
}

function buildSeededWiki(datasetId: string, datasetName: string): DemoWikiState {
  const now = Date.now()
  const pages: WikiPageDetail[] = [
    {
      datasetId,
      wikiRevision: 3,
      slug: "hybrid-retrieval",
      title: "Hybrid Retrieval Pipeline",
      aliases: ["BM25F", "RRF Fusion"],
      tags: ["rag", "retrieval", "v3"],
      summary: "Combines field-weighted BM25F lexical search with optional dense vectors and Knowledge Wiki navigation.",
      markdownBody:
        "AI4J Studio fuses field-weighted BM25F scores with dense embeddings when available [S1].\n" +
        "When no embedding model is configured, zero-embedding [[knowledge-wiki]] pages and lexical expansion bridge semantic gaps [S2].\n\n" +
        "See also [[obsidian-mirror]] for bidirectional Vault sync.",
      renderedMarkdown:
        "---\ntitle: Hybrid Retrieval Pipeline\nhumanEdited: true\n---\n# Hybrid Retrieval Pipeline\n\n" +
        "AI4J Studio fuses field-weighted BM25F scores with dense embeddings when available [S1].",
      humanEdited: true,
      conflicts: ["Legacy note specifies topK=4 whereas rag-pipeline.md recommends topK=6 for Hybrid RRF."],
      citations: [
        { citationId: "S1", documentId: "doc-3", sourceName: "rag-pipeline.md", startOffset: 120, endOffset: 340, excerpt: "Weighted RRF combines BM25F title/heading/body scores with vector cosine similarity." },
        { citationId: "S2", documentId: "doc-4", sourceName: "daemon-rpc.md", startOffset: 45, endOffset: 210, excerpt: "Zero-embedding mode uses structural INDEX.md and read-only Wiki navigation tools." },
      ],
      sourceDocIds: ["doc-3", "doc-4"],
      outboundLinks: ["knowledge-wiki", "obsidian-mirror"],
      backlinks: ["knowledge-wiki"],
      contentSha256: "demo-sha-hybrid-001",
      updatedAt: now,
      neighbors: [
        { slug: "knowledge-wiki", title: "Knowledge Wiki Architecture", summary: "KV-cache-safe 4-layer synthesis with [S1] provenance and humanEdited protection.", relation: "bidirectional" },
        { slug: "obsidian-mirror", title: "Obsidian Bidirectional Mirror", summary: "Sentinel-guarded (.ai4j-wiki-managed) mirror sync preserving human edits.", relation: "outbound" },
      ],
    },
    {
      datasetId,
      wikiRevision: 3,
      slug: "knowledge-wiki",
      title: "Knowledge Wiki Architecture",
      aliases: ["Wiki Compiler", "INDEX.md"],
      tags: ["wiki", "kv-cache"],
      summary: "KV-cache-safe 4-layer synthesis with [S1] provenance and humanEdited protection.",
      markdownBody:
        "Managed Wiki pages live under `.ai4j/knowledge/<id>/wiki/` so the workspace Git tree stays clean [S1].\n" +
        "Agents read `INDEX.md` via `kb_get_index` and drill into pages via `kb_get_wiki_page` without mutating the System Prompt [S1].\n\n" +
        "Linked concepts: [[hybrid-retrieval]] and [[obsidian-mirror]].",
      renderedMarkdown:
        "# Knowledge Wiki Architecture\n\nManaged Wiki pages live under `.ai4j/knowledge/<id>/wiki/` [S1].",
      humanEdited: false,
      conflicts: [],
      citations: [
        { citationId: "S1", documentId: "doc-3", sourceName: "rag-pipeline.md", startOffset: 410, endOffset: 620, excerpt: "System Prompt remains static; mid-session Wiki revisions append <system-reminder> deltas." },
      ],
      sourceDocIds: ["doc-3"],
      outboundLinks: ["hybrid-retrieval", "obsidian-mirror"],
      backlinks: ["hybrid-retrieval", "obsidian-mirror"],
      contentSha256: "demo-sha-wiki-002",
      updatedAt: now,
      neighbors: [
        { slug: "hybrid-retrieval", title: "Hybrid Retrieval Pipeline", summary: "Combines field-weighted BM25F lexical search with optional dense vectors.", relation: "bidirectional" },
        { slug: "obsidian-mirror", title: "Obsidian Bidirectional Mirror", summary: "Sentinel-guarded (.ai4j-wiki-managed) mirror sync preserving human edits.", relation: "bidirectional" },
      ],
    },
    {
      datasetId,
      wikiRevision: 3,
      slug: "obsidian-mirror",
      title: "Obsidian Bidirectional Mirror",
      aliases: ["Vault Sync"],
      tags: ["obsidian", "mirror"],
      summary: "Sentinel-guarded (.ai4j-wiki-managed) mirror sync preserving human edits.",
      markdownBody:
        "Mirror sync strictly requires a `.ai4j-wiki-managed` sentinel inside the target Obsidian subfolder [S1].\n" +
        "Pulls human edits first and hashes changed files so `humanEdited=true` pages are never overwritten by [[knowledge-wiki]] recompilation.",
      renderedMarkdown:
        "# Obsidian Bidirectional Mirror\n\nMirror sync strictly requires a `.ai4j-wiki-managed` sentinel [S1].",
      humanEdited: false,
      conflicts: [],
      citations: [
        { citationId: "S1", documentId: "doc-4", sourceName: "daemon-rpc.md", startOffset: 240, endOffset: 410, excerpt: "Never mutate .obsidian/ or Vault root; mirror sync operates only inside sentinel-guarded directories." },
      ],
      sourceDocIds: ["doc-4"],
      outboundLinks: ["knowledge-wiki"],
      backlinks: ["hybrid-retrieval", "knowledge-wiki"],
      contentSha256: "demo-sha-mirror-003",
      updatedAt: now,
      neighbors: [
        { slug: "knowledge-wiki", title: "Knowledge Wiki Architecture", summary: "KV-cache-safe 4-layer synthesis with [S1] provenance.", relation: "bidirectional" },
        { slug: "hybrid-retrieval", title: "Hybrid Retrieval Pipeline", summary: "Combines field-weighted BM25F lexical search with optional dense vectors.", relation: "backlink" },
      ],
    },
  ]

  return {
    revision: 3,
    obsidianVault: datasetId === "project-docs",
    wikiMirrorDir: `docs/${datasetName.toLowerCase().replace(/\s+/g, "-")}-wiki`,
    pages,
  }
}

function renderDemoIndexMarkdown(datasetName: string, state: DemoWikiState): string {
  const lines = [
    `# ${datasetName} — Knowledge Wiki INDEX (rev ${state.revision})`,
    "",
    "## Topic Pages",
    ...state.pages.map(
      (p) =>
        `- [[${p.slug}]] **${p.title}**${p.humanEdited ? " `[humanEdited]`" : ""}${p.conflicts.length > 0 ? ` \`⚠ ${p.conflicts.length} conflict\`` : ""} — ${p.summary ?? ""}`,
    ),
  ]
  return lines.join("\n")
}

function toSummaryRow(p: WikiPageDetail): WikiPageSummaryRow {
  return {
    slug: p.slug,
    title: p.title,
    aliases: p.aliases,
    tags: p.tags,
    summary: p.summary,
    humanEdited: p.humanEdited,
    conflictCount: p.conflicts.length,
    outboundLinks: p.outboundLinks,
    backlinks: p.backlinks,
    sourceDocIds: p.sourceDocIds,
    updatedAt: p.updatedAt,
  }
}

export function createDemoKnowledgeV3Client(opts: DemoKnowledgeV3Options = {}): KnowledgeV3ApiClient {
  const wikiByDataset = new Map<string, DemoWikiState>()
  const cancelledRuns = new Set<string>()
  const delayMs = opts.stepDelayMs ?? 12

  let currentModels: SanitizedRagModelsConfig = {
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
  }

  const findDataset = (datasetId: string): KnowledgeDatasetView | undefined =>
    opts.getDatasets?.().find((d) => d.id === datasetId)

  const assertLocal = (datasetId: string, writable: boolean, action: string): KnowledgeDatasetView | undefined => {
    const ds = findDataset(datasetId)
    if (ds && ds.scope === "REMOTE") {
      throw new Error(`${action} is only available for local/workspace datasets: ${ds.id}`)
    }
    if (writable && ds && isDatasetReadOnly(ds)) {
      throw new Error(`Dataset is read-only: ${ds.id}`)
    }
    return ds
  }

  const ensureWiki = (datasetId: string): { ds?: KnowledgeDatasetView; state: DemoWikiState } => {
    const ds = assertLocal(datasetId, false, "Knowledge Wiki")
    let state = wikiByDataset.get(datasetId)
    if (!state) {
      state = buildSeededWiki(datasetId, ds?.name ?? datasetId)
      wikiByDataset.set(datasetId, state)
    }
    return { ds, state }
  }

  return {
    async getWikiIndex(datasetId: string): Promise<WikiIndexResponse> {
      const { ds, state } = ensureWiki(datasetId)
      const name = ds?.name ?? datasetId
      return {
        datasetId,
        datasetName: name,
        hasWiki: state.pages.length > 0,
        wikiRevision: state.revision,
        pageCount: state.pages.length,
        totalChars: ds?.totalChars ?? 42800,
        recommendedStrategy: ds?.recommendedStrategy ?? "WIKI_INDEX",
        obsidianVault: ds?.obsidianVault ?? state.obsidianVault,
        wikiMirrorDir: ds?.wikiMirrorDir ?? state.wikiMirrorDir,
        starterQuestions: [
          "How does Hybrid Retrieval fuse BM25F with dense vectors?",
          "How does Obsidian mirror sync protect humanEdited pages?",
        ],
        pages: state.pages.map(toSummaryRow),
        indexMarkdown: renderDemoIndexMarkdown(name, state),
      }
    },

    async listWikiPages(datasetId: string): Promise<WikiPagesListResponse> {
      const { ds, state } = ensureWiki(datasetId)
      return {
        datasetId,
        datasetName: ds?.name ?? datasetId,
        hasWiki: state.pages.length > 0,
        wikiRevision: state.revision,
        pageCount: state.pages.length,
        pages: state.pages.map(toSummaryRow),
      }
    },

    async getWikiPage(
      datasetId: string,
      slug: string,
      includeNeighbors = true,
    ): Promise<WikiPageDetail> {
      const { state } = ensureWiki(datasetId)
      const needle = slug.trim().toLowerCase()
      const found = state.pages.find(
        (p) =>
          p.slug.toLowerCase() === needle ||
          p.title.toLowerCase() === needle ||
          p.aliases.some((a) => a.toLowerCase() === needle),
      )
      if (!found) {
        throw new Error(`Wiki page not found: ${slug}`)
      }
      return {
        ...found,
        wikiRevision: state.revision,
        neighbors: includeNeighbors ? found.neighbors : undefined,
      }
    },

    async estimateWikiCompile(datasetId: string, incremental = true): Promise<WikiCompileEstimate> {
      const { ds } = ensureWiki(datasetId)
      const totalDocs = ds?.documentCount ?? 12
      const docsToProcess = incremental ? Math.max(1, Math.min(3, totalDocs)) : totalDocs
      const docsSkipped = Math.max(0, totalDocs - docsToProcess)
      return {
        datasetId,
        totalDocs,
        docsToProcess,
        docsSkipped,
        estimatedLlmCalls: Math.max(1, Math.ceil(docsToProcess / 2)),
        estimatedInputTokens: docsToProcess * 1850,
        estimatedOutputTokens: docsToProcess * 620,
        incremental,
        totalSourceChars: ds?.totalChars ?? 42800,
        recommendedStrategy: "WIKI_INDEX",
        compilerModel: currentModels.wikiCompilerModel || "gpt-4o-mini",
        llmAvailable: true,
      }
    },

    async compileWiki(
      datasetId: string,
      req: WikiCompileRequest = {},
      compileOpts: WikiCompileOptions = {},
    ): Promise<WikiCompileResult> {
      const ds = assertLocal(datasetId, true, "Wiki compile")
      const { state } = ensureWiki(datasetId)
      const runId = `wiki-demo-${Date.now().toString(36)}`
      const incremental = req.incremental !== false
      const docs = incremental ? ["rag-pipeline.md", "daemon-rpc.md"] : ["jvm-tuning.md", "rag-pipeline.md", "daemon-rpc.md"]
      const preserved = state.pages.filter((p) => p.humanEdited).length

      const checkAbort = () => {
        if (compileOpts.signal?.aborted || cancelledRuns.has(runId)) {
          throw new WikiCompileCancelledError(`Wiki compile cancelled: ${runId}`)
        }
      }

      compileOpts.onProgress?.({
        runId,
        datasetId,
        phase: "PLANNING",
        processedDocs: 0,
        totalDocs: docs.length,
        skippedDocs: incremental ? 10 : 0,
        compiledPages: state.pages.length,
        preservedHumanPages: preserved,
        currentDocName: null,
        message: `Planning ${incremental ? "incremental" : "full"} Wiki compile...`,
        progressPercent: 10,
      })

      for (let i = 0; i < docs.length; i++) {
        if (delayMs > 0) await Bun.sleep(delayMs)
        checkAbort()
        compileOpts.onProgress?.({
          runId,
          datasetId,
          phase: "SYNTHESIZING",
          processedDocs: i + 1,
          totalDocs: docs.length,
          skippedDocs: incremental ? 10 : 0,
          compiledPages: state.pages.length,
          preservedHumanPages: preserved,
          currentDocName: docs[i],
          message: `Synthesizing ${docs[i]} (${i + 1}/${docs.length})`,
          progressPercent: Math.min(90, 20 + Math.round(((i + 1) / docs.length) * 70)),
        })
      }
      checkAbort()

      state.revision += 1
      for (const p of state.pages) {
        p.wikiRevision = state.revision
        p.updatedAt = Date.now()
      }
      const indexMarkdown = renderDemoIndexMarkdown(ds?.name ?? datasetId, state)

      compileOpts.onProgress?.({
        runId,
        datasetId,
        phase: "DONE",
        processedDocs: docs.length,
        totalDocs: docs.length,
        skippedDocs: incremental ? 10 : 0,
        compiledPages: state.pages.length,
        preservedHumanPages: preserved,
        currentDocName: null,
        message: `Compiled Knowledge Wiki rev ${state.revision} (preserved ${preserved} human-edited page)`,
        progressPercent: 100,
      })

      return {
        runId,
        datasetId,
        compilerModel: currentModels.wikiCompilerModel || "gpt-4o-mini",
        wikiRevision: state.revision,
        pageCount: state.pages.length,
        processedDocCount: docs.length,
        skippedDocCount: incremental ? 10 : 0,
        createdPageCount: 0,
        updatedPageCount: Math.max(0, state.pages.length - preserved),
        preservedHumanPageCount: preserved,
        cancelled: false,
        warnings: [],
        mirrorSynced: Boolean(state.wikiMirrorDir),
        indexMarkdown,
      }
    },

    async cancelWikiCompile(datasetId: string, runId: string) {
      cancelledRuns.add(runId)
      return { datasetId, runId, cancelled: true }
    },

    async syncWikiMirror(datasetId: string, wikiMirrorDir?: string): Promise<WikiMirrorSyncResult> {
      assertLocal(datasetId, true, "Wiki mirror sync")
      const { state } = ensureWiki(datasetId)
      const effectiveDir = (wikiMirrorDir ?? state.wikiMirrorDir).trim()
      if (!effectiveDir) {
        throw new Error(`wikiMirrorDir is not configured for dataset: ${datasetId}`)
      }
      state.wikiMirrorDir = effectiveDir
      state.revision += 1
      return {
        datasetId,
        mirrorDir: effectiveDir,
        sentinelPath: `${effectiveDir}/.ai4j-wiki-managed`,
        pulledHumanEdits: ["hybrid-retrieval"],
        pushedPages: state.pages.map((p) => p.slug),
        wikiRevision: state.revision,
        managedStoreUpdated: true,
      }
    },

    async discoverModels(): Promise<KnowledgeModelsDiscoverResponse> {
      return {
        workspacePath: opts.getWorkspacePath?.() ?? process.cwd(),
        reusableProviders: [
          {
            id: "profile:openai-main",
            source: "provider_profile",
            profileName: "openai-main",
            reuseProviderProfile: "openai-main",
            provider: "openai",
            recommendedModel: "text-embedding-3-small",
            dimensions: 1536,
            baseUrl: "https://api.openai.com/",
            apiKeyConfigured: true,
            secretMasked: "sk-...9x2",
            active: true,
            label: "Reuse openai-main (openai / text-embedding-3-small)",
          },
          {
            id: "env:dashscope",
            source: "env",
            provider: "dashscope",
            recommendedModel: "text-embedding-v3",
            dimensions: 1024,
            baseUrl: "https://dashscope.aliyuncs.com/compatible-mode/",
            apiKeyRef: "${DASHSCOPE_API_KEY}",
            apiKeyConfigured: true,
            secretMasked: "ds-...4k1",
            active: false,
            label: "Use DASHSCOPE_API_KEY (dashscope / text-embedding-v3)",
          },
        ],
        ollama: {
          reachable: true,
          baseUrl: "http://127.0.0.1:11434",
          probeMs: 14,
          installedModels: ["nomic-embed-text:latest", "bge-m3:latest"],
          allModelCount: 4,
          suggestedPullModels: ["nomic-embed-text", "bge-m3"],
          recommendedModel: "nomic-embed-text:latest",
        },
        hasReusableOption: true,
        current: {
          embedding: { ...currentModels.embedding },
          reranker: { ...currentModels.reranker },
          wikiCompilerModel: currentModels.wikiCompilerModel,
        },
      }
    },

    async applyModels(req: KnowledgeModelsApplyRequest): Promise<KnowledgeModelsApplyResponse> {
      if (req.clearEmbedding) {
        currentModels = {
          ...currentModels,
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
        }
      } else if (req.reuseProviderProfile) {
        currentModels = {
          ...currentModels,
          embedding: {
            provider: req.provider || "openai",
            model: req.model || "text-embedding-3-small",
            baseUrl: req.baseUrl || "https://api.openai.com/",
            apiKeyRef: req.apiKeyRef || "",
            reuseProviderProfile: req.reuseProviderProfile,
            dimensions: req.dimensions ?? 1536,
            apiKeyConfigured: true,
            secretMasked: "",
          },
        }
      } else if (req.provider || req.model) {
        const provider = req.provider || "ollama"
        const isOllama = provider.toLowerCase() === "ollama"
        currentModels = {
          ...currentModels,
          embedding: {
            provider,
            model: req.model || (isOllama ? "nomic-embed-text:latest" : "text-embedding-3-small"),
            baseUrl: req.baseUrl || (isOllama ? "http://127.0.0.1:11434/" : ""),
            apiKeyRef: req.apiKeyRef || "",
            reuseProviderProfile: "",
            dimensions: req.dimensions ?? (isOllama ? 768 : 1536),
            apiKeyConfigured: !isOllama && Boolean(req.apiKeyRef),
            secretMasked: "",
          },
        }
      }
      if (req.wikiCompilerModel !== undefined) {
        currentModels = { ...currentModels, wikiCompilerModel: req.wikiCompilerModel }
      }
      const embeddingConfigured = Boolean(currentModels.embedding.provider && currentModels.embedding.model)
      const localIds = (opts.getDatasets?.() ?? [])
        .filter((d) => d.scope !== "REMOTE")
        .map((d) => d.id)
      return {
        applied: true,
        embeddingConfigured,
        wikiCompilerModel: currentModels.wikiCompilerModel,
        ragModels: {
          embedding: { ...currentModels.embedding },
          reranker: { ...currentModels.reranker },
          wikiCompilerModel: currentModels.wikiCompilerModel,
        },
        reindexRequired: embeddingConfigured && localIds.length > 0,
        datasetsRequiringReindex: embeddingConfigured ? localIds : [],
      }
    },

    async updateDataset(
      datasetId: string,
      req: UpdateKnowledgeDatasetV3Request,
    ): Promise<KnowledgeDatasetView> {
      const ds = assertLocal(datasetId, true, "Dataset update")
      if (!ds) {
        throw new Error(`Dataset not found: ${datasetId}`)
      }
      const updated: KnowledgeDatasetView = {
        ...ds,
        ...(req.name !== undefined ? { name: req.name } : {}),
        ...(req.description !== undefined ? { description: req.description } : {}),
        ...(req.autoMountWorkspace !== undefined ? { autoMountWorkspace: req.autoMountWorkspace } : {}),
        ...(req.wikiMirrorDir !== undefined ? { wikiMirrorDir: req.wikiMirrorDir } : {}),
        ...(req.autoCompileWikiOnSync !== undefined
          ? { autoCompileWikiOnSync: req.autoCompileWikiOnSync }
          : {}),
        ...(req.autoSync !== undefined ? { autoSync: req.autoSync } : {}),
        ...(req.readOnly !== undefined ? { readOnly: req.readOnly } : {}),
        updatedAt: Date.now(),
      }
      opts.onDatasetUpdated?.(updated)
      return updated
    },
  }
}

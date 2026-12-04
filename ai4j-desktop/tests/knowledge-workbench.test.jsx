import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { CitationPeekPopover } from "../src/components/ai/CitationPeekPopover"
import { MarkdownRenderer } from "../src/components/ai/MarkdownRenderer"
import { KnowledgeDocCanvas } from "../src/components/knowledge/KnowledgeDocCanvas"
import { KnowledgePipelineDrawer } from "../src/components/knowledge/KnowledgePipelineDrawer"
import { KnowledgeTreeSidebar } from "../src/components/knowledge/KnowledgeTreeSidebar"
import { KnowledgeXRayDrawer } from "../src/components/knowledge/KnowledgeXRayDrawer"
import { RagModelsSection } from "../src/components/settings/RagModelsSection"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { KnowledgeMountPill } from "../src/components/workbench/KnowledgeMountPill"
import { viewsKnowledgeEn } from "../src/i18n/locales/viewsKnowledgeEn"
import { viewsKnowledgeZh } from "../src/i18n/locales/viewsKnowledgeZh"
import {
  buildDocumentFolderTree,
  buildSliceOverlayBlocks,
  canMutateDataset,
  filterDatasetsByHashQuery,
  getPresetDefaultProfile,
  matchHashKnowledgeTrigger,
  profileRequiresReindex,
  shouldOpenHashKnowledgePopup,
} from "../src/lib/knowledgeUtils"

function collectLeafKeys(obj, prefix = "") {
  const keys = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v, next))
    } else {
      keys.push(next)
    }
  }
  return keys.sort()
}

const SAMPLE_LOCAL_DATASET = {
  id: "kb-arch",
  name: "Architecture Specs",
  description: "Design docs",
  scope: "WORKSPACE",
  sourceType: "LINKED_FOLDER",
  profile: getPresetDefaultProfile("AUTO_ROUTING"),
  indexedProfile: getPresetDefaultProfile("AUTO_ROUTING"),
  linkedFolderPath: "/docs/arch",
  persistToManifest: false,
  autoSync: false,
  readOnly: false,
  reindexRequired: false,
  dirtyCount: 2,
  documentCount: 3,
  chunkCount: 12,
  vectorCount: 0,
  effectiveRetrievalMode: "LEXICAL_ONLY",
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

const SAMPLE_REMOTE_RO_DATASET = {
  id: "kb-corp",
  name: "Enterprise Shared KB",
  scope: "REMOTE",
  sourceType: "REMOTE",
  profile: getPresetDefaultProfile("TECH_DOC"),
  persistToManifest: false,
  autoSync: false,
  readOnly: true,
  reindexRequired: false,
  dirtyCount: 0,
  documentCount: 0,
  chunkCount: 0,
  vectorCount: 0,
  effectiveRetrievalMode: "HYBRID",
  remote: {
    endpointUrl: "https://rag.example.internal/api/rag",
    remoteDataset: "team-shared",
    readOnly: true,
  },
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

test("# knowledge trigger guards Markdown headings (`# `, `##`) and fires on `#arch`", () => {
  // Negative controls: Markdown headings & inline hashes MUST NOT trigger
  expect(matchHashKnowledgeTrigger("# ")).toBeNull()
  expect(matchHashKnowledgeTrigger("# 标题")).toBeNull()
  expect(matchHashKnowledgeTrigger("# Heading")).toBeNull()
  expect(matchHashKnowledgeTrigger("##")).toBeNull()
  expect(matchHashKnowledgeTrigger("## Section")).toBeNull()
  expect(matchHashKnowledgeTrigger("##arch")).toBeNull()
  expect(matchHashKnowledgeTrigger("issue#123")).toBeNull()
  expect(matchHashKnowledgeTrigger("C#")).toBeNull()

  // Positive controls: `#` alone or `#query` after start/whitespace MUST trigger
  expect(matchHashKnowledgeTrigger("#")).toEqual({ query: "", start: 0, end: 1 })
  expect(matchHashKnowledgeTrigger("#arch")).toEqual({ query: "arch", start: 0, end: 5 })
  expect(matchHashKnowledgeTrigger("请参考 #架构")).toEqual({ query: "架构", start: 4, end: 7 })

  // Popup only opens when >= 1 dataset exists and no other popup is active
  expect(shouldOpenHashKnowledgePopup("#arch", 0, false)).toBe(false)
  expect(shouldOpenHashKnowledgePopup("#arch", 2, true)).toBe(false)
  expect(shouldOpenHashKnowledgePopup("# 标题", 2, false)).toBe(false)
  expect(shouldOpenHashKnowledgePopup("#arch", 2, false)).toBe(true)

  const filtered = filterDatasetsByHashQuery([SAMPLE_LOCAL_DATASET, SAMPLE_REMOTE_RO_DATASET], "arch")
  expect(filtered.map((d) => d.id)).toEqual(["kb-arch"])
})

test("buildSliceOverlayBlocks maps startOffset/endOffset with parent-child nesting and highlights X-Ray hit", () => {
  const source = "# Overview\nAlpha paragraph here.\nBeta paragraph here.\n# Tail\nEnd notes."
  const chunks = [
    {
      chunkId: "p-1",
      documentId: "doc-1",
      chunkRole: "PARENT",
      sectionTitle: "Overview",
      startOffset: 0,
      endOffset: 54,
      content: source.slice(0, 54),
    },
    {
      chunkId: "c-1",
      documentId: "doc-1",
      parentChunkId: "p-1",
      chunkRole: "CHILD",
      startOffset: 11,
      endOffset: 32,
      content: source.slice(11, 32),
    },
    {
      chunkId: "c-2",
      documentId: "doc-1",
      parentChunkId: "p-1",
      chunkRole: "CHILD",
      startOffset: 33,
      endOffset: 53,
      content: source.slice(33, 53),
    },
    {
      chunkId: "s-2",
      documentId: "doc-1",
      chunkRole: "STANDALONE",
      sectionTitle: "Tail",
      startOffset: 54,
      endOffset: source.length,
      content: source.slice(54),
    },
  ]

  const blocks = buildSliceOverlayBlocks(source, chunks)
  expect(blocks.length).toBe(2)
  expect(blocks[0].indexLabel).toBe("P1")
  expect(blocks[0].children.map((c) => c.indexLabel)).toEqual(["P1.1", "P1.2"])
  expect(blocks[0].children[0].text).toBe("Alpha paragraph here.")
  expect(blocks[1].indexLabel).toBe("#2")
  expect(blocks[1].text).toBe("# Tail\nEnd notes.")

  // Verify KnowledgeDocCanvas highlights the selected X-Ray child slice
  const html = renderToStaticMarkup(
    <KnowledgeDocCanvas
      dataset={SAMPLE_LOCAL_DATASET}
      document={{
        datasetId: "kb-arch",
        documentId: "doc-1",
        title: "Architecture.md",
        normalizedContent: source,
        updatedAt: Date.now(),
        chunks,
        mediaAssets: [],
        tables: [],
      }}
      loading={false}
      activeTab="slices"
      onTabChange={() => {}}
      livePreview={null}
      previewLoading={false}
      highlightedChunkId="c-2"
      resolveMediaUrl={(u) => u}
      onSaveInlineNote={async () => {}}
      onOpenCreateNote={() => {}}
      onTriggerUpload={() => {}}
      onOpenCreateDataset={() => {}}
    />,
  )
  expect(html).toContain('data-slice-id="c-2"')
  expect(html).toContain('data-highlighted="true"')
  expect(html).toContain("P1.2")
})

test("buildDocumentFolderTree preserves linked folder directory hierarchy", () => {
  const tree = buildDocumentFolderTree([
    { documentId: "d1", title: "intro.md", sourcePath: "docs/arch/intro.md", chunkCount: 3, updatedAt: 1 },
    { documentId: "d2", title: "api.md", sourcePath: "docs/api.md", chunkCount: 5, updatedAt: 2 },
    { documentId: "d3", title: "readme.md", sourceName: "readme.md", chunkCount: 2, updatedAt: 3 },
  ])
  expect(tree[0].isDir).toBe(true)
  expect(tree[0].name).toBe("docs")
  expect(tree[0].children[0].isDir).toBe(true)
  expect(tree[0].children[0].name).toBe("arch")
  expect(tree[0].children[0].children[0].document?.documentId).toBe("d1")
  expect(tree[1].isDir).toBe(false)
  expect(tree[1].document?.documentId).toBe("d3")
})

test("read-only remote shared dataset disables upload/edit/delete controls and displays notice", () => {
  expect(canMutateDataset(SAMPLE_LOCAL_DATASET)).toBe(true)
  expect(canMutateDataset(SAMPLE_REMOTE_RO_DATASET)).toBe(false)

  const sidebarHtml = renderToStaticMarkup(
    <TooltipProvider>
      <KnowledgeTreeSidebar
        width={260}
        datasets={[SAMPLE_REMOTE_RO_DATASET]}
        activeDatasetId={SAMPLE_REMOTE_RO_DATASET.id}
        activeDocumentId={null}
        documentsByDataset={{}}
        syncingDatasetId={null}
        uploadingDatasetId={null}
        onSelectDataset={() => {}}
        onSelectDocument={() => {}}
        onOpenCreateDataset={() => {}}
        onOpenLinkFolder={() => {}}
        onOpenCreateNote={() => {}}
        onOpenConnectRemote={() => {}}
        onUploadFiles={() => {}}
        onSyncDataset={() => {}}
        onRequestDeleteDataset={() => {}}
        onRequestDeleteDocument={() => {}}
      />
    </TooltipProvider>,
  )
  // Upload File and New Note buttons MUST NOT render for read-only remote dataset
  expect(sidebarHtml).not.toContain('aria-label="上传文件"')
  expect(sidebarHtml).not.toContain('aria-label="Upload File"')
  expect(sidebarHtml).not.toContain('aria-label="新建知识卡片"')
  expect(sidebarHtml).not.toContain('aria-label="New Note Card"')

  // Positive control: writable local dataset DOES render upload and note controls
  const localSidebarHtml = renderToStaticMarkup(
    <TooltipProvider>
      <KnowledgeTreeSidebar
        width={260}
        datasets={[SAMPLE_LOCAL_DATASET]}
        activeDatasetId={SAMPLE_LOCAL_DATASET.id}
        activeDocumentId={null}
        documentsByDataset={{}}
        syncingDatasetId={null}
        uploadingDatasetId={null}
        onSelectDataset={() => {}}
        onSelectDocument={() => {}}
        onOpenCreateDataset={() => {}}
        onOpenLinkFolder={() => {}}
        onOpenCreateNote={() => {}}
        onOpenConnectRemote={() => {}}
        onUploadFiles={() => {}}
        onSyncDataset={() => {}}
        onRequestDeleteDataset={() => {}}
        onRequestDeleteDocument={() => {}}
      />
    </TooltipProvider>,
  )
  expect(
    localSidebarHtml.includes('aria-label="上传文件"') ||
      localSidebarHtml.includes('aria-label="Upload File"'),
  ).toBe(true)

  const canvasHtml = renderToStaticMarkup(
    <KnowledgeDocCanvas
      dataset={SAMPLE_REMOTE_RO_DATASET}
      document={null}
      loading={false}
      activeTab="source"
      onTabChange={() => {}}
      livePreview={null}
      previewLoading={false}
      highlightedChunkId={null}
      resolveMediaUrl={(u) => u}
      onSaveInlineNote={async () => {}}
      onOpenCreateNote={() => {}}
      onTriggerUpload={() => {}}
      onOpenCreateDataset={() => {}}
    />,
  )
  expect(canvasHtml).toContain("https://rag.example.internal/api/rag")
})

test("profileRequiresReindex distinguishes hot-apply retrieval tuning from ingestion shadow rebuild", () => {
  const base = getPresetDefaultProfile("AUTO_ROUTING")

  // Retrieval-side tuning -> hot apply (no reindex!)
  expect(
    profileRequiresReindex(base, {
      ...base,
      topK: 10,
      searchTopK: 40,
      hybridVectorWeight: 0.75,
      enableQueryPlanner: true,
      enableReranker: true,
      confidenceThreshold: 0.4,
      autoAbstain: true,
      retrievalMode: "LEXICAL_ONLY",
    }),
  ).toBe(false)

  // Ingestion-side or embedding changes -> shadow reindex confirmation required
  expect(profileRequiresReindex(base, { ...base, preset: "TECH_DOC" })).toBe(true)
  expect(profileRequiresReindex(base, { ...base, chunker: "PARENT_CHILD" })).toBe(true)
  expect(profileRequiresReindex(base, { ...base, chunkSize: 600 })).toBe(true)
  expect(profileRequiresReindex(base, { ...base, chunkOverlap: 80 })).toBe(true)
  expect(profileRequiresReindex(base, { ...base, embeddingModel: "text-embedding-3-small" })).toBe(true)
  expect(profileRequiresReindex(base, { ...base, embeddingDimensions: 1536 })).toBe(true)
  expect(profileRequiresReindex(base, { ...base, enableVisionDescription: true })).toBe(true)
  expect(profileRequiresReindex(base, { ...base, enableRedactor: true })).toBe(true)

  const drawerHtml = renderToStaticMarkup(
    <KnowledgePipelineDrawer
      width={360}
      dataset={SAMPLE_LOCAL_DATASET}
      previewLoading={false}
      saving={false}
      onPreviewChange={() => {}}
      onApplyHot={async () => {}}
      onRequestShadowReindex={() => {}}
      onClose={() => {}}
    />,
  )
  expect(drawerHtml).toContain("AUTO_ROUTING" in viewsKnowledgeZh.knowledge.pipeline.presets ? "智能路由" : "")
})

test("RagModelsSection, KnowledgeXRayDrawer, KnowledgeMountPill, and CitationPeekPopover render cleanly", () => {
  const ragHtml = renderToStaticMarkup(
    <RagModelsSection
      value={{
        embedding: { provider: "", model: "", baseUrl: "", apiKeyRef: "", apiKey: "", dimensions: null },
        reranker: { enabled: false, provider: "", model: "", baseUrl: "", apiKeyRef: "", apiKey: "" },
      }}
      onSave={async () => {}}
    />,
  )
  expect(ragHtml).toContain("BM25")

  const xrayHtml = renderToStaticMarkup(
    <KnowledgeXRayDrawer
      width={360}
      activeDataset={SAMPLE_LOCAL_DATASET}
      allDatasetIds={[SAMPLE_LOCAL_DATASET.id]}
      selectedHitChunkId="c-1"
      searching={false}
      result={{
        query: "shadow rebuild",
        searchedDatasetIds: ["kb-arch"],
        hits: [
          {
            citationId: "S1",
            datasetId: "kb-arch",
            datasetName: "Architecture Specs",
            chunkId: "c-1",
            documentId: "doc-1",
            sourceName: "design.md",
            score: 0.912,
            retrievalScore: 0.85,
            fusionScore: 0.88,
            rerankScore: 0.912,
            retrieverSource: "BM25",
            content: "Shadow index swaps atomically.",
          },
        ],
        degradedToLexical: true,
        confidenceStatus: "SUFFICIENT",
        trace: {
          planningDurationMs: 2,
          retrieveDurationMs: 14,
          rerankDurationMs: 0,
          totalDurationMs: 16,
        },
        elapsedMs: 16,
      }}
      resolveMediaUrl={(u) => u}
      onRunSearch={async () => {}}
      onSelectHit={() => {}}
      onClose={() => {}}
    />,
  )
  expect(xrayHtml).toContain("xray-pipeline-chain")
  expect(xrayHtml).toContain("S1")
  expect(xrayHtml).toContain("0.912")

  const mountHtml = renderToStaticMarkup(
    <KnowledgeMountPill
      datasets={[SAMPLE_LOCAL_DATASET]}
      mount={{ sessionId: "s1", mountedDatasetIds: ["kb-arch"], retrievalMode: "TOOL_AUTO" }}
      connected={true}
      onToggleDataset={async () => {}}
      onChangeMode={async () => {}}
      onOpenKnowledgeWorkspace={() => {}}
    />,
  )
  expect(mountHtml).toContain("knowledge-mount-pill")

  const citeHtml = renderToStaticMarkup(
    <CitationPeekPopover
      citations={[
        {
          citationId: "S1",
          datasetId: "kb-arch",
          datasetName: "Architecture Specs",
          documentId: "doc-1",
          sourceName: "design.md",
          score: 0.91,
          snippet: "Shadow rebuild ensures zero downtime.",
        },
      ]}
    />,
  )
  expect(citeHtml).toContain("kb-citation-pill-S1")

  const mdHtml = renderToStaticMarkup(
    <MarkdownRenderer
      content={"The shadow store swaps atomically [S1], while `literal [S1] in code` stays untouched."}
      knowledgeCitations={[
        {
          citationId: "S1",
          datasetId: "kb-arch",
          datasetName: "Architecture Specs",
          documentId: "doc-1",
          sourceName: "design.md",
          score: 0.91,
          snippet: "Shadow rebuild ensures zero downtime.",
        },
      ]}
    />,
  )
  expect(mdHtml).toContain("kb-citation-pill-S1")
  expect(mdHtml).toContain("literal [S1] in code")
  expect((mdHtml.match(/kb-citation-pill-S1/g) || []).length).toBe(1)
})

test("ZH and EN knowledge i18n locale slices have 100% 1:1 key parity", () => {
  const zhKeys = collectLeafKeys(viewsKnowledgeZh)
  const enKeys = collectLeafKeys(viewsKnowledgeEn)
  expect(zhKeys.length).toBeGreaterThan(80)
  expect(zhKeys).toEqual(enKeys)
})

test("No per-message distill-to-KB button on assistant footers & zero hardcoded dark hex in new knowledge components", () => {
  const turnItemSrc = readFileSync(
    join(import.meta.dir, "../src/components/workbench/ChatTurnItem.tsx"),
    "utf8",
  )
  expect(turnItemSrc).not.toContain("沉淀到知识库")
  expect(turnItemSrc).not.toContain("Distill to Knowledge")

  const newFiles = [
    "../src/components/settings/RagModelsSection.tsx",
    "../src/components/knowledge/KnowledgeView.tsx",
    "../src/components/knowledge/KnowledgeTreeSidebar.tsx",
    "../src/components/knowledge/KnowledgeDocCanvas.tsx",
    "../src/components/knowledge/KnowledgeXRayDrawer.tsx",
    "../src/components/knowledge/KnowledgePipelineDrawer.tsx",
    "../src/components/knowledge/KnowledgeModals.tsx",
    "../src/components/knowledge/KnowledgeConfirmModals.tsx",
    "../src/components/knowledge/KnowledgeHeaderBar.tsx",
    "../src/components/knowledge/KnowledgeCitationDockPane.tsx",
    "../src/components/workbench/KnowledgeMountPill.tsx",
    "../src/components/workbench/KnowledgeMentionPopup.tsx",
    "../src/components/ai/CitationPeekPopover.tsx",
  ]
  for (const rel of newFiles) {
    const src = readFileSync(join(import.meta.dir, rel), "utf8")
    expect(src).not.toMatch(/#(?:0c0c0e|161619|18181c|121216|222228)/i)
  }
})

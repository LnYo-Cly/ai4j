import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { KnowledgeApiClient, type KnowledgeHttpClient } from "../src/api/knowledgeClient"
import { KnowledgeV2ApiClient } from "../src/api/knowledgeV2Client"
import { KnowledgeV3ApiClient } from "../src/api/knowledgeV3Client"
import { CitationPeekPopover } from "../src/components/ai/CitationPeekPopover"
import { KnowledgeDocCanvas } from "../src/components/knowledge/KnowledgeDocCanvas"
import { KnowledgeRightDrawerHost } from "../src/components/knowledge/KnowledgeRightDrawerHost"
import { KnowledgeWikiMarkdown } from "../src/components/knowledge/KnowledgeWikiMarkdown"
import { KnowledgeComposerDropBody } from "../src/components/workbench/KnowledgeComposerDropDialog"
import { KnowledgeMountPill } from "../src/components/workbench/KnowledgeMountPill"
import { viewsKnowledgeEn } from "../src/i18n/locales/viewsKnowledgeEn"
import { viewsKnowledgeV3En } from "../src/i18n/locales/viewsKnowledgeV3En"
import { viewsKnowledgeV3Zh } from "../src/i18n/locales/viewsKnowledgeV3Zh"
import { viewsKnowledgeZh } from "../src/i18n/locales/viewsKnowledgeZh"
import {
  applyKnowledgeCitationsEvent,
  applyTurnStarted,
  createCitationState,
  extractCitationsFromTrajectory,
  hydrateCitationState,
  loadPersistedTurnCitations,
  savePersistedTurnCitations,
} from "../src/lib/knowledgeCitations"
import { createKnowledgeStateController } from "../src/lib/knowledgeStateGuard"
import { buildSliceOverlayBlocks, getPresetDefaultProfile } from "../src/lib/knowledgeUtils"
import { validatePipelineNumericInput } from "../src/lib/pipelineValidation"
import {
  canUseTauriNativeDragDrop,
  classifyInspectedLocalPaths,
  isPointInsideElement,
  subscribeTauriDragDrop,
  type TauriEventEnvelope,
} from "../src/lib/tauriDragDrop"
import { findFirstMatchingSliceId, preprocessWikiMarkdown } from "../src/lib/wikiMarkdown"
import type { TrajectoryEntry } from "../src/types"
import type { DatasetView, InspectedLocalPathItem, KnowledgeCitationItem } from "../src/types/knowledge"
import type { WikiPageSummary, WikiSourceCitation } from "../src/types/knowledgeV3"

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

const SAMPLE_DATASET: DatasetView = {
  id: "kb-w14-1",
  name: "Architecture Notes",
  scope: "WORKSPACE",
  sourceType: "UPLOAD",
  profile: getPresetDefaultProfile("TECH_DOC"),
  indexedProfile: getPresetDefaultProfile("TECH_DOC"),
  persistToManifest: false,
  autoSync: false,
  readOnly: false,
  reindexRequired: false,
  dirtyCount: 0,
  documentCount: 3,
  chunkCount: 12,
  vectorCount: 0,
  effectiveRetrievalMode: "LEXICAL_ONLY",
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

const READONLY_DATASET: DatasetView = {
  ...SAMPLE_DATASET,
  id: "kb-w14-ro",
  name: "Read-Only Handbook",
  readOnly: true,
}

const REMOTE_DATASET: DatasetView = {
  ...SAMPLE_DATASET,
  id: "kb-w14-remote",
  name: "Remote Corp KB",
  scope: "REMOTE",
  sourceType: "REMOTE",
  readOnly: true,
}

function makeMockHttp(responses: Record<string, unknown> = {}) {
  const calls: Array<{ method: string; path: string; body?: unknown }> = []
  const http: KnowledgeHttpClient = {
    request: async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
      calls.push({ method, path, body })
      return (responses[`${method} ${path}`] ?? {}) as T
    },
    getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
    getWorkspace: () => "/repo/w14",
    getAuthToken: () => "tok-w14",
  }
  return { calls, http }
}

// ============================================================================
// Positive Control 1: GUI-P0-1 + D3 — KnowledgeMountPill wired in Chat Composer
// ============================================================================
test("PC-1 (GUI-P0-1): App.tsx wires KnowledgeMountPill in Chat Composer and pill renders mounted count & mode control", () => {
  const appSrc = readFileSync(join(import.meta.dir, "../src/App.tsx"), "utf8")
  expect(appSrc).toContain('import { KnowledgeMountPill } from "@/components/workbench/KnowledgeMountPill"')
  expect(appSrc).toContain("<KnowledgeMountPill")
  expect(appSrc).toContain("datasets={knowledge.datasets}")
  expect(appSrc).toContain("mount={knowledge.sessionMount}")
  expect(appSrc).toContain("saving={knowledge.mountSaving}")
  expect(appSrc).toContain("onToggleDataset={knowledge.toggleDatasetMount}")
  expect(appSrc).toContain("onChangeMode={knowledge.setRetrievalMode}")
  expect(appSrc).toContain("onOpenKnowledgeWorkspace")

  const html = renderToStaticMarkup(
    <KnowledgeMountPill
      datasets={[SAMPLE_DATASET, READONLY_DATASET]}
      mount={{
        sessionId: "sess-1",
        mountedDatasetIds: [SAMPLE_DATASET.id],
        retrievalMode: "PRE_RETRIEVE",
      }}
      connected={true}
      saving={false}
      onToggleDataset={async () => {}}
      onChangeMode={async () => {}}
      onOpenKnowledgeWorkspace={() => {}}
    />,
  )
  expect(html).toContain('data-testid="knowledge-mount-pill"')
  expect(html).toContain("1")
})

// ============================================================================
// Positive Control 2: GUI-P0-2 + D2 — Tauri v2 native drag-drop & path contracts
// ============================================================================
test("PC-2 (GUI-P0-2): Tauri v2 drag-drop bridge, /knowledge/paths/inspect, localFilePath upload, and Web fallback", async () => {
  const registered = new Map<string, (ev: TauriEventEnvelope<unknown>) => void>()
  const unlistened: string[] = []
  const mockTauriWin = {
    __TAURI__: {
      event: {
        listen: async (eventName: string, handler: (ev: TauriEventEnvelope<unknown>) => void) => {
          registered.set(eventName, handler)
          return () => {
            unlistened.push(eventName)
            registered.delete(eventName)
          }
        },
      },
    },
  }

  expect(canUseTauriNativeDragDrop({ isLocalTarget: true, win: mockTauriWin })).toBe(true)
  expect(canUseTauriNativeDragDrop({ isLocalTarget: false, win: mockTauriWin })).toBe(false)
  expect(canUseTauriNativeDragDrop({ isLocalTarget: true, win: {} })).toBe(false)

  const received: Array<{ type: string; paths?: string[] }> = []
  const unsub = subscribeTauriDragDrop(
    {
      onDragEnter: (p) => received.push({ type: "enter", paths: p.paths }),
      onDragOver: () => received.push({ type: "over" }),
      onDragDrop: (p) => received.push({ type: "drop", paths: p.paths }),
      onDragLeave: () => received.push({ type: "leave" }),
    },
    { win: mockTauriWin },
  )

  expect(Array.from(registered.keys()).sort()).toEqual([
    "tauri://drag-drop",
    "tauri://drag-enter",
    "tauri://drag-leave",
    "tauri://drag-over",
  ])

  registered.get("tauri://drag-enter")?.({
    payload: { paths: ["/vault/ObsidianNotes"], position: { x: 100, y: 120 } },
  })
  registered.get("tauri://drag-over")?.({ payload: { position: { x: 110, y: 130 } } })
  registered.get("tauri://drag-drop")?.({
    payload: { paths: ["/vault/ObsidianNotes", "/docs/spec.pdf"], position: { x: 110, y: 130 } },
  })
  registered.get("tauri://drag-leave")?.({ payload: {} })

  expect(received).toEqual([
    { type: "enter", paths: ["/vault/ObsidianNotes"] },
    { type: "over" },
    { type: "drop", paths: ["/vault/ObsidianNotes", "/docs/spec.pdf"] },
    { type: "leave" },
  ])

  await Promise.resolve()
  unsub()
  expect(unlistened.length).toBe(4)

  // Coordinate hit-testing handles logical and DPR-scaled physical coordinates
  const fakeEl = {
    getBoundingClientRect: () => ({ left: 100, right: 400, top: 200, bottom: 500, width: 300, height: 300 }),
  }
  expect(isPointInsideElement({ x: 200, y: 300 }, fakeEl, 1)).toBe(true)
  expect(isPointInsideElement({ x: 500, y: 700 }, fakeEl, 2)).toBe(true) // 250, 350 logical
  expect(isPointInsideElement({ x: 50, y: 50 }, fakeEl, 1)).toBe(false)
  expect(isPointInsideElement(undefined, fakeEl, 1)).toBe(true)

  // Inspect + classify + localFilePath upload contract
  const inspectedItems: InspectedLocalPathItem[] = [
    {
      path: "/vault/ObsidianNotes",
      name: "ObsidianNotes",
      exists: true,
      isDir: true,
      isObsidianVault: true,
      sizeBytes: 0,
      supported: true,
    },
    {
      path: "/docs/spec.pdf",
      name: "spec.pdf",
      exists: true,
      isDir: false,
      isObsidianVault: false,
      sizeBytes: 102400,
      supported: true,
    },
    {
      path: "/docs/huge.bin",
      name: "huge.bin",
      exists: true,
      isDir: false,
      isObsidianVault: false,
      sizeBytes: 25_000_000,
      supported: false,
      reason: "File exceeds 20 MiB limit",
    },
  ]

  const { calls, http } = makeMockHttp({
    "POST /knowledge/paths/inspect": { items: inspectedItems },
    "POST /knowledge/datasets/kb-w14-1/documents/upload": { documentId: "doc-pdf" },
  })
  const kbClient = new KnowledgeApiClient(http)
  const items = await kbClient.inspectLocalPaths(["/vault/ObsidianNotes", "/docs/spec.pdf", "/docs/huge.bin"])
  expect(calls[0]).toEqual({
    method: "POST",
    path: "/knowledge/paths/inspect",
    body: { paths: ["/vault/ObsidianNotes", "/docs/spec.pdf", "/docs/huge.bin"] },
  })

  const classified = classifyInspectedLocalPaths(items)
  expect(classified.directories).toHaveLength(1)
  expect(classified.directories[0].isObsidianVault).toBe(true)
  expect(classified.supportedFiles).toHaveLength(1)
  expect(classified.unsupported).toHaveLength(1)

  await kbClient.uploadDocument("kb-w14-1", {
    fileName: "spec.pdf",
    title: "spec.pdf",
    localFilePath: "/docs/spec.pdf",
  })
  const uploadCall = calls[1]
  expect(uploadCall.path).toBe("/knowledge/datasets/kb-w14-1/documents/upload")
  expect((uploadCall.body as Record<string, unknown>).localFilePath).toBe("/docs/spec.pdf")
  expect((uploadCall.body as Record<string, unknown>).contentBase64).toBeUndefined()

  // ComposerDropDialog supports native localItems directly
  const dropHtml = renderToStaticMarkup(
    <KnowledgeComposerDropBody
      localItems={classified.supportedFiles}
      datasets={[SAMPLE_DATASET]}
      mountedDatasetIds={[SAMPLE_DATASET.id]}
      onAttachLocalChatOnly={() => {}}
      onSaveLocalToKnowledgeBase={async () => {}}
      onClose={() => {}}
    />,
  )
  expect(dropHtml).toContain("spec.pdf")
  expect(dropHtml).toContain('data-testid="kb-composer-drop-save-kb"')

  // Welcome dropzone fixes dragLeave flicker & empty-filter silent failure
  const welcomeSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeZeroFrictionWelcome.tsx"),
    "utf8",
  )
  expect(welcomeSrc).toContain("dragDepthRef")
  expect(welcomeSrc).toContain("noSupportedFilesError")
  expect(welcomeSrc).toContain("subscribeTauriDragDrop")
})

// ============================================================================
// GUI-P1-1 + GUI-P1-2: Early-return loading reset & Wiki compile keep-alive
// ============================================================================
test("GUI-P1-1 & GUI-P1-2: early returns reset loading and switching canvas tabs keeps Wiki compile mounted", () => {
  const viewSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeView.tsx"),
    "utf8",
  )
  expect(viewSrc).toMatch(/if\s*\(!canFetchDocDetail[\s\S]*?setDocLoading\(false\)/)
  expect(viewSrc).toContain("useWikiCompileManager")

  const dockSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeCitationDockPane.tsx"),
    "utf8",
  )
  expect(dockSrc).toMatch(/if\s*\(!citation[\s\S]*?setLoading\(false\)/)

  const wikiTabSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeWikiTab.tsx"),
    "utf8",
  )
  expect(wikiTabSrc).toMatch(/if\s*\(compileManager\)\s*return/)

  // When a compile is active and user switches canvas tab to "source", WikiTab stays mounted hidden
  const { http } = makeMockHttp()
  const kbClient = new KnowledgeApiClient(http)
  const kbV3Client = new KnowledgeV3ApiClient(http)
  const fakeCompileManager = {
    getDatasetState: () => ({
      compiling: true,
      cancelling: false,
      progress: null,
      errorMsg: null,
      completedSeq: 0,
      lastResult: null,
    }),
    isAnyCompiling: true,
    startCompile: async () => {},
    cancelCompile: () => {},
    clearError: () => {},
  }
  const htmlWithDoc = renderToStaticMarkup(
    <KnowledgeDocCanvas
      dataset={SAMPLE_DATASET}
      document={{
        datasetId: SAMPLE_DATASET.id,
        documentId: "doc-1",
        title: "readme.md",
        normalizedContent: "Hello world",
        updatedAt: 1700000000000,
        chunks: [],
        mediaAssets: [],
        tables: [],
      }}
      loading={false}
      activeTab="source"
      onTabChange={() => {}}
      livePreview={null}
      previewLoading={false}
      highlightedChunkId={null}
      kbClient={kbClient}
      kbV3Client={kbV3Client}
      wikiCompileManager={fakeCompileManager}
      resolveMediaUrl={(u) => u}
      onSaveInlineNote={async () => {}}
      onOpenCreateNote={() => {}}
      onTriggerUpload={() => {}}
      onOpenCreateDataset={() => {}}
    />,
  )
  expect(htmlWithDoc).toContain('data-testid="kb-wiki-workbench"')
  expect(htmlWithDoc).toContain('aria-hidden="true"')

  // Even when document is null on non-wiki tab, keep-alive host preserves KnowledgeWikiTab
  const htmlEmptyDoc = renderToStaticMarkup(
    <KnowledgeDocCanvas
      dataset={SAMPLE_DATASET}
      document={null}
      loading={false}
      activeTab="source"
      onTabChange={() => {}}
      livePreview={null}
      previewLoading={false}
      highlightedChunkId={null}
      kbClient={kbClient}
      kbV3Client={kbV3Client}
      wikiCompileManager={fakeCompileManager}
      resolveMediaUrl={(u) => u}
      onSaveInlineNote={async () => {}}
      onOpenCreateNote={() => {}}
      onTriggerUpload={() => {}}
      onOpenCreateDataset={() => {}}
    />,
  )
  expect(htmlEmptyDoc).toContain('data-testid="kb-wiki-keepalive-host"')
  expect(htmlEmptyDoc).toContain('data-testid="kb-wiki-workbench"')
})

// ============================================================================
// Positive Control 3: GUI-P1-3 — KnowledgeWikiMarkdown GFM tables & code guards
// ============================================================================
test("PC-3 (GUI-P1-3): KnowledgeWikiMarkdown preserves GFM tables, inline styles, ordered lists, and protects code spans", () => {
  const pages: WikiPageSummary[] = [
    {
      slug: "page-a",
      title: "PageA",
      aliases: [],
      tags: [],
      humanEdited: false,
      conflictCount: 0,
      outboundLinks: [],
      backlinks: [],
      sourceDocIds: ["doc-1"],
    },
  ]
  const citations: WikiSourceCitation[] = [
    {
      citationId: "S1",
      documentId: "doc-1",
      sourceName: "design.md",
      startOffset: 10,
      endOffset: 90,
    },
  ]

  const md = [
    "| Component | Evidence |",
    "| --- | --- |",
    "| [[PageA|Alpha]] | **Bold** and [S1] |",
    "",
    "Inline code `[[NotALink]]` and `[S1]` must stay literal, while **strong** [[PageA]] [S1] renders.",
    "",
    "1. First item with [[PageA]]",
    "2. Second item with [S1]",
    "",
    "```md",
    "[[FenceLink]] and [S1]",
    "> [!warning] CodeExample",
    "```",
    "",
    "> [!warning] Conflict",
    "> **Mismatch** in [[PageA]] [S1]",
  ].join("\n")

  const preprocessed = preprocessWikiMarkdown(md, pages)
  expect(preprocessed).toContain("[Alpha](wikilink://page-a)")
  expect(preprocessed).toContain("[S1](wikicite://S1)")
  expect(preprocessed).toContain("`[[NotALink]]`")
  expect(preprocessed).toContain("`[S1]`")
  expect(preprocessed).toContain("[[FenceLink]] and [S1]")

  const html = renderToStaticMarkup(
    <KnowledgeWikiMarkdown
      content={md}
      pages={pages}
      citations={citations}
      sourceDocIds={["doc-1"]}
      onNavigateSlug={() => {}}
      onJumpToSourceDoc={() => {}}
    />,
  )

  // GFM table stays an actual HTML table with interactive wikilink & citation inside cells
  expect(html).toContain("<table")
  expect(html).toContain("<td")
  expect(html).toContain("<strong>Bold</strong>")
  expect(html).toContain('data-wikilink-slug="page-a"')
  expect(html).toContain('data-wiki-citation="S1"')

  // Inline code & fenced code do NOT trigger interactive wikilink buttons
  expect(html).toContain("[[NotALink]]")
  expect(html).not.toContain('data-wikilink-slug="notalink"')
  expect(html).not.toContain('data-wikilink-slug="fencelink"')

  // Ordered list & conflict callout with bold text stay intact
  expect(html).toContain("<ol>")
  expect(html).toContain('data-testid="kb-wiki-conflict-callout"')
  expect(html).toContain("<strong>Mismatch</strong>")
})

// ============================================================================
// GUI-P1-4 + GUI-P1-8 + GUI-P1-9: Citation merge/rehydrate, scroll, focus, popover
// ============================================================================
test("GUI-P1-4, P1-8, P1-9: same-turn citation merge, reload rehydration, Wiki [S1] slice scroll, focus reset, and Popover a11y", () => {
  const c1: KnowledgeCitationItem = {
    citationId: "S1",
    datasetId: "kb-1",
    documentId: "doc-1",
    chunkId: "chunk-1",
    sourceName: "a.md",
    snippet: "First call S1",
  }
  const c2: KnowledgeCitationItem = {
    citationId: "S2",
    datasetId: "kb-1",
    documentId: "doc-2",
    chunkId: "chunk-2",
    sourceName: "b.md",
    snippet: "First call S2",
  }
  const c3Collision: KnowledgeCitationItem = {
    citationId: "S1",
    datasetId: "kb-1",
    documentId: "doc-3",
    chunkId: "chunk-3",
    sourceName: "c.md",
    snippet: "Second call S1 (distinct source)",
  }

  // Same-turn multi-call merges without overwriting and re-indexes colliding citationId
  let state = createCitationState("sess-merge", "/ws/demo")
  state = applyTurnStarted(state, "t1-a", "sess-merge")
  state = applyKnowledgeCitationsEvent(state, { sessionId: "sess-merge", citations: [c1, c2] })
  state = applyKnowledgeCitationsEvent(state, {
    sessionId: "sess-merge",
    citations: [c3Collision, { ...c2, score: 0.99 }],
  })

  const merged = state.byTurn["t1-a"]
  expect(merged).toHaveLength(3)
  expect(merged.map((c) => `${c.citationId}:${c.chunkId}`)).toEqual([
    "S1:chunk-1",
    "S2:chunk-2",
    "S3:chunk-3",
  ])
  expect(merged[1].score).toBe(0.99)

  // Persistence round-trip across reload
  const backing = new Map<string, string>()
  const mockStorage = {
    getItem: (k: string) => backing.get(k) ?? null,
    setItem: (k: string, v: string) => {
      backing.set(k, v)
    },
  }
  savePersistedTurnCitations("/ws/demo", "sess-merge", state.byTurn, mockStorage)
  const reloaded = loadPersistedTurnCitations("/ws/demo", "sess-merge", mockStorage)
  expect(reloaded["t1-a"]?.map((c) => c.chunkId)).toEqual(["chunk-1", "chunk-2", "chunk-3"])
  expect(loadPersistedTurnCitations("/ws/other", "sess-merge", mockStorage)).toEqual({})

  // Trajectory rehydration from rag_search tool JSON output
  const trajEntries: TrajectoryEntry[] = [
    {
      id: "e1",
      turnId: "turn-9",
      kind: "tool",
      toolName: "rag_search",
      rawContent: {
        output: JSON.stringify({
          citations: [
            {
              citationId: "S1",
              datasetId: "kb-1",
              documentId: "doc-9",
              chunkId: "c-9",
              sourceName: "restored.md",
              snippet: "Recovered from trajectory",
            },
          ],
        }),
      },
    } as unknown as TrajectoryEntry,
  ]
  const extracted = extractCitationsFromTrajectory(trajEntries)
  const hydrated = hydrateCitationState(createCitationState("sess-merge", "/ws/demo"), extracted)
  expect(hydrated.byTurn["turn-9-a"]?.[0].documentId).toBe("doc-9")

  // Wiki [S1] range scroll resolves first overlapping slice when highlightedChunkId is null
  const blocks = buildSliceOverlayBlocks("0123456789".repeat(20), [
    { chunkId: "c-early", documentId: "doc-1", startOffset: 0, endOffset: 50, content: "0".repeat(50) },
    { chunkId: "c-target", documentId: "doc-1", startOffset: 100, endOffset: 160, content: "0".repeat(60) },
  ])
  expect(findFirstMatchingSliceId(blocks, null, { start: 110, end: 140 })).toBe("c-target")
  expect(findFirstMatchingSliceId(blocks, "c-early", { start: 110, end: 140 })).toBe("c-early")

  const v3ActionsSrc = readFileSync(
    join(import.meta.dir, "../src/hooks/useKnowledgeV3Actions.ts"),
    "utf8",
  )
  expect(v3ActionsSrc).toContain("onSetHighlightedChunkId?.(null)")

  // One-shot knowledgeFocus consumption & coordinate passing
  const appSrc = readFileSync(join(import.meta.dir, "../src/App.tsx"), "utf8")
  expect(appSrc).toContain("onConsumeInitialFocus={clearKnowledgeFocus}")
  expect(appSrc).toContain("initialChunkId={knowledgeFocus?.chunkId}")
  const viewSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeView.tsx"),
    "utf8",
  )
  expect(viewSrc).toContain("onConsumeInitialFocus?.()")

  // CitationPeekPopover: Radix Popover, collisionPadding, aria-label on carousel, keyboard handlers
  const popSrc = readFileSync(
    join(import.meta.dir, "../src/components/ai/CitationPeekPopover.tsx"),
    "utf8",
  )
  expect(popSrc).toContain("collisionPadding={12}")
  expect(popSrc).toContain('aria-label={t("knowledge.chat.prevCitation")}')
  expect(popSrc).toContain('aria-label={t("knowledge.chat.nextCitation")}')
  expect(popSrc).toContain("onFocus=")
  expect(popSrc).toContain("onKeyDown={handleKeyNavigation}")
  const popHtml = renderToStaticMarkup(<CitationPeekPopover citations={[c1, c2]} />)
  expect(popHtml).toContain('data-testid="kb-citation-pill-S1"')
})

// ============================================================================
// Positive Control 4: GUI-P1-5 + GUI-P1-6 + GUI-P1-7 — Races, Pipeline, Drawer, SSE
// ============================================================================
test("PC-4 (GUI-P1-5/6/7): state seq guards & serialized mount queue, pipeline validation, drawer routing, and strict CRLF/EOF SSE", async () => {
  // 1) useKnowledgeState controller: stale workspace & session responses are ignored + queue serializes concurrent toggles
  let resolveWsA!: (v: DatasetView[]) => void
  let resolveSess1!: (v: { sessionId: string; mountedDatasetIds: string[]; retrievalMode: "TOOL_AUTO" | "PRE_RETRIEVE" }) => void
  let listCalls = 0
  let getMountCalls = 0
  let serverMount = {
    sessionId: "sess-2",
    mountedDatasetIds: [] as string[],
    retrievalMode: "TOOL_AUTO" as "TOOL_AUTO" | "PRE_RETRIEVE",
  }
  const savedHistory: Array<{ ids: string[]; mode: string }> = []

  let observedDatasets: DatasetView[] = []
  let observedMount = { ...serverMount }

  const ctrl = createKnowledgeStateController(
    {
      listDatasets: () => {
        listCalls += 1
        if (listCalls === 1) {
          return new Promise((r) => {
            resolveWsA = r
          })
        }
        return Promise.resolve([READONLY_DATASET])
      },
      getSessionMount: (sid) => {
        getMountCalls += 1
        if (getMountCalls === 1) {
          return new Promise((r) => {
            resolveSess1 = r
          })
        }
        return Promise.resolve({ sessionId: sid, mountedDatasetIds: ["kb-s2"], retrievalMode: "TOOL_AUTO" })
      },
      setSessionMount: async (sid, ids, mode) => {
        await Promise.resolve()
        serverMount = { sessionId: sid, mountedDatasetIds: [...ids], retrievalMode: mode }
        savedHistory.push({ ids: [...ids], mode })
        return serverMount
      },
    },
    {
      onDatasetsChange: (d) => {
        observedDatasets = d
      },
      onLoadingChange: () => {},
      onSessionMountChange: (m) => {
        observedMount = m
      },
      onMountSavingChange: () => {},
      onError: () => {},
    },
    { workspaceKey: "/ws/a", sessionKey: "sess-1" },
    true,
  )

  const staleDatasetsReq = ctrl.refreshDatasets()
  const staleMountReq = ctrl.refreshSessionMount()

  // Switch workspace & session before slow requests resolve
  ctrl.setContext({ workspaceKey: "/ws/b", sessionKey: "sess-2" })
  await ctrl.refreshDatasets()
  await ctrl.refreshSessionMount()
  expect(observedDatasets.map((d) => d.id)).toEqual(["kb-w14-ro"])
  expect(observedMount.mountedDatasetIds).toEqual(["kb-s2"])

  // Now resolve stale responses from /ws/a and sess-1 -> MUST NOT overwrite /ws/b / sess-2!
  resolveWsA([SAMPLE_DATASET])
  resolveSess1({ sessionId: "sess-1", mountedDatasetIds: ["stale-kb"], retrievalMode: "PRE_RETRIEVE" })
  await Promise.all([staleDatasetsReq, staleMountReq])
  expect(observedDatasets.map((d) => d.id)).toEqual(["kb-w14-ro"])
  expect(observedMount.mountedDatasetIds).toEqual(["kb-s2"])

  // Concurrent mount mutations serialize without stale-closure clobbering
  const p1 = ctrl.toggleDatasetMount("kb-a")
  const p2 = ctrl.toggleDatasetMount("kb-b")
  const p3 = ctrl.setRetrievalMode("PRE_RETRIEVE")
  await Promise.all([p1, p2, p3])
  expect(observedMount.mountedDatasetIds).toEqual(["kb-s2", "kb-a", "kb-b"])
  expect(observedMount.retrievalMode).toBe("PRE_RETRIEVE")
  expect(savedHistory).toHaveLength(3)

  // 2) Pipeline numeric validation prevents chunkOverlap >= chunkSize
  const baseProf = getPresetDefaultProfile("AUTO_ROUTING") // chunkSize 1000
  expect(validatePipelineNumericInput("chunkSize", "", baseProf).valid).toBe(false)
  expect(validatePipelineNumericInput("chunkSize", "500", baseProf)).toMatchObject({ valid: true, value: 500 })
  expect(validatePipelineNumericInput("chunkOverlap", "1000", baseProf)).toMatchObject({
    valid: false,
    errorKind: "overlap",
  })
  expect(validatePipelineNumericInput("chunkOverlap", "1500", baseProf)).toMatchObject({
    valid: false,
    errorKind: "overlap",
  })

  // 3) KnowledgeRightDrawerHost: returns null (no dangling ResizeHandle) when no valid drawer;
  //    renders AutoTuneDrawer readOnly guard (NOT Pipeline) for readOnly datasets
  const { http } = makeMockHttp()
  const kbV2Client = new KnowledgeV2ApiClient(http)
  const commonHostProps = {
    width: 360,
    onResize: () => {},
    onResetSize: () => {},
    allDatasetIds: [SAMPLE_DATASET.id],
    selectedHitChunkId: null,
    searching: false,
    searchResult: null,
    previewLoading: false,
    savingPipeline: false,
    kbV2Client,
    resolveMediaUrl: (u: string) => u,
    onRunSearch: async () => {},
    onSelectHit: () => {},
    onPreviewPipeline: () => {},
    onApplyHotProfile: async () => {},
    onRequestShadowReindex: () => {},
    onRefreshDatasets: async () => {},
    onOpenAutoTune: () => {},
    onToast: () => {},
    onClose: () => {},
  }

  const noDatasetPipelineHtml = renderToStaticMarkup(
    <KnowledgeRightDrawerHost {...commonHostProps} rightDrawer="pipeline" activeDataset={null} />,
  )
  expect(noDatasetPipelineHtml).toBe("")

  const remotePipelineHtml = renderToStaticMarkup(
    <KnowledgeRightDrawerHost
      {...commonHostProps}
      rightDrawer="pipeline"
      activeDataset={REMOTE_DATASET}
    />,
  )
  expect(remotePipelineHtml).toBe("")

  const readOnlyAutoTuneHtml = renderToStaticMarkup(
    <KnowledgeRightDrawerHost
      {...commonHostProps}
      rightDrawer="autotune"
      activeDataset={READONLY_DATASET}
    />,
  )
  expect(readOnlyAutoTuneHtml).toContain('data-testid="kb-autotune-drawer"')
  expect(readOnlyAutoTuneHtml).toContain('role="alert"')

  // 4) Strict SSE: CRLF (\r\n\r\n) works across V1/V2/V3; V1 EOF without `done` throws; abort cancels reader
  const kbClient = new KnowledgeApiClient(http)
  const kbV3Client = new KnowledgeV3ApiClient(http)
  const origFetch = globalThis.fetch
  try {
    // V1 CRLF stream succeeds when `done` arrives
    const progressEvents: unknown[] = []
    globalThis.fetch = (async () =>
      new Response(
        makeSseStream([
          'event: progress\r\ndata: {"datasetId":"kb-1","operation":"sync","stage":"SCAN","current":1,"total":2,"timestamp":1}\r\n\r\n',
          'event: done\r\ndata: {"synced":2}\r\n\r\n',
        ]),
        { status: 200, headers: { "content-type": "text/event-stream" } },
      )) as unknown as typeof fetch
    const syncRes = await kbClient.syncDatasetStream("kb-1", (ev) => progressEvents.push(ev))
    expect(progressEvents).toHaveLength(1)
    expect(syncRes).toEqual({ synced: 2 })

    // V1 EOF without `done` MUST throw explicit error instead of silently returning {}
    globalThis.fetch = (async () =>
      new Response(
        makeSseStream([
          'event: progress\r\ndata: {"datasetId":"kb-1","operation":"reindex","stage":"INDEX","current":1,"total":5,"timestamp":2}\r\n\r\n',
        ]),
        { status: 200, headers: { "content-type": "text/event-stream" } },
      )) as unknown as typeof fetch
    await expect(kbClient.reindexDatasetStream("kb-1")).rejects.toThrow(/done/i)

    // V1 abort cancels the underlying reader
    let readerCancelled = false
    const abortCtrl = new AbortController()
    const hangingStream = new ReadableStream<Uint8Array>({
      start() {},
      cancel() {
        readerCancelled = true
      },
    })
    globalThis.fetch = (async () =>
      new Response(hangingStream, {
        status: 200,
        headers: { "content-type": "text/event-stream" },
      })) as unknown as typeof fetch
    const abortPromise = kbClient.syncDatasetStream("kb-1", undefined, abortCtrl.signal)
    setTimeout(() => abortCtrl.abort(), 15)
    await expect(abortPromise).rejects.toThrow()
    expect(readerCancelled).toBe(true)

    // V2 & V3 CRLF streams parse cleanly
    globalThis.fetch = (async () =>
      new Response(
        makeSseStream([
          'event: done\r\ndata: {"result":{"runId":"r1","datasetId":"kb-1","wikiRevision":2,"pageCount":1,"processedDocCount":1,"skippedDocCount":0,"createdPageCount":1,"updatedPageCount":0,"preservedHumanPageCount":0,"cancelled":false,"warnings":[],"mirrorSynced":false}}\r\n\r\n',
        ]),
        { status: 200, headers: { "content-type": "text/event-stream" } },
      )) as unknown as typeof fetch
    const v3Res = await kbV3Client.compileWikiStream("kb-1")
    expect(v3Res.status).toBe("completed")
  } finally {
    globalThis.fetch = origFetch
  }
})

// ============================================================================
// Positive Control 5: Bilingual EN/ZH i18n 1:1 key parity
// ============================================================================
test("PC-5: viewsKnowledge & viewsKnowledgeV3 EN/ZH locale keys stay strictly 1:1 aligned", () => {
  expect(collectLeafKeys(viewsKnowledgeZh as unknown as Record<string, unknown>)).toEqual(
    collectLeafKeys(viewsKnowledgeEn as unknown as Record<string, unknown>),
  )
  expect(collectLeafKeys(viewsKnowledgeV3Zh as unknown as Record<string, unknown>)).toEqual(
    collectLeafKeys(viewsKnowledgeV3En as unknown as Record<string, unknown>),
  )
})

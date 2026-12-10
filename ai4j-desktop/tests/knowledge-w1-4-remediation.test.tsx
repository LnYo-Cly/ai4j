import { afterEach, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React, { act, useState } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { KnowledgeApiClient, type KnowledgeHttpClient } from "../src/api/knowledgeClient"
import { KnowledgeV2ApiClient } from "../src/api/knowledgeV2Client"
import { KnowledgeV3ApiClient } from "../src/api/knowledgeV3Client"
import { CitationPeekPopover } from "../src/components/ai/CitationPeekPopover"
import { KnowledgeDocCanvas } from "../src/components/knowledge/KnowledgeDocCanvas"
import { KnowledgeRightDrawerHost } from "../src/components/knowledge/KnowledgeRightDrawerHost"
import { KnowledgeWikiMarkdown } from "../src/components/knowledge/KnowledgeWikiMarkdown"
import { KnowledgeWikiTab } from "../src/components/knowledge/KnowledgeWikiTab"
import { KnowledgeComposerDropBody } from "../src/components/workbench/KnowledgeComposerDropDialog"
import { KnowledgeMountPill } from "../src/components/workbench/KnowledgeMountPill"
import { useComposerKnowledgeDrop } from "../src/hooks/useComposerKnowledgeDrop"
import { useWikiCompileManager, type WikiCompileManager } from "../src/hooks/useWikiCompileManager"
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
  buildLocalChatAttachmentBlock,
  canUseTauriNativeDragDrop,
  classifyInspectedLocalPaths,
  inferLocalMimeType,
  isChatOnlyLocalMediaItem,
  isPointInsideElement,
  subscribeTauriDragDrop,
  toLocalFileUrl,
  type TauriEventEnvelope,
} from "../src/lib/tauriDragDrop"
import { findFirstMatchingSliceId, preprocessWikiMarkdown } from "../src/lib/wikiMarkdown"
import type { TrajectoryEntry, TypedBlock } from "../src/types"
import type { DatasetView, InspectedLocalPathItem, KnowledgeCitationItem } from "../src/types/knowledge"
import type {
  WikiCompileProgressEvent,
  WikiCompileResult,
  WikiIndexResponse,
  WikiPageDetail,
  WikiPageSummary,
  WikiSourceCitation,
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
  const composerSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/FloatingComposerCard.tsx"), "utf8")
  expect(appSrc).toContain("<FloatingComposerCard")
  expect(appSrc).toContain("knowledge={knowledge}")
  expect(appSrc).toContain("onOpenKnowledgeWorkspace")
  expect(composerSrc).toContain('import { KnowledgeMountPill } from "@/components/workbench/KnowledgeMountPill"')
  expect(composerSrc).toContain("<KnowledgeMountPill")
  expect(composerSrc).toContain("datasets={knowledge.datasets}")
  expect(composerSrc).toContain("mount={knowledge.sessionMount}")
  expect(composerSrc).toContain("saving={knowledge.mountSaving}")
  expect(composerSrc).toContain("onToggleDataset={knowledge.toggleDatasetMount}")
  expect(composerSrc).toContain("onChangeMode={knowledge.setRetrievalMode}")
  expect(composerSrc).toContain("onOpenKnowledgeWorkspace={onOpenKnowledgeWorkspace}")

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
  expect(wikiTabSrc).toMatch(/if\s*\(hasCompileManager\)\s*return/)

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
  const secondaryViewsSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/AppSecondaryViews.tsx"), "utf8")
  expect(appSrc).toContain("onClearKnowledgeFocus={clearKnowledgeFocus}")
  expect(appSrc).toContain("knowledgeFocus={knowledgeFocus}")
  expect(secondaryViewsSrc).toContain("onConsumeInitialFocus={onClearKnowledgeFocus}")
  expect(secondaryViewsSrc).toContain("initialChunkId={knowledgeFocus?.chunkId}")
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

// ============================================================================
// Minimal deterministic DOM shim for React 19 `createRoot` + `act` effect tests
// ============================================================================
interface FakeNode {
  nodeType: number
  nodeName: string
  tagName?: string
  ownerDocument: FakeDocument
  parentNode: FakeNode | null
  childNodes: FakeNode[]
  nodeValue?: string
  attributes?: Map<string, string>
  listeners?: Map<string, Set<(ev: unknown) => void>>
  style?: Record<string, string>
  classList?: { contains: (cls: string) => boolean; add: (cls: string) => void; remove: (cls: string) => void }
  value?: string
  defaultValue?: string
  type?: string
  disabled?: boolean
  checked?: boolean
  defaultChecked?: boolean
  namespaceURI?: string
  readonly firstChild: FakeNode | null
  readonly lastChild: FakeNode | null
  readonly nextSibling: FakeNode | null
  readonly previousSibling: FakeNode | null
  textContent: string
  appendChild(child: FakeNode): FakeNode
  insertBefore(child: FakeNode, ref: FakeNode | null): FakeNode
  removeChild(child: FakeNode): FakeNode
  setAttribute?(name: string, val: string): void
  setAttributeNS?(_ns: string | null, name: string, val: string): void
  getAttribute?(name: string): string | null
  removeAttribute?(name: string): void
  hasAttribute?(name: string): boolean
  addEventListener?(type: string, fn: (ev: unknown) => void): void
  removeEventListener?(type: string, fn: (ev: unknown) => void): void
  dispatchEvent?(ev: Record<string, unknown>): boolean
  querySelectorAll?(selector: string): FakeNode[]
}

interface FakeDocument {
  nodeType: number
  nodeName: string
  defaultView: unknown
  body: FakeNode
  documentElement: FakeNode
  activeElement: FakeNode | null
  createElement(tag: string): FakeNode
  createElementNS(ns: string, tag: string): FakeNode
  createTextNode(text: string): FakeNode
  createComment(text: string): FakeNode
  addEventListener(type: string, fn: (ev: unknown) => void): void
  removeEventListener(type: string, fn: (ev: unknown) => void): void
}

function createMinimalDom() {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()

  function makeNode(nodeType: number, nodeName: string, ownerDocument: FakeDocument, ns?: string): FakeNode {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
    const node: FakeNode = {
      nodeType,
      nodeName,
      tagName: nodeType === 1 ? nodeName : undefined,
      ownerDocument,
      parentNode: null,
      childNodes: [],
      attributes: attrs,
      listeners,
      style: {},
      classList: { contains: () => false, add: () => {}, remove: () => {} },
      namespaceURI: ns,
      get firstChild() {
        return this.childNodes[0] ?? null
      },
      get lastChild() {
        return this.childNodes[this.childNodes.length - 1] ?? null
      },
      get nextSibling() {
        if (!this.parentNode) return null
        const idx = this.parentNode.childNodes.indexOf(this)
        return idx >= 0 ? (this.parentNode.childNodes[idx + 1] ?? null) : null
      },
      get previousSibling() {
        if (!this.parentNode) return null
        const idx = this.parentNode.childNodes.indexOf(this)
        return idx > 0 ? (this.parentNode.childNodes[idx - 1] ?? null) : null
      },
      get textContent(): string {
        if (this.nodeType === 3 || this.nodeType === 8) return this.nodeValue ?? ""
        return this.childNodes.map((c) => c.textContent).join("")
      },
      set textContent(val: string) {
        if (this.nodeType === 3 || this.nodeType === 8) {
          this.nodeValue = String(val ?? "")
          return
        }
        for (const c of this.childNodes) c.parentNode = null
        this.childNodes = []
        if (val) {
          this.appendChild(ownerDocument.createTextNode(String(val)))
        }
      },
      appendChild(child: FakeNode) {
        if (child.parentNode) child.parentNode.removeChild(child)
        child.parentNode = this
        this.childNodes.push(child)
        return child
      },
      insertBefore(child: FakeNode, ref: FakeNode | null) {
        if (child.parentNode) child.parentNode.removeChild(child)
        if (!ref) return this.appendChild(child)
        const idx = this.childNodes.indexOf(ref)
        if (idx < 0) return this.appendChild(child)
        child.parentNode = this
        this.childNodes.splice(idx, 0, child)
        return child
      },
      removeChild(child: FakeNode) {
        const idx = this.childNodes.indexOf(child)
        if (idx >= 0) {
          this.childNodes.splice(idx, 1)
          child.parentNode = null
        }
        return child
      },
      setAttribute(name: string, val: string) {
        attrs.set(name, String(val))
        if (name === "value") this.value = String(val)
      },
      setAttributeNS(_ns: string | null, name: string, val: string) {
        attrs.set(name, String(val))
      },
      getAttribute(name: string) {
        return attrs.get(name) ?? null
      },
      removeAttribute(name: string) {
        attrs.delete(name)
      },
      hasAttribute(name: string) {
        return attrs.has(name)
      },
      addEventListener(type: string, fn: (ev: unknown) => void) {
        let set = listeners.get(type)
        if (!set) {
          set = new Set()
          listeners.set(type, set)
        }
        set.add(fn)
      },
      removeEventListener(type: string, fn: (ev: unknown) => void) {
        listeners.get(type)?.delete(fn)
      },
      dispatchEvent(ev: Record<string, unknown>) {
        ev.target = ev.target ?? this
        ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true })
        ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true })
        const path: FakeNode[] = []
        let cur: FakeNode | null = this
        while (cur) {
          path.push(cur)
          cur = cur.parentNode
        }
        for (const n of path) {
          ev.currentTarget = n
          for (const fn of n.listeners?.get(String(ev.type)) ?? []) fn(ev)
          if (ev.cancelBubble) break
        }
        if (!ev.cancelBubble) {
          ev.currentTarget = ownerDocument
          for (const fn of docListeners.get(String(ev.type)) ?? []) fn(ev)
        }
        return !ev.defaultPrevented
      },
      querySelectorAll(selector: string) {
        const out: FakeNode[] = []
        const testIdMatch = /^\[data-testid="([^"]+)"\]$/.exec(selector)
        const walk = (n: FakeNode) => {
          if (n.nodeType === 1) {
            if (testIdMatch) {
              if (n.getAttribute?.("data-testid") === testIdMatch[1]) out.push(n)
            } else if (n.tagName?.toLowerCase() === selector.toLowerCase()) {
              out.push(n)
            }
          }
          for (const c of n.childNodes) walk(c)
        }
        walk(this)
        return out
      },
    }
    return node
  }

  const doc: FakeDocument = {
    nodeType: 9,
    nodeName: "#document",
    defaultView: null,
    body: null as unknown as FakeNode,
    documentElement: null as unknown as FakeNode,
    activeElement: null,
    createElement(tag: string) {
      return makeNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml")
    },
    createElementNS(ns: string, tag: string) {
      return makeNode(1, tag.toUpperCase(), doc, ns)
    },
    createTextNode(text: string) {
      const n = makeNode(3, "#text", doc)
      n.nodeValue = String(text ?? "")
      return n
    },
    createComment(text: string) {
      const n = makeNode(8, "#comment", doc)
      n.nodeValue = String(text ?? "")
      return n
    },
    addEventListener(type: string, fn: (ev: unknown) => void) {
      let set = docListeners.get(type)
      if (!set) {
        set = new Set()
        docListeners.set(type, set)
      }
      set.add(fn)
    },
    removeEventListener(type: string, fn: (ev: unknown) => void) {
      docListeners.get(type)?.delete(fn)
    },
  }

  doc.documentElement = doc.createElement("html")
  doc.body = doc.createElement("body")
  doc.documentElement.appendChild(doc.body)

  const win = {
    document: doc,
    window: null as unknown,
    navigator: { userAgent: "bun-test" },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    HTMLElement: function HTMLElement() {},
    HTMLIFrameElement: function HTMLIFrameElement() {},
    Element: function Element() {},
    SVGElement: function SVGElement() {},
    Event: class FakeEvent {
      type: string
      bubbles: boolean
      cancelable: boolean
      constructor(type: string, init?: { bubbles?: boolean; cancelable?: boolean }) {
        this.type = type
        this.bubbles = Boolean(init?.bubbles)
        this.cancelable = Boolean(init?.cancelable)
      }
    },
    addEventListener: doc.addEventListener,
    removeEventListener: doc.removeEventListener,
    setTimeout: globalThis.setTimeout.bind(globalThis),
    clearTimeout: globalThis.clearTimeout.bind(globalThis),
    requestAnimationFrame: (cb: (t: number) => void) => globalThis.setTimeout(() => cb(Date.now()), 0),
    cancelAnimationFrame: (id: number) => globalThis.clearTimeout(id),
    getComputedStyle: () => ({}),
  }
  win.window = win
  doc.defaultView = win

  return { doc, win }
}

let activeDomRestore: (() => void) | null = null
afterEach(() => {
  if (activeDomRestore) {
    const restore = activeDomRestore
    activeDomRestore = null
    restore()
  }
})

async function withMinimalDom<T>(fn: (ctx: { doc: FakeDocument; container: FakeNode }) => Promise<T>): Promise<T> {
  const g = globalThis as Record<string, unknown>
  const prevWindow = g.window
  const prevDocument = g.document
  const prevNode = g.Node
  const prevHTMLElement = g.HTMLElement
  const prevHTMLIFrameElement = g.HTMLIFrameElement
  const prevElement = g.Element
  const prevSVGElement = g.SVGElement
  const prevEvent = g.Event
  const prevAct = g.IS_REACT_ACT_ENVIRONMENT
  const restore = () => {
    g.window = prevWindow
    g.document = prevDocument
    g.Node = prevNode
    g.HTMLElement = prevHTMLElement
    g.HTMLIFrameElement = prevHTMLIFrameElement
    g.Element = prevElement
    g.SVGElement = prevSVGElement
    g.Event = prevEvent
    g.IS_REACT_ACT_ENVIRONMENT = prevAct
  }
  activeDomRestore = restore
  const { doc, win } = createMinimalDom()
  g.window = win
  g.document = doc
  g.Node = win.Node
  g.HTMLElement = win.HTMLElement
  g.HTMLIFrameElement = win.HTMLIFrameElement
  g.Element = win.Element
  g.SVGElement = win.SVGElement
  g.Event = win.Event
  g.IS_REACT_ACT_ENVIRONMENT = true
  const container = doc.createElement("div")
  doc.body.appendChild(container)
  try {
    return await fn({ doc, container })
  } finally {
    if (activeDomRestore === restore) activeDomRestore = null
    restore()
  }
}

function getReactProps(node: FakeNode): Record<string, unknown> {
  const rec = node as unknown as Record<string, unknown>
  const propsKey = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  return propsKey && rec[propsKey] && typeof rec[propsKey] === "object"
    ? (rec[propsKey] as Record<string, unknown>)
    : {}
}

// ============================================================================
// Rework F-01 Regression & Positive Control:
// useWikiCompileManager stability + KnowledgeWikiTab state preservation across
// parent re-renders, compile progress ticks, and post-compile index/page reload
// ============================================================================
test("F-01 (Rework PC): useWikiCompileManager stays stable; KnowledgeWikiTab preserves unsaved edits & selected page across re-renders/progress ticks and reloads on completion", async () => {
  await withMinimalDom(async ({ container }) => {
    const samplePageSummary: WikiPageSummary = {
      slug: "arch",
      title: "Architecture",
      summary: "Core architecture overview",
      aliases: [],
      tags: [],
      humanEdited: false,
      conflictCount: 0,
      outboundLinks: [],
      backlinks: [],
      sourceDocIds: ["doc-1"],
    }
    const sampleIndex: WikiIndexResponse = {
      datasetId: SAMPLE_DATASET.id,
      datasetName: SAMPLE_DATASET.name,
      wikiRevision: 1,
      pageCount: 1,
      obsidianVault: false,
      indexMarkdown: "# Index\n- [[arch]]",
      pages: [samplePageSummary],
    }
    const samplePageDetail: WikiPageDetail = {
      datasetId: SAMPLE_DATASET.id,
      slug: "arch",
      title: "Architecture",
      summary: "Core architecture overview",
      markdownBody: "Original body content.",
      humanEdited: false,
      wikiRevision: 1,
      aliases: [],
      tags: [],
      outboundLinks: [],
      backlinks: [],
      sourceDocIds: ["doc-1"],
      sourceCitations: [],
      conflicts: [],
    }

    let getWikiIndexCalls = 0
    let getWikiPageCalls = 0
    let onCompileProgress: ((ev: WikiCompileProgressEvent) => void) | null = null
    let resolveCompile!: (outcome: { status: "completed"; result: WikiCompileResult }) => void

    const { http } = makeMockHttp()
    const kbClient = new KnowledgeApiClient(http)
    const kbV3Client = new KnowledgeV3ApiClient(http)
    kbV3Client.getWikiIndex = async () => {
      getWikiIndexCalls += 1
      return { ...sampleIndex, wikiRevision: getWikiIndexCalls }
    }
    kbV3Client.getWikiPage = async (_dsId, slug) => {
      getWikiPageCalls += 1
      return { ...samplePageDetail, slug, wikiRevision: getWikiPageCalls }
    }
    kbV3Client.compileWikiStream = async (_dsId, _req, onProgress) => {
      onCompileProgress = onProgress ?? null
      return new Promise((resolve) => {
        resolveCompile = resolve
      })
    }

    const observedManagers: WikiCompileManager[] = []
    let triggerParentRerender!: () => void
    let latestManager!: WikiCompileManager

    function Harness() {
      const [tick, setTick] = useState(0)
      triggerParentRerender = () => setTick((n) => n + 1)
      // Intentionally pass fresh inline callbacks on every render like KnowledgeView does
      const compileManager = useWikiCompileManager({
        kbV3Client,
        onRefreshDatasets: async () => {},
        onToast: () => {},
      })
      observedManagers.push(compileManager)
      latestManager = compileManager
      return (
        <div data-tick={tick}>
          <KnowledgeWikiTab
            dataset={SAMPLE_DATASET}
            kbClient={kbClient}
            kbV3Client={kbV3Client}
            isLocalTarget={true}
            compileManager={compileManager}
            onRefreshDatasets={async () => {}}
            onToast={() => {}}
          />
        </div>
      )
    }

    const root = createRoot(container as unknown as Element)
    await act(async () => {
      root.render(<Harness />)
    })

    // 1) Initial mount loads Wiki index exactly once
    expect(getWikiIndexCalls).toBe(1)
    expect(getWikiPageCalls).toBe(0)

    // 2) Select Wiki page `arch`
    const pageButtons = container.querySelectorAll?.("button") ?? []
    const archBtn = pageButtons.find((b) => b.textContent.includes("Architecture"))
    expect(archBtn).toBeDefined()
    await act(async () => {
      ;(getReactProps(archBtn!).onClick as () => void)?.()
    })
    expect(getWikiPageCalls).toBe(1)

    // 3) Enter edit mode and write unsaved draft content
    const editBtn = (container.querySelectorAll?.("button") ?? []).find(
      (b) => b.getAttribute?.("data-testid") === "kb-wiki-edit-btn" || b.textContent.includes("Edit"),
    )
    expect(editBtn).toBeDefined()
    await act(async () => {
      ;(getReactProps(editBtn!).onClick as () => void)?.()
    })
    const inputs = container.querySelectorAll?.("input") ?? []
    const textareas = container.querySelectorAll?.("textarea") ?? []
    expect(inputs.length).toBeGreaterThan(0)
    expect(textareas.length).toBeGreaterThan(0)
    await act(async () => {
      ;(getReactProps(inputs[0]).onChange as (e: { target: { value: string } }) => void)?.({
        target: { value: "Unsaved Draft Title" },
      })
      ;(getReactProps(textareas[0]).onChange as (e: { target: { value: string } }) => void)?.({
        target: { value: "Unsaved Draft Markdown Body" },
      })
    })
    expect(getReactProps(inputs[0]).value).toBe("Unsaved Draft Title")
    expect(getReactProps(textareas[0]).value).toBe("Unsaved Draft Markdown Body")

    // 4) Unrelated parent re-renders MUST keep compileManager stable, preserve unsaved edits, and NOT re-fetch index
    const mgrBeforeRerender = latestManager
    await act(async () => {
      triggerParentRerender()
    })
    await act(async () => {
      triggerParentRerender()
    })
    expect(latestManager).toBe(mgrBeforeRerender)
    expect(latestManager.getDatasetState).toBe(mgrBeforeRerender.getDatasetState)
    expect(latestManager.startCompile).toBe(mgrBeforeRerender.startCompile)
    expect(latestManager.cancelCompile).toBe(mgrBeforeRerender.cancelCompile)
    expect(getWikiIndexCalls).toBe(1)
    expect(getReactProps((container.querySelectorAll?.("input") ?? [])[0]).value).toBe("Unsaved Draft Title")
    expect(getReactProps((container.querySelectorAll?.("textarea") ?? [])[0]).value).toBe("Unsaved Draft Markdown Body")

    // 5) Start background Wiki compile and emit 3 SSE progress ticks
    let compilePromise!: Promise<void>
    await act(async () => {
      compilePromise = latestManager.startCompile({
        datasetId: SAMPLE_DATASET.id,
        incremental: true,
        language: "en",
      })
    })
    const mgrWhileCompiling = latestManager
    expect(mgrWhileCompiling.isAnyCompiling).toBe(true)
    expect(mgrWhileCompiling.getDatasetState).toBe(mgrBeforeRerender.getDatasetState)
    expect(mgrWhileCompiling.startCompile).toBe(mgrBeforeRerender.startCompile)
    expect(mgrWhileCompiling.cancelCompile).toBe(mgrBeforeRerender.cancelCompile)

    for (let step = 1; step <= 3; step++) {
      await act(async () => {
        onCompileProgress?.({
          runId: "run-1",
          datasetId: SAMPLE_DATASET.id,
          phase: "SYNTHESIZING",
          processedDocs: step,
          totalDocs: 3,
          pagesGenerated: step,
          percent: step * 33,
        })
      })
      // Manager object remains referentially identical during progress ticks
      expect(latestManager).toBe(mgrWhileCompiling)
    }

    // CRITICAL F-01 invariant: zero spurious getWikiIndex calls & unsaved edits survive all progress ticks
    expect(getWikiIndexCalls).toBe(1)
    expect(getWikiPageCalls).toBe(1)
    expect(getReactProps((container.querySelectorAll?.("input") ?? [])[0]).value).toBe("Unsaved Draft Title")
    expect(getReactProps((container.querySelectorAll?.("textarea") ?? [])[0]).value).toBe("Unsaved Draft Markdown Body")

    // 6) Complete compile -> completedSeq increments -> reloads index AND active selected page
    await act(async () => {
      resolveCompile({
        status: "completed",
        result: {
          runId: "run-1",
          datasetId: SAMPLE_DATASET.id,
          wikiRevision: 5,
          pageCount: 1,
          processedDocCount: 3,
          skippedDocCount: 0,
          createdPageCount: 0,
          updatedPageCount: 1,
          preservedHumanPageCount: 0,
          cancelled: false,
          warnings: [],
          mirrorSynced: false,
        },
      })
      await compilePromise
    })
    expect(latestManager.getDatasetState(SAMPLE_DATASET.id).completedSeq).toBe(1)
    expect(getWikiIndexCalls).toBe(2)
    expect(getWikiPageCalls).toBe(2)

    await act(async () => {
      root.unmount()
    })
  })
})

// ============================================================================
// Rework F-02 Regression & Positive Control:
// Part A: handleAttachLocalChatOnly emits RFC 8089 file:/// URL + mimeType
// Part B: Strict media-only classification + rejected toast in pure & mixed drops
// ============================================================================
test("F-02 (Rework PC): local chat attachment emits file:/// url + mimeType and rejects >20MiB/empty/binary/missing paths with unsupportedPathsNotice toast (including mixed drops)", async () => {
  // Part A: Pure URL encoding + MIME inference checks across Windows drive, UNC, and POSIX paths
  expect(toLocalFileUrl("D:\\Projects\\My Docs\\spec #1 (100%).pdf")).toBe(
    "file:///D:/Projects/My%20Docs/spec%20%231%20(100%25).pdf",
  )
  expect(toLocalFileUrl("\\\\nas-01\\team share\\photo #2.png")).toBe(
    "file://nas-01/team%20share/photo%20%232.png",
  )
  expect(toLocalFileUrl("/workspace/笔记/report #1?.md")).toBe(
    "file:///workspace/%E7%AC%94%E8%AE%B0/report%20%231%3F.md",
  )
  expect(toLocalFileUrl("file:///already/encoded.pdf")).toBe("file:///already/encoded.pdf")

  expect(inferLocalMimeType("spec.pdf")).toBe("application/pdf")
  expect(inferLocalMimeType("notes.md")).toBe("text/markdown")
  expect(inferLocalMimeType("diagram.png")).toBe("image/png")
  expect(inferLocalMimeType("clip.mp3")).toBe("audio/mpeg")
  expect(inferLocalMimeType("demo.mp4")).toBe("video/mp4")
  expect(inferLocalMimeType("unknown.xyz")).toBe("application/octet-stream")

  const builtBlock = buildLocalChatAttachmentBlock({
    path: "D:\\Projects\\My Docs\\spec #1.pdf",
    name: "spec #1.pdf",
    exists: true,
    isDir: false,
    isObsidianVault: false,
    sizeBytes: 4096,
    supported: true,
  })
  expect(builtBlock).toEqual({
    type: "DOCUMENT",
    name: "spec #1.pdf",
    mimeType: "application/pdf",
    url: "file:///D:/Projects/My%20Docs/spec%20%231.pdf",
    path: "D:\\Projects\\My Docs\\spec #1.pdf",
    sizeBytes: 4096,
  })

  // Part B pure classifier check: oversized or empty media MUST NOT pass as chat-only media
  expect(
    isChatOnlyLocalMediaItem({
      path: "/media/ok.png",
      name: "ok.png",
      exists: true,
      isDir: false,
      isObsidianVault: false,
      sizeBytes: 12345,
      supported: false,
      reason: "Unsupported file type: .png",
    }),
  ).toBe(true)
  expect(
    isChatOnlyLocalMediaItem({
      path: "/media/huge.png",
      name: "huge.png",
      exists: true,
      isDir: false,
      isObsidianVault: false,
      sizeBytes: 25_000_000,
      supported: false,
      reason: "File exceeds 20 MiB limit",
    }),
  ).toBe(false)
  expect(
    isChatOnlyLocalMediaItem({
      path: "/media/empty.png",
      name: "empty.png",
      exists: true,
      isDir: false,
      isObsidianVault: false,
      sizeBytes: 0,
      supported: false,
      reason: "File is empty",
    }),
  ).toBe(false)

  // End-to-end hook execution with React 19 createRoot + act
  await withMinimalDom(async ({ container }) => {
    let nextInspectResult: InspectedLocalPathItem[] = []
    const appendedBatches: TypedBlock[][] = []
    const toasts: string[] = []
    const createdDatasets: Array<Record<string, unknown>> = []
    const mountedIds: string[] = []

    const { http } = makeMockHttp()
    const kbClient = new KnowledgeApiClient(http)
    kbClient.inspectLocalPaths = async () => nextInspectResult
    kbClient.createDataset = async (input) => {
      createdDatasets.push(input as unknown as Record<string, unknown>)
      return { ...SAMPLE_DATASET, id: "kb-linked-1", name: input.name }
    }
    kbClient.syncDatasetStream = async () => ({})

    let hookApi!: ReturnType<typeof useComposerKnowledgeDrop>
    function DropHarness() {
      hookApi = useComposerKnowledgeDrop({
        active: true,
        connected: true,
        isLocalTarget: true,
        kbClient,
        datasets: [SAMPLE_DATASET],
        refreshDatasets: async () => {},
        ensureDatasetMounted: async (id) => {
          mountedIds.push(id)
        },
        onAttachChatFiles: async () => {},
        onAppendAttachments: (blocks) => {
          appendedBatches.push(blocks)
        },
        onToast: (msg) => {
          toasts.push(msg)
        },
      })
      return <div />
    }

    const root = createRoot(container as unknown as Element)
    await act(async () => {
      root.render(<DropHarness />)
    })

    // 1) "Only attach to this chat" emits file:/// url + mimeType + path + sizeBytes
    await act(async () => {
      hookApi.handleAttachLocalChatOnly([
        {
          path: "D:\\Docs\\Quarterly Report #1.pdf",
          name: "Quarterly Report #1.pdf",
          exists: true,
          isDir: false,
          isObsidianVault: false,
          sizeBytes: 8192,
          supported: true,
        },
      ])
    })
    expect(appendedBatches).toHaveLength(1)
    expect(appendedBatches[0][0]).toEqual({
      type: "DOCUMENT",
      name: "Quarterly Report #1.pdf",
      mimeType: "application/pdf",
      url: "file:///D:/Docs/Quarterly%20Report%20%231.pdf",
      path: "D:\\Docs\\Quarterly Report #1.pdf",
      sizeBytes: 8192,
    })

    // 2) Rejected-only drop (>20 MiB PDF, empty file, .exe, .zip, missing path, >20 MiB PNG, empty PNG)
    appendedBatches.length = 0
    toasts.length = 0
    nextInspectResult = [
      { path: "/docs/huge.pdf", name: "huge.pdf", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 25_000_000, supported: false, reason: "File exceeds 20 MiB limit" },
      { path: "/docs/empty.md", name: "empty.md", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 0, supported: false, reason: "File is empty" },
      { path: "/bin/setup.exe", name: "setup.exe", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 4096, supported: false, reason: "Unsupported file type: .exe" },
      { path: "/tmp/archive.zip", name: "archive.zip", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 4096, supported: false, reason: "Unsupported file type: .zip" },
      { path: "/missing/ghost.md", name: "ghost.md", exists: false, isDir: false, isObsidianVault: false, sizeBytes: 0, supported: false, reason: "Path does not exist" },
      { path: "/media/huge.png", name: "huge.png", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 25_000_000, supported: false, reason: "File exceeds 20 MiB limit" },
      { path: "/media/empty.png", name: "empty.png", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 0, supported: false, reason: "File is empty" },
    ]
    await act(async () => {
      await hookApi.handleNativeDropPaths(nextInspectResult.map((i) => i.path))
    })
    expect(appendedBatches).toHaveLength(0)
    expect(hookApi.pendingLocalItems).toBeNull()
    expect(toasts).toHaveLength(1)
    expect(toasts[0]).toContain("7")
    expect(toasts[0]).toContain("File exceeds 20 MiB limit")

    // 3) Mixed drop: directory + valid KB PDF + genuine PNG + oversized PDF + .exe
    appendedBatches.length = 0
    toasts.length = 0
    createdDatasets.length = 0
    mountedIds.length = 0
    nextInspectResult = [
      { path: "/vault/Notes", name: "Notes", exists: true, isDir: true, isObsidianVault: true, sizeBytes: 0, supported: true },
      { path: "/docs/valid.pdf", name: "valid.pdf", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 12000, supported: true },
      { path: "/media/chart.png", name: "chart.png", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 51200, supported: false, reason: "Unsupported file type: .png" },
      { path: "/docs/oversized.pdf", name: "oversized.pdf", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 30_000_000, supported: false, reason: "File exceeds 20 MiB limit" },
      { path: "/bin/tool.exe", name: "tool.exe", exists: true, isDir: false, isObsidianVault: false, sizeBytes: 8192, supported: false, reason: "Unsupported file type: .exe" },
    ]
    await act(async () => {
      await hookApi.handleNativeDropPaths(nextInspectResult.map((i) => i.path))
    })
    expect(createdDatasets).toHaveLength(1)
    expect(createdDatasets[0]).toMatchObject({ sourceType: "LINKED_FOLDER", preset: "TECH_DOC" })
    expect(mountedIds).toEqual(["kb-linked-1"])
    expect(hookApi.pendingLocalItems?.map((i) => i.name)).toEqual(["valid.pdf"])
    expect(appendedBatches).toHaveLength(1)
    expect(appendedBatches[0]).toEqual([
      {
        type: "IMAGE",
        name: "chart.png",
        mimeType: "image/png",
        url: "file:///media/chart.png",
        path: "/media/chart.png",
        sizeBytes: 51200,
      },
    ])
    // Rejected items still emit unsupportedPathsNotice toast even alongside valid dir + KB file!
    expect(toasts.some((m) => m.includes("2") && m.includes("File exceeds 20 MiB limit"))).toBe(true)

    await act(async () => {
      root.unmount()
    })
  })
})

// ============================================================================
// Rework N-01..N-02 Cleanups Verification
// ============================================================================
test("N-01 & N-02 cleanups: popover pointer guard, stable Wiki container, preview abort on doc switch, and useEffect context sync", () => {
  const popSrc = readFileSync(
    join(import.meta.dir, "../src/components/ai/CitationPeekPopover.tsx"),
    "utf8",
  )
  expect(popSrc).toContain("pointerDownRef")
  expect(popSrc).toContain("onPointerDown=")

  const canvasSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeDocCanvas.tsx"),
    "utf8",
  )
  expect(canvasSrc).not.toContain("const hiddenWikiHost")
  expect(canvasSrc.match(/<KnowledgeWikiTab/g)?.length).toBe(1)

  const viewSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeView.tsx"),
    "utf8",
  )
  expect(viewSrc).toMatch(/previewSeqRef\.current\s*\+=\s*1[\s\S]*?previewAbortRef\.current\?\.abort\(\)[\s\S]*?if\s*\(!canFetchDocDetail/)

  const stateSrc = readFileSync(
    join(import.meta.dir, "../src/hooks/useKnowledgeState.ts"),
    "utf8",
  )
  expect(stateSrc).toMatch(/useEffect\(\(\)\s*=>\s*\{\s*controllerRef\.current\?\.setConnected\(connected\)\s*controllerRef\.current\?\.setContext\(\{\s*workspaceKey,\s*sessionKey\s*\}\)/)
})

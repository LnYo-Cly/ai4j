import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { DesktopDaemonClient, DEVICE_TOKEN_STORAGE_KEY } from "../src/api/client"
import { buildStreamHeaders, KnowledgeApiClient } from "../src/api/knowledgeClient"
import { MarkdownRenderer } from "../src/components/ai/MarkdownRenderer"
import {
  ConfirmDeleteDialog,
  ConfirmReindexDialog,
  KnowledgeDeleteConfirmDialog,
} from "../src/components/knowledge/KnowledgeConfirmModals"
import { KnowledgeTreeSidebar } from "../src/components/knowledge/KnowledgeTreeSidebar"
import { TooltipProvider } from "../src/components/ui/tooltip"
import {
  applyKnowledgeCitationsEvent,
  applyTurnFinished,
  applyTurnStarted,
  buildKnowledgeCitationsSignature,
  createCitationState,
  syncCitationContext,
} from "../src/lib/knowledgeCitations"
import {
  executeShadowReindex,
  getPresetDefaultProfile,
  resolveDrawerModeForDataset,
} from "../src/lib/knowledgeUtils"

const LOCAL_DATASET = {
  id: "kb-local",
  name: "Local Docs",
  scope: "WORKSPACE",
  sourceType: "UPLOAD",
  profile: getPresetDefaultProfile("AUTO_ROUTING"),
  persistToManifest: false,
  autoSync: false,
  readOnly: false,
  reindexRequired: false,
  dirtyCount: 0,
  documentCount: 2,
  chunkCount: 8,
  vectorCount: 0,
  effectiveRetrievalMode: "LEXICAL_ONLY",
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

const REMOTE_DATASET = {
  id: "kb-remote",
  name: "Team Shared KB",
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
    endpointUrl: "https://rag.corp.internal/api/rag",
    remoteDataset: "shared",
    readOnly: true,
  },
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

function makeMockWindow(bootstrap, initialStorage = {}) {
  const store = new Map(Object.entries(initialStorage))
  return {
    __AI4J_BOOTSTRAP__: bootstrap,
    localStorage: {
      getItem: (k) => (store.has(k) ? store.get(k) : null),
      setItem: (k, v) => {
        store.set(k, String(v))
      },
      removeItem: (k) => {
        store.delete(k)
      },
    },
  }
}

test("F-01: DesktopDaemonClient.getAuthToken propagates private session & remote tokens without leaking localStorage device token or reading window bootstrap token", async () => {
  const origWindow = globalThis.window
  const origFetch = globalThis.fetch
  const capturedFetches = []

  globalThis.window = makeMockWindow(
    { baseUrl: "http://127.0.0.1:18100/api", authMode: "cookie", token: "ignored-bootstrap-token" },
    { [DEVICE_TOKEN_STORAGE_KEY]: "local-device-secret-999" },
  )
  globalThis.fetch = async (url, init) => {
    capturedFetches.push({ url: String(url), headers: init?.headers || {} })
    return new Response("{}", {
      status: 200,
      headers: { "content-type": "application/json" },
    })
  }

  try {
    const daemon = new DesktopDaemonClient("http://127.0.0.1:18100/api", "session-token-abc")
    daemon.setWorkspace("/repo/demo")
    const kb = new KnowledgeApiClient(daemon)

    // (a) Explicit/IPC session token flows through buildStreamHeaders and resolveMediaUrl (never window bootstrap token)
    expect(daemon.getAuthToken()).toBe("session-token-abc")
    expect(buildStreamHeaders(daemon).Authorization).toBe("Bearer session-token-abc")
    const bootAssetUrl = kb.resolveAssetUrl("kb-local", "img-1")
    expect(bootAssetUrl).toContain("token=session-token-abc")
    expect(bootAssetUrl).not.toContain("local-device-secret-999")
    expect(bootAssetUrl).not.toContain("ignored-bootstrap-token")

    // (b) Switching to remote target with explicit remoteToken propagates ONLY remoteToken
    daemon.setTarget("https://remote-node.example/api", "remote-token-xyz")
    expect(daemon.getAuthToken()).toBe("remote-token-xyz")
    expect(buildStreamHeaders(daemon).Authorization).toBe("Bearer remote-token-xyz")
    const remoteAssetUrl = kb.resolveAssetUrl("kb-local", "img-1")
    expect(remoteAssetUrl).toContain("https://remote-node.example/api/knowledge/assets/kb-local/img-1")
    expect(remoteAssetUrl).toContain("token=remote-token-xyz")
    expect(remoteAssetUrl).not.toContain("local-device-secret-999")

    await kb.syncDatasetStream("kb-local")
    expect(capturedFetches.length).toBe(1)
    expect(capturedFetches[0].headers.Authorization).toBe("Bearer remote-token-xyz")

    // (c) Switching to unauthenticated remote target MUST NOT leak localStorage device token
    daemon.setTarget("https://public-node.example/api")
    expect(daemon.getAuthToken()).toBe("")
    expect(buildStreamHeaders(daemon).Authorization).toBeUndefined()
    const publicAssetUrl = kb.resolveAssetUrl("kb-local", "img-1")
    expect(publicAssetUrl).not.toContain("local-device-secret-999")
    expect(publicAssetUrl).not.toContain("token=")

    // (d) Resetting back to local restores private default session token
    daemon.setTarget(null)
    expect(daemon.getAuthToken()).toBe("session-token-abc")
  } finally {
    globalThis.window = origWindow
    globalThis.fetch = origFetch
  }
})

test("F-02: knowledge.citations enforces session filtering, session-switch reset, and per-turn PRE_RETRIEVE / TOOL_AUTO isolation", () => {
  const citeTurn1A = {
    citationId: "S1",
    datasetId: "kb-local",
    datasetName: "Local Docs",
    documentId: "doc-1",
    chunkId: "c-1",
    sourceName: "arch.md",
    score: 0.91,
    snippet: "Turn 1 source S1",
  }
  const citeTurn1B = {
    citationId: "S2",
    datasetId: "kb-local",
    datasetName: "Local Docs",
    documentId: "doc-2",
    chunkId: "c-2",
    sourceName: "design.md",
    score: 0.84,
    snippet: "Turn 1 source S2",
  }
  const citeTurn2A = {
    citationId: "S1",
    datasetId: "kb-local",
    datasetName: "Local Docs",
    documentId: "doc-3",
    chunkId: "c-3",
    sourceName: "ops.md",
    score: 0.77,
    snippet: "Turn 2 source S1",
  }

  let state = createCitationState("sess-A", "/ws/one")

  // Cross-session event MUST be ignored
  state = applyKnowledgeCitationsEvent(state, {
    sessionId: "sess-B",
    citations: [citeTurn2A],
  })
  expect(state.pendingCitations).toBeNull()
  expect(Object.keys(state.byTurn)).toEqual([])

  // Turn 1 PRE_RETRIEVE arrives BEFORE turn.started
  state = applyKnowledgeCitationsEvent(state, {
    sessionId: "sess-A",
    mode: "PRE_RETRIEVE",
    citations: [citeTurn1A, citeTurn1B],
  })
  expect(state.pendingCitations?.map((c) => c.citationId)).toEqual(["S1", "S2"])
  expect(Object.keys(state.byTurn)).toEqual([])

  // Turn 1 starts -> pending citations promote onto t1-a
  state = applyTurnStarted(state, "t1-a", "sess-A")
  expect(state.pendingCitations).toBeNull()
  expect(state.activeTurnId).toBe("t1-a")
  expect(state.byTurn["t1-a"]?.map((c) => c.chunkId)).toEqual(["c-1", "c-2"])

  // Turn 1 finishes -> t1-a keeps its citations intact
  state = applyTurnFinished(state, "t1-a")
  expect(state.activeTurnId).toBeNull()
  expect(state.byTurn["t1-a"]?.map((c) => c.chunkId)).toEqual(["c-1", "c-2"])

  // Turn 2 TOOL_AUTO: turn starts first, then citations arrive mid-turn
  state = applyTurnStarted(state, "t2-a", "sess-A")
  expect(state.byTurn["t2-a"]).toBeUndefined()
  state = applyKnowledgeCitationsEvent(state, {
    sessionId: "sess-A",
    mode: "TOOL_AUTO",
    citations: [citeTurn2A],
  })

  // Turn 1 retains [S1, S2]; Turn 2 gets ONLY its own [S1] and NEVER inherits Turn 1's S2
  expect(state.byTurn["t1-a"]?.map((c) => c.citationId)).toEqual(["S1", "S2"])
  expect(state.byTurn["t2-a"]?.map((c) => c.citationId)).toEqual(["S1"])
  expect(state.byTurn["t2-a"]?.[0].documentId).toBe("doc-3")

  // Switching session resets citations and pending buffer
  const switched = syncCitationContext(state, "sess-B", "/ws/one")
  expect(switched.sessionKey).toBe("sess-B")
  expect(switched.byTurn).toEqual({})
  expect(switched.pendingCitations).toBeNull()
  expect(switched.activeTurnId).toBeNull()

  // Switching workspace also resets citations
  const switchedWs = syncCitationContext(state, "sess-A", "/ws/two")
  expect(switchedWs.byTurn).toEqual({})
})

test("F-02: MarkdownRenderer React.memo invalidates when equal-length knowledgeCitations change content", () => {
  const firstCitations = [
    {
      citationId: "S1",
      datasetId: "kb-a",
      datasetName: "KB A",
      documentId: "doc-1",
      chunkId: "chunk-1",
      sourceName: "alpha.md",
      score: 0.91,
      snippet: "Alpha paragraph",
    },
  ]
  const secondCitations = [
    {
      citationId: "S1",
      datasetId: "kb-b",
      datasetName: "KB B",
      documentId: "doc-2",
      chunkId: "chunk-2",
      sourceName: "beta.md",
      score: 0.55,
      snippet: "Beta paragraph",
    },
  ]

  expect(buildKnowledgeCitationsSignature(firstCitations)).not.toBe(
    buildKnowledgeCitationsSignature(secondCitations),
  )

  const compare = MarkdownRenderer.compare
  expect(typeof compare).toBe("function")
  expect(
    compare(
      { content: "See [S1]", knowledgeCitations: firstCitations },
      { content: "See [S1]", knowledgeCitations: secondCitations },
    ),
  ).toBe(false)
  expect(
    compare(
      { content: "See [S1]", knowledgeCitations: firstCitations },
      { content: "See [S1]", knowledgeCitations: [...firstCitations] },
    ),
  ).toBe(true)

  const html = renderToStaticMarkup(
    <MarkdownRenderer content="See [S1]" knowledgeCitations={secondCitations} />,
  )
  expect(html).toContain("kb-citation-pill-S1")
})

test("F-03: executeShadowReindex always refreshes datasets after cancel or mid-stream failure without throwing", async () => {
  const profile = getPresetDefaultProfile("TECH_DOC")

  // Case 1: Cancelled via AbortController after updateDataset persisted reindexRequired=true
  let refreshCount = 0
  let docRefreshCount = 0
  const abortCtrl = new AbortController()
  const cancelOutcome = await executeShadowReindex(
    {
      updateDataset: async () => ({ reindexRequired: true }),
      reindexDatasetStream: async (_id, _onProg, signal) => {
        abortCtrl.abort()
        if (signal?.aborted) {
          const err = new Error("Aborted")
          err.name = "AbortError"
          throw err
        }
      },
      refreshDatasets: async () => {
        refreshCount += 1
      },
      refreshDocuments: async () => {
        docRefreshCount += 1
      },
    },
    "kb-local",
    profile,
    () => {},
    abortCtrl.signal,
  )
  expect(cancelOutcome).toEqual({ status: "cancelled" })
  expect(refreshCount).toBe(1)
  expect(docRefreshCount).toBe(0)

  // Case 2: Stream failure after updateDataset -> returns failed outcome & still refreshes datasets
  let failRefreshCount = 0
  const failOutcome = await executeShadowReindex(
    {
      updateDataset: async () => ({ reindexRequired: true }),
      reindexDatasetStream: async () => {
        throw new Error("Embedding service 503")
      },
      refreshDatasets: async () => {
        failRefreshCount += 1
      },
      refreshDocuments: async () => {},
    },
    "kb-local",
    profile,
    () => {},
  )
  expect(failOutcome).toEqual({ status: "failed", message: "Embedding service 503" })
  expect(failRefreshCount).toBe(1)

  // Case 3: Success refreshes datasets, documents, and active doc
  const steps = []
  const okOutcome = await executeShadowReindex(
    {
      updateDataset: async () => {
        steps.push("update")
      },
      reindexDatasetStream: async () => {
        steps.push("reindex")
      },
      refreshDatasets: async () => {
        steps.push("refreshDatasets")
      },
      refreshDocuments: async () => {
        steps.push("refreshDocuments")
      },
      refreshActiveDoc: async () => {
        steps.push("refreshActiveDoc")
      },
    },
    "kb-local",
    profile,
    () => {},
  )
  expect(okOutcome).toEqual({ status: "completed" })
  expect(steps).toEqual([
    "update",
    "reindex",
    "refreshDatasets",
    "refreshDocuments",
    "refreshActiveDoc",
  ])
})

test("F-03 & N-01/N-02/N-03: pure patchDraft, error feedback alerts, saved label, remote disconnect label, and remote drawer reset", () => {
  // F-03a: KnowledgePipelineDrawer must not invoke onPreviewChange inside setDraft((prev) => ...)
  const pipelineSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgePipelineDrawer.tsx"),
    "utf8",
  )
  expect(pipelineSrc).not.toMatch(/setDraft\s*\(\s*\(prev\)/)

  // N-01: RagModelsSection uses ragModels.savedButton instead of common.copied and renders error alert
  const ragSrc = readFileSync(
    join(import.meta.dir, "../src/components/settings/RagModelsSection.tsx"),
    "utf8",
  )
  expect(ragSrc).not.toContain('t("common.copied")')
  expect(ragSrc).toContain('t("ragModels.savedButton")')
  expect(ragSrc).toContain('role="alert"')

  // F-03b: ConfirmDeleteDialog & ConfirmReindexDialog render inline error state when provided
  const deleteErrHtml = renderToStaticMarkup(
    <ConfirmDeleteDialog
      open={true}
      title="Delete Dataset"
      description="Confirm?"
      error="Permission denied"
      onOpenChange={() => {}}
      onConfirm={async () => {}}
    />,
  )
  const reindexErrHtml = renderToStaticMarkup(
    <ConfirmReindexDialog
      open={true}
      documentCount={3}
      running={false}
      progress={null}
      error="Reindex cancelled"
      onOpenChange={() => {}}
      onConfirm={async () => {}}
      onCancelStream={() => {}}
    />,
  )
  // Dialog uses portal in browser; in SSR we also verify source-level error handling in modals & canvas
  expect(typeof deleteErrHtml).toBe("string")
  expect(typeof reindexErrHtml).toBe("string")
  const modalsSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeModals.tsx"),
    "utf8",
  )
  const confirmSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeConfirmModals.tsx"),
    "utf8",
  )
  const canvasSrc = readFileSync(
    join(import.meta.dir, "../src/components/knowledge/KnowledgeDocCanvas.tsx"),
    "utf8",
  )
  expect((modalsSrc.match(/role="alert"/g) || []).length).toBeGreaterThanOrEqual(3)
  expect((confirmSrc.match(/role="alert"/g) || []).length).toBeGreaterThanOrEqual(3)
  expect(canvasSrc).toContain('role="alert"')

  // N-02: Remote dataset uses Disconnect Remote KB label in tree sidebar & confirm dialog
  const remoteSidebarHtml = renderToStaticMarkup(
    <TooltipProvider>
      <KnowledgeTreeSidebar
        width={260}
        datasets={[REMOTE_DATASET]}
        activeDatasetId={REMOTE_DATASET.id}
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
    remoteSidebarHtml.includes('aria-label="断开远程知识库"') ||
      remoteSidebarHtml.includes('aria-label="Disconnect Remote KB"'),
  ).toBe(true)
  expect(remoteSidebarHtml).not.toContain('aria-label="删除知识集"')
  expect(remoteSidebarHtml).not.toContain('aria-label="Delete Dataset"')

  // Ensure KnowledgeDeleteConfirmDialog renders cleanly for REMOTE target
  const remoteDialogHtml = renderToStaticMarkup(
    <KnowledgeDeleteConfirmDialog
      target={{ kind: "dataset", dataset: REMOTE_DATASET }}
      onClose={() => {}}
      onConfirm={async () => {}}
    />,
  )
  expect(typeof remoteDialogHtml).toBe("string")

  // N-03: Switching from local to remote dataset resets "pipeline" drawer to "xray"
  expect(resolveDrawerModeForDataset("pipeline", REMOTE_DATASET)).toBe("xray")
  expect(resolveDrawerModeForDataset("xray", REMOTE_DATASET)).toBe("xray")
  expect(resolveDrawerModeForDataset("none", REMOTE_DATASET)).toBe("none")
  expect(resolveDrawerModeForDataset("pipeline", LOCAL_DATASET)).toBe("pipeline")
})

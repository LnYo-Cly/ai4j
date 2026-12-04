import { createMemo, createSignal, type Accessor, type Setter } from "solid-js"
import type {
  CreateKnowledgeDatasetRequest,
  KnowledgeApiClient,
  KnowledgeCitationItem,
  KnowledgeDatasetView,
  KnowledgeDocumentSummary,
  KnowledgePresetItem,
  KnowledgeProgressEvent,
  KnowledgeSearchRequest,
  KnowledgeSearchResponse,
  KnowledgeSessionMount,
  KnowledgeSyncStatus,
  ReindexKnowledgeResult,
  SessionRetrievalMode,
  SyncKnowledgeResult,
  UploadKnowledgeDocumentRequest,
} from "../client/knowledgeClient.js"
import type { Ai4jBackendClient } from "../client/types.js"
import type { KnowledgeModalInitialSearch } from "../components/KnowledgeModal.js"
import type { ToastLevel } from "../components/ToastOverlay.js"
import type { ChatTurn } from "../data/demoSession.js"
import {
  executeKbCommand,
  formatTopBarKbBadge,
  isDatasetReadOnly,
  isKbCommand,
  parseKbCommand,
  type KbProgressState,
} from "./kbCommands.js"

const DEMO_DATASETS: KnowledgeDatasetView[] = [
  {
    id: "personal-notes",
    name: "Personal Notes",
    scope: "PERSONAL",
    sourceType: "UPLOAD",
    dirtyCount: 0,
    documentCount: 4,
    chunkCount: 28,
    vectorCount: 0,
    effectiveRetrievalMode: "LEXICAL_ONLY",
    profile: { preset: "AUTO_ROUTING", chunker: "AUTO_ROUTING", topK: 5, retrievalMode: "HYBRID" },
  },
  {
    id: "project-docs",
    name: "Architecture Docs",
    scope: "WORKSPACE",
    sourceType: "LINKED_FOLDER",
    linkedFolderPath: "docs/architecture",
    dirtyCount: 2,
    documentCount: 12,
    chunkCount: 94,
    vectorCount: 94,
    effectiveRetrievalMode: "HYBRID",
    profile: {
      preset: "TECH_DOC",
      chunker: "PARENT_CHILD",
      topK: 6,
      retrievalMode: "HYBRID",
      enableReranker: true,
    },
  },
  {
    id: "corp-wiki",
    name: "Enterprise Shared Wiki",
    scope: "REMOTE",
    sourceType: "REMOTE",
    readOnly: true,
    dirtyCount: 0,
    documentCount: 148,
    chunkCount: 0,
    vectorCount: 0,
    effectiveRetrievalMode: "REMOTE",
    remote: { endpointUrl: "https://rag.internal/api/rag", remoteDataset: "corp-wiki", readOnly: true },
  },
]

const DEMO_DOCS: Record<string, KnowledgeDocumentSummary[]> = {
  "personal-notes": [
    { documentId: "doc-1", sourceName: "jvm-tuning.md", title: "JVM Tuning", chunkCount: 12 },
    { documentId: "doc-2", sourceName: "rag-checklist.md", title: "RAG Checklist", chunkCount: 16 },
  ],
  "project-docs": [
    { documentId: "doc-3", sourceName: "rag-pipeline.md", title: "RAG Pipeline", chunkCount: 42 },
    { documentId: "doc-4", sourceName: "daemon-rpc.md", title: "Daemon RPC", chunkCount: 52 },
  ],
}

export function createDemoKnowledgeClient(): KnowledgeApiClient {
  let datasets = DEMO_DATASETS.map((d) => ({ ...d }))
  const mounts = new Map<string, KnowledgeSessionMount>()
  return {
    listPresets: async (): Promise<KnowledgePresetItem[]> => [],
    listDatasets: async (scope) =>
      scope ? datasets.filter((d) => d.scope === scope) : datasets.map((d) => ({ ...d })),
    getDataset: async (id) => {
      const found = datasets.find((d) => d.id === id)
      if (!found) throw new Error(`Dataset not found: ${id}`)
      return { ...found }
    },
    createDataset: async (req: CreateKnowledgeDatasetRequest) => {
      const created: KnowledgeDatasetView = {
        id: req.id || `kb-${Date.now().toString(36)}`,
        name: req.name,
        scope: req.scope ?? "PERSONAL",
        sourceType: req.sourceType ?? "UPLOAD",
        linkedFolderPath: req.linkedFolderPath,
        readOnly: req.readOnly,
        dirtyCount: 0,
        documentCount: 0,
        chunkCount: 0,
        vectorCount: 0,
        effectiveRetrievalMode: "LEXICAL_ONLY",
        profile: req.profile ?? { preset: req.preset ?? "AUTO_ROUTING", topK: 5 },
      }
      datasets = [...datasets, created]
      return created
    },
    listDocuments: async (datasetId) => DEMO_DOCS[datasetId] ?? [],
    uploadDocument: async (datasetId: string, req: UploadKnowledgeDocumentRequest) => {
      const ds = datasets.find((d) => d.id === datasetId)
      if (!ds) throw new Error(`Dataset not found: ${datasetId}`)
      if (isDatasetReadOnly(ds)) throw new Error(`Dataset is read-only: ${datasetId}`)
      ds.documentCount += 1
      return { documentId: `doc-${Date.now().toString(36)}`, fileName: req.fileName }
    },
    getSyncStatus: async (datasetId): Promise<KnowledgeSyncStatus> => ({
      datasetId,
      dirtyCount: datasets.find((d) => d.id === datasetId)?.dirtyCount ?? 0,
      addedCount: 0,
      modifiedCount: 0,
      deletedCount: 0,
      unchangedCount: 0,
      skippedCount: 0,
      added: [],
      modified: [],
      deleted: [],
    }),
    syncDataset: async (datasetId, onProgress): Promise<SyncKnowledgeResult> => {
      const ds = datasets.find((d) => d.id === datasetId)
      if (!ds) throw new Error(`Dataset not found: ${datasetId}`)
      if (isDatasetReadOnly(ds)) throw new Error(`Dataset is read-only: ${datasetId}`)
      const count = Math.max(1, ds.dirtyCount)
      onProgress?.({
        datasetId,
        operation: "sync",
        stage: "indexing",
        current: count,
        total: count,
        currentItem: "rag-pipeline.md",
      })
      ds.dirtyCount = 0
      return { datasetId, indexedCount: count, deletedCount: 0, unchangedCount: ds.documentCount, skippedCount: 0 }
    },
    reindexDataset: async (datasetId): Promise<ReindexKnowledgeResult> => ({
      datasetId,
      documentCount: 0,
      chunkCount: 0,
    }),
    search: async (req: KnowledgeSearchRequest): Promise<KnowledgeSearchResponse> => ({
      query: req.query,
      searchedDatasetIds: req.datasetIds ?? datasets.map((d) => d.id),
      degradedToLexical: false,
      elapsedMs: 18,
      hits: [
        {
          citationId: "S1",
          datasetId: "project-docs",
          datasetName: "Architecture Docs",
          scope: "WORKSPACE",
          documentId: "doc-3",
          sourceName: "rag-pipeline.md",
          sectionTitle: "Hybrid Retrieval",
          score: 0.91,
          retrieverSource: "hybrid",
          displayContent: `Matched "${req.query}" via LocalBM25 + Hybrid vector fusion with shadow atomic swap.`,
        },
      ],
    }),
    getSessionMount: async (sessionId) => {
      const key = sessionId || "_default"
      return (
        mounts.get(key) ?? {
          sessionId: key,
          mountedDatasetIds: [],
          retrievalMode: "TOOL_AUTO",
        }
      )
    },
    setSessionMount: async (sessionId, mountedDatasetIds, retrievalMode = "TOOL_AUTO") => {
      const key = sessionId || "_default"
      const next: KnowledgeSessionMount = {
        sessionId: key,
        mountedDatasetIds: [...mountedDatasetIds],
        retrievalMode,
        updatedAt: Date.now(),
      }
      mounts.set(key, next)
      return next
    },
  }
}

export function parseKnowledgeCitationsEvent(data: Record<string, unknown>): KnowledgeCitationItem[] {
  const rawList = Array.isArray(data.citations) ? data.citations : []
  const out: KnowledgeCitationItem[] = []
  for (let i = 0; i < rawList.length; i++) {
    const row = rawList[i] as Record<string, unknown> | null
    if (!row || typeof row !== "object") continue
    out.push({
      citationId: typeof row.citationId === "string" && row.citationId ? row.citationId : `S${i + 1}`,
      datasetId: typeof row.datasetId === "string" ? row.datasetId : undefined,
      datasetName: typeof row.datasetName === "string" ? row.datasetName : undefined,
      scope: typeof row.scope === "string" ? row.scope : undefined,
      documentId: typeof row.documentId === "string" ? row.documentId : undefined,
      chunkId: typeof row.chunkId === "string" ? row.chunkId : undefined,
      sourceName: typeof row.sourceName === "string" ? row.sourceName : undefined,
      sourcePath: typeof row.sourcePath === "string" ? row.sourcePath : undefined,
      sectionTitle: typeof row.sectionTitle === "string" ? row.sectionTitle : undefined,
      pageNumber: typeof row.pageNumber === "number" ? row.pageNumber : undefined,
      score: typeof row.score === "number" ? row.score : undefined,
      snippet: typeof row.snippet === "string" ? row.snippet : undefined,
    })
  }
  return out
}

export function mergeCitations(
  existing: KnowledgeCitationItem[] | undefined,
  incoming: KnowledgeCitationItem[],
): KnowledgeCitationItem[] {
  const result = [...(existing ?? [])]
  const seen = new Set(
    result.map((c) => `${c.citationId}|${c.sourceName ?? ""}|${c.sectionTitle ?? ""}`),
  )
  for (const item of incoming) {
    const key = `${item.citationId}|${item.sourceName ?? ""}|${item.sectionTitle ?? ""}`
    if (!seen.has(key)) {
      seen.add(key)
      result.push(item)
    }
  }
  return result
}

export interface CreateKnowledgeControllerDeps {
  client?: Ai4jBackendClient
  workspacePath: Accessor<string>
  sessionId: Accessor<string | null>
  setTurns: Setter<ChatTurn[]>
  showToast: (text: string, level?: ToastLevel, durationMs?: number) => void
  setLastNotice: (notice: string) => void
}

export function createTuiKnowledgeController(deps: CreateKnowledgeControllerDeps) {
  const demoClient = !deps.client ? createDemoKnowledgeClient() : null
  const getApi = (): KnowledgeApiClient | null => deps.client?.knowledgeClient ?? demoClient

  const [datasets, setDatasets] = createSignal<KnowledgeDatasetView[]>([])
  const [mount, setMount] = createSignal<KnowledgeSessionMount>({
    sessionId: "_default",
    mountedDatasetIds: [],
    retrievalMode: "TOOL_AUTO",
  })
  const [modalOpen, setModalOpen] = createSignal(false)
  const [modalInitialSearch, setModalInitialSearch] = createSignal<KnowledgeModalInitialSearch | null>(null)
  const [progress, setProgress] = createSignal<KbProgressState | null>(null)

  let pendingCitations: KnowledgeCitationItem[] = []

  const topBarBadge = createMemo(() =>
    formatTopBarKbBadge(datasets(), mount().mountedDatasetIds),
  )

  const refresh = async (): Promise<void> => {
    const api = getApi()
    if (!api) return
    const [list, sessionMount] = await Promise.all([
      api.listDatasets().catch(() => datasets()),
      api.getSessionMount(deps.sessionId()).catch(() => mount()),
    ])
    setDatasets(list)
    setMount(sessionMount)
  }

  const openModal = (initialSearch: KnowledgeModalInitialSearch | null = null) => {
    setModalInitialSearch(initialSearch)
    setModalOpen(true)
    void refresh()
  }

  const closeModal = () => {
    setModalOpen(false)
    setModalInitialSearch(null)
  }

  const toggleDatasetMount = async (datasetId: string): Promise<void> => {
    const api = getApi()
    if (!api) return
    const curr = mount()
    const nextIds = curr.mountedDatasetIds.includes(datasetId)
      ? curr.mountedDatasetIds.filter((id) => id !== datasetId)
      : [...curr.mountedDatasetIds, datasetId]
    const updated = await api.setSessionMount(deps.sessionId(), nextIds, curr.retrievalMode)
    setMount(updated)
  }

  const mountDataset = async (ds: KnowledgeDatasetView): Promise<void> => {
    const api = getApi()
    if (!api) return
    const curr = mount()
    if (curr.mountedDatasetIds.includes(ds.id)) return
    const updated = await api.setSessionMount(
      deps.sessionId(),
      [...curr.mountedDatasetIds, ds.id],
      curr.retrievalMode,
    )
    setMount(updated)
    deps.showToast(`Mounted KB: ${ds.name}`, "info")
  }

  const toggleRetrievalMode = async (): Promise<void> => {
    const api = getApi()
    if (!api) return
    const curr = mount()
    const nextMode: SessionRetrievalMode = curr.retrievalMode === "TOOL_AUTO" ? "PRE_RETRIEVE" : "TOOL_AUTO"
    const updated = await api.setSessionMount(deps.sessionId(), curr.mountedDatasetIds, nextMode)
    setMount(updated)
    deps.showToast(`KB retrieval mode: ${nextMode}`, "info")
  }

  const syncDataset = async (datasetId: string): Promise<string> => {
    const api = getApi()
    if (!api) throw new Error("Knowledge service unavailable")
    const ds = datasets().find((d) => d.id === datasetId)
    if (ds && isDatasetReadOnly(ds)) {
      throw new Error(`Read-only remote dataset "${ds.name}" cannot be synced`)
    }
    const label = ds?.name ?? datasetId
    setProgress({
      operation: "sync",
      datasetLabel: label,
      stage: "scanning",
      current: 0,
      total: Math.max(1, ds?.dirtyCount ?? 1),
    })
    try {
      const res = await api.syncDataset(datasetId, (ev: KnowledgeProgressEvent) => {
        setProgress({
          operation: ev.operation || "sync",
          datasetLabel: label,
          stage: ev.stage || "indexing",
          current: ev.current ?? 0,
          total: ev.total ?? 0,
          item: ev.currentItem ?? undefined,
          message: ev.message ?? undefined,
        })
      })
      await refresh()
      const summary = `Synced ${label}: +${res.indexedCount ?? 0} indexed, -${res.deletedCount ?? 0} deleted`
      deps.setLastNotice(summary)
      return summary
    } finally {
      setProgress(null)
    }
  }

  const searchKnowledge = async (
    query: string,
    datasetIds?: string[],
  ): Promise<KnowledgeSearchResponse> => {
    const api = getApi()
    if (!api) throw new Error("Knowledge service unavailable")
    return api.search({ query, datasetIds, topK: 6, includeTrace: true })
  }

  const loadDocuments = async (datasetId: string): Promise<KnowledgeDocumentSummary[]> => {
    const api = getApi()
    if (!api) return []
    return api.listDocuments(datasetId)
  }

  const handleKbCommand = (raw: string): boolean => {
    if (!isKbCommand(raw)) return false
    const parsed = parseKbCommand(raw)
    if (!parsed) return false
    if (parsed.kind === "open") {
      openModal(null)
      return true
    }
    const api = getApi()
    if (!api) {
      deps.showToast("Knowledge Base requires HTTP daemon connection", "warning")
      return true
    }
    void executeKbCommand(parsed, {
      client: api,
      workspacePath: deps.workspacePath(),
      sessionId: deps.sessionId(),
      datasets: datasets(),
      mount: mount(),
      onProgress: setProgress,
    })
      .then((res) => {
        if (res.datasets) setDatasets(res.datasets)
        if (res.mount) setMount(res.mount)
        deps.setLastNotice(res.message)
        deps.showToast(res.message, res.ok ? "success" : "error", res.ok ? 3600 : 4800)
        if (res.openModal) {
          openModal(
            res.searchQuery
              ? { query: res.searchQuery, response: res.searchResponse }
              : null,
          )
        }
      })
      .catch((err) => {
        const msg = err instanceof Error ? err.message : String(err)
        deps.setLastNotice(`KB error: ${msg.slice(0, 48)}`)
        deps.showToast(msg, "error", 4800)
      })
    return true
  }

  const handleKnowledgeCitationsEvent = (data: Record<string, unknown>) => {
    const items = parseKnowledgeCitationsEvent(data)
    if (items.length === 0) return
    let attached = false
    deps.setTurns((prev) => {
      for (let i = prev.length - 1; i >= 0; i--) {
        if (prev[i].role === "assistant") {
          attached = true
          return prev.map((t, idx) =>
            idx === i ? { ...t, citations: mergeCitations(t.citations, items) } : t,
          )
        }
      }
      return prev
    })
    if (!attached) {
      pendingCitations = mergeCitations(pendingCitations, items)
    }
  }

  const flushPendingCitationsToLatestAssistant = () => {
    if (pendingCitations.length === 0) return
    const batch = pendingCitations
    pendingCitations = []
    deps.setTurns((prev) => {
      for (let i = prev.length - 1; i >= 0; i--) {
        if (prev[i].role === "assistant") {
          return prev.map((t, idx) =>
            idx === i ? { ...t, citations: mergeCitations(t.citations, batch) } : t,
          )
        }
      }
      return prev
    })
  }

  if (demoClient) {
    void refresh()
  }

  return {
    datasets,
    mount,
    modalOpen,
    modalInitialSearch,
    progress,
    topBarBadge,
    refresh,
    openModal,
    closeModal,
    toggleDatasetMount,
    mountDataset,
    toggleRetrievalMode,
    syncDataset,
    searchKnowledge,
    loadDocuments,
    handleKbCommand,
    handleKnowledgeCitationsEvent,
    flushPendingCitationsToLatestAssistant,
  }
}

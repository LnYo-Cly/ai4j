import { createEffect, createMemo, createSignal, type Accessor, type Setter } from "solid-js"
import type {
  KnowledgeApiClient,
  KnowledgeCitationItem,
  KnowledgeDatasetView,
  KnowledgeDocumentSummary,
  KnowledgeProgressEvent,
  KnowledgeSearchResponse,
  KnowledgeSessionMount,
  SessionRetrievalMode,
} from "../client/knowledgeClient.js"
import type { Ai4jBackendClient } from "../client/types.js"
import type { KnowledgeModalInitialSearch } from "../components/KnowledgeModal.js"
import type { ToastLevel } from "../components/ToastOverlay.js"
import type { ChatTurn } from "../data/demoSession.js"
import type { CopyClipboardResult } from "../utils/clipboard.js"
import {
  executeKbCommand,
  formatTopBarKbBadge,
  isDatasetReadOnly,
  isKbCommand,
  normalizeSessionKey,
  parseKbCommand,
  type KbProgressState,
} from "./kbCommands.js"
import { createDemoKnowledgeClient } from "./kbDemoClient.js"
import type { KnowledgeV2ApiClient } from "./kbV2Client.js"
import { createTuiKnowledgeV2Controller } from "./kbV2State.js"
import type { KnowledgeV3ApiClient } from "./kbV3Client.js"
import { createTuiKnowledgeV3Controller } from "./kbV3State.js"

export { createDemoKnowledgeClient }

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

function citationContentKey(c: KnowledgeCitationItem): string {
  const ds = c.datasetId ?? c.datasetName ?? ""
  if (c.chunkId) return `${ds}|chunk:${c.chunkId}`
  const doc = c.documentId ?? c.sourcePath ?? c.sourceName ?? ""
  const sec = c.sectionTitle ?? ""
  const page = c.pageNumber != null ? String(c.pageNumber) : ""
  const snip = (c.snippet ?? "").replace(/\s+/g, " ").trim().slice(0, 80)
  return `${ds}|${doc}|${sec}|${page}|${snip}`
}

export function mergeCitations(
  existing: KnowledgeCitationItem[] | undefined,
  incoming: KnowledgeCitationItem[],
): KnowledgeCitationItem[] {
  const result = [...(existing ?? [])]
  const seen = new Set(result.map(citationContentKey))
  for (const item of incoming) {
    const key = citationContentKey(item)
    if (!seen.has(key)) {
      seen.add(key)
      result.push(item)
    }
  }
  return result.map((item, idx) => ({
    ...item,
    citationId: `S${idx + 1}`,
  }))
}

function attachCitationsToStreamingTurn(
  prev: ChatTurn[],
  items: KnowledgeCitationItem[],
  turnId: string | null,
  allowFallbackWhenTurnIdMissing: boolean,
): { next: ChatTurn[]; attached: boolean } {
  if (turnId) {
    const targetId = `a-${turnId}`
    const exactIdx = prev.findIndex(
      (t) => t.id === targetId && t.role === "assistant" && t.streaming === true,
    )
    if (exactIdx >= 0) {
      return {
        attached: true,
        next: prev.map((t, idx) =>
          idx === exactIdx ? { ...t, citations: mergeCitations(t.citations, items) } : t,
        ),
      }
    }
    if (!allowFallbackWhenTurnIdMissing) {
      return { attached: false, next: prev }
    }
  }
  for (let i = prev.length - 1; i >= 0; i--) {
    if (prev[i].role === "assistant" && prev[i].streaming === true) {
      return {
        attached: true,
        next: prev.map((t, idx) =>
          idx === i ? { ...t, citations: mergeCitations(t.citations, items) } : t,
        ),
      }
    }
  }
  return { attached: false, next: prev }
}

function emptyMountFor(sessionKey: string): KnowledgeSessionMount {
  return {
    sessionId: sessionKey,
    mountedDatasetIds: [],
    retrievalMode: "TOOL_AUTO",
  }
}

export interface CreateKnowledgeControllerDeps {
  client?: Ai4jBackendClient
  v2Client?: KnowledgeV2ApiClient
  v3Client?: KnowledgeV3ApiClient
  disableDemo?: boolean
  workspacePath: Accessor<string>
  sessionId: Accessor<string | null>
  turns?: Accessor<ChatTurn[]>
  onCopyClipboard?: (text: string) => Promise<CopyClipboardResult>
  setTurns: Setter<ChatTurn[]>
  showToast: (text: string, level?: ToastLevel, durationMs?: number) => void
  setLastNotice: (notice: string) => void
}

const KB_HTTP_REQUIRED_MSG =
  "Knowledge Base requires HTTP daemon connection (unavailable in --stdio or --center mode)"

export function createTuiKnowledgeController(deps: CreateKnowledgeControllerDeps) {
  const demoClient = !deps.client && !deps.disableDemo ? createDemoKnowledgeClient() : null
  const getApi = (): KnowledgeApiClient | null => deps.client?.knowledgeClient ?? demoClient
  const activeSessionKey = () => normalizeSessionKey(deps.sessionId())

  const [datasets, setDatasets] = createSignal<KnowledgeDatasetView[]>([])
  const [mount, setMount] = createSignal<KnowledgeSessionMount>(emptyMountFor("_default"))
  const [modalOpen, setModalOpen] = createSignal(false)
  const [modalInitialSearch, setModalInitialSearch] = createSignal<KnowledgeModalInitialSearch | null>(null)
  const [progress, setProgress] = createSignal<KbProgressState | null>(null)

  let pendingCitations: KnowledgeCitationItem[] = []
  let mountSyncSeq = 0
  let lastTrackedSessionKey: string | null = null

  const topBarBadge = createMemo(() =>
    formatTopBarKbBadge(datasets(), mount().mountedDatasetIds),
  )

  const applyWriteMount = (targetKey: string, updated: KnowledgeSessionMount) => {
    mountSyncSeq++
    if (activeSessionKey() === targetKey) {
      setMount({
        ...updated,
        sessionId: normalizeSessionKey(updated.sessionId || targetKey),
      })
    }
  }

  const resolveFreshMount = async (
    api: KnowledgeApiClient,
    targetKey: string,
  ): Promise<KnowledgeSessionMount> => {
    try {
      const fetched = await api.getSessionMount(targetKey)
      return {
        ...fetched,
        sessionId: normalizeSessionKey(fetched.sessionId || targetKey),
      }
    } catch {
      const curr = mount()
      return normalizeSessionKey(curr.sessionId) === targetKey ? curr : emptyMountFor(targetKey)
    }
  }

  const refreshSessionMount = async (targetKey: string = activeSessionKey()): Promise<void> => {
    const api = getApi()
    if (!api) return
    const seq = ++mountSyncSeq
    try {
      const fetched = await api.getSessionMount(targetKey)
      if (seq === mountSyncSeq && activeSessionKey() === targetKey) {
        setMount({
          ...fetched,
          sessionId: normalizeSessionKey(fetched.sessionId || targetKey),
        })
      }
    } catch {
      // keep clean reset mount on fetch failure
    }
  }

  createEffect(() => {
    const nextKey = activeSessionKey()
    if (lastTrackedSessionKey === null) {
      lastTrackedSessionKey = nextKey
      return
    }
    if (nextKey === lastTrackedSessionKey) return
    lastTrackedSessionKey = nextKey
    pendingCitations = []
    setMount(emptyMountFor(nextKey))
    void refreshSessionMount(nextKey)
  })

  const refresh = async (): Promise<void> => {
    const api = getApi()
    if (!api) return
    const targetKey = activeSessionKey()
    lastTrackedSessionKey = targetKey
    const seq = ++mountSyncSeq
    const [list, sessionMount] = await Promise.all([
      api.listDatasets().catch(() => datasets()),
      api.getSessionMount(targetKey).catch(() =>
        normalizeSessionKey(mount().sessionId) === targetKey ? mount() : emptyMountFor(targetKey),
      ),
    ])
    setDatasets(list)
    if (seq === mountSyncSeq && activeSessionKey() === targetKey) {
      setMount({
        ...sessionMount,
        sessionId: normalizeSessionKey(sessionMount.sessionId || targetKey),
      })
    }
  }

  let closeSiblingModals: () => void = () => {}

  const openModal = (initialSearch: KnowledgeModalInitialSearch | null = null) => {
    const api = getApi()
    if (!api) {
      deps.setLastNotice(KB_HTTP_REQUIRED_MSG)
      deps.showToast(KB_HTTP_REQUIRED_MSG, "warning", 4600)
      return
    }
    closeSiblingModals()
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
    const targetKey = activeSessionKey()
    const base = await resolveFreshMount(api, targetKey)
    const nextIds = base.mountedDatasetIds.includes(datasetId)
      ? base.mountedDatasetIds.filter((id) => id !== datasetId)
      : [...base.mountedDatasetIds, datasetId]
    const updated = await api.setSessionMount(targetKey, nextIds, base.retrievalMode)
    applyWriteMount(targetKey, updated)
  }

  const mountDataset = async (ds: KnowledgeDatasetView): Promise<void> => {
    const api = getApi()
    if (!api) return
    const targetKey = activeSessionKey()
    const base = await resolveFreshMount(api, targetKey)
    if (base.mountedDatasetIds.includes(ds.id)) {
      applyWriteMount(targetKey, base)
      return
    }
    const updated = await api.setSessionMount(
      targetKey,
      [...base.mountedDatasetIds, ds.id],
      base.retrievalMode,
    )
    applyWriteMount(targetKey, updated)
    deps.showToast(`Mounted KB: ${ds.name}`, "info")
  }

  const toggleRetrievalMode = async (): Promise<void> => {
    const api = getApi()
    if (!api) return
    const targetKey = activeSessionKey()
    const base = await resolveFreshMount(api, targetKey)
    const nextMode: SessionRetrievalMode = base.retrievalMode === "TOOL_AUTO" ? "PRE_RETRIEVE" : "TOOL_AUTO"
    const updated = await api.setSessionMount(targetKey, base.mountedDatasetIds, nextMode)
    applyWriteMount(targetKey, updated)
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

  const reindexDataset = async (datasetId: string): Promise<string> => {
    const api = getApi()
    if (!api) throw new Error("Knowledge service unavailable")
    const ds = datasets().find((d) => d.id === datasetId)
    if (ds && isDatasetReadOnly(ds)) {
      throw new Error(`Read-only remote dataset "${ds.name}" cannot be reindexed`)
    }
    const label = ds?.name ?? datasetId
    setProgress({
      operation: "reindex",
      datasetLabel: label,
      stage: "reindexing",
      current: 0,
      total: Math.max(1, ds?.documentCount ?? 1),
    })
    try {
      const res = await api.reindexDataset(datasetId, (ev: KnowledgeProgressEvent) => {
        setProgress({
          operation: ev.operation || "reindex",
          datasetLabel: label,
          stage: ev.stage || "reindexing",
          current: ev.current ?? 0,
          total: ev.total ?? 0,
          item: ev.currentItem ?? undefined,
          message: ev.message ?? undefined,
        })
      })
      await refresh()
      const summary = `Reindexed ${label}: ${res.documentCount ?? ds?.documentCount ?? 0} docs, ${res.chunkCount ?? ds?.chunkCount ?? 0} chunks`
      deps.setLastNotice(summary)
      return summary
    } finally {
      setProgress(null)
    }
  }

  let v3Ref: ReturnType<typeof createTuiKnowledgeV3Controller> | null = null
  const v2 = createTuiKnowledgeV2Controller({
    getKbApi: getApi,
    v2ClientOverride: deps.v2Client,
    datasets,
    workspacePath: deps.workspacePath,
    sessionId: deps.sessionId,
    refreshDatasets: refresh,
    reindexDataset: async (id) => {
      await reindexDataset(id)
    },
    onCopyClipboard: deps.onCopyClipboard,
    onBeforeOpenModal: () => {
      closeModal()
      v3Ref?.closeAllModals()
    },
    showToast: deps.showToast,
    setLastNotice: deps.setLastNotice,
  })

  const v3 = createTuiKnowledgeV3Controller({
    getKbApi: getApi,
    v3ClientOverride: deps.v3Client,
    datasets,
    onDatasetUpdated: (updated) => {
      setDatasets((prev) => prev.map((d) => (d.id === updated.id ? { ...d, ...updated } : d)))
    },
    workspacePath: deps.workspacePath,
    refreshDatasets: refresh,
    reindexDataset,
    onBeforeOpenModal: () => {
      closeModal()
      v2.closeAllModals()
    },
    showToast: deps.showToast,
    setLastNotice: deps.setLastNotice,
  })
  v3Ref = v3
  closeSiblingModals = () => {
    v2.closeAllModals()
    v3.closeAllModals()
  }

  const closeAllModals = () => {
    closeModal()
    v2.closeAllModals()
    v3.closeAllModals()
  }

  const anyModalOpen = () => modalOpen() || v2.anyModalOpen() || v3.anyModalOpen()

  const handleKbCommand = (raw: string): boolean => {
    if (!isKbCommand(raw)) return false
    const parsed = parseKbCommand(raw)
    if (!parsed) return false
    const api = getApi()
    if (!api) {
      deps.setLastNotice(KB_HTTP_REQUIRED_MSG)
      deps.showToast(KB_HTTP_REQUIRED_MSG, "warning", 4600)
      return true
    }
    if (parsed.kind === "open") {
      openModal(null)
      return true
    }
    const targetKey = activeSessionKey()
    void executeKbCommand(parsed, {
      client: api,
      workspacePath: deps.workspacePath(),
      sessionId: targetKey,
      datasets: datasets(),
      mount: mount(),
      onProgress: setProgress,
      v2: {
        v2Client: v2.getV2Client(),
        turns: deps.turns?.() ?? [],
        onCopyClipboard: deps.onCopyClipboard,
      },
      v3: {
        v3Client: v3.getV3Client(),
        onProgress: setProgress,
      },
    })
      .then((res) => {
        if (res.datasets) setDatasets(res.datasets)
        if (res.mount) applyWriteMount(targetKey, res.mount)
        deps.setLastNotice(res.message)
        const opensAnyModal = Boolean(
          res.openModal ||
            res.v2?.openTune ||
            res.v2?.openDistill ||
            res.v2?.openMcp ||
            res.v3?.openWiki ||
            res.v3?.openModels,
        )
        const toastText =
          !opensAnyModal && res.lines && res.lines.length > 0
            ? [res.message, ...res.lines.slice(0, 4)].join("\n")
            : res.message
        const toastDuration = !opensAnyModal && res.lines && res.lines.length > 0 ? 5800 : res.ok ? 3600 : 4800
        deps.showToast(toastText, res.ok ? "success" : "error", toastDuration)
        if (res.openModal) {
          openModal(
            res.searchQuery
              ? { query: res.searchQuery, response: res.searchResponse }
              : null,
          )
        }
        if (res.v2) {
          v2.handleV2CommandPayload(res.v2)
        }
        if (res.v3) {
          v3.handleV3CommandPayload(res.v3)
          if (
            !res.datasets &&
            (res.v3.modelsApply || res.v3.wikiCompileResult || res.v3.wikiMirrorResult)
          ) {
            void refresh()
          }
        }
      })
      .catch((err) => {
        const msg = err instanceof Error ? err.message : String(err)
        deps.setLastNotice(`KB error: ${msg.slice(0, 48)}`)
        deps.showToast(msg, "error", 4800)
      })
    return true
  }

  const clearPendingCitations = () => {
    pendingCitations = []
  }

  const handleKnowledgeCitationsEvent = (data: Record<string, unknown>) => {
    const rawEventSession =
      typeof data.sessionId === "string" && data.sessionId.trim() ? data.sessionId.trim() : null
    if (rawEventSession && normalizeSessionKey(rawEventSession) !== activeSessionKey()) {
      return
    }
    const items = parseKnowledgeCitationsEvent(data)
    if (items.length === 0) return
    const eventTurnId =
      typeof data.turnId === "string" && data.turnId.trim() ? data.turnId.trim() : null
    let attached = false
    deps.setTurns((prev) => {
      const res = attachCitationsToStreamingTurn(prev, items, eventTurnId, false)
      attached = res.attached
      return res.next
    })
    if (!attached) {
      pendingCitations = mergeCitations(pendingCitations, items)
    }
  }

  const flushPendingCitationsToLatestAssistant = (turnId?: string) => {
    if (pendingCitations.length === 0) return
    const batch = pendingCitations
    let attached = false
    deps.setTurns((prev) => {
      const res = attachCitationsToStreamingTurn(prev, batch, turnId ?? null, true)
      attached = res.attached
      return res.next
    })
    if (attached) {
      pendingCitations = []
    }
  }

  if (demoClient) {
    void refresh()
  }

  return {
    datasets,
    mount,
    modalOpen,
    anyModalOpen,
    closeAllModals,
    modalInitialSearch,
    progress,
    topBarBadge,
    v2,
    v3,
    refresh,
    openModal,
    closeModal,
    toggleDatasetMount,
    mountDataset,
    toggleRetrievalMode,
    syncDataset,
    reindexDataset,
    searchKnowledge,
    loadDocuments,
    handleKbCommand,
    clearPendingCitations,
    handleKnowledgeCitationsEvent,
    flushPendingCitationsToLatestAssistant,
  }
}

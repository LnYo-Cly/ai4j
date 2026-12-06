import { createSignal, type Accessor } from "solid-js"
import type { KnowledgeApiClient, KnowledgeDatasetView } from "../client/knowledgeClient.js"
import type { ToastLevel } from "../components/ToastOverlay.js"
import {
  WikiCompileCancelledError,
  resolveKnowledgeV3Client,
  type DiscoveredReusableProvider,
  type KnowledgeModelsApplyRequest,
  type KnowledgeModelsDiscoverResponse,
  type KnowledgeV3ApiClient,
  type ModelsModalOption,
  type ModelsModalState,
  type WikiCompileEstimate,
  type WikiCompileProgressEvent,
  type WikiCompileResult,
  type WikiIndexResponse,
  type WikiMirrorSyncResult,
  type WikiModalPhase,
  type WikiModalState,
  type WikiPageDetail,
} from "./kbV3Client.js"
import type { KbV3CommandPayload } from "./kbV3Commands.js"

export type { ModelsModalOption, ModelsModalState, WikiModalPhase, WikiModalState }

export interface CreateKnowledgeV3ControllerDeps {
  getKbApi: () => KnowledgeApiClient | null
  v3ClientOverride?: KnowledgeV3ApiClient | null
  datasets: Accessor<KnowledgeDatasetView[]>
  onDatasetUpdated?: (updated: KnowledgeDatasetView) => void
  workspacePath: Accessor<string>
  refreshDatasets: () => Promise<void>
  reindexDataset?: (datasetId: string) => Promise<string | void>
  onBeforeOpenModal?: () => void
  showToast: (text: string, level?: ToastLevel, durationMs?: number) => void
  setLastNotice: (notice: string) => void
}

export function buildModelsModalOptions(
  discovered: KnowledgeModelsDiscoverResponse,
): ModelsModalOption[] {
  const options: ModelsModalOption[] = []
  const current = discovered.current.embedding

  for (const p of discovered.reusableProviders as DiscoveredReusableProvider[]) {
    const isActive =
      Boolean(p.reuseProviderProfile && current.reuseProviderProfile === p.reuseProviderProfile) ||
      (!current.reuseProviderProfile &&
        current.provider === p.provider &&
        current.model === p.recommendedModel)
    const credLabel = p.reuseProviderProfile
      ? `profile:${p.reuseProviderProfile}${p.secretMasked ? ` · ${p.secretMasked}` : ""}`
      : `${p.apiKeyRef || "env"}${p.secretMasked ? ` · ${p.secretMasked}` : ""}`
    options.push({
      id: p.id,
      kind: "provider",
      label: p.label,
      detail: `${p.provider}/${p.recommendedModel}${p.dimensions ? ` (${p.dimensions}d)` : ""} · ${credLabel}`,
      badge: p.source === "provider_profile" ? "Chat Provider" : "Env Var",
      active: isActive,
      request: p.reuseProviderProfile
        ? {
            reuseProviderProfile: p.reuseProviderProfile,
            provider: p.provider,
            model: p.recommendedModel,
            ...(p.dimensions ? { dimensions: p.dimensions } : {}),
          }
        : {
            provider: p.provider,
            model: p.recommendedModel,
            ...(p.apiKeyRef ? { apiKeyRef: p.apiKeyRef } : {}),
            ...(p.baseUrl ? { baseUrl: p.baseUrl } : {}),
            ...(p.dimensions ? { dimensions: p.dimensions } : {}),
          },
    })
  }

  for (const modelName of discovered.ollama.installedModels ?? []) {
    const isActive = current.provider === "ollama" && current.model === modelName
    options.push({
      id: `ollama:${modelName}`,
      kind: "ollama",
      label: `Local Ollama · ${modelName}`,
      detail: `${discovered.ollama.baseUrl} · local zero-key semantic embedding`,
      badge: "Ollama",
      active: isActive,
      request: {
        provider: "ollama",
        model: modelName,
        baseUrl: discovered.ollama.baseUrl,
      },
    })
  }

  options.push({
    id: "clear:local-fast",
    kind: "clear",
    label: "Local Fast (Zero-Embedding BM25F + Wiki)",
    detail: "Disable external embedding model and rely on BM25F + Knowledge Wiki",
    badge: "Zero-Key",
    active: !current.provider || !current.model,
    request: { clearEmbedding: true },
  })

  return options
}

export function createTuiKnowledgeV3Controller(deps: CreateKnowledgeV3ControllerDeps) {
  let cachedDemoClient: KnowledgeV3ApiClient | null = null
  const getV3Client = (): KnowledgeV3ApiClient => {
    if (deps.v3ClientOverride) return deps.v3ClientOverride
    const api = deps.getKbApi()
    if (api?.getHttpConnection) {
      return resolveKnowledgeV3Client(api)
    }
    if (!cachedDemoClient) {
      cachedDemoClient = resolveKnowledgeV3Client(null, {
        demoOptions: {
          getDatasets: () => deps.datasets(),
          onDatasetUpdated: deps.onDatasetUpdated,
          getWorkspacePath: () => deps.workspacePath(),
        },
      })
    }
    return cachedDemoClient
  }

  const [wikiOpen, setWikiOpen] = createSignal(false)
  const [wikiState, setWikiState] = createSignal<WikiModalState | null>(null)
  const [modelsOpen, setModelsOpen] = createSignal(false)
  const [modelsState, setModelsState] = createSignal<ModelsModalState | null>(null)

  let activeCompileAbort: AbortController | null = null
  let activeCompileRunId: string | null = null
  let wikiSeq = 0, pageSeq = 0, estimateSeq = 0, mirrorSeq = 0, refreshWikiSeq = 0, modelsSeq = 0

  const patchWiki = (patch: Partial<WikiModalState>) =>
    setWikiState((prev) => (prev ? { ...prev, ...patch } : prev))

  const anyModalOpen = () => wikiOpen() || modelsOpen()

  const cancelActiveCompileRun = () => {
    const st = wikiState()
    const runId = activeCompileRunId
    activeCompileRunId = null
    if (activeCompileAbort) {
      activeCompileAbort.abort()
      activeCompileAbort = null
    }
    if (runId && st) {
      void getV3Client().cancelWikiCompile(st.dataset.id, runId).catch(() => {})
    }
  }

  const loadWikiPageBySlug = async (datasetId: string, slug: string) => {
    const seq = ++pageSeq
    patchWiki({ pageLoading: true })
    try {
      const detail = await getV3Client().getWikiPage(datasetId, slug, true)
      if (seq !== pageSeq || !wikiOpen()) return
      patchWiki({ selectedPage: detail, pageLoading: false })
    } catch (err) {
      if (seq !== pageSeq || !wikiOpen()) return
      const msg = err instanceof Error ? err.message : String(err)
      patchWiki({ pageLoading: false, statusMsg: msg, statusError: true })
    }
  }

  const openWikiModal = async (opts: {
    dataset: KnowledgeDatasetView
    initialView?: "index" | "page" | "compile"
    index?: WikiIndexResponse
    page?: WikiPageDetail
    estimate?: WikiCompileEstimate
    incremental?: boolean
  }) => {
    deps.onBeforeOpenModal?.()
    closeModelsModal()
    cancelActiveCompileRun()
    const seq = ++wikiSeq
    pageSeq++; estimateSeq++; mirrorSeq++; refreshWikiSeq++
    setWikiOpen(true)

    const initialIdx =
      opts.page && opts.index
        ? Math.max(0, opts.index.pages.findIndex((p) => p.slug === opts.page!.slug) + 1)
        : 0

    setWikiState({
      dataset: opts.dataset,
      phase: opts.initialView === "compile" && opts.estimate ? "confirm_compile" : opts.index ? "browse" : "loading",
      index: opts.index ?? null,
      selectedIdx: initialIdx,
      selectedPage: opts.page ?? null,
      pageLoading: false,
      estimate: opts.estimate ?? null,
      incremental: opts.incremental !== false,
      progress: null,
      compileResult: null,
      mirrorResult: null,
      statusMsg: opts.initialView === "compile"
        ? "Review estimate: press y/Enter to start compile, f to toggle incremental/full, Esc to back"
        : null,
      statusError: false,
    })

    if (!opts.index) {
      try {
        const index = await getV3Client().getWikiIndex(opts.dataset.id)
        if (seq !== wikiSeq || !wikiOpen()) return
        const idx = opts.page ? Math.max(0, index.pages.findIndex((p) => p.slug === opts.page!.slug) + 1) : 0
        patchWiki({
          index,
          selectedIdx: idx,
          phase: opts.initialView === "compile" && opts.estimate ? "confirm_compile" : "browse",
        })
      } catch (err) {
        if (seq !== wikiSeq || !wikiOpen()) return
        const msg = err instanceof Error ? err.message : String(err)
        patchWiki({ phase: "error", statusMsg: msg, statusError: true })
      }
    }
  }

  const closeWikiModal = () => {
    cancelActiveCompileRun()
    wikiSeq++; pageSeq++; estimateSeq++; mirrorSeq++; refreshWikiSeq++
    setWikiOpen(false)
    setWikiState(null)
  }

  const selectWikiRow = (idx: number) => {
    const st = wikiState()
    if (!st || !st.index) return
    const total = st.index.pages.length + 1
    const clamped = Math.max(0, Math.min(total - 1, idx))
    if (clamped === 0) {
      pageSeq++
      patchWiki({ selectedIdx: 0, selectedPage: null, pageLoading: false })
      return
    }
    const row = st.index.pages[clamped - 1]
    patchWiki({ selectedIdx: clamped })
    if (row) {
      void loadWikiPageBySlug(st.dataset.id, row.slug)
    }
  }

  const openWikiSlug = (slug: string) => {
    const st = wikiState()
    if (!st || !st.index) return
    const idx = st.index.pages.findIndex((p) => p.slug === slug)
    if (idx >= 0) {
      selectWikiRow(idx + 1)
    } else {
      void loadWikiPageBySlug(st.dataset.id, slug)
    }
  }

  const requestWikiCompileEstimate = async (incremental?: boolean) => {
    const st = wikiState()
    if (!st || st.phase === "compiling" || st.phase === "mirroring") return
    const nextInc = incremental ?? st.incremental
    const openSeq = wikiSeq
    const seq = ++estimateSeq
    patchWiki({
      incremental: nextInc,
      statusMsg: `Estimating ${nextInc ? "incremental" : "full"} Wiki compile...`,
      statusError: false,
    })
    try {
      const estimate = await getV3Client().estimateWikiCompile(st.dataset.id, nextInc)
      if (seq !== estimateSeq || openSeq !== wikiSeq || !wikiOpen()) return
      patchWiki({
        phase: "confirm_compile",
        estimate,
        incremental: nextInc,
        statusMsg: "Press y/Enter to start SSE compile · f toggle full/incremental · Esc cancel",
        statusError: false,
      })
    } catch (err) {
      if (seq !== estimateSeq || openSeq !== wikiSeq || !wikiOpen()) return
      const msg = err instanceof Error ? err.message : String(err)
      patchWiki({ phase: "browse", statusMsg: msg, statusError: true })
    }
  }

  const startWikiCompile = async () => {
    const st = wikiState()
    if (!st || st.phase === "compiling") return
    cancelActiveCompileRun()
    const seq = ++wikiSeq
    const abortCtrl = new AbortController()
    activeCompileAbort = abortCtrl
    activeCompileRunId = null

    patchWiki({
      phase: "compiling",
      compileResult: null,
      progress: {
        runId: "",
        datasetId: st.dataset.id,
        phase: "PLANNING",
        processedDocs: 0,
        totalDocs: st.estimate?.docsToProcess ?? 1,
        skippedDocs: st.estimate?.docsSkipped ?? 0,
        compiledPages: st.index?.pageCount ?? 0,
        preservedHumanPages: 0,
        progressPercent: 5,
        message: "Starting Knowledge Wiki compilation...",
      },
      statusMsg: "Compiling Knowledge Wiki... press Esc to cancel",
      statusError: false,
    })

    try {
      const result = await getV3Client().compileWiki(
        st.dataset.id,
        { incremental: st.incremental },
        {
          signal: abortCtrl.signal,
          onProgress: (ev) => {
            if (seq !== wikiSeq) return
            if (ev.runId) activeCompileRunId = ev.runId
            patchWiki({ progress: ev })
          },
        },
      )
      if (seq !== wikiSeq || !wikiOpen()) return
      activeCompileAbort = null
      activeCompileRunId = null
      const refreshedIndex = await getV3Client().getWikiIndex(st.dataset.id).catch(() => st.index)
      if (seq !== wikiSeq || !wikiOpen()) return
      await deps.refreshDatasets()
      if (seq !== wikiSeq || !wikiOpen()) return
      const msg = `Wiki compiled: rev ${result.wikiRevision} · ${result.pageCount} pages (${result.preservedHumanPageCount} human-edited preserved)`
      patchWiki({
        phase: "browse",
        index: refreshedIndex,
        compileResult: result,
        progress: null,
        statusMsg: msg,
        statusError: false,
      })
      deps.setLastNotice(msg)
      deps.showToast(msg, "success", 4200)
    } catch (err) {
      if (seq !== wikiSeq) return
      activeCompileAbort = null
      activeCompileRunId = null
      if (err instanceof WikiCompileCancelledError) {
        const msg = "Wiki compile cancelled by user"
        patchWiki({ phase: "browse", progress: null, statusMsg: msg, statusError: false })
        deps.setLastNotice(msg)
        deps.showToast(msg, "warning")
        return
      }
      const msg = err instanceof Error ? err.message : String(err)
      patchWiki({ phase: "browse", progress: null, statusMsg: msg, statusError: true })
      deps.showToast(`Wiki compile failed: ${msg}`, "error", 4800)
    }
  }

  const cancelWikiCompile = () => {
    const st = wikiState()
    if (!st || st.phase !== "compiling") return
    patchWiki({ statusMsg: "Cancelling Wiki compile...", statusError: false })
    cancelActiveCompileRun()
  }

  const dismissCompileConfirm = () => {
    if (wikiState()?.phase !== "confirm_compile") return
    patchWiki({ phase: "browse", statusMsg: "Compile cancelled", statusError: false })
  }

  const triggerWikiMirrorSync = async () => {
    const st = wikiState()
    if (!st || st.phase === "compiling" || st.phase === "mirroring") return
    const openSeq = wikiSeq
    const seq = ++mirrorSeq
    patchWiki({ phase: "mirroring", statusMsg: "Syncing Obsidian mirror (.ai4j-wiki-managed)...", statusError: false })
    try {
      const res = await getV3Client().syncWikiMirror(st.dataset.id)
      if (seq !== mirrorSeq || openSeq !== wikiSeq || !wikiOpen()) return
      const refreshedIndex = await getV3Client().getWikiIndex(st.dataset.id).catch(() => st.index)
      if (seq !== mirrorSeq || openSeq !== wikiSeq || !wikiOpen()) return
      await deps.refreshDatasets()
      if (seq !== mirrorSeq || openSeq !== wikiSeq || !wikiOpen()) return
      const msg = `Mirror synced (${res.mirrorDir}): pulled ${res.pulledHumanEdits.length} human edit(s), pushed ${res.pushedPages.length} page(s) · rev ${res.wikiRevision}`
      patchWiki({ phase: "browse", index: refreshedIndex, mirrorResult: res, statusMsg: msg, statusError: false })
      deps.setLastNotice(msg)
      deps.showToast(msg, "success", 4200)
    } catch (err) {
      if (seq !== mirrorSeq || openSeq !== wikiSeq || !wikiOpen()) return
      const msg = err instanceof Error ? err.message : String(err)
      patchWiki({ phase: "browse", statusMsg: msg, statusError: true })
      deps.showToast(`Mirror sync error: ${msg}`, "error", 4800)
    }
  }

  const refreshWiki = async () => {
    const st = wikiState()
    if (!st || st.phase === "compiling" || st.phase === "mirroring") return
    const openSeq = wikiSeq
    const seq = ++refreshWikiSeq
    try {
      const index = await getV3Client().getWikiIndex(st.dataset.id)
      if (seq !== refreshWikiSeq || openSeq !== wikiSeq || !wikiOpen()) return
      patchWiki({ index, statusMsg: `Refreshed Wiki rev ${index.wikiRevision}`, statusError: false })
      if (st.selectedIdx > 0) {
        const row = index.pages[st.selectedIdx - 1]
        if (row) void loadWikiPageBySlug(st.dataset.id, row.slug)
      }
    } catch (err) {
      if (seq !== refreshWikiSeq || openSeq !== wikiSeq || !wikiOpen()) return
      patchWiki({ statusMsg: err instanceof Error ? err.message : String(err), statusError: true })
    }
  }

  // --- Models Modal State ---
  const openModelsModal = async (preloaded?: KnowledgeModelsDiscoverResponse) => {
    deps.onBeforeOpenModal?.()
    closeWikiModal()
    modelsSeq++
    setModelsOpen(true)
    if (preloaded) {
      const options = buildModelsModalOptions(preloaded)
      setModelsState({
        loading: false, applying: false, discovered: preloaded, options,
        selectedIdx: 0, statusMsg: null, statusError: false,
      })
      return
    }
    setModelsState({
      loading: true, applying: false, discovered: null, options: [], selectedIdx: 0,
      statusMsg: "Discovering reusable Chat Providers & local Ollama models...", statusError: false,
    })
    await refreshModels()
  }

  const refreshModels = async () => {
    const seq = ++modelsSeq
    setModelsState((prev) => (prev ? { ...prev, loading: true, statusMsg: "Scanning providers & local Ollama...", statusError: false } : prev))
    try {
      const discovered = await getV3Client().discoverModels()
      if (seq !== modelsSeq || !modelsOpen()) return
      const options = buildModelsModalOptions(discovered)
      setModelsState({
        loading: false, applying: false, discovered, options, selectedIdx: 0, statusMsg: null, statusError: false,
      })
    } catch (err) {
      if (seq !== modelsSeq || !modelsOpen()) return
      const msg = err instanceof Error ? err.message : String(err)
      setModelsState((prev) => (prev ? { ...prev, loading: false, statusMsg: msg, statusError: true } : prev))
    }
  }

  const closeModelsModal = () => {
    modelsSeq++
    setModelsOpen(false)
    setModelsState(null)
  }

  const closeAllModals = () => {
    closeWikiModal()
    closeModelsModal()
  }

  const selectModelOption = (idx: number) => {
    setModelsState((prev) => {
      if (!prev || prev.options.length === 0) return prev
      return { ...prev, selectedIdx: Math.max(0, Math.min(prev.options.length - 1, idx)) }
    })
  }

  const applySelectedModel = async (explicitOption?: ModelsModalOption) => {
    const st = modelsState()
    if (!st || st.applying || st.loading || st.reindexing) return
    const opt = explicitOption ?? st.options[st.selectedIdx]
    if (!opt) return
    const seq = ++modelsSeq
    setModelsState((prev) => (prev ? { ...prev, applying: true, statusMsg: `Applying ${opt.label}...`, statusError: false } : prev))
    try {
      const res = await getV3Client().applyModels(opt.request)
      if (seq !== modelsSeq || !modelsOpen()) return
      const refreshed = await getV3Client().discoverModels()
      if (seq !== modelsSeq || !modelsOpen()) return
      const nextOptions = buildModelsModalOptions(refreshed)
      await deps.refreshDatasets()
      if (seq !== modelsSeq || !modelsOpen()) return
      const pendingIds = res.reindexRequired ? res.datasetsRequiringReindex : []
      const reindexNote =
        pendingIds.length > 0
          ? ` · ${pendingIds.length} dataset(s) need reindex (press R/y or run /kb reindex)`
          : ""
      const msg = `Applied: ${opt.label}${reindexNote}`
      setModelsState({
        loading: false, applying: false, reindexing: false, pendingReindexDatasetIds: pendingIds,
        discovered: refreshed, options: nextOptions,
        selectedIdx: Math.min(st.selectedIdx, Math.max(0, nextOptions.length - 1)),
        statusMsg: msg, statusError: false,
      })
      deps.setLastNotice(msg)
      deps.showToast(msg, "success", 4200)
    } catch (err) {
      if (seq !== modelsSeq || !modelsOpen()) return
      const msg = err instanceof Error ? err.message : String(err)
      setModelsState((prev) => (prev ? { ...prev, applying: false, statusMsg: msg, statusError: true } : prev))
      deps.showToast(`Apply model failed: ${msg}`, "error", 4800)
    }
  }

  const reindexPendingDatasets = async () => {
    const st = modelsState()
    const targetIds = st?.pendingReindexDatasetIds ?? []
    if (!st || st.applying || st.reindexing || targetIds.length === 0) return
    if (!deps.reindexDataset) {
      const msg = "Run `/kb reindex` to rebuild affected datasets."
      setModelsState((prev) => (prev ? { ...prev, statusMsg: msg, statusError: false } : prev))
      return
    }
    const seq = ++modelsSeq
    setModelsState((prev) =>
      prev ? { ...prev, reindexing: true, statusMsg: `Reindexing ${targetIds.length} dataset(s)...`, statusError: false } : prev,
    )
    try {
      for (const id of targetIds) {
        await deps.reindexDataset(id)
      }
      await deps.refreshDatasets()
      if (seq !== modelsSeq || !modelsOpen()) return
      const msg = `Reindexed ${targetIds.length} dataset(s) with updated embedding model`
      setModelsState((prev) =>
        prev ? { ...prev, reindexing: false, pendingReindexDatasetIds: [], statusMsg: msg, statusError: false } : prev,
      )
      deps.setLastNotice(msg)
      deps.showToast(msg, "success", 4200)
    } catch (err) {
      if (seq !== modelsSeq || !modelsOpen()) return
      const msg = err instanceof Error ? err.message : String(err)
      setModelsState((prev) => (prev ? { ...prev, reindexing: false, statusMsg: msg, statusError: true } : prev))
      deps.showToast(`Reindex failed: ${msg}`, "error", 4800)
    }
  }

  const handleV3CommandPayload = (payload?: KbV3CommandPayload) => {
    if (!payload) return
    if (payload.openWiki) void openWikiModal(payload.openWiki)
    if (payload.openModels) void openModelsModal(payload.openModels.discovered)
  }

  return {
    getV3Client,
    anyModalOpen,
    closeAllModals,
    wikiOpen,
    wikiState,
    openWikiModal,
    closeWikiModal,
    selectWikiRow,
    openWikiSlug,
    requestWikiCompileEstimate,
    startWikiCompile,
    cancelWikiCompile,
    dismissCompileConfirm,
    triggerWikiMirrorSync,
    refreshWiki,
    modelsOpen,
    modelsState,
    openModelsModal,
    closeModelsModal,
    refreshModels,
    selectModelOption,
    applySelectedModel,
    reindexPendingDatasets,
    handleV3CommandPayload,
  }
}

export type TuiKnowledgeV3Controller = ReturnType<typeof createTuiKnowledgeV3Controller>

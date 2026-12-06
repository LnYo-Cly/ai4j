import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { Show, createEffect, createMemo, createSignal, untrack } from "solid-js"
import type {
  KnowledgeDatasetView,
  KnowledgeDocumentSummary,
  KnowledgeSearchResponse,
  SessionRetrievalMode,
} from "../client/knowledgeClient.js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import {
  formatCitationInsertText,
  formatInlineProgressBar,
  groupDatasetsByScope,
  isDatasetReadOnly,
  sliceSlidingWindow,
  type DatasetScopeBucket,
  type KbProgressState,
} from "../lib/kbFormat.js"
import type { ResolvedTheme } from "../theme/themes.js"
import {
  KnowledgeDatasetHeaderCard,
  KnowledgeModalDocsPane,
  KnowledgeModalLeftPane,
  KnowledgeModalSearchPane,
  type KnowledgeLeftRow,
} from "./KnowledgeModalSearchPane.js"

export { formatCitationInsertText, groupDatasetsByScope, type DatasetScopeBucket }

export interface KnowledgeModalInitialSearch {
  query: string
  response?: KnowledgeSearchResponse | null
}

export interface KnowledgeModalProps {
  open: boolean
  theme: ResolvedTheme
  datasets: KnowledgeDatasetView[]
  mountedDatasetIds: string[]
  retrievalMode: SessionRetrievalMode
  progress?: KbProgressState | null
  initialSearch?: KnowledgeModalInitialSearch | null
  onRefresh?: () => Promise<void>
  onLoadDocuments?: (datasetId: string) => Promise<KnowledgeDocumentSummary[]>
  onToggleMount: (datasetId: string) => Promise<void>
  onToggleRetrievalMode?: () => Promise<void>
  onSyncDataset: (datasetId: string) => Promise<string>
  onReindexDataset?: (datasetId: string) => Promise<string>
  onSearch: (query: string, datasetIds?: string[]) => Promise<KnowledgeSearchResponse>
  onInsertCitation: (citationText: string) => void
  onClose: () => void
}

export function KnowledgeModal(props: KnowledgeModalProps) {
  const dims = useTerminalDimensions()
  const isNarrow = () => dims().width < 92
  const isShort = () => dims().height <= 26
  const isCompact = () => isNarrow() || isShort()
  const innerWidth = () => Math.max(40, dims().width - (isCompact() ? 6 : 10))
  const leftPaneWidth = () =>
    Math.max(24, Math.min(38, Math.floor((innerWidth() - 2) * (isNarrow() ? 0.36 : 0.38))))
  const rightClip = () => Math.max(24, innerWidth() - leftPaneWidth() - 6)

  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [documents, setDocuments] = createSignal<KnowledgeDocumentSummary[]>([])
  const [docsLoading, setDocsLoading] = createSignal(false)
  const [statusMsg, setStatusMsg] = createSignal<string | null>(null)
  const [statusError, setStatusError] = createSignal(false)

  // Inline search state (activated via `/` or `/kb search <query>`)
  const [searchMode, setSearchMode] = createSignal(false)
  const [searchFocus, setSearchFocus] = createSignal<"input" | "results">("input")
  const [searchScope, setSearchScope] = createSignal<"selected" | "mounted">("selected")
  const [searchQuery, setSearchQuery] = createSignal("")
  const [searchLoading, setSearchLoading] = createSignal(false)
  const [searchResponse, setSearchResponse] = createSignal<KnowledgeSearchResponse | null>(null)
  const [searchHitIdx, setSearchHitIdx] = createSignal(0)
  let searchSeq = 0

  const groupedBuckets = createMemo(() => groupDatasetsByScope(props.datasets))
  const orderedDatasets = createMemo(() => groupedBuckets().flatMap((b) => b.items))

  const flatLeftRows = createMemo<KnowledgeLeftRow[]>(() => {
    const rows: KnowledgeLeftRow[] = []
    let dsIdx = 0
    for (const bucket of groupedBuckets()) {
      rows.push({ kind: "header", label: bucket.label })
      for (const ds of bucket.items) {
        rows.push({ kind: "dataset", ds, datasetIdx: dsIdx++ })
      }
    }
    return rows
  })

  const visibleLeftRows = createMemo(() => {
    const rows = flatLeftRows()
    const maxRows = Math.max(6, dims().height - (isShort() ? 8 : 11))
    const activeFlatIdx = Math.max(
      0,
      rows.findIndex((r) => r.kind === "dataset" && r.datasetIdx === selectedIdx()),
    )
    return sliceSlidingWindow(rows, activeFlatIdx, maxRows)
  })

  const visibleSearchHits = createMemo(() => {
    const maxHits = isShort() ? 3 : Math.max(4, Math.min(6, Math.floor((dims().height - 16) / 2)))
    return sliceSlidingWindow(searchResponse()?.hits ?? [], searchHitIdx(), maxHits)
  })

  const maxVisibleDocs = () => Math.max(3, Math.min(10, dims().height - (isShort() ? 14 : 18)))

  const selectedDataset = createMemo<KnowledgeDatasetView | null>(() => {
    const list = orderedDatasets()
    if (list.length === 0) return null
    return list[selectedIdx()] ?? list[0] ?? null
  })

  let docLoadSeq = 0
  const loadSelectedDocs = (ds: KnowledgeDatasetView | null) => {
    if (!ds || ds.scope === "REMOTE" || !props.onLoadDocuments) {
      setDocuments([])
      setDocsLoading(false)
      return
    }
    const seq = ++docLoadSeq
    setDocsLoading(true)
    void props
      .onLoadDocuments(ds.id)
      .then((list) => {
        if (seq === docLoadSeq) {
          setDocuments(list)
          setDocsLoading(false)
        }
      })
      .catch(() => {
        if (seq === docLoadSeq) {
          setDocuments([])
          setDocsLoading(false)
        }
      })
  }

  createEffect(() => {
    if (!props.open) return
    const initSearch = props.initialSearch
    untrack(() => {
      setSelectedIdx(0)
      setStatusMsg(null)
      setStatusError(false)
      if (initSearch) {
        setSearchMode(true)
        setSearchScope("mounted")
        setSearchQuery(initSearch.query)
        setSearchResponse(initSearch.response ?? null)
        setSearchHitIdx(0)
        setSearchFocus((initSearch.response?.hits?.length ?? 0) > 0 ? "results" : "input")
      } else {
        setSearchMode(false)
        setSearchFocus("input")
        setSearchScope("selected")
        setSearchQuery("")
        setSearchResponse(null)
        setSearchHitIdx(0)
      }
      void props.onRefresh?.()
    })
  })

  createEffect(() => {
    const len = orderedDatasets().length
    if (len === 0) setSelectedIdx(0)
    else if (selectedIdx() >= len) setSelectedIdx(len - 1)
  })

  createEffect(() => {
    if (!props.open) return
    loadSelectedDocs(selectedDataset())
  })

  const searchScopeLabel = createMemo(() => {
    if (searchScope() === "mounted") {
      return props.mountedDatasetIds.length > 0
        ? `All mounted (${props.mountedDatasetIds.length})`
        : "All datasets"
    }
    return selectedDataset()?.name ?? "All datasets"
  })

  const toggleSearchScope = () => {
    const next = searchScope() === "selected" ? "mounted" : "selected"
    setSearchScope(next)
    setStatusError(false)
    setStatusMsg(
      next === "mounted"
        ? `Search scope: ${props.mountedDatasetIds.length > 0 ? `all mounted (${props.mountedDatasetIds.length})` : "all datasets"}`
        : `Search scope: ${selectedDataset()?.name ?? "all datasets"}`,
    )
  }

  const runInlineSearch = () => {
    const q = searchQuery().trim()
    if (!q) {
      setStatusError(true)
      setStatusMsg("Enter a search query first")
      return
    }
    const target = selectedDataset()
    const targetIds =
      searchScope() === "mounted"
        ? props.mountedDatasetIds.length > 0
          ? props.mountedDatasetIds
          : undefined
        : target
          ? [target.id]
          : undefined
    const seq = ++searchSeq
    setSearchLoading(true)
    setStatusError(false)
    setStatusMsg(`Searching "${q}" (${searchScopeLabel()})...`)
    void props
      .onSearch(q, targetIds)
      .then((res) => {
        if (seq !== searchSeq || !props.open) return
        setSearchResponse(res)
        setSearchHitIdx(0)
        setSearchLoading(false)
        setSearchFocus(res.hits.length > 0 ? "results" : "input")
        setStatusMsg(
          `${res.hits.length} hit(s) · ${res.degradedToLexical ? "BM25" : "Hybrid/Vec"} · ${res.elapsedMs ?? 0}ms`,
        )
      })
      .catch((err) => {
        if (seq !== searchSeq || !props.open) return
        setSearchLoading(false)
        setStatusError(true)
        setStatusMsg(err instanceof Error ? err.message : String(err))
      })
  }

  const insertSelectedHit = () => {
    const hits = searchResponse()?.hits ?? []
    const chosen = hits[searchHitIdx()] ?? hits[0]
    if (!chosen) return
    props.onInsertCitation(formatCitationInsertText(chosen))
    props.onClose()
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return

    if (searchMode()) {
      const hits = searchResponse()?.hits ?? []
      if (key.name === "escape") {
        key.preventDefault()
        setSearchMode(false)
        setSearchFocus("input")
        return
      }
      if (key.ctrl && key.name === "s") {
        key.preventDefault()
        toggleSearchScope()
        return
      }
      if (key.name === "tab") {
        key.preventDefault()
        if (hits.length > 0) setSearchFocus((f) => (f === "input" ? "results" : "input"))
        return
      }
      if (searchFocus() === "input") {
        if (key.name === "down" && hits.length > 0) {
          key.preventDefault()
          setSearchFocus("results")
          setSearchHitIdx(0)
        }
        return
      }
      if (key.name === "s") {
        key.preventDefault()
        toggleSearchScope()
        return
      }
      if (key.name === "/" || key.name === "i") {
        key.preventDefault()
        setSearchFocus("input")
        return
      }
      if (key.name === "down" || key.name === "j") {
        key.preventDefault()
        if (hits.length > 0) setSearchHitIdx((i) => Math.min(hits.length - 1, i + 1))
        return
      }
      if (key.name === "up" || key.name === "k") {
        key.preventDefault()
        if (hits.length > 0) setSearchHitIdx((i) => Math.max(0, i - 1))
        return
      }
      if (key.name === "return" || key.name === "enter") {
        key.preventDefault()
        insertSelectedHit()
      }
      return
    }

    if (key.name === "escape" || key.name === "q") {
      key.preventDefault()
      props.onClose()
      return
    }
    if (key.name === "/") {
      key.preventDefault()
      setSearchScope(selectedDataset() ? "selected" : "mounted")
      setSearchMode(true)
      setSearchFocus("input")
      return
    }
    if (key.name === "m" && props.onToggleRetrievalMode) {
      key.preventDefault()
      void props
        .onToggleRetrievalMode()
        .then(() => {
          setStatusError(false)
          setStatusMsg("Session retrieval mode switched")
        })
        .catch((err) => {
          setStatusError(true)
          setStatusMsg(err instanceof Error ? err.message : String(err))
        })
      return
    }

    const list = orderedDatasets()
    if (key.name === "down" || key.name === "j") {
      key.preventDefault()
      if (list.length > 0) setSelectedIdx((i) => Math.min(list.length - 1, i + 1))
      return
    }
    if (key.name === "up" || key.name === "k") {
      key.preventDefault()
      if (list.length > 0) setSelectedIdx((i) => Math.max(0, i - 1))
      return
    }

    const ds = selectedDataset()
    if (!ds) return

    if (key.name === "space" || key.sequence === " ") {
      key.preventDefault()
      setStatusError(false)
      void props
        .onToggleMount(ds.id)
        .then(() => {
          const nowMounted = props.mountedDatasetIds.includes(ds.id)
          setStatusMsg(`${nowMounted ? "Mounted" : "Unmounted"} ${ds.name}`)
        })
        .catch((err) => {
          setStatusError(true)
          setStatusMsg(err instanceof Error ? err.message : String(err))
        })
      return
    }

    const isUpperR = (key.name === "r" && key.shift) || key.sequence === "R"
    if (isUpperR && props.onReindexDataset) {
      key.preventDefault()
      if (isDatasetReadOnly(ds)) {
        setStatusError(true)
        setStatusMsg(`Read-only remote dataset "${ds.name}" cannot be reindexed`)
        return
      }
      setStatusError(false)
      setStatusMsg(`Reindexing ${ds.name}...`)
      void props
        .onReindexDataset(ds.id)
        .then((msg) => {
          setStatusError(false)
          setStatusMsg(msg)
          loadSelectedDocs(selectedDataset())
        })
        .catch((err) => {
          setStatusError(true)
          setStatusMsg(err instanceof Error ? err.message : String(err))
        })
      return
    }

    if (key.name === "r" && !key.shift && key.sequence !== "R") {
      key.preventDefault()
      if (isDatasetReadOnly(ds)) {
        setStatusError(true)
        setStatusMsg(`Read-only remote dataset "${ds.name}" cannot be synced or modified`)
        return
      }
      if (ds.sourceType !== "LINKED_FOLDER" && !ds.linkedFolderPath) {
        setStatusError(true)
        setStatusMsg(`Dataset "${ds.name}" (${ds.sourceType}) is not a linked folder — press R to reindex`)
        return
      }
      setStatusError(false)
      setStatusMsg(`Syncing ${ds.name}...`)
      void props
        .onSyncDataset(ds.id)
        .then((msg) => {
          setStatusError(false)
          setStatusMsg(msg)
          loadSelectedDocs(selectedDataset())
        })
        .catch((err) => {
          setStatusError(true)
          setStatusMsg(err instanceof Error ? err.message : String(err))
        })
    }
  })

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={isCompact() ? 1 : 2}
        left={isCompact() ? 1 : 3}
        right={isCompact() ? 1 : 3}
        bottom={isCompact() ? 1 : 3}
        border={true}
        borderStyle="rounded"
        borderColor={props.theme.info}
        backgroundColor={props.theme.backgroundOverlay}
        flexDirection="column"
        paddingLeft={1}
        paddingRight={1}
        paddingTop={isShort() ? 0 : 1}
        paddingBottom={isShort() ? 0 : 1}
        gap={isShort() ? 0 : 1}
        zIndex={55}
      >
        {/* Header */}
        <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
          <box flexDirection="row" gap={1} flexShrink={1}>
            <text fg={props.theme.info} flexShrink={0}>
              <b>Knowledge Base</b>
            </text>
            <text fg={props.theme.textDim}>
              {clipDisplayWidth(
                `(${props.datasets.length} datasets · ${props.mountedDatasetIds.length} mounted · ${props.retrievalMode})`,
                Math.max(16, innerWidth() - 28),
              )}
            </text>
          </box>
          <text fg={props.theme.textDim} flexShrink={0}>
            {searchMode() ? "esc back" : "esc close"}
          </text>
        </box>

        {/* Dual-pane body */}
        <box flexDirection="row" flexGrow={1} flexShrink={1} width="100%" gap={isCompact() ? 1 : 2}>
          {/* Left Pane: Grouped datasets with sliding window */}
          <KnowledgeModalLeftPane
            theme={props.theme}
            leftPaneWidth={leftPaneWidth()}
            hasRows={flatLeftRows().length > 0}
            visibleRows={visibleLeftRows()}
            selectedDatasetId={selectedDataset()?.id ?? null}
            mountedDatasetIds={props.mountedDatasetIds}
          />

          {/* Right Pane: Pipeline summary + Documents OR Inline Search */}
          <box flexDirection="column" flexGrow={1} flexShrink={1} gap={isShort() ? 0 : 1}>
            <Show
              when={selectedDataset()}
              fallback={<text fg={props.theme.textDim}>Select a dataset on the left to inspect its pipeline.</text>}
            >
              {(ds) => (
                <KnowledgeDatasetHeaderCard
                  theme={props.theme}
                  dataset={ds()}
                  isNarrow={isNarrow()}
                  isShort={isShort()}
                  rightClip={rightClip()}
                />
              )}
            </Show>

            {/* Right lower area: Inline Search or Documents List */}
            <Show
              when={searchMode()}
              fallback={
                <KnowledgeModalDocsPane
                  theme={props.theme}
                  selectedDataset={selectedDataset()}
                  documents={documents()}
                  docsLoading={docsLoading()}
                  maxVisibleDocs={maxVisibleDocs()}
                  rightClip={rightClip()}
                />
              }
            >
              <KnowledgeModalSearchPane
                open={props.open && searchMode()}
                theme={props.theme}
                isShort={isShort()}
                rightClip={rightClip()}
                searchFocus={searchFocus()}
                searchScope={searchScope()}
                searchScopeLabel={searchScopeLabel()}
                searchQuery={searchQuery()}
                searchLoading={searchLoading()}
                searchResponse={searchResponse()}
                searchHitIdx={searchHitIdx()}
                visibleSearchHits={visibleSearchHits()}
                onQueryInput={(v: string) => setSearchQuery(v)}
                onSubmitSearch={runInlineSearch}
              />
            </Show>
          </box>
        </box>

        {/* Inline progress or status strip */}
        <Show when={props.progress}>
          {(p) => <text fg={props.theme.info} flexShrink={0}>{clipDisplayWidth(formatInlineProgressBar(p()), innerWidth())}</text>}
        </Show>
        <Show when={statusMsg() && !props.progress}>
          <text fg={statusError() ? props.theme.error : props.theme.success} flexShrink={0}>
            {clipDisplayWidth(statusMsg()!, innerWidth())}
          </text>
        </Show>

        {/* Footer keybindings */}
        <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
          <text fg={props.theme.textDim}>
            {clipDisplayWidth(
              searchMode()
                ? "Tab input/results · Ctrl+S/s scope · j/k hit · Enter insert · Esc back"
                : isNarrow()
                  ? "j/k · Space mount · r sync · R reindex · / search · m mode · Esc"
                  : "j/k nav · Space mount · r sync · R reindex · / search · m mode · Esc close",
              Math.max(24, innerWidth() - 5),
            )}
          </text>
          <text fg={props.theme.textDim} flexShrink={0}>/kb</text>
        </box>
      </box>
    </Show>
  )
}

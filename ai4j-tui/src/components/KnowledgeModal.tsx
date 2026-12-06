import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal, untrack } from "solid-js"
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
  formatPipelineChain,
  groupDatasetsByScope,
  isDatasetReadOnly,
  sliceSlidingWindow,
  type DatasetScopeBucket,
  type KbProgressState,
} from "../lib/kbFormat.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { KnowledgeModalDocsPane, KnowledgeModalSearchPane } from "./KnowledgeModalSearchPane.js"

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

type LeftRow =
  | { kind: "header"; label: string }
  | { kind: "dataset"; ds: KnowledgeDatasetView; datasetIdx: number }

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
  const [searchQuery, setSearchQuery] = createSignal("")
  const [searchLoading, setSearchLoading] = createSignal(false)
  const [searchResponse, setSearchResponse] = createSignal<KnowledgeSearchResponse | null>(null)
  const [searchHitIdx, setSearchHitIdx] = createSignal(0)

  const groupedBuckets = createMemo(() => groupDatasetsByScope(props.datasets))
  const orderedDatasets = createMemo(() => groupedBuckets().flatMap((b) => b.items))

  const flatLeftRows = createMemo<LeftRow[]>(() => {
    const rows: LeftRow[] = []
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
        setSearchQuery(initSearch.query)
        setSearchResponse(initSearch.response ?? null)
        setSearchHitIdx(0)
        setSearchFocus((initSearch.response?.hits?.length ?? 0) > 0 ? "results" : "input")
      } else {
        setSearchMode(false)
        setSearchFocus("input")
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

  const runInlineSearch = () => {
    const q = searchQuery().trim()
    if (!q) {
      setStatusError(true)
      setStatusMsg("Enter a search query first")
      return
    }
    const target = selectedDataset()
    const targetIds = target ? [target.id] : undefined
    setSearchLoading(true)
    setStatusError(false)
    setStatusMsg(`Searching "${q}"...`)
    void props
      .onSearch(q, targetIds)
      .then((res) => {
        setSearchResponse(res)
        setSearchHitIdx(0)
        setSearchLoading(false)
        setSearchFocus(res.hits.length > 0 ? "results" : "input")
        setStatusMsg(
          `${res.hits.length} hit(s) · ${res.degradedToLexical ? "BM25" : "Hybrid/Vec"} · ${res.elapsedMs ?? 0}ms`,
        )
      })
      .catch((err) => {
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
          <box
            flexDirection="column"
            width={leftPaneWidth()}
            flexShrink={0}
            backgroundColor={props.theme.backgroundPanel}
            border={["right"]}
            borderColor={props.theme.borderSubtle}
            paddingRight={1}
            paddingLeft={1}
            gap={0}
          >
            <Show
              when={flatLeftRows().length > 0}
              fallback={
                <box flexDirection="column" gap={0} paddingTop={1}>
                  <text fg={props.theme.textMuted}>No knowledge datasets yet.</text>
                  <text fg={props.theme.textDim}>Run /kb add &lt;path&gt; to ingest.</text>
                </box>
              }
            >
              <For each={visibleLeftRows().items}>
                {(row) => {
                  if (row.kind === "header") {
                    return (
                      <text fg={props.theme.accent}>
                        <b>{clipDisplayWidth(row.label, Math.max(12, leftPaneWidth() - 3))}</b>
                      </text>
                    )
                  }
                  const ds = row.ds
                  const isSelected = () => selectedDataset()?.id === ds.id
                  const isMounted = () => props.mountedDatasetIds.includes(ds.id)
                  const readOnly = () => isDatasetReadOnly(ds)
                  const badgeCols = (readOnly() ? 3 : 0) + (ds.reindexRequired ? 3 : 0) + (ds.dirtyCount > 0 ? 5 : 0) + 4
                  return (
                    <box
                      flexDirection="row"
                      justifyContent="space-between"
                      width="100%"
                      backgroundColor={
                        isSelected() ? props.theme.backgroundElement : props.theme.backgroundPanel
                      }
                      paddingLeft={1}
                      paddingRight={1}
                    >
                      <box flexDirection="row" gap={1} flexShrink={1}>
                        <text fg={isSelected() ? props.theme.primary : props.theme.textDim} flexShrink={0}>
                          {isSelected() ? "▶" : " "}
                        </text>
                        <text fg={isMounted() ? props.theme.success : props.theme.textDim} flexShrink={0}>
                          {isMounted() ? "[✓]" : "[ ]"}
                        </text>
                        <text fg={isSelected() ? props.theme.text : props.theme.textMuted}>
                          {clipDisplayWidth(ds.name, Math.max(8, leftPaneWidth() - 10 - badgeCols))}
                        </text>
                        <Show when={readOnly()}>
                          <text fg={props.theme.warning} flexShrink={0}>🔒</text>
                        </Show>
                        <Show when={ds.reindexRequired}>
                          <text fg={props.theme.warning} flexShrink={0}>[!]</text>
                        </Show>
                      </box>
                      <box flexDirection="row" gap={1} flexShrink={0}>
                        <Show when={ds.dirtyCount > 0}>
                          <text fg={props.theme.warning}>↻ {ds.dirtyCount}</text>
                        </Show>
                        <text fg={props.theme.textDim}>{ds.documentCount}d</text>
                      </box>
                    </box>
                  )
                }}
              </For>
            </Show>
          </box>

          {/* Right Pane: Pipeline summary + Documents OR Inline Search */}
          <box flexDirection="column" flexGrow={1} flexShrink={1} gap={isShort() ? 0 : 1}>
            <Show
              when={selectedDataset()}
              fallback={<text fg={props.theme.textDim}>Select a dataset on the left to inspect its pipeline.</text>}
            >
              {(ds) => (
                <box flexDirection="column" width="100%" gap={0}>
                  <box flexDirection="row" justifyContent="space-between" width="100%">
                    <box flexDirection="row" gap={1} flexShrink={1}>
                      <text fg={props.theme.primary}>
                        <b>{clipDisplayWidth(ds().name, Math.max(12, rightClip() - 22))}</b>
                      </text>
                      <Show when={!isNarrow()}>
                        <text fg={props.theme.textDim}>({ds().id})</text>
                      </Show>
                      <Show when={isDatasetReadOnly(ds())}>
                        <text fg={props.theme.warning} flexShrink={0}>🔒 Read-Only</text>
                      </Show>
                      <Show when={ds().reindexRequired}>
                        <text fg={props.theme.warning} flexShrink={0}>[reindex]</text>
                      </Show>
                    </box>
                    <text fg={props.theme.textMuted} flexShrink={0}>
                      {ds().documentCount}d · {ds().chunkCount}c
                    </text>
                  </box>
                  <box
                    flexDirection="column"
                    width="100%"
                    backgroundColor={props.theme.backgroundPanel}
                    border={["left"]}
                    borderColor={props.theme.info}
                    paddingLeft={1}
                    paddingRight={1}
                  >
                    <text fg={props.theme.info}>
                      <b>Pipeline:</b> {clipDisplayWidth(formatPipelineChain(ds()), Math.max(16, rightClip() - 12))}
                    </text>
                    <text fg={props.theme.textDim}>
                      {clipDisplayWidth(
                        ds().linkedFolderPath
                          ? `Linked: ${ds().linkedFolderPath!}`
                          : ds().remote?.endpointUrl
                            ? `Endpoint: ${ds().remote!.endpointUrl}`
                            : `Source: ${ds().sourceType} · Vectors: ${ds().vectorCount}`,
                        Math.max(16, rightClip() - 2),
                      )}
                    </text>
                  </box>
                </box>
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
                ? "Tab input/results · j/k hit · Enter insert · Esc browse"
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

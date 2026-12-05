import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal, untrack } from "solid-js"
import type {
  KnowledgeDatasetView,
  KnowledgeDocumentSummary,
  KnowledgeSearchResponse,
  SessionRetrievalMode,
} from "../client/knowledgeClient.js"
import {
  formatCitationInsertText,
  formatInlineProgressBar,
  formatPipelineChain,
  formatSearchHitHeader,
  groupDatasetsByScope,
  isDatasetReadOnly,
  sliceSlidingWindow,
  type DatasetScopeBucket,
  type KbProgressState,
} from "../lib/kbFormat.js"
import type { ResolvedTheme } from "../theme/themes.js"

export { formatCitationInsertText, groupDatasetsByScope, type DatasetScopeBucket }

function clipText(text: string, maxLen: number): string {
  const clean = text.replace(/\s+/g, " ").trim()
  if (clean.length <= maxLen) return clean
  return `${clean.slice(0, Math.max(1, maxLen - 1))}…`
}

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
  onSearch: (query: string, datasetIds?: string[]) => Promise<KnowledgeSearchResponse>
  onInsertCitation: (citationText: string) => void
  onClose: () => void
}

export function KnowledgeModal(props: KnowledgeModalProps) {
  const dims = useTerminalDimensions()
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
  const visibleSearchHits = createMemo(() =>
    sliceSlidingWindow(searchResponse()?.hits ?? [], searchHitIdx(), 6),
  )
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
        if (hits.length > 0) {
          setSearchFocus((f) => (f === "input" ? "results" : "input"))
        }
        return
      }
      if (searchFocus() === "input") {
        if (key.name === "down" && hits.length > 0) {
          key.preventDefault()
          setSearchFocus("results")
          setSearchHitIdx(0)
          return
        }
        return
      }
      // searchFocus() === "results"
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
        return
      }
      return
    }

    // Browse mode keyboard handling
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
      void props.onToggleRetrievalMode().then(() => {
        setStatusError(false)
        setStatusMsg(`Session retrieval mode switched`)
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

    if (key.name === "r") {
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

  const leftPaneWidth = () => Math.max(28, Math.min(40, Math.floor((dims().width - 10) * 0.38)))
  const rightClip = () => Math.max(28, dims().width - leftPaneWidth() - 18)

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={2}
        left={3}
        right={3}
        bottom={3}
        border={true}
        borderStyle="rounded"
        borderColor={props.theme.info}
        backgroundColor={props.theme.backgroundOverlay}
        flexDirection="column"
        padding={1}
        gap={1}
        zIndex={55}
      >
        {/* Header */}
        <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
          <box flexDirection="row" gap={1}>
            <text fg={props.theme.info}>
              <b>Knowledge Base</b>
            </text>
            <text fg={props.theme.textDim}>
              ({props.datasets.length} datasets · {props.mountedDatasetIds.length} mounted · {props.retrievalMode})
            </text>
          </box>
          <text fg={props.theme.textDim}>
            {searchMode() ? "esc back · enter search/insert" : "esc close"}
          </text>
        </box>

        {/* Dual-pane body */}
        <box flexDirection="row" flexGrow={1} flexShrink={1} width="100%" gap={2}>
          {/* Left Pane: Grouped datasets */}
          <box
            flexDirection="column"
            width={leftPaneWidth()}
            flexShrink={0}
            backgroundColor={props.theme.backgroundPanel}
            border={["right"]}
            borderColor={props.theme.borderSubtle}
            paddingRight={1}
            paddingLeft={1}
            gap={1}
          >
            <Show
              when={groupedBuckets().length > 0}
              fallback={
                <box flexDirection="column" gap={0} paddingTop={1}>
                  <text fg={props.theme.textMuted}>No knowledge datasets yet.</text>
                  <text fg={props.theme.textDim}>Run /kb add &lt;path&gt; to ingest.</text>
                </box>
              }
            >
              <For each={groupedBuckets()}>
                {(bucket) => (
                  <box flexDirection="column" width="100%" gap={0}>
                    <text fg={props.theme.accent}>
                      <b>{bucket.label}</b>
                    </text>
                    <For each={bucket.items}>
                      {(ds) => {
                        const isSelected = () => selectedDataset()?.id === ds.id
                        const isMounted = () => props.mountedDatasetIds.includes(ds.id)
                        const readOnly = () => isDatasetReadOnly(ds)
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
                              <text fg={isSelected() ? props.theme.primary : props.theme.textDim}>
                                {isSelected() ? "▶" : " "}
                              </text>
                              <text fg={isMounted() ? props.theme.success : props.theme.textDim}>
                                {isMounted() ? "[✓]" : "[ ]"}
                              </text>
                              <text fg={isSelected() ? props.theme.text : props.theme.textMuted}>
                                {clipText(ds.name, Math.max(10, leftPaneWidth() - 18))}
                              </text>
                              <Show when={readOnly()}>
                                <text fg={props.theme.warning}>🔒</text>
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
                  </box>
                )}
              </For>
            </Show>
          </box>

          {/* Right Pane: Pipeline summary + Documents OR Inline Search */}
          <box flexDirection="column" flexGrow={1} flexShrink={1} gap={1}>
            <Show
              when={selectedDataset()}
              fallback={<text fg={props.theme.textDim}>Select a dataset on the left to inspect its pipeline.</text>}
            >
              {(ds) => (
                <box flexDirection="column" width="100%" gap={0}>
                  <box flexDirection="row" justifyContent="space-between" width="100%">
                    <box flexDirection="row" gap={1}>
                      <text fg={props.theme.primary}>
                        <b>{ds().name}</b>
                      </text>
                      <text fg={props.theme.textDim}>({ds().id})</text>
                      <Show when={isDatasetReadOnly(ds())}>
                        <text fg={props.theme.warning}>🔒 Read-Only</text>
                      </Show>
                    </box>
                    <text fg={props.theme.textMuted}>
                      {ds().documentCount} docs · {ds().chunkCount} chunks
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
                    marginTop={0}
                  >
                    <text fg={props.theme.info}>
                      <b>Pipeline:</b> {formatPipelineChain(ds())}
                    </text>
                    <text fg={props.theme.textDim}>
                      {ds().linkedFolderPath
                        ? `Linked: ${clipText(ds().linkedFolderPath!, rightClip())}`
                        : ds().remote?.endpointUrl
                          ? `Endpoint: ${clipText(ds().remote!.endpointUrl, rightClip())}`
                          : `Source: ${ds().sourceType} · Vectors: ${ds().vectorCount}`}
                    </text>
                  </box>
                </box>
              )}
            </Show>

            {/* Right lower area: Inline Search or Documents List */}
            <Show
              when={searchMode()}
              fallback={
                <box flexDirection="column" flexGrow={1} flexShrink={1} gap={0}>
                  <box flexDirection="row" justifyContent="space-between" width="100%">
                    <text fg={props.theme.accent}>
                      <b>Documents</b>
                    </text>
                    <text fg={props.theme.textDim}>press / for inline search</text>
                  </box>
                  <Show
                    when={!docsLoading()}
                    fallback={<text fg={props.theme.textDim}>  Loading documents...</text>}
                  >
                    <Show
                      when={documents().length > 0}
                      fallback={
                        <text fg={props.theme.textDim}>
                          {selectedDataset()?.scope === "REMOTE"
                            ? "  Remote shared dataset — press / to test live retrieval"
                            : "  No indexed documents yet (use /kb add <path>)"}
                        </text>
                      }
                    >
                      <For each={documents().slice(0, 10)}>
                        {(doc) => (
                          <box flexDirection="row" justifyContent="space-between" width="100%" paddingLeft={1}>
                            <text fg={props.theme.text}>
                              • {clipText(doc.sourceName || doc.title || doc.documentId, rightClip() - 14)}
                            </text>
                            <text fg={props.theme.textDim}>{doc.chunkCount} chunks</text>
                          </box>
                        )}
                      </For>
                    </Show>
                  </Show>
                </box>
              }
            >
              <box flexDirection="column" flexGrow={1} flexShrink={1} gap={1}>
                <box
                  flexDirection="row"
                  width="100%"
                  backgroundColor={props.theme.backgroundElement}
                  border={["left"]}
                  borderColor={searchFocus() === "input" ? props.theme.primary : props.theme.borderSubtle}
                  paddingLeft={1}
                  paddingRight={1}
                  gap={1}
                >
                  <text fg={props.theme.primary}>/</text>
                  <input
                    focused={props.open && searchMode() && searchFocus() === "input"}
                    value={searchQuery()}
                    placeholder="Type query & press Enter to search..."
                    placeholderColor={props.theme.textDim}
                    backgroundColor={props.theme.backgroundElement}
                    focusedBackgroundColor={props.theme.backgroundElement}
                    textColor={props.theme.text}
                    focusedTextColor={props.theme.text}
                    width="100%"
                    onInput={(v: string) => setSearchQuery(v)}
                    onSubmit={runInlineSearch}
                  />
                </box>

                <Show
                  when={!searchLoading()}
                  fallback={<text fg={props.theme.info}>  Searching knowledge base...</text>}
                >
                  <Show
                    when={(searchResponse()?.hits?.length ?? 0) > 0}
                    fallback={
                      <text fg={props.theme.textDim}>
                        {searchResponse()
                          ? `  No matches for "${searchResponse()!.query}"`
                          : "  Enter a query above to test retrieval without polluting chat"}
                      </text>
                    }
                  >
                    <For each={visibleSearchHits().items}>
                      {(hit, idx) => {
                        const active = () =>
                          searchFocus() === "results" && visibleSearchHits().start + idx() === searchHitIdx()
                        const snippet = clipText(hit.displayContent || hit.content || "", rightClip())
                        return (
                          <box
                            flexDirection="column"
                            width="100%"
                            backgroundColor={active() ? props.theme.backgroundElement : props.theme.backgroundOverlay}
                            paddingLeft={1}
                            paddingRight={1}
                          >
                            <text fg={active() ? props.theme.primary : props.theme.info}>
                              <b>{active() ? "▶ " : "  "}{formatSearchHitHeader(hit, searchResponse()?.degradedToLexical)}</b>
                            </text>
                            <text fg={active() ? props.theme.text : props.theme.textMuted}>
                              {"  "}{snippet}
                            </text>
                          </box>
                        )
                      }}
                    </For>
                  </Show>
                </Show>
              </box>
            </Show>
          </box>
        </box>

        {/* Inline progress or status strip */}
        <Show when={props.progress}>
          {(p) => <text fg={props.theme.info}>{formatInlineProgressBar(p())}</text>}
        </Show>
        <Show when={statusMsg() && !props.progress}>
          <text fg={statusError() ? props.theme.error : props.theme.success}>{statusMsg()}</text>
        </Show>

        {/* Footer keybindings */}
        <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
          <text fg={props.theme.textDim}>
            {searchMode()
              ? "Tab input/results · j/k hit · Enter insert citation · Esc browse"
              : "j/k nav · Space mount · r sync · / search · m mode · /kb tune|distill|mcp · Esc close"}
          </text>
          <text fg={props.theme.textDim}>/kb</text>
        </box>
      </box>
    </Show>
  )
}

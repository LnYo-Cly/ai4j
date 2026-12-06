import { For, Show } from "solid-js"
import type {
  KnowledgeDatasetView,
  KnowledgeDocumentSummary,
  KnowledgeSearchHitView,
  KnowledgeSearchResponse,
} from "../client/knowledgeClient.js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import {
  formatDatasetV3Badges,
  formatPipelineChain,
  formatSearchHitHeader,
  isDatasetReadOnly,
  type SlidingWindowResult,
} from "../lib/kbFormat.js"
import type { ResolvedTheme } from "../theme/themes.js"

export type KnowledgeLeftRow =
  | { kind: "header"; label: string }
  | { kind: "dataset"; ds: KnowledgeDatasetView; datasetIdx: number }

export interface KnowledgeModalLeftPaneProps {
  theme: ResolvedTheme
  leftPaneWidth: number
  hasRows: boolean
  visibleRows: SlidingWindowResult<KnowledgeLeftRow>
  selectedDatasetId: string | null
  mountedDatasetIds: string[]
}

export function KnowledgeModalLeftPane(props: KnowledgeModalLeftPaneProps) {
  return (
    <box
      flexDirection="column"
      width={props.leftPaneWidth}
      flexShrink={0}
      backgroundColor={props.theme.backgroundPanel}
      border={["right"]}
      borderColor={props.theme.borderSubtle}
      paddingRight={1}
      paddingLeft={1}
      gap={0}
    >
      <Show
        when={props.hasRows}
        fallback={
          <box flexDirection="column" gap={0} paddingTop={1}>
            <text fg={props.theme.textMuted}>No knowledge datasets yet.</text>
            <text fg={props.theme.textDim}>Run /kb add &lt;path&gt; to ingest.</text>
          </box>
        }
      >
        <For each={props.visibleRows.items}>
          {(row) => {
            if (row.kind === "header") {
              return (
                <text fg={props.theme.accent}>
                  <b>{clipDisplayWidth(row.label, Math.max(12, props.leftPaneWidth - 3))}</b>
                </text>
              )
            }
            const ds = row.ds
            const isSelected = () => props.selectedDatasetId === ds.id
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
                    {clipDisplayWidth(ds.name, Math.max(8, props.leftPaneWidth - 10 - badgeCols))}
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
  )
}

export interface KnowledgeDatasetHeaderCardProps {
  theme: ResolvedTheme
  dataset: KnowledgeDatasetView
  isNarrow: boolean
  isShort: boolean
  rightClip: number
}

export function KnowledgeDatasetHeaderCard(props: KnowledgeDatasetHeaderCardProps) {
  const badgesText = () => formatDatasetV3Badges(props.dataset).join(" · ")
  const sourceLine = () => {
    const ds = props.dataset
    const base = ds.linkedFolderPath
      ? `Linked: ${ds.linkedFolderPath}`
      : ds.remote?.endpointUrl
        ? `Endpoint: ${ds.remote.endpointUrl}`
        : `Source: ${ds.sourceType} · Vectors: ${ds.vectorCount}`
    return props.isShort ? `${badgesText()} · ${base}` : base
  }
  return (
    <box flexDirection="column" width="100%" gap={0}>
      <box flexDirection="row" justifyContent="space-between" width="100%">
        <box flexDirection="row" gap={1} flexShrink={1}>
          <text fg={props.theme.primary}>
            <b>{clipDisplayWidth(props.dataset.name, Math.max(12, props.rightClip - 22))}</b>
          </text>
          <Show when={!props.isNarrow}>
            <text fg={props.theme.textDim}>({props.dataset.id})</text>
          </Show>
          <Show when={isDatasetReadOnly(props.dataset)}>
            <text fg={props.theme.warning} flexShrink={0}>🔒 Read-Only</text>
          </Show>
          <Show when={props.dataset.reindexRequired}>
            <text fg={props.theme.warning} flexShrink={0}>[reindex]</text>
          </Show>
        </box>
        <text fg={props.theme.textMuted} flexShrink={0}>
          {props.dataset.documentCount}d · {props.dataset.chunkCount}c
        </text>
      </box>
      <box
        flexDirection="column"
        width="100%"
        backgroundColor={props.theme.backgroundPanel}
        border={["left"]}
        borderColor={props.dataset.reindexRequired ? props.theme.warning : props.theme.info}
        paddingLeft={1}
        paddingRight={1}
      >
        <text fg={props.theme.info}>
          <b>Pipeline:</b> {clipDisplayWidth(formatPipelineChain(props.dataset), Math.max(16, props.rightClip - 12))}
        </text>
        <Show when={!props.isShort}>
          <text fg={props.theme.accent}>
            {clipDisplayWidth(badgesText(), Math.max(16, props.rightClip - 2))}
          </text>
          <Show when={props.dataset.reindexRequired}>
            <text fg={props.theme.warning}>
              {clipDisplayWidth("⚠ Reindex Required — press R to rebuild", Math.max(16, props.rightClip - 2))}
            </text>
          </Show>
        </Show>
        <text fg={props.theme.textDim}>
          {clipDisplayWidth(sourceLine(), Math.max(16, props.rightClip - 2))}
        </text>
      </box>
    </box>
  )
}

export interface KnowledgeModalDocsPaneProps {
  theme: ResolvedTheme
  selectedDataset: KnowledgeDatasetView | null
  documents: KnowledgeDocumentSummary[]
  docsLoading: boolean
  maxVisibleDocs: number
  rightClip: number
}

export function KnowledgeModalDocsPane(props: KnowledgeModalDocsPaneProps) {
  return (
    <box flexDirection="column" flexGrow={1} flexShrink={1} gap={0}>
      <box flexDirection="row" justifyContent="space-between" width="100%">
        <text fg={props.theme.accent}>
          <b>Documents</b>
        </text>
        <text fg={props.theme.textDim}>/ search</text>
      </box>
      <Show
        when={!props.docsLoading}
        fallback={<text fg={props.theme.textDim}>  Loading documents...</text>}
      >
        <Show
          when={props.documents.length > 0}
          fallback={
            <text fg={props.theme.textDim}>
              {clipDisplayWidth(
                props.selectedDataset?.scope === "REMOTE"
                  ? "  Remote shared dataset — press / to test live retrieval"
                  : "  No indexed documents yet (use /kb add <path>)",
                props.rightClip,
              )}
            </text>
          }
        >
          <For each={props.documents.slice(0, props.maxVisibleDocs)}>
            {(doc) => (
              <box flexDirection="row" justifyContent="space-between" width="100%" paddingLeft={1}>
                <text fg={props.theme.text}>
                  • {clipDisplayWidth(doc.sourceName || doc.title || doc.documentId, Math.max(12, props.rightClip - 14))}
                </text>
                <text fg={props.theme.textDim} flexShrink={0}>{doc.chunkCount} chunks</text>
              </box>
            )}
          </For>
        </Show>
      </Show>
    </box>
  )
}

export interface KnowledgeModalSearchPaneProps {
  open: boolean
  theme: ResolvedTheme
  isShort: boolean
  rightClip: number
  searchFocus: "input" | "results"
  searchScope: "selected" | "mounted"
  searchScopeLabel: string
  searchQuery: string
  searchLoading: boolean
  searchResponse: KnowledgeSearchResponse | null
  searchHitIdx: number
  visibleSearchHits: SlidingWindowResult<KnowledgeSearchHitView>
  onQueryInput: (value: string) => void
  onSubmitSearch: () => void
}

export function KnowledgeModalSearchPane(props: KnowledgeModalSearchPaneProps) {
  return (
    <box flexDirection="column" flexGrow={1} flexShrink={1} gap={props.isShort ? 0 : 1}>
      <box flexDirection="row" justifyContent="space-between" width="100%">
        <text fg={props.theme.accent}>
          {clipDisplayWidth(`Scope: ${props.searchScopeLabel}`, Math.max(16, props.rightClip - 20))}
        </text>
        <text fg={props.theme.textDim} flexShrink={0}>
          {props.searchScope === "selected" ? "Ctrl+S: all mounted" : "Ctrl+S: selected"}
        </text>
      </box>
      <box
        flexDirection="row"
        width="100%"
        backgroundColor={props.theme.backgroundElement}
        border={["left"]}
        borderColor={props.searchFocus === "input" ? props.theme.primary : props.theme.borderSubtle}
        paddingLeft={1}
        paddingRight={1}
        gap={1}
      >
        <text fg={props.theme.primary}>/</text>
        <input
          focused={props.open && props.searchFocus === "input"}
          value={props.searchQuery}
          placeholder="Type query & press Enter to search..."
          placeholderColor={props.theme.textDim}
          backgroundColor={props.theme.backgroundElement}
          focusedBackgroundColor={props.theme.backgroundElement}
          textColor={props.theme.text}
          focusedTextColor={props.theme.text}
          width="100%"
          onInput={props.onQueryInput}
          onSubmit={props.onSubmitSearch}
        />
      </box>

      <Show
        when={!props.searchLoading}
        fallback={<text fg={props.theme.info}>  Searching knowledge base...</text>}
      >
        <Show
          when={(props.searchResponse?.hits?.length ?? 0) > 0}
          fallback={
            <text fg={props.theme.textDim}>
              {clipDisplayWidth(
                props.searchResponse
                  ? `  No matches for "${props.searchResponse.query}"`
                  : "  Enter a query above to test retrieval without polluting chat",
                props.rightClip,
              )}
            </text>
          }
        >
          <For each={props.visibleSearchHits.items}>
            {(hit, idx) => {
              const active = () =>
                props.searchFocus === "results" && props.visibleSearchHits.start + idx() === props.searchHitIdx
              const snippet = clipDisplayWidth(
                hit.displayContent || hit.content || "",
                Math.max(16, props.rightClip - 4),
              )
              return (
                <box
                  flexDirection="column"
                  width="100%"
                  backgroundColor={active() ? props.theme.backgroundElement : props.theme.backgroundOverlay}
                  paddingLeft={1}
                  paddingRight={1}
                >
                  <text fg={active() ? props.theme.primary : props.theme.info}>
                    <b>
                      {active() ? "▶ " : "  "}
                      {clipDisplayWidth(
                        formatSearchHitHeader(hit, props.searchResponse?.degradedToLexical),
                        Math.max(16, props.rightClip - 4),
                      )}
                    </b>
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
  )
}

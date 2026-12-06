import { For, Show } from "solid-js"
import type {
  KnowledgeDatasetView,
  KnowledgeDocumentSummary,
  KnowledgeSearchHitView,
  KnowledgeSearchResponse,
} from "../client/knowledgeClient.js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import { formatSearchHitHeader, type SlidingWindowResult } from "../lib/kbFormat.js"
import type { ResolvedTheme } from "../theme/themes.js"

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

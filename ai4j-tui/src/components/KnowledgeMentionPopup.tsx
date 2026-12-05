import { For, Show } from "solid-js"
import type { KnowledgeDatasetView } from "../client/knowledgeClient.js"
import {
  formatInlineProgressBar,
  isDatasetReadOnly,
  type KbProgressState,
} from "../lib/kbCommands.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { Spinner } from "./Spinner.js"

export interface ActiveHashMention {
  query: string
  startIdx: number
}

/**
 * Extracts an active `#dataset` mention at the end of the draft.
 * Strictly returns `null` when `#` is followed by whitespace (e.g. `# Heading`, `## Title`),
 * protecting Markdown headings from misfiring knowledge completion.
 */
export function extractActiveHashMention(text: string): ActiveHashMention | null {
  if (!text) return null
  const match = /(?:^|\s)#([^\s#]*)$/.exec(text)
  if (!match) return null
  const hashOffset = match.index + (match[0].startsWith("#") ? 0 : 1)
  return { query: match[1] ?? "", startIdx: hashOffset }
}

export function filterDatasetsForHashMention(
  datasets: KnowledgeDatasetView[],
  rawQuery: string,
): KnowledgeDatasetView[] {
  if (!datasets || datasets.length === 0) return []
  const q = rawQuery.trim().toLowerCase()
  if (!q) return datasets.slice(0, 10)
  return datasets
    .filter((d) => {
      const hay = `${d.id} ${d.name} ${d.scope}`.toLowerCase()
      return hay.includes(q)
    })
    .slice(0, 10)
}

export function applyHashMentionSelection(
  draft: string,
  mention: ActiveHashMention,
  dataset: KnowledgeDatasetView,
): string {
  const token = dataset.id.includes(" ") ? `"${dataset.id}"` : dataset.id
  return `${draft.slice(0, mention.startIdx)}#${token} `
}

export interface KnowledgeMentionPopupProps {
  theme: ResolvedTheme
  datasets: KnowledgeDatasetView[]
  mountedDatasetIds?: string[]
  selectedIdx: number
}

export function KnowledgeMentionPopup(props: KnowledgeMentionPopupProps) {
  const visibleWindow = () => {
    const items = props.datasets
    const maxVisible = 6
    if (items.length <= maxVisible) return { items, offset: 0 }
    const start = Math.max(
      0,
      Math.min(props.selectedIdx - Math.floor(maxVisible / 2), items.length - maxVisible),
    )
    return { items: items.slice(start, start + maxVisible), offset: start }
  }

  return (
    <box
      flexDirection="column"
      flexShrink={0}
      width="100%"
      backgroundColor={props.theme.backgroundOverlay}
      border={["left"]}
      borderColor={props.theme.info}
      paddingLeft={2}
      paddingRight={2}
      paddingTop={1}
      paddingBottom={1}
      gap={0}
    >
      <box flexDirection="row" justifyContent="space-between" width="100%">
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.info}>
            <b># Knowledge Base</b>
          </text>
          <text fg={props.theme.textDim}>({props.datasets.length})</text>
        </box>
        <text fg={props.theme.textDim}>↑/↓ select · tab/enter mount · esc close</text>
      </box>

      <Show
        when={props.datasets.length > 0}
        fallback={<text fg={props.theme.textDim}>  No matching knowledge dataset</text>}
      >
        <For each={visibleWindow().items}>
          {(ds, localIdx) => {
            const isSelected = () => visibleWindow().offset + localIdx() === props.selectedIdx
            const isMounted = () => (props.mountedDatasetIds ?? []).includes(ds.id)
            const readOnly = () => isDatasetReadOnly(ds)
            return (
              <box
                flexDirection="row"
                justifyContent="space-between"
                width="100%"
                backgroundColor={
                  isSelected() ? props.theme.backgroundElement : props.theme.backgroundOverlay
                }
                paddingLeft={1}
                paddingRight={1}
              >
                <box flexDirection="row" gap={1}>
                  <text fg={isSelected() ? props.theme.primary : props.theme.text}>
                    {isSelected() ? `▶ #${ds.id}` : `  #${ds.id}`}
                  </text>
                  <text fg={props.theme.textMuted}>{ds.name}</text>
                  <Show when={readOnly()}>
                    <text fg={props.theme.warning}>🔒</text>
                  </Show>
                  <Show when={isMounted()}>
                    <text fg={props.theme.success}>[mounted]</text>
                  </Show>
                </box>
                <text fg={props.theme.textDim}>
                  {ds.scope.toLowerCase()} · {ds.documentCount}d
                </text>
              </box>
            )
          }}
        </For>
      </Show>
    </box>
  )
}

export interface KnowledgeProgressBarProps {
  theme: ResolvedTheme
  progress: KbProgressState | null
}

export function KnowledgeProgressBar(props: KnowledgeProgressBarProps) {
  return (
    <Show when={props.progress}>
      {(p) => (
        <box
          flexDirection="row"
          width="100%"
          flexShrink={0}
          backgroundColor={props.theme.backgroundPanel}
          border={["left"]}
          borderColor={props.theme.info}
          paddingLeft={2}
          paddingRight={2}
          gap={1}
        >
          <Spinner fg={props.theme.info} />
          <text fg={props.theme.info}>{formatInlineProgressBar(p())}</text>
        </box>
      )}
    </Show>
  )
}

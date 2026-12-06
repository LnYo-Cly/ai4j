import { For, Show } from "solid-js"
import type { KnowledgeCitationItem } from "../client/knowledgeClient.js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import type { ResolvedTheme } from "../theme/themes.js"

const COLLAPSED_CITATION_LIMIT = 6

export interface MessageCitationsBlockProps {
  theme: ResolvedTheme
  citations: KnowledgeCitationItem[]
  expanded: boolean
}

export function MessageCitationsBlock(props: MessageCitationsBlockProps) {
  const visibleCitations = () =>
    props.expanded ? props.citations : props.citations.slice(0, COLLAPSED_CITATION_LIMIT)

  const hiddenCount = () =>
    props.expanded ? 0 : Math.max(0, props.citations.length - COLLAPSED_CITATION_LIMIT)

  const hasExpandableDetails = () =>
    props.citations.length > COLLAPSED_CITATION_LIMIT ||
    props.citations.some((c) => Boolean(c.snippet?.trim() || c.sourcePath?.trim()))

  return (
    <box
      flexDirection="column"
      width="100%"
      backgroundColor={props.theme.backgroundPanel}
      border={["left"]}
      borderColor={props.theme.info}
      paddingLeft={2}
      paddingRight={2}
      gap={0}
    >
      <box flexDirection="row" justifyContent="space-between" width="100%">
        <text fg={props.theme.info}>
          <b>Sources ({props.citations.length})</b>
        </text>
        <Show when={hasExpandableDetails()}>
          <text fg={props.theme.textDim}>
            {props.expanded ? "[ctrl+o collapse]" : "[ctrl+o expand]"}
          </text>
        </Show>
      </box>
      <For each={visibleCitations()}>
        {(cite) => {
          const doc = cite.sourceName || cite.documentId || cite.datasetName || "source"
          const sec = cite.sectionTitle?.trim() ? `#${cite.sectionTitle.trim()}` : ""
          const page = cite.pageNumber != null ? ` (p.${cite.pageNumber})` : ""
          const score = typeof cite.score === "number" ? ` · ${cite.score.toFixed(2)}` : ""
          const snippet = cite.snippet?.replace(/\s+/g, " ").trim() ?? ""
          const sourcePath = cite.sourcePath?.trim() ?? ""
          return (
            <box flexDirection="column" width="100%" gap={0}>
              <box flexDirection="row" gap={1} width="100%">
                <text fg={props.theme.info} flexShrink={0}>
                  <b>[{cite.citationId}]</b>
                </text>
                <text fg={props.theme.textMuted}>
                  {clipDisplayWidth(`${doc}${sec}${page}`, 64)}
                </text>
                <Show when={cite.datasetName || score}>
                  <text fg={props.theme.textDim}>
                    {cite.datasetName ? `(${cite.datasetName}${score})` : score}
                  </text>
                </Show>
              </box>
              <Show when={props.expanded && sourcePath.length > 0}>
                <text fg={props.theme.textDim}>
                  {"    "}path: {clipDisplayWidth(sourcePath, 96)}
                </text>
              </Show>
              <Show when={props.expanded && snippet.length > 0}>
                <text fg={props.theme.textMuted}>
                  {"    "}"{clipDisplayWidth(snippet, 120)}"
                </text>
              </Show>
            </box>
          )
        }}
      </For>
      <Show when={hiddenCount() > 0}>
        <text fg={props.theme.textDim}>
          +{hiddenCount()} more (ctrl+o to expand)
        </text>
      </Show>
    </box>
  )
}

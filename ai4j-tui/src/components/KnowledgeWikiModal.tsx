import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createMemo } from "solid-js"
import type { WikiModalState } from "../lib/kbV3State.js"
import { sliceSlidingWindow } from "../lib/kbFormat.js"
import type { ResolvedTheme } from "../theme/themes.js"

export interface KnowledgeWikiModalProps {
  open: boolean
  theme: ResolvedTheme
  state: WikiModalState | null
  onSelectRow: (idx: number) => void
  onRequestEstimate: (incremental?: boolean) => void | Promise<void>
  onStartCompile: () => void | Promise<void>
  onCancelCompile: () => void
  onDismissCompileConfirm: () => void
  onSyncMirror: () => void | Promise<void>
  onRefresh: () => void | Promise<void>
  onClose: () => void
}

function clip(text: string, maxLen: number): string {
  const clean = text.replace(/\s+/g, " ").trim()
  if (clean.length <= maxLen) return clean
  return `${clean.slice(0, Math.max(1, maxLen - 1))}…`
}

function renderProgressBar(percent: number, width = 18): string {
  const clamped = Math.max(0, Math.min(100, Math.round(percent)))
  const filled = Math.round((clamped / 100) * width)
  return `${"█".repeat(filled)}${"░".repeat(Math.max(0, width - filled))} ${clamped}%`
}

interface NavRow {
  kind: "index" | "page"
  slug: string
  label: string
  humanEdited: boolean
  conflictCount: number
}

export function KnowledgeWikiModal(props: KnowledgeWikiModalProps) {
  const dims = useTerminalDimensions()
  const isNarrow = () => dims().width < 96
  const leftWidth = () => Math.max(28, Math.min(40, Math.floor((dims().width - 10) * 0.36)))
  const rightClip = () =>
    isNarrow() ? Math.max(40, dims().width - 14) : Math.max(32, dims().width - leftWidth() - 18)

  const navRows = createMemo<NavRow[]>(() => {
    const idx = props.state?.index
    const rows: NavRow[] = [
      { kind: "index", slug: "__index__", label: "INDEX.md", humanEdited: false, conflictCount: 0 },
    ]
    if (!idx) return rows
    for (const p of idx.pages) {
      rows.push({
        kind: "page",
        slug: p.slug,
        label: p.title || p.slug,
        humanEdited: Boolean(p.humanEdited),
        conflictCount: p.conflictCount ?? 0,
      })
    }
    return rows
  })

  const visibleRows = createMemo(() => {
    const st = props.state
    const maxRows = isNarrow() ? 5 : Math.max(6, Math.min(14, dims().height - 14))
    return sliceSlidingWindow(navRows(), st?.selectedIdx ?? 0, maxRows)
  })

  const bodyLines = createMemo(() => {
    const st = props.state
    if (!st) return []
    const maxLines = isNarrow() ? 6 : Math.max(6, dims().height - 20)
    if (st.selectedIdx === 0) {
      const md = st.index?.indexMarkdown || "(Empty INDEX.md — run compile or add documents)"
      return md.split(/\r?\n/).slice(0, maxLines)
    }
    const md = st.selectedPage?.markdownBody || st.selectedPage?.renderedMarkdown || ""
    return md.split(/\r?\n/).slice(0, maxLines)
  })

  useKeyboard((key: KeyEvent) => {
    if (!props.open || !props.state) return
    const st = props.state

    if (st.phase === "compiling") {
      if (key.name === "escape") {
        key.preventDefault()
        props.onCancelCompile()
      }
      return
    }

    if (st.phase === "confirm_compile") {
      if (key.name === "escape" || key.name === "n") {
        key.preventDefault()
        props.onDismissCompileConfirm()
        return
      }
      if (key.name === "y" || key.name === "return" || key.name === "enter") {
        key.preventDefault()
        void props.onStartCompile()
        return
      }
      if (key.name === "f") {
        key.preventDefault()
        void props.onRequestEstimate(!st.incremental)
      }
      return
    }

    if (key.name === "escape" || key.name === "q") {
      key.preventDefault()
      props.onClose()
      return
    }

    const total = navRows().length
    if ((key.name === "down" || key.name === "j") && total > 0) {
      key.preventDefault()
      props.onSelectRow(Math.min(total - 1, st.selectedIdx + 1))
      return
    }
    if ((key.name === "up" || key.name === "k") && total > 0) {
      key.preventDefault()
      props.onSelectRow(Math.max(0, st.selectedIdx - 1))
      return
    }
    if (key.name === "i") {
      key.preventDefault()
      props.onSelectRow(0)
      return
    }
    if (key.name === "c") {
      key.preventDefault()
      void props.onRequestEstimate(st.incremental)
      return
    }
    if (key.name === "m") {
      key.preventDefault()
      void props.onSyncMirror()
      return
    }
    if (key.name === "r") {
      key.preventDefault()
      void props.onRefresh()
    }
  })

  return (
    <Show when={props.open && props.state}>
      {(st) => (
        <box
          position="absolute"
          top={2}
          left={isNarrow() ? 1 : 3}
          right={isNarrow() ? 1 : 3}
          bottom={2}
          border={true}
          borderStyle="rounded"
          borderColor={props.theme.accent}
          backgroundColor={props.theme.backgroundOverlay}
          flexDirection="column"
          padding={1}
          gap={1}
          zIndex={63}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <box flexDirection="row" gap={1} flexShrink={1}>
              <text fg={props.theme.accent}>
                <b>Knowledge Wiki</b>
              </text>
              <text fg={props.theme.primary}>{clip(st().dataset.name, 22)}</text>
              <Show when={st().index}>
                {(idx) => (
                  <>
                    <text fg={props.theme.success}>[rev {idx().wikiRevision}]</text>
                    <text fg={props.theme.info}>[{idx().recommendedStrategy}]</text>
                    <Show when={idx().obsidianVault}>
                      <text fg={props.theme.warning}>[Obsidian Vault]</text>
                    </Show>
                  </>
                )}
              </Show>
            </box>
            <text fg={props.theme.textDim}>
              {st().phase === "compiling" ? "Esc cancel compile" : "Esc close"}
            </text>
          </box>

          {/* Compile estimate confirmation banner */}
          <Show when={st().phase === "confirm_compile" && st().estimate}>
            {(est) => (
              <box
                flexDirection="column"
                width="100%"
                backgroundColor={props.theme.backgroundPanel}
                border={["left"]}
                borderColor={props.theme.warning}
                paddingLeft={1}
                paddingRight={1}
                flexShrink={0}
              >
                <text fg={props.theme.warning}>
                  <b>
                    Compile Estimate ({est().incremental ? "Incremental" : "Full Rebuild"}) ·{" "}
                    {est().docsToProcess}/{est().totalDocs} docs ({est().docsSkipped} skipped)
                  </b>
                </text>
                <text fg={props.theme.text}>
                  Calls: ~{est().estimatedLlmCalls} LLM · Tokens: ~{est().estimatedInputTokens} in / ~
                  {est().estimatedOutputTokens} out · Model: {est().compilerModel || "active chat model"}
                  {est().llmAvailable ? "" : " (LLM unavailable)"}
                </text>
                <text fg={props.theme.textDim}>
                  Press y / Enter to compile · f toggle full/incremental · n / Esc back
                </text>
              </box>
            )}
          </Show>

          {/* Live SSE Compile Progress Bar */}
          <Show when={st().phase === "compiling" && st().progress}>
            {(prog) => (
              <box
                flexDirection="column"
                width="100%"
                backgroundColor={props.theme.backgroundPanel}
                border={["left"]}
                borderColor={props.theme.info}
                paddingLeft={1}
                paddingRight={1}
                flexShrink={0}
              >
                <text fg={props.theme.info}>
                  <b>
                    [{prog().phase}] {renderProgressBar(prog().progressPercent)} ({prog().processedDocs}/
                    {prog().totalDocs} docs · {prog().preservedHumanPages} human preserved)
                  </b>
                </text>
                <text fg={props.theme.textMuted}>
                  {clip(prog().message || prog().currentDocName || "Synthesizing Wiki pages...", rightClip() + 20)}
                </text>
              </box>
            )}
          </Show>

          {/* Dual-pane Wiki browser */}
          <box
            flexDirection={isNarrow() ? "column" : "row"}
            flexGrow={1}
            flexShrink={1}
            width="100%"
            gap={1}
          >
            {/* Left Pane: INDEX.md + Pages */}
            <box
              flexDirection="column"
              width={isNarrow() ? "100%" : leftWidth()}
              flexShrink={0}
              backgroundColor={props.theme.backgroundPanel}
              border={isNarrow() ? ["bottom"] : ["right"]}
              borderColor={props.theme.borderSubtle}
              paddingLeft={1}
              paddingRight={1}
              gap={0}
            >
              <text fg={props.theme.info}>
                <b>Pages ({st().index?.pageCount ?? 0})</b>
              </text>
              <For each={visibleRows().items}>
                {(row, localIdx) => {
                  const rowIndex = () => visibleRows().start + localIdx()
                  const active = () => rowIndex() === st().selectedIdx
                  const maxLabel = Math.max(14, leftWidth() - 16)
                  return (
                    <box
                      flexDirection="row"
                      justifyContent="space-between"
                      width="100%"
                      backgroundColor={active() ? props.theme.backgroundElement : props.theme.backgroundPanel}
                      paddingLeft={1}
                      paddingRight={1}
                    >
                      <box flexDirection="row" gap={1} flexShrink={1}>
                        <text fg={active() ? props.theme.primary : props.theme.textDim}>
                          {active() ? "▶" : " "}
                        </text>
                        <text fg={active() ? props.theme.text : props.theme.textMuted}>
                          {clip(row.label, maxLabel)}
                        </text>
                      </box>
                      <box flexDirection="row" gap={1} flexShrink={0}>
                        <Show when={row.humanEdited}>
                          <text fg={props.theme.warning}>[edited]</text>
                        </Show>
                        <Show when={row.conflictCount > 0}>
                          <text fg={props.theme.error}>⚠{row.conflictCount}</text>
                        </Show>
                      </box>
                    </box>
                  )
                }}
              </For>
            </box>

            {/* Right Pane: INDEX.md or Selected Page Detail */}
            <box flexDirection="column" flexGrow={1} flexShrink={1} gap={1}>
              <Show
                when={st().selectedIdx === 0}
                fallback={
                  <Show
                    when={!st().pageLoading && st().selectedPage}
                    fallback={<text fg={props.theme.textDim}>Loading Wiki page...</text>}
                  >
                    {(page) => (
                      <box flexDirection="column" width="100%" gap={1}>
                        <box flexDirection="row" justifyContent="space-between" width="100%">
                          <box flexDirection="row" gap={1} flexShrink={1}>
                            <text fg={props.theme.primary}>
                              <b>{clip(page().title, rightClip() - 18)}</b>
                            </text>
                            <text fg={props.theme.textDim}>[[{page().slug}]]</text>
                            <Show when={page().humanEdited}>
                              <text fg={props.theme.warning}>[humanEdited]</text>
                            </Show>
                          </box>
                          <text fg={props.theme.textDim}>rev {page().wikiRevision}</text>
                        </box>

                        {/* Conflicts Callout */}
                        <Show when={(page().conflicts?.length ?? 0) > 0}>
                          <box
                            flexDirection="column"
                            width="100%"
                            backgroundColor={props.theme.toolErrorBg}
                            border={["left"]}
                            borderColor={props.theme.warning}
                            paddingLeft={1}
                            paddingRight={1}
                          >
                            <text fg={props.theme.warning}>
                              <b>⚠ Conflicts ({page().conflicts.length})</b>
                            </text>
                            <For each={page().conflicts.slice(0, 2)}>
                              {(c) => <text fg={props.theme.text}>{clip(c, rightClip())}</text>}
                            </For>
                          </box>
                        </Show>

                        {/* Page Body */}
                        <box
                          flexDirection="column"
                          width="100%"
                          backgroundColor={props.theme.backgroundPanel}
                          paddingLeft={1}
                          paddingRight={1}
                          gap={0}
                        >
                          <For each={bodyLines()}>
                            {(line) => <text fg={props.theme.text}>{clip(line, rightClip())}</text>}
                          </For>
                        </box>

                        {/* Wikilinks & Layer 1 Citations */}
                        <Show when={(page().outboundLinks?.length ?? 0) > 0 || (page().backlinks?.length ?? 0) > 0}>
                          <text fg={props.theme.info}>
                            <b>Links:</b>{" "}
                            {page()
                              .outboundLinks.map((s) => `[[${s}]]`)
                              .join(" · ") || "none"}
                            {page().backlinks.length > 0
                              ? ` · Backlinks: ${page().backlinks.map((s) => `[[${s}]]`).join(", ")}`
                              : ""}
                          </text>
                        </Show>
                        <Show when={(page().citations?.length ?? 0) > 0}>
                          <box flexDirection="column" width="100%" gap={0}>
                            <text fg={props.theme.accent}>
                              <b>Layer 1 Citations ({page().citations.length})</b>
                            </text>
                            <For each={page().citations.slice(0, 3)}>
                              {(cit) => (
                                <text fg={props.theme.textMuted}>
                                  [{cit.citationId}] {cit.sourceName || cit.documentId}
                                  {cit.excerpt ? ` — ${clip(cit.excerpt, rightClip() - 24)}` : ""}
                                </text>
                              )}
                            </For>
                          </box>
                        </Show>
                      </box>
                    )}
                  </Show>
                }
              >
                {/* INDEX.md View */}
                <box flexDirection="column" width="100%" gap={1}>
                  <box flexDirection="row" justifyContent="space-between" width="100%">
                    <text fg={props.theme.primary}>
                      <b>INDEX.md</b>
                    </text>
                    <Show when={st().index?.wikiMirrorDir}>
                      <text fg={props.theme.textDim}>
                        Mirror: {clip(st().index!.wikiMirrorDir!, Math.max(16, rightClip() - 16))}
                      </text>
                    </Show>
                  </box>
                  <box
                    flexDirection="column"
                    width="100%"
                    backgroundColor={props.theme.backgroundPanel}
                    paddingLeft={1}
                    paddingRight={1}
                    gap={0}
                  >
                    <For each={bodyLines()}>
                      {(line) => <text fg={props.theme.text}>{clip(line, rightClip())}</text>}
                    </For>
                  </box>
                </box>
              </Show>
            </box>
          </box>

          {/* Status line */}
          <Show when={st().statusMsg}>
            <text fg={st().statusError ? props.theme.error : props.theme.success} flexShrink={0}>
              {clip(st().statusMsg!, dims().width - 10)}
            </text>
          </Show>

          {/* Footer keybindings */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <text fg={props.theme.textDim}>
              {st().phase === "compiling"
                ? "Esc cancel active compile"
                : st().phase === "confirm_compile"
                  ? "y / Enter confirm compile · f full/inc · Esc back"
                  : "j/k pages · i index · c compile · m mirror sync · r refresh · Esc close"}
            </text>
            <text fg={props.theme.textDim}>/kb wiki</text>
          </box>
        </box>
      )}
    </Show>
  )
}

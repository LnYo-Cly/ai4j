import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import { sliceSlidingWindow } from "../lib/kbFormat.js"
import type { WikiModalState } from "../lib/kbV3State.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { KnowledgeWikiBanners } from "./KnowledgeWikiBanners.js"

export interface KnowledgeWikiModalProps {
  open: boolean
  theme: ResolvedTheme
  state: WikiModalState | null
  onSelectRow: (idx: number) => void
  onOpenSlug?: (slug: string) => void
  onRequestEstimate: (incremental?: boolean) => void | Promise<void>
  onStartCompile: () => void | Promise<void>
  onCancelCompile: () => void
  onDismissCompileConfirm: () => void
  onSyncMirror: () => void | Promise<void>
  onRefresh: () => void | Promise<void>
  onClose: () => void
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
  const isShort = () => dims().height <= 26
  const isCompact = () => isNarrow() || isShort()
  const innerWidth = () => Math.max(40, dims().width - (isCompact() ? 6 : 10))
  const leftWidth = () => Math.max(26, Math.min(38, Math.floor((innerWidth() - 2) * 0.35)))
  const rightClip = () =>
    isNarrow() ? Math.max(34, innerWidth() - 4) : Math.max(28, innerWidth() - leftWidth() - 6)

  const [scrollOffset, setScrollOffset] = createSignal(0)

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
    const maxRows = isShort() ? 3 : isNarrow() ? 4 : Math.max(6, Math.min(14, dims().height - 14))
    return sliceSlidingWindow(navRows(), st?.selectedIdx ?? 0, maxRows)
  })

  const allBodyLines = createMemo<string[]>(() => {
    const st = props.state
    if (!st) return []
    if (st.selectedIdx === 0) {
      const md = st.index?.indexMarkdown || "(Empty INDEX.md — run compile or add documents)"
      return md.split(/\r?\n/)
    }
    const md = st.selectedPage?.markdownBody || st.selectedPage?.renderedMarkdown || ""
    return md ? md.split(/\r?\n/) : []
  })

  const bodyViewportLines = createMemo(() => {
    const st = props.state
    const hasBanner = st?.phase === "confirm_compile" || st?.phase === "compiling"
    const hasConflicts = Boolean(st && st.selectedIdx > 0 && (st.selectedPage?.conflicts?.length ?? 0) > 0)
    const hasCitations = Boolean(st && st.selectedIdx > 0 && (st.selectedPage?.citations?.length ?? 0) > 0)
    if (isShort()) {
      let avail = isNarrow() ? 6 : 9
      if (hasBanner) avail -= 3
      if (hasConflicts) avail -= 2
      if (hasCitations) avail -= 2
      return Math.max(3, avail)
    }
    const base = isNarrow() ? 6 : Math.max(6, dims().height - 20)
    return Math.max(4, base - (hasBanner ? 3 : 0))
  })

  const maxScrollOffset = createMemo(() =>
    Math.max(0, allBodyLines().length - bodyViewportLines()),
  )

  const clampedScroll = createMemo(() =>
    Math.max(0, Math.min(maxScrollOffset(), scrollOffset())),
  )

  const bodyLines = createMemo(() => {
    const start = clampedScroll()
    return allBodyLines().slice(start, start + bodyViewportLines())
  })

  const lineProgressLabel = createMemo(() => {
    const total = allBodyLines().length
    if (total === 0) return ""
    const start = clampedScroll() + 1
    const end = Math.min(total, clampedScroll() + bodyViewportLines())
    return `L${start}-${end}/${total}`
  })

  const jumpTargets = createMemo<string[]>(() => {
    const st = props.state
    if (!st) return []
    const out: string[] = []
    const seen = new Set<string>()
    const push = (slug: string) => {
      const clean = slug.trim()
      if (!clean || seen.has(clean)) return
      seen.add(clean)
      out.push(clean)
    }
    if (st.selectedIdx === 0) {
      for (const p of st.index?.pages ?? []) push(p.slug)
    } else if (st.selectedPage) {
      for (const s of st.selectedPage.outboundLinks ?? []) push(s)
      for (const s of st.selectedPage.backlinks ?? []) push(s)
    }
    return out.slice(0, 9)
  })

  createEffect(() => {
    const _idx = props.state?.selectedIdx
    const _slug = props.state?.selectedPage?.slug
    void _idx
    void _slug
    setScrollOffset(0)
  })

  const jumpToSlug = (slug: string) => {
    if (props.onOpenSlug) {
      props.onOpenSlug(slug)
      return
    }
    const pages = props.state?.index?.pages ?? []
    const found = pages.findIndex((p) => p.slug === slug)
    if (found >= 0) props.onSelectRow(found + 1)
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open || !props.state) return
    const st = props.state

    if (st.phase === "mirroring") {
      return
    }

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

    // Body scrolling: PageUp / PageDown / Ctrl+U / Ctrl+D
    const step = Math.max(1, bodyViewportLines() - 1)
    if (key.name === "pagedown" || (key.ctrl && key.name === "d")) {
      key.preventDefault()
      setScrollOffset((prev) => Math.min(maxScrollOffset(), prev + step))
      return
    }
    if (key.name === "pageup" || (key.ctrl && key.name === "u")) {
      key.preventDefault()
      setScrollOffset((prev) => Math.max(0, prev - step))
      return
    }

    // [[wikilink]] neighbor jump: 1..9 or 'l'/Enter for first target
    const targets = jumpTargets()
    const digit = key.sequence && /^[1-9]$/.test(key.sequence)
      ? Number(key.sequence)
      : /^[1-9]$/.test(key.name)
        ? Number(key.name)
        : 0
    if (digit > 0 && digit <= targets.length) {
      key.preventDefault()
      jumpToSlug(targets[digit - 1])
      return
    }
    if ((key.name === "l" || key.name === "return" || key.name === "enter") && targets.length > 0) {
      key.preventDefault()
      jumpToSlug(targets[0])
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
          top={isCompact() ? 1 : 2}
          left={isCompact() ? 1 : 3}
          right={isCompact() ? 1 : 3}
          bottom={isCompact() ? 1 : 2}
          border={true}
          borderStyle="rounded"
          borderColor={props.theme.accent}
          backgroundColor={props.theme.backgroundOverlay}
          flexDirection="column"
          paddingLeft={1}
          paddingRight={1}
          paddingTop={isShort() ? 0 : 1}
          paddingBottom={isShort() ? 0 : 1}
          gap={isShort() ? 0 : 1}
          zIndex={63}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <box flexDirection="row" gap={1} flexShrink={1}>
              <text fg={props.theme.accent} flexShrink={0}>
                <b>Knowledge Wiki</b>
              </text>
              <text fg={props.theme.primary}>{clipDisplayWidth(st().dataset.name, isNarrow() ? 16 : 22)}</text>
              <Show when={st().index}>
                {(idx) => (
                  <>
                    <text fg={props.theme.success} flexShrink={0}>[rev {idx().wikiRevision}]</text>
                    <Show when={!isNarrow()}>
                      <text fg={props.theme.info} flexShrink={0}>[{idx().recommendedStrategy}]</text>
                    </Show>
                    <Show when={idx().obsidianVault}>
                      <text fg={props.theme.warning} flexShrink={0}>[Obsidian Vault]</text>
                    </Show>
                  </>
                )}
              </Show>
            </box>
            <text fg={props.theme.textDim} flexShrink={0}>
              {st().phase === "compiling"
                ? "Esc cancel"
                : st().phase === "mirroring"
                  ? "Mirroring..."
                  : "Esc close"}
            </text>
          </box>

          {/* Compile estimate & live SSE progress banners */}
          <KnowledgeWikiBanners
            theme={props.theme}
            state={st()}
            isNarrow={isNarrow()}
            innerWidth={innerWidth()}
          />

          {/* Dual-pane Wiki browser */}
          <box
            flexDirection={isNarrow() ? "column" : "row"}
            flexGrow={1}
            flexShrink={1}
            width="100%"
            gap={isShort() ? 0 : 1}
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
              <box flexDirection="row" justifyContent="space-between" width="100%">
                <text fg={props.theme.info}>
                  <b>Pages ({st().index?.pageCount ?? 0})</b>
                </text>
                <Show when={visibleRows().total > visibleRows().items.length}>
                  <text fg={props.theme.textDim}>
                    {visibleRows().start + 1}-{visibleRows().end}/{visibleRows().total}
                  </text>
                </Show>
              </box>
              <For each={visibleRows().items}>
                {(row, localIdx) => {
                  const rowIndex = () => visibleRows().start + localIdx()
                  const active = () => rowIndex() === st().selectedIdx
                  const maxLabel = isNarrow()
                    ? Math.max(18, innerWidth() - 20)
                    : Math.max(12, leftWidth() - 14)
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
                        <text fg={active() ? props.theme.primary : props.theme.textDim} flexShrink={0}>
                          {active() ? "▶" : " "}
                        </text>
                        <text fg={active() ? props.theme.text : props.theme.textMuted}>
                          {clipDisplayWidth(row.label, maxLabel)}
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
            <box flexDirection="column" flexGrow={1} flexShrink={1} gap={isShort() ? 0 : 1}>
              <Show
                when={st().selectedIdx === 0}
                fallback={
                  <Show
                    when={!st().pageLoading && st().selectedPage}
                    fallback={<text fg={props.theme.textDim}>Loading Wiki page...</text>}
                  >
                    {(page) => (
                      <box flexDirection="column" width="100%" gap={isShort() ? 0 : 1}>
                        <box flexDirection="row" justifyContent="space-between" width="100%">
                          <box flexDirection="row" gap={1} flexShrink={1}>
                            <text fg={props.theme.primary}>
                              <b>
                                {clipDisplayWidth(
                                  page().title,
                                  Math.max(12, rightClip() - (isNarrow() ? 38 : 34)),
                                )}
                              </b>
                            </text>
                            <Show when={!isNarrow()}>
                              <text fg={props.theme.textDim} flexShrink={0}>[[{page().slug}]]</text>
                            </Show>
                            <Show when={page().humanEdited}>
                              <text fg={props.theme.warning} flexShrink={0}>[humanEdited]</text>
                            </Show>
                          </box>
                          <text fg={props.theme.textDim} flexShrink={0}>
                            rev {page().wikiRevision}{lineProgressLabel() ? ` · ${lineProgressLabel()}` : ""}
                          </text>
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
                            <For each={page().conflicts.slice(0, isShort() ? 1 : 2)}>
                              {(c) => <text fg={props.theme.text}>{clipDisplayWidth(c, rightClip())}</text>}
                            </For>
                          </box>
                        </Show>

                        {/* Scrollable Page Body */}
                        <box
                          flexDirection="column"
                          width="100%"
                          backgroundColor={props.theme.backgroundPanel}
                          paddingLeft={1}
                          paddingRight={1}
                          gap={0}
                        >
                          <For each={bodyLines()}>
                            {(line) => (
                              <text fg={props.theme.text}>
                                {clipDisplayWidth(line, rightClip(), { collapseWhitespace: false })}
                              </text>
                            )}
                          </For>
                        </box>

                        {/* Numbered Wikilinks (1..9 jump) & Layer 1 Citations */}
                        <Show when={jumpTargets().length > 0}>
                          <text fg={props.theme.info}>
                            <b>Links:</b>{" "}
                            {clipDisplayWidth(
                              jumpTargets()
                                .map((s, idx) => `[${idx + 1}][[${s}]]`)
                                .join(" · "),
                              Math.max(20, rightClip() - 7),
                            )}
                          </text>
                        </Show>
                        <Show when={(page().citations?.length ?? 0) > 0}>
                          <box flexDirection="column" width="100%" gap={0}>
                            <text fg={props.theme.accent}>
                              <b>Layer 1 Citations ({page().citations.length})</b>
                            </text>
                            <For each={page().citations.slice(0, isShort() ? 1 : 3)}>
                              {(cit) => (
                                <text fg={props.theme.textMuted}>
                                  {clipDisplayWidth(
                                    `[${cit.citationId}] ${cit.sourceName || cit.documentId}${cit.excerpt ? ` — ${cit.excerpt}` : ""}`,
                                    rightClip(),
                                  )}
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
                <box flexDirection="column" width="100%" gap={isShort() ? 0 : 1}>
                  <box flexDirection="row" justifyContent="space-between" width="100%">
                    <text fg={props.theme.primary}>
                      <b>INDEX.md</b>
                    </text>
                    <text fg={props.theme.textDim} flexShrink={0}>
                      {clipDisplayWidth(
                        `${st().index?.wikiMirrorDir ? `Mirror: ${st().index!.wikiMirrorDir}` : ""}${lineProgressLabel() ? `${st().index?.wikiMirrorDir ? " · " : ""}${lineProgressLabel()}` : ""}`,
                        Math.max(16, rightClip() - 12),
                      )}
                    </text>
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
                      {(line) => (
                        <text fg={props.theme.text}>
                          {clipDisplayWidth(line, rightClip(), { collapseWhitespace: false })}
                        </text>
                      )}
                    </For>
                  </box>
                </box>
              </Show>
            </box>
          </box>

          {/* Status line */}
          <Show when={st().statusMsg}>
            <text fg={st().statusError ? props.theme.error : props.theme.success} flexShrink={0}>
              {clipDisplayWidth(st().statusMsg!, innerWidth())}
            </text>
          </Show>

          {/* Footer keybindings */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <text fg={props.theme.textDim}>
              {clipDisplayWidth(
                st().phase === "compiling"
                  ? "Esc cancel active compile"
                  : st().phase === "mirroring"
                    ? "Syncing Obsidian mirror..."
                    : st().phase === "confirm_compile"
                      ? "y/Enter confirm compile · f full/inc · Esc back"
                      : isNarrow()
                        ? "j/k · PgUp/Dn scroll · 1-9 link · c compile · m mirror · Esc"
                        : "j/k pages · PgUp/Dn scroll · 1-9/l link · i index · c compile · m mirror · r refresh · Esc",
                Math.max(24, innerWidth() - 10),
              )}
            </text>
            <text fg={props.theme.textDim} flexShrink={0}>/kb wiki</text>
          </box>
        </box>
      )}
    </Show>
  )
}

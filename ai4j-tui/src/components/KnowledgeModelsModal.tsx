import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createMemo } from "solid-js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import { sliceSlidingWindow } from "../lib/kbFormat.js"
import type { ModelsModalState, TuiKnowledgeV3Controller } from "../lib/kbV3State.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { KnowledgeWikiModal } from "./KnowledgeWikiModal.js"

export interface KnowledgeModelsModalProps {
  open: boolean
  theme: ResolvedTheme
  state: ModelsModalState | null
  onSelectIdx: (idx: number) => void
  onApply: () => void | Promise<void>
  onReindexPending?: () => void | Promise<void>
  onRefresh: () => void | Promise<void>
  onClose: () => void
}

export function KnowledgeModelsModal(props: KnowledgeModelsModalProps) {
  const dims = useTerminalDimensions()
  const isNarrow = () => dims().width < 90
  const isShort = () => dims().height <= 26
  const isCompact = () => isNarrow() || isShort()
  const innerWidth = () => Math.max(40, dims().width - (isCompact() ? 6 : 12))

  const activeModeLabel = createMemo(() => {
    const emb = props.state?.discovered?.current.embedding
    if (emb && emb.provider && emb.model) {
      return `Semantic Enhanced (${emb.provider} / ${emb.model})`
    }
    return "Local Fast / Knowledge Wiki (Zero-Embedding)"
  })

  const visibleOptions = createMemo(() => {
    const st = props.state
    const hasBanner = (st?.pendingReindexDatasetIds?.length ?? 0) > 0
    const maxOpts = isShort()
      ? (hasBanner ? 3 : 4)
      : Math.max(4, Math.floor((dims().height - (hasBanner ? 15 : 13)) / 2))
    return sliceSlidingWindow(st?.options ?? [], st?.selectedIdx ?? 0, maxOpts)
  })

  useKeyboard((key: KeyEvent) => {
    if (!props.open || !props.state) return
    const st = props.state
    if (st.applying || st.reindexing) return

    if (key.name === "escape" || key.name === "q") {
      key.preventDefault()
      props.onClose()
      return
    }
    const pendingCount = st.pendingReindexDatasetIds?.length ?? 0
    const isUpperR = (key.name === "r" && key.shift) || key.sequence === "R"
    if (pendingCount > 0 && (isUpperR || key.name === "y")) {
      key.preventDefault()
      void props.onReindexPending?.()
      return
    }
    const total = st.options.length
    if ((key.name === "down" || key.name === "j") && total > 0) {
      key.preventDefault()
      props.onSelectIdx(Math.min(total - 1, st.selectedIdx + 1))
      return
    }
    if ((key.name === "up" || key.name === "k") && total > 0) {
      key.preventDefault()
      props.onSelectIdx(Math.max(0, st.selectedIdx - 1))
      return
    }
    if ((key.name === "a" || key.name === "return" || key.name === "enter") && total > 0) {
      key.preventDefault()
      void props.onApply()
      return
    }
    if (key.name === "r" && !key.shift && key.sequence !== "R") {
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
          left={isCompact() ? 1 : 4}
          right={isCompact() ? 1 : 4}
          bottom={isCompact() ? 1 : 2}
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
          zIndex={63}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <box flexDirection="row" gap={1} flexShrink={1}>
              <text fg={props.theme.info}>
                <b>Knowledge Models &amp; Discovery</b>
              </text>
              <text fg={props.theme.success}>[Zero Plaintext Keys]</text>
            </box>
            <text fg={props.theme.textDim} flexShrink={0}>Esc close</text>
          </box>

          {/* Active Mode & Local Ollama Status */}
          <Show when={st().discovered}>
            {(disc) => (
              <box
                flexDirection="column"
                width="100%"
                backgroundColor={props.theme.backgroundPanel}
                border={["left"]}
                borderColor={props.theme.primary}
                paddingLeft={1}
                paddingRight={1}
                flexShrink={0}
              >
                <text fg={props.theme.text}>
                  <b>Active Mode:</b> {clipDisplayWidth(activeModeLabel(), Math.max(20, innerWidth() - 16))}
                </text>
                <text fg={props.theme.textMuted}>
                  {clipDisplayWidth(
                    `Wiki Compiler: ${disc().current.wikiCompilerModel || "active chat model"} · Local Ollama: ${
                      disc().ollama.reachable
                        ? `online (${disc().ollama.baseUrl}, ${disc().ollama.installedModels.length} embed model(s), ${disc().ollama.probeMs}ms)`
                        : `offline (${disc().ollama.baseUrl})`
                    }`,
                    Math.max(24, innerWidth() - 3),
                  )}
                </text>
                <Show
                  when={
                    !isShort() &&
                    disc().ollama.reachable &&
                    disc().ollama.installedModels.length === 0 &&
                    disc().ollama.suggestedPullModels.length > 0
                  }
                >
                  <text fg={props.theme.textDim}>
                    {clipDisplayWidth(
                      `Tip: run \`ollama pull ${disc().ollama.suggestedPullModels[0]}\` for free local semantic search`,
                      Math.max(24, innerWidth() - 3),
                    )}
                  </text>
                </Show>
              </box>
            )}
          </Show>

          {/* Post-apply Reindex Prompt Banner */}
          <Show when={(st().pendingReindexDatasetIds?.length ?? 0) > 0}>
            <box
              flexDirection="column"
              width="100%"
              backgroundColor={props.theme.toolErrorBg}
              border={["left"]}
              borderColor={props.theme.warning}
              paddingLeft={1}
              paddingRight={1}
              flexShrink={0}
            >
              <text fg={props.theme.warning}>
                <b>
                  {clipDisplayWidth(
                    `Reindex Required: ${st().pendingReindexDatasetIds!.length} dataset(s) need shadow rebuild`,
                    Math.max(24, innerWidth() - 3),
                  )}
                </b>
              </text>
              <text fg={props.theme.textMuted}>
                {clipDisplayWidth(
                  "Press R or y to rebuild now, or run /kb reindex later.",
                  Math.max(24, innerWidth() - 3),
                )}
              </text>
            </box>
          </Show>

          {/* Selectable Discovered Presets */}
          <box flexDirection="column" flexGrow={1} flexShrink={1} width="100%" gap={0}>
            <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
              <text fg={props.theme.accent}>
                <b>
                  {clipDisplayWidth(
                    `Reusable Chat Providers & Local Ollama Presets (${st().options.length})`,
                    Math.max(24, innerWidth() - 12),
                  )}
                </b>
              </text>
              <Show when={visibleOptions().total > visibleOptions().items.length}>
                <text fg={props.theme.textDim} flexShrink={0}>
                  {visibleOptions().start + 1}-{visibleOptions().end}/{visibleOptions().total}
                </text>
              </Show>
            </box>
            <Show
              when={!st().loading}
              fallback={<text fg={props.theme.textDim}>  Discovering providers &amp; probing local Ollama...</text>}
            >
              <For each={visibleOptions().items}>
                {(opt, localIdx) => {
                  const selected = () => visibleOptions().start + localIdx() === st().selectedIdx
                  const badgeColor = () =>
                    opt.kind === "ollama"
                      ? props.theme.success
                      : opt.kind === "provider"
                        ? props.theme.info
                        : props.theme.warning
                  return (
                    <box
                      flexDirection="column"
                      width="100%"
                      backgroundColor={selected() ? props.theme.backgroundElement : props.theme.backgroundOverlay}
                      paddingLeft={1}
                      paddingRight={1}
                    >
                      <box flexDirection="row" justifyContent="space-between" width="100%">
                        <box flexDirection="row" gap={1} flexShrink={1}>
                          <text fg={selected() ? props.theme.primary : props.theme.textDim} flexShrink={0}>
                            {selected() ? "▶" : " "}
                          </text>
                          <text fg={badgeColor()} flexShrink={0}>[{opt.badge}]</text>
                          <text fg={selected() ? props.theme.text : props.theme.textMuted}>
                            <b>{clipDisplayWidth(opt.label, Math.max(16, innerWidth() - 28))}</b>
                          </text>
                        </box>
                        <Show when={opt.active}>
                          <text fg={props.theme.success} flexShrink={0}>[ACTIVE]</text>
                        </Show>
                      </box>
                      <text fg={props.theme.textDim}>
                        {"   "}
                        {clipDisplayWidth(opt.detail, Math.max(20, innerWidth() - 6))}
                      </text>
                    </box>
                  )
                }}
              </For>
            </Show>
          </box>

          {/* Status line */}
          <Show when={st().statusMsg}>
            <text fg={st().statusError ? props.theme.error : props.theme.success} flexShrink={0}>
              {clipDisplayWidth(st().statusMsg!, innerWidth())}
            </text>
          </Show>

          {/* Footer */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <text fg={props.theme.textDim}>
              {clipDisplayWidth(
                (st().pendingReindexDatasetIds?.length ?? 0) > 0
                  ? "R/y reindex now · j/k select · a/Enter apply · r refresh · Esc"
                  : isNarrow()
                    ? "j/k select · a/Enter apply · r refresh · Esc close"
                    : "j/k select · a / Enter apply preset · r refresh · Esc close",
                Math.max(24, innerWidth() - 12),
              )}
            </text>
            <text fg={props.theme.textDim} flexShrink={0}>/kb models</text>
          </box>
        </box>
      )}
    </Show>
  )
}

export interface KnowledgeV3ModalsProps {
  theme: ResolvedTheme
  v3: TuiKnowledgeV3Controller
}

export function KnowledgeV3Modals(props: KnowledgeV3ModalsProps) {
  return (
    <>
      <KnowledgeWikiModal
        open={props.v3.wikiOpen()}
        theme={props.theme}
        state={props.v3.wikiState()}
        onSelectRow={props.v3.selectWikiRow}
        onOpenSlug={props.v3.openWikiSlug}
        onRequestEstimate={props.v3.requestWikiCompileEstimate}
        onStartCompile={props.v3.startWikiCompile}
        onCancelCompile={props.v3.cancelWikiCompile}
        onDismissCompileConfirm={props.v3.dismissCompileConfirm}
        onSyncMirror={props.v3.triggerWikiMirrorSync}
        onRefresh={props.v3.refreshWiki}
        onClose={props.v3.closeWikiModal}
      />
      <KnowledgeModelsModal
        open={props.v3.modelsOpen()}
        theme={props.theme}
        state={props.v3.modelsState()}
        onSelectIdx={props.v3.selectModelOption}
        onApply={props.v3.applySelectedModel}
        onReindexPending={props.v3.reindexPendingDatasets}
        onRefresh={props.v3.refreshModels}
        onClose={props.v3.closeModelsModal}
      />
    </>
  )
}

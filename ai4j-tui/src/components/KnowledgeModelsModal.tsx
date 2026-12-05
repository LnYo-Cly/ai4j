import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createMemo } from "solid-js"
import type { ModelsModalState, TuiKnowledgeV3Controller } from "../lib/kbV3State.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { KnowledgeWikiModal } from "./KnowledgeWikiModal.js"

export interface KnowledgeModelsModalProps {
  open: boolean
  theme: ResolvedTheme
  state: ModelsModalState | null
  onSelectIdx: (idx: number) => void
  onApply: () => void | Promise<void>
  onRefresh: () => void | Promise<void>
  onClose: () => void
}

function clip(text: string, maxLen: number): string {
  const clean = text.replace(/\s+/g, " ").trim()
  if (clean.length <= maxLen) return clean
  return `${clean.slice(0, Math.max(1, maxLen - 1))}…`
}

export function KnowledgeModelsModal(props: KnowledgeModelsModalProps) {
  const dims = useTerminalDimensions()
  const isNarrow = () => dims().width < 90
  const innerWidth = () => Math.max(52, dims().width - 14)

  const activeModeLabel = createMemo(() => {
    const emb = props.state?.discovered?.current.embedding
    if (emb && emb.provider && emb.model) {
      return `Semantic Enhanced (${emb.provider} / ${emb.model})`
    }
    return "Local Fast / Knowledge Wiki (Zero-Embedding)"
  })

  useKeyboard((key: KeyEvent) => {
    if (!props.open || !props.state) return
    const st = props.state
    if (st.applying) return

    if (key.name === "escape" || key.name === "q") {
      key.preventDefault()
      props.onClose()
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
          left={isNarrow() ? 1 : 4}
          right={isNarrow() ? 1 : 4}
          bottom={2}
          border={true}
          borderStyle="rounded"
          borderColor={props.theme.info}
          backgroundColor={props.theme.backgroundOverlay}
          flexDirection="column"
          padding={1}
          gap={1}
          zIndex={63}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.info}>
                <b>Knowledge Models &amp; Discovery</b>
              </text>
              <text fg={props.theme.success}>[Zero Plaintext Keys]</text>
            </box>
            <text fg={props.theme.textDim}>Esc close</text>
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
                  <b>Active Mode:</b> {clip(activeModeLabel(), innerWidth() - 14)}
                </text>
                <text fg={props.theme.textMuted}>
                  <b>Wiki Compiler:</b> {disc().current.wikiCompilerModel || "active chat model"} ·{" "}
                  <b>Local Ollama:</b>{" "}
                  {disc().ollama.reachable
                    ? `online (${disc().ollama.baseUrl}, ${disc().ollama.installedModels.length} embed model(s), ${disc().ollama.probeMs}ms)`
                    : `offline (${disc().ollama.baseUrl})`}
                </text>
                <Show
                  when={
                    disc().ollama.reachable &&
                    disc().ollama.installedModels.length === 0 &&
                    disc().ollama.suggestedPullModels.length > 0
                  }
                >
                  <text fg={props.theme.textDim}>
                    Tip: run `ollama pull {disc().ollama.suggestedPullModels[0]}` for free local semantic search
                  </text>
                </Show>
              </box>
            )}
          </Show>

          {/* Selectable Discovered Presets */}
          <box flexDirection="column" flexGrow={1} flexShrink={1} width="100%" gap={0}>
            <text fg={props.theme.accent}>
              <b>Reusable Chat Providers &amp; Local Ollama Presets ({st().options.length})</b>
            </text>
            <Show
              when={!st().loading}
              fallback={<text fg={props.theme.textDim}>  Discovering providers &amp; probing local Ollama...</text>}
            >
              <For each={st().options}>
                {(opt, idx) => {
                  const selected = () => idx() === st().selectedIdx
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
                          <text fg={selected() ? props.theme.primary : props.theme.textDim}>
                            {selected() ? "▶" : " "}
                          </text>
                          <text fg={badgeColor()}>[{opt.badge}]</text>
                          <text fg={selected() ? props.theme.text : props.theme.textMuted}>
                            <b>{clip(opt.label, innerWidth() - 28)}</b>
                          </text>
                        </box>
                        <Show when={opt.active}>
                          <text fg={props.theme.success}>[ACTIVE]</text>
                        </Show>
                      </box>
                      <text fg={props.theme.textDim}>
                        {"   "}
                        {clip(opt.detail, innerWidth() - 6)}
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
              {clip(st().statusMsg!, dims().width - 10)}
            </text>
          </Show>

          {/* Footer */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <text fg={props.theme.textDim}>j/k select · a / Enter apply preset · r refresh · Esc close</text>
            <text fg={props.theme.textDim}>/kb models</text>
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
        onRefresh={props.v3.refreshModels}
        onClose={props.v3.closeModelsModal}
      />
    </>
  )
}

import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import type { McpConfigPayload } from "../lib/kbV2Client.js"
import { extractMcpCopyPayload, type McpCopyTarget } from "../lib/kbV2Commands.js"
import type { TuiKnowledgeV2Controller } from "../lib/kbV2State.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { KnowledgeDistillModal } from "./KnowledgeDistillModal.js"
import { KnowledgeTuneModal } from "./KnowledgeTuneModal.js"

const MCP_TARGETS: Array<{ id: McpCopyTarget; key: string; label: string; shortLabel: string }> = [
  { id: "claude", key: "1", label: "Claude HTTP", shortLabel: "Claude" },
  { id: "codex", key: "2", label: "Codex HTTP", shortLabel: "Codex" },
  { id: "claude-stdio", key: "3", label: "Claude Stdio", shortLabel: "Cl-Stdio" },
  { id: "codex-stdio", key: "4", label: "Codex Stdio", shortLabel: "Cx-Stdio" },
  { id: "cursor", key: "5", label: "Cursor HTTP", shortLabel: "Cursor" },
  { id: "stdio", key: "6", label: "Stdio JSON", shortLabel: "Stdio" },
]

export interface KnowledgeMcpModalProps {
  open: boolean
  theme: ResolvedTheme
  config: McpConfigPayload | null
  onCopyTarget: (target: McpCopyTarget) => Promise<string>
  onClose: () => void
}

export function KnowledgeMcpModal(props: KnowledgeMcpModalProps) {
  const dims = useTerminalDimensions()
  const isNarrow = () => dims().width < 92
  const isShort = () => dims().height <= 26
  const isCompact = () => isNarrow() || isShort()
  const innerWidth = () => Math.max(40, dims().width - (isCompact() ? 6 : 12))

  const [targetIdx, setTargetIdx] = createSignal(0)
  const [statusMsg, setStatusMsg] = createSignal<string | null>(null)
  const [statusErr, setStatusErr] = createSignal(false)

  createEffect(() => {
    if (props.open) {
      setTargetIdx(0)
      setStatusMsg(null)
      setStatusErr(false)
    }
  })

  const activeTarget = createMemo<McpCopyTarget>(() => MCP_TARGETS[targetIdx()]?.id ?? "claude")
  const snippetLines = createMemo(() => {
    const cfg = props.config
    if (!cfg) return []
    const payload = extractMcpCopyPayload(cfg, activeTarget())
    const availForSnippet = isShort()
      ? Math.max(2, (statusMsg() ? 3 : 4) - Math.max(0, cfg.tools.length - 7))
      : dims().height <= 30
        ? 4
        : 7
    return payload.text.split(/\r?\n/).slice(0, availForSnippet)
  })

  const triggerCopy = () => {
    void props
      .onCopyTarget(activeTarget())
      .then((msg) => {
        setStatusErr(false)
        setStatusMsg(msg)
      })
      .catch((err) => {
        setStatusErr(true)
        setStatusMsg(err instanceof Error ? err.message : String(err))
      })
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    if (key.name === "escape" || key.name === "q") {
      key.preventDefault()
      props.onClose()
      return
    }
    if (key.name === "left" || key.name === "h" || key.name === "backtab" || (key.name === "tab" && key.shift)) {
      key.preventDefault()
      setTargetIdx((i) => (i - 1 + MCP_TARGETS.length) % MCP_TARGETS.length)
      return
    }
    if (key.name === "right" || key.name === "l" || (key.name === "tab" && !key.shift)) {
      key.preventDefault()
      setTargetIdx((i) => (i + 1) % MCP_TARGETS.length)
      return
    }
    const numIdx = MCP_TARGETS.findIndex((t) => t.key === key.name || t.key === key.sequence)
    if (numIdx >= 0) {
      key.preventDefault()
      setTargetIdx(numIdx)
      return
    }
    if (key.name === "c" || key.name === "return" || key.name === "enter") {
      key.preventDefault()
      triggerCopy()
    }
  })

  return (
    <Show when={props.open && props.config}>
      {(cfg) => (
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
          zIndex={62}
        >
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <box flexDirection="row" gap={1} flexShrink={1}>
              <text fg={props.theme.info}>
                <b>Knowledge MCP Server</b>
              </text>
              <text fg={props.theme.success}>[READ-ONLY]</text>
              <Show when={!isNarrow()}>
                <text fg={props.theme.textDim}>
                  {clipDisplayWidth(`${cfg().serverName} · ${cfg().protocolVersion}`, Math.max(14, innerWidth() - 46))}
                </text>
              </Show>
            </box>
            <text fg={props.theme.textDim} flexShrink={0}>Esc close</text>
          </box>

          {/* Endpoint & Auth */}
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
              <b>HTTP:</b> {clipDisplayWidth(cfg().endpointUrl, Math.max(20, innerWidth() - 9))}
            </text>
            <Show
              when={!isShort()}
              fallback={
                <text fg={props.theme.textDim}>
                  {clipDisplayWidth(
                    `Stdio: ${cfg().stdioCommand} ${cfg().stdioArgs.join(" ")} · Auth: ${cfg().authRequired ? cfg().tokenHeader : "open"}`,
                    Math.max(24, innerWidth() - 3),
                  )}
                </text>
              }
            >
              <text fg={props.theme.textMuted}>
                <b>Stdio:</b> {clipDisplayWidth(`${cfg().stdioCommand} ${cfg().stdioArgs.join(" ")}`, Math.max(20, innerWidth() - 10))}
              </text>
              <text fg={props.theme.textDim}>
                {clipDisplayWidth(
                  `Auth: ${cfg().authRequired ? `${cfg().tokenHeader} ($${cfg().tokenEnvVar})` : "loopback open"} · No write/delete tools exposed`,
                  Math.max(24, innerWidth() - 3),
                )}
              </text>
            </Show>
          </box>

          {/* Strictly Read-Only MCP Tools */}
          <box flexDirection="column" width="100%" gap={0} flexShrink={0}>
            <text fg={props.theme.accent}>
              <b>Read-Only Tools ({cfg().tools.length})</b>
            </text>
            <For each={cfg().tools}>
              {(tool) => (
                <box flexDirection="row" gap={1} paddingLeft={1}>
                  <text fg={props.theme.success} flexShrink={0}>[RO]</text>
                  <text fg={props.theme.primary} flexShrink={0}>
                    <b>{tool.name}</b>
                  </text>
                  <text fg={props.theme.textMuted}>
                    {clipDisplayWidth(tool.description, Math.max(12, innerWidth() - tool.name.length - 10))}
                  </text>
                </box>
              )}
            </For>
          </box>

          {/* Client Template Selector + Snippet */}
          <box flexDirection="column" flexGrow={1} flexShrink={1} width="100%" gap={0}>
            <box flexDirection="row" gap={1} flexShrink={0}>
              <For each={MCP_TARGETS}>
                {(item, idx) => {
                  const active = () => idx() === targetIdx()
                  const lbl = () => (isNarrow() ? item.shortLabel : item.label)
                  return (
                    <text
                      fg={active() ? props.theme.primary : props.theme.textDim}
                      bg={active() ? props.theme.backgroundElement : undefined}
                    >
                      {active() ? `[${item.key}:${lbl()}]` : `${item.key}:${lbl()}`}
                    </text>
                  )
                }}
              </For>
            </box>
            <box
              flexDirection="column"
              width="100%"
              backgroundColor={props.theme.backgroundPanel}
              border={["left"]}
              borderColor={props.theme.borderSubtle}
              paddingLeft={1}
              paddingRight={1}
              flexGrow={1}
            >
              <For each={snippetLines()}>
                {(line) => (
                  <text fg={props.theme.text}>
                    {clipDisplayWidth(line, Math.max(20, innerWidth() - 4), { collapseWhitespace: false })}
                  </text>
                )}
              </For>
            </box>
          </box>

          <Show when={statusMsg()}>
            <text fg={statusErr() ? props.theme.error : props.theme.success} flexShrink={0}>
              {clipDisplayWidth(statusMsg()!, innerWidth())}
            </text>
          </Show>

          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <text fg={props.theme.textDim}>
              {clipDisplayWidth(
                isNarrow()
                  ? "1-6/Tab/S-Tab · c/Enter copy · Esc close"
                  : "1-6 / Tab / Shift+Tab target · c / Enter copy to clipboard · Esc close",
                Math.max(20, innerWidth() - 9),
              )}
            </text>
            <text fg={props.theme.textDim} flexShrink={0}>/kb mcp</text>
          </box>
        </box>
      )}
    </Show>
  )
}

export interface KnowledgeV2ModalsProps {
  theme: ResolvedTheme
  v2: TuiKnowledgeV2Controller
}

export function KnowledgeV2Modals(props: KnowledgeV2ModalsProps) {
  return (
    <>
      <KnowledgeTuneModal
        open={props.v2.tuneOpen()}
        theme={props.theme}
        state={props.v2.tuneState()}
        onSelectVariant={props.v2.selectTuneVariant}
        onStartRun={props.v2.startTuneRun}
        onCancelRun={props.v2.cancelTune}
        onApply={props.v2.applySelectedOrRecommended}
        onConfirmReindex={props.v2.confirmShadowReindex}
        onCancelReindexConfirm={props.v2.cancelReindexConfirm}
        onSwitchMode={props.v2.switchTuneModeAndRerun}
        onRerun={props.v2.rerunTune}
        onGenerateQa={props.v2.generateEvalQaAndRerun}
        onClose={props.v2.closeTuneModal}
      />
      <KnowledgeDistillModal
        open={props.v2.distillOpen()}
        theme={props.theme}
        state={props.v2.distillState()}
        onSelectIdx={props.v2.selectDistillIdx}
        onToggleCandidate={props.v2.toggleDistillCandidate}
        onToggleMergeToWiki={props.v2.toggleDistillMergeToWiki}
        onEditCandidate={props.v2.updateDistillCandidate}
        onCommit={props.v2.commitDistill}
        onClose={props.v2.closeDistillModal}
      />
      <KnowledgeMcpModal
        open={props.v2.mcpOpen()}
        theme={props.theme}
        config={props.v2.mcpConfig()}
        onCopyTarget={props.v2.copyMcpTarget}
        onClose={props.v2.closeMcpModal}
      />
    </>
  )
}

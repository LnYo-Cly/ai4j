import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createMemo, createSignal } from "solid-js"
import type { McpConfigPayload } from "../lib/kbV2Client.js"
import { extractMcpCopyPayload, type McpCopyTarget } from "../lib/kbV2Commands.js"
import type { TuiKnowledgeV2Controller } from "../lib/kbV2State.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { KnowledgeDistillModal } from "./KnowledgeDistillModal.js"
import { KnowledgeTuneModal } from "./KnowledgeTuneModal.js"

const MCP_TARGETS: Array<{ id: McpCopyTarget; key: string; label: string }> = [
  { id: "claude", key: "1", label: "Claude Code" },
  { id: "codex", key: "2", label: "Codex" },
  { id: "cursor", key: "3", label: "Cursor" },
  { id: "http", key: "4", label: "HTTP JSON" },
  { id: "stdio", key: "5", label: "Stdio JSON" },
]

export interface KnowledgeMcpModalProps {
  open: boolean
  theme: ResolvedTheme
  config: McpConfigPayload | null
  onCopyTarget: (target: McpCopyTarget) => Promise<string>
  onClose: () => void
}

function clipLine(text: string, maxLen: number): string {
  if (text.length <= maxLen) return text
  return `${text.slice(0, Math.max(1, maxLen - 1))}…`
}

export function KnowledgeMcpModal(props: KnowledgeMcpModalProps) {
  const dims = useTerminalDimensions()
  const isNarrow = () => dims().width < 92
  const innerWidth = () => Math.max(54, dims().width - 14)

  const [targetIdx, setTargetIdx] = createSignal(0)
  const [statusMsg, setStatusMsg] = createSignal<string | null>(null)
  const [statusErr, setStatusErr] = createSignal(false)

  const activeTarget = createMemo<McpCopyTarget>(() => MCP_TARGETS[targetIdx()]?.id ?? "claude")
  const snippetLines = createMemo(() => {
    const cfg = props.config
    if (!cfg) return []
    const payload = extractMcpCopyPayload(cfg, activeTarget())
    const maxLines = dims().height <= 30 ? 4 : 7
    return payload.text.split(/\r?\n/).slice(0, maxLines)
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
    if (key.name === "left" || key.name === "h") {
      key.preventDefault()
      setTargetIdx((i) => (i - 1 + MCP_TARGETS.length) % MCP_TARGETS.length)
      return
    }
    if (key.name === "right" || key.name === "l" || key.name === "tab") {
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
          zIndex={62}
        >
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.info}>
                <b>Knowledge MCP Server</b>
              </text>
              <text fg={props.theme.success}>[READ-ONLY]</text>
              <text fg={props.theme.textDim}>
                {cfg().serverName} · {cfg().protocolVersion}
              </text>
            </box>
            <text fg={props.theme.textDim}>Esc close</text>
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
              <b>HTTP:</b> {clipLine(cfg().endpointUrl, innerWidth() - 8)}
            </text>
            <text fg={props.theme.textMuted}>
              <b>Stdio:</b> {clipLine(`${cfg().stdioCommand} ${cfg().stdioArgs.join(" ")}`, innerWidth() - 9)}
            </text>
            <text fg={props.theme.textDim}>
              Auth: {cfg().authRequired ? `${cfg().tokenHeader} ($${cfg().tokenEnvVar})` : "loopback open"} · No write/delete tools exposed
            </text>
          </box>

          {/* 7 Strictly Read-Only MCP Tools */}
          <box flexDirection="column" width="100%" gap={0} flexShrink={0}>
            <text fg={props.theme.accent}>
              <b>Read-Only Tools ({cfg().tools.length})</b>
            </text>
            <For each={cfg().tools}>
              {(tool) => (
                <box flexDirection="row" gap={1} paddingLeft={1}>
                  <text fg={props.theme.success}>[RO]</text>
                  <text fg={props.theme.primary}>
                    <b>{tool.name}</b>
                  </text>
                  <text fg={props.theme.textMuted}>
                    {clipLine(tool.description, Math.max(20, innerWidth() - tool.name.length - 10))}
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
                  return (
                    <text
                      fg={active() ? props.theme.primary : props.theme.textDim}
                      bg={active() ? props.theme.backgroundElement : undefined}
                    >
                      {active() ? ` [${item.key}:${item.label}] ` : ` ${item.key}:${item.label} `}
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
                {(line) => <text fg={props.theme.text}>{clipLine(line, innerWidth() - 4)}</text>}
              </For>
            </box>
          </box>

          <Show when={statusMsg()}>
            <text fg={statusErr() ? props.theme.error : props.theme.success} flexShrink={0}>
              {statusMsg()}
            </text>
          </Show>

          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <text fg={props.theme.textDim}>1-5 / Tab target · c / Enter copy to clipboard · Esc close</text>
            <text fg={props.theme.textDim}>/kb mcp</text>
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

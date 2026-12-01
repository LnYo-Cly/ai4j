import type { KeyEvent } from "@opentui/core"
import { useKeyboard } from "@opentui/solid"
import { For, Show, createEffect, createSignal } from "solid-js"
import type { ResolvedTheme } from "../theme/themes.js"

export type ApprovalDecision = "allow" | "always" | "reject"

export interface InlineApprovalDockProps {
  theme: ResolvedTheme
  approvalId?: string
  toolName: string
  command: string
  queueTotal?: number
  onDecision: (decision: ApprovalDecision) => void
}

interface ApprovalOption {
  decision: ApprovalDecision
  keyHint: string
  label: string
}

/**
 * OpenCode / Claude Code / Codex-style inline bottom-docked permission prompt.
 * Replaces the composer slot while awaiting approval so the conversation and diffs
 * above remain 100% visible and unobstructed.
 */
export function InlineApprovalDock(props: InlineApprovalDockProps) {
  const [selectedIdx, setSelectedIdx] = createSignal(0)

  const options = (): ApprovalOption[] => [
    { decision: "allow", keyHint: "Y", label: "Allow once" },
    { decision: "always", keyHint: "A", label: `Always allow ${props.toolName} in this session` },
    { decision: "reject", keyHint: "N", label: "Reject and keep safe (Esc)" },
  ]

  createEffect(() => {
    // Reset highlight whenever a new approval request moves to the front of the queue
    void props.approvalId
    void props.command
    setSelectedIdx(0)
  })

  useKeyboard((key: KeyEvent) => {
    if (key.name === "up") {
      key.preventDefault()
      setSelectedIdx((i) => (i - 1 + 3) % 3)
      return
    }
    if (key.name === "down") {
      key.preventDefault()
      setSelectedIdx((i) => (i + 1) % 3)
      return
    }
    if (key.name === "return") {
      key.preventDefault()
      const chosen = options()[selectedIdx()] ?? options()[0]
      props.onDecision(chosen.decision)
      return
    }
    if (key.name === "y") {
      key.preventDefault()
      props.onDecision("allow")
      return
    }
    if (key.name === "a") {
      key.preventDefault()
      props.onDecision("always")
      return
    }
    if (key.name === "n" || key.name === "escape") {
      key.preventDefault()
      props.onDecision("reject")
    }
  })

  return (
    <box
      flexDirection="column"
      flexShrink={0}
      width="100%"
      paddingLeft={2}
      paddingRight={2}
      paddingBottom={1}
    >
      <box
        flexDirection="column"
        flexShrink={0}
        width="100%"
        backgroundColor={props.theme.backgroundElement}
        border={["left"]}
        borderColor={props.theme.warning}
        paddingLeft={2}
        paddingRight={2}
        paddingTop={1}
        paddingBottom={1}
        gap={1}
      >
        <box flexDirection="row" justifyContent="space-between" width="100%">
          <box flexDirection="row" gap={1}>
            <text fg={props.theme.warning}>
              <b>! Permission</b>
            </text>
            <text fg={props.theme.textMuted}>· {props.toolName}</text>
            <Show when={(props.queueTotal ?? 1) > 1}>
              <text fg={props.theme.accent}>
                <b>[1/{props.queueTotal}]</b>
              </text>
            </Show>
          </box>
          <text fg={props.theme.textDim}>↑/↓ enter · Y / A / N / Esc</text>
        </box>

        <box
          flexDirection="column"
          width="100%"
          backgroundColor={props.theme.backgroundPanel}
          border={["left"]}
          borderColor={props.theme.borderSubtle}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={0}
          paddingBottom={0}
        >
          <text fg={props.theme.text}>{props.command}</text>
        </box>

        <box flexDirection="column" gap={0} width="100%">
          <For each={options()}>
            {(opt, idx) => {
              const isSelected = () => selectedIdx() === idx()
              const color = () =>
                opt.decision === "allow"
                  ? props.theme.success
                  : opt.decision === "always"
                    ? props.theme.accent
                    : props.theme.error
              return (
                <box
                  flexDirection="row"
                  gap={1}
                  width="100%"
                  backgroundColor={
                    isSelected() ? props.theme.backgroundPanel : props.theme.backgroundElement
                  }
                  paddingLeft={1}
                  paddingRight={1}
                >
                  <text fg={isSelected() ? color() : props.theme.textDim}>
                    {isSelected() ? "❯" : " "}
                  </text>
                  <text fg={color()}>
                    <b>[{opt.keyHint}]</b>
                  </text>
                  <text fg={isSelected() ? props.theme.text : props.theme.textMuted}>
                    {opt.label}
                  </text>
                </box>
              )
            }}
          </For>
        </box>
      </box>
    </box>
  )
}

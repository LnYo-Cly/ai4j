import { useTerminalDimensions } from "@opentui/solid"
import { For, Show, createMemo } from "solid-js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import type { ResolvedTheme } from "../theme/themes.js"

export type ToastLevel = "info" | "success" | "warning" | "error"

export interface ToastMessage {
  id: number
  level: ToastLevel
  text: string
}

export interface ToastOverlayProps {
  toast: ToastMessage | null
  theme: ResolvedTheme
}

export function ToastOverlay(props: ToastOverlayProps) {
  const dims = useTerminalDimensions()
  const isCompact = () => dims().width <= 84 || dims().height <= 26

  const accent = () => {
    const level = props.toast?.level
    if (level === "success") return props.theme.success
    if (level === "warning") return props.theme.warning
    if (level === "error") return props.theme.error
    return props.theme.primary
  }

  const icon = () => {
    const level = props.toast?.level
    if (level === "success") return "✓"
    if (level === "warning") return "!"
    if (level === "error") return "✗"
    return "●"
  }

  const toastLines = createMemo(() => {
    const raw = props.toast?.text ?? ""
    if (!raw) return []
    const maxCols = Math.max(20, dims().width - (isCompact() ? 10 : 14))
    const maxRows = dims().height <= 26 ? 5 : 8
    return raw
      .split(/\r?\n/)
      .map((line) => line.trim())
      .filter((line) => line.length > 0)
      .slice(0, maxRows)
      .map((line, idx) => clipDisplayWidth(line, idx === 0 ? maxCols - 2 : maxCols))
  })

  return (
    <Show when={props.toast && toastLines().length > 0}>
      <box
        position="absolute"
        top={isCompact() ? 1 : 2}
        right={isCompact() ? 1 : 3}
        zIndex={90}
        backgroundColor={props.theme.backgroundOverlay}
        border={["left"]}
        borderColor={accent()}
        paddingLeft={isCompact() ? 1 : 2}
        paddingRight={isCompact() ? 1 : 2}
        paddingTop={0}
        paddingBottom={0}
        flexDirection="column"
        gap={0}
      >
        <box flexDirection="row" gap={1}>
          <text fg={accent()} flexShrink={0}>
            <b>{icon()}</b>
          </text>
          <text fg={props.theme.text}>{toastLines()[0]}</text>
        </box>
        <For each={toastLines().slice(1)}>
          {(line) => <text fg={props.theme.textMuted}>  {line}</text>}
        </For>
      </box>
    </Show>
  )
}

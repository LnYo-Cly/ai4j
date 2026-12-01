import { Show } from "solid-js"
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

  return (
    <Show when={props.toast}>
      {(toast) => (
        <box
          position="absolute"
          top={2}
          right={3}
          zIndex={90}
          backgroundColor={props.theme.backgroundOverlay}
          border={["left"]}
          borderColor={accent()}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={0}
          paddingBottom={0}
        >
          <box flexDirection="row" gap={1}>
            <text fg={accent()}>
              <b>{icon()}</b>
            </text>
            <text fg={props.theme.text}>{toast().text}</text>
          </box>
        </box>
      )}
    </Show>
  )
}

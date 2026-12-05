import { For } from "solid-js"
import type { ResolvedTheme } from "../theme/themes.js"

interface BrandRow {
  left: string
  right: string
}

const BRAND_ROWS: BrandRow[] = [
  { left: "         ⢀⣀⣀⡀       ", right: "" },
  { left: "    ⢀⣠⣶⣾⣿⣿⣿⣿⣿⣿⣷⣦⡀   ", right: "" },
  { left: "  ⢀⣴⣿⣿⣿⣿⣿⣿⣿⣿⠿⠛⠛⠛⠛   ", right: "" },
  { left: " ⢠⣿⣿⣿⣿⣿⣿⣿⠟⠉  ", right: "    ⢀⣿ " },
  { left: " ⣿⣿⣿⣿⣿⡿⠋  ", right: "     ⢀⣠⣿⣿⡇" },
  { left: "⢰⣿⣿⣿⠟⠉ ", right: "     ⣠⣴⣿⣿⣿⣿ " },
  { left: " ⣿⣿⠋ ", right: "   ⢀⣠⣴⣿⣿⣿⣿⣿⣿⠇ " },
  { left: " ⠘⠇", right: "⢀⣀⣠⣤⣶⣿⣿⣿⣿⣿⣿⣿⣿⡿⠃  " },
  { left: "", right: "   ⠈⠛⢿⣿⣿⣿⣿⣿⣿⣿⠿⠟⠉    " },
  { left: "", right: "       ⠈⠉⠉⠉         " },
]

export interface BrandMarkProps {
  theme?: Pick<ResolvedTheme, "primary" | "accent">
  compact?: boolean
}

export function BrandMark(props: BrandMarkProps = {}) {
  const primaryColor = () => props.theme?.primary ?? "#60a5fa"
  const accentColor = () => props.theme?.accent ?? "#a78bfa"

  if (props.compact) {
    return (
      <box flexDirection="row" gap={1} flexShrink={0}>
        <text fg={primaryColor()}>◆</text>
        <text fg={accentColor()}>
          <b>AI4J</b>
        </text>
      </box>
    )
  }

  return (
    <box flexDirection="column" gap={0} flexShrink={0}>
      <For each={BRAND_ROWS}>
        {(row) => (
          <box flexDirection="row" gap={0}>
            {row.left ? <text fg={primaryColor()}>{row.left}</text> : null}
            {row.right ? <text fg={accentColor()}>{row.right}</text> : null}
          </box>
        )}
      </For>
    </box>
  )
}

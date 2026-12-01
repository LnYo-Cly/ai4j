import { For } from "solid-js"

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

export function BrandMark() {
  return (
    <box flexDirection="column" gap={0} flexShrink={0}>
      <For each={BRAND_ROWS}>
        {(row) => (
          <box flexDirection="row" gap={0}>
            {row.left ? <text fg="#9B94F2">{row.left}</text> : null}
            {row.right ? <text fg="#F5A285">{row.right}</text> : null}
          </box>
        )}
      </For>
    </box>
  )
}

import { For, Show } from "solid-js"
import type { A2uiComponent, A2uiSurfaceState } from "../client/a2uiTypes.js"
import {
  deriveTableView,
  type A2uiFocusState,
  type NormalizedTuiTableColumn,
} from "../lib/a2uiFocusState.js"
import { buildCollapsedA2uiHint, resolveDynamicValue } from "../lib/a2uiStore.js"
import { clipDisplayWidth, stringDisplayWidth } from "../lib/displayWidth.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { Spinner } from "./Spinner.js"

function asString(val: unknown, fallback = ""): string {
  if (val === undefined || val === null) return fallback
  return String(val)
}

function resolveProp(comp: A2uiComponent, key: string, surface: A2uiSurfaceState): unknown {
  return resolveDynamicValue(comp[key], surface.dataModel)
}

function resolveSemanticColor(toneRaw: string | undefined, theme: ResolvedTheme): string | null {
  switch ((toneRaw || "").trim().toLowerCase()) {
    case "success":
    case "ok":
    case "pass":
    case "positive":
      return theme.success
    case "warning":
    case "warn":
      return theme.warning
    case "error":
    case "danger":
    case "fail":
    case "negative":
      return theme.error
    case "info":
      return theme.info
    case "accent":
      return theme.accent
    default:
      return null
  }
}

function classifyCellTone(rawText: string, theme: ResolvedTheme): { fg: string; prefix: string } | null {
  const upper = rawText.trim().toUpperCase()
  if (!upper) return null
  if (
    upper === "PASS" ||
    upper === "PASSED" ||
    upper === "OK" ||
    upper === "SUCCESS" ||
    upper === "HEALTHY" ||
    upper === "READY" ||
    upper === "DONE" ||
    upper === "GREEN"
  ) {
    return { fg: theme.success, prefix: "● " }
  }
  if (upper === "WARN" || upper === "WARNING" || upper === "DEGRADED" || upper === "PENDING") {
    return { fg: theme.warning, prefix: "● " }
  }
  if (
    upper === "FAIL" ||
    upper === "FAILED" ||
    upper === "ERROR" ||
    upper === "BLOCKED" ||
    upper === "CRITICAL"
  ) {
    return { fg: theme.error, prefix: "● " }
  }
  if (upper === "RUNNING" || upper === "ACTIVE" || upper === "INFO") {
    return { fg: theme.info, prefix: "● " }
  }
  return null
}

export function padCellDisplay(
  text: string,
  width: number,
  align: "left" | "right" | "center",
): string {
  const clipped = clipDisplayWidth(text, width)
  const w = stringDisplayWidth(clipped)
  const pad = Math.max(0, width - w)
  if (align === "right") return " ".repeat(pad) + clipped
  if (align === "center") {
    const left = Math.floor(pad / 2)
    return " ".repeat(left) + clipped + " ".repeat(pad - left)
  }
  return clipped + " ".repeat(pad)
}

function computeColumnWidths(
  columns: NormalizedTuiTableColumn[],
  rows: string[][],
  maxTableWidth: number,
  theme: ResolvedTheme,
  sortColIdx: number | null,
): number[] {
  const colGap = 2
  const natural = columns.map((col, idx) => {
    const headerText = sortColIdx === idx ? `${col.label} ↑` : col.label
    let w = stringDisplayWidth(headerText)
    for (const r of rows) {
      const cell = r[idx] ?? ""
      const tone = classifyCellTone(cell, theme)
      const display = tone ? `${tone.prefix}${cell}` : cell
      w = Math.max(w, stringDisplayWidth(display))
    }
    return Math.max(4, Math.min(w, 36))
  })
  const totalNatural =
    natural.reduce((acc, w) => acc + w, 0) + Math.max(0, columns.length - 1) * colGap
  const budget = Math.max(24, maxTableWidth)
  if (totalNatural <= budget) return natural

  const available = Math.max(columns.length * 4, budget - Math.max(0, columns.length - 1) * colGap)
  const scale = available / Math.max(1, natural.reduce((acc, w) => acc + w, 0))
  const widths = natural.map((w) => Math.max(4, Math.floor(w * scale)))
  let used = widths.reduce((acc, w) => acc + w, 0)
  for (let i = widths.length - 1; i >= 0 && used > available; i--) {
    const shrink = Math.min(widths[i] - 4, used - available)
    widths[i] -= shrink
    used -= shrink
  }
  return widths
}

export function renderProgressTrack(percent: number, width = 28): { filled: string; empty: string } {
  const clamped = Math.max(0, Math.min(100, percent))
  const filledLen = Math.round((clamped / 100) * width)
  return {
    filled: "━".repeat(filledLen),
    empty: "─".repeat(Math.max(0, width - filledLen)),
  }
}

/**
 * Native OpenTUI editorial renderers for Studio data primitives:
 * `DataTable` (interactive sort/filter/select/rowActions via `/a2ui focus`), `ProgressBar`, and `StatusBadge`.
 */
export function renderTuiDataWidget(
  comp: A2uiComponent,
  surface: A2uiSurfaceState,
  theme: ResolvedTheme,
  availableWidth: number,
  focusState?: A2uiFocusState | null,
): any | undefined {
  switch (comp.component) {
    case "DataTable": {
      const caption = asString(resolveProp(comp, "caption", surface) ?? resolveProp(comp, "title", surface))
      const view = deriveTableView(comp, surface, focusState)
      if (view.columns.length === 0) return null

      const isFocusedTable = Boolean(
        focusState && focusState.surfaceId === surface.surfaceId && focusState.tableId === comp.id,
      )
      const isReadOnly = surface.state !== "active"
      const selectedSet = new Set(view.selectedValues)
      const activeRowIdx =
        isFocusedTable && view.visibleRows.length > 0
          ? Math.max(0, Math.min(focusState!.selectedRowIndex, view.visibleRows.length - 1))
          : -1

      const actionTag = view.rowActions.length > 0 ? view.rowActions.map((a) => `[${a.label}]`).join(" ") : ""
      const prefixWidth = (isFocusedTable ? 2 : 0) + (view.selectableEnabled ? 4 : 0)
      const actionWidth = actionTag ? stringDisplayWidth(actionTag) + 2 : 0
      const maxWidth = Math.max(24, availableWidth - 8 - prefixWidth - actionWidth)
      const matrix = view.visibleRows.map((r) => r.cells)
      const widths = computeColumnWidths(view.columns, matrix, maxWidth, theme, view.sortColIdx)
      const dividerWidth = Math.min(
        Math.max(12, availableWidth - 8),
        prefixWidth +
          widths.reduce((acc, w) => acc + w, 0) +
          Math.max(0, widths.length - 1) * 2 +
          actionWidth,
      )
      const sortArrow = view.sortDir === "asc" ? " ↑" : " ↓"

      return (
        <box flexDirection="column" width="100%" gap={0}>
          <Show when={caption.length > 0 || view.filterQuery.length > 0 || view.selectedValues.length > 0}>
            <box flexDirection="row" justifyContent="space-between" width="100%">
              <text fg={theme.textDim}>{caption}</text>
              <box flexDirection="row" gap={2}>
                <Show when={view.filterQuery.length > 0}>
                  <text fg={theme.info}>
                    /{view.filterQuery} ({view.visibleRows.length}/{view.totalRows})
                  </text>
                </Show>
                <Show when={view.selectedValues.length > 0}>
                  <text fg={theme.primary}>{view.selectedValues.length} selected</text>
                </Show>
              </box>
            </box>
          </Show>
          <box flexDirection="row" gap={2} width="100%">
            <Show when={isFocusedTable}>
              <text fg={theme.textDim}>{" "}</text>
            </Show>
            <Show when={view.selectableEnabled}>
              <text fg={theme.textDim}>{"   "}</text>
            </Show>
            <For each={view.columns}>
              {(col, idx) => {
                const label = view.sortColIdx === idx() ? `${col.label}${sortArrow}` : col.label
                return (
                  <text fg={view.sortColIdx === idx() ? theme.primary : theme.textDim}>
                    <b>{padCellDisplay(label, widths[idx()], col.align)}</b>
                  </text>
                )
              }}
            </For>
          </box>
          <text fg={theme.borderSubtle}>{"─".repeat(Math.max(12, dividerWidth))}</text>
          <Show
            when={view.visibleRows.length > 0}
            fallback={<text fg={theme.textDim}>{view.filterQuery ? "No matching rows" : "No rows"}</text>}
          >
            <For each={view.visibleRows}>
              {(row, rIdx) => {
                const isRowActive = () => activeRowIdx === rIdx()
                const isChecked = () => selectedSet.has(row.selectionValue)
                return (
                  <box
                    flexDirection="row"
                    gap={2}
                    width="100%"
                    backgroundColor={isRowActive() ? theme.backgroundElement : undefined}
                  >
                    <Show when={isFocusedTable}>
                      <text fg={isRowActive() ? theme.primary : theme.textDim}>
                        {isRowActive() ? "▸" : " "}
                      </text>
                    </Show>
                    <Show when={view.selectableEnabled}>
                      <text fg={isReadOnly ? theme.textDim : isChecked() ? theme.primary : theme.textDim}>
                        {isChecked() ? "[✓]" : "[ ]"}
                      </text>
                    </Show>
                    <For each={view.columns}>
                      {(col, idx) => {
                        const raw = row.cells[idx()] ?? "—"
                        const tone = classifyCellTone(raw, theme)
                        const text = tone ? `${tone.prefix}${raw}` : raw
                        const fg = tone ? tone.fg : idx() === 0 ? theme.text : theme.textMuted
                        return <text fg={fg}>{padCellDisplay(text, widths[idx()], col.align)}</text>
                      }}
                    </For>
                    <Show when={actionTag.length > 0}>
                      <text fg={isReadOnly ? theme.textDim : isRowActive() ? theme.accent : theme.primary}>
                        {actionTag}
                      </text>
                    </Show>
                  </box>
                )
              }}
            </For>
          </Show>
        </box>
      )
    }

    case "ProgressBar": {
      const label = asString(resolveProp(comp, "label", surface) ?? resolveProp(comp, "title", surface))
      const rawVal = Number(resolveProp(comp, "value", surface))
      const rawMax = Number(resolveProp(comp, "max", surface))
      const max = !Number.isNaN(rawMax) && rawMax > 0 ? rawMax : 100
      const value = Number.isNaN(rawVal) ? 0 : Math.max(0, Math.min(max, rawVal))
      const percent = Math.round((value / max) * 100)
      const hint = asString(resolveProp(comp, "hint", surface) ?? resolveProp(comp, "detail", surface))
      const showPercent = resolveProp(comp, "showPercent", surface) !== false
      const toneColor =
        resolveSemanticColor(asString(resolveProp(comp, "tone", surface)), theme) ?? theme.primary
      const barWidth = Math.max(18, Math.min(44, availableWidth - 18))
      const track = renderProgressTrack(percent, barWidth)

      return (
        <box flexDirection="column" width="100%" gap={0}>
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <text fg={theme.text}>{label || "Progress"}</text>
            <Show when={showPercent}>
              <text fg={theme.textMuted}>
                <b>{percent}%</b>
              </text>
            </Show>
          </box>
          <box flexDirection="row" gap={0}>
            <Show when={track.filled.length > 0}>
              <text fg={toneColor}>{track.filled}</text>
            </Show>
            <Show when={track.empty.length > 0}>
              <text fg={theme.borderSubtle}>{track.empty}</text>
            </Show>
          </box>
          <Show when={hint.length > 0}>
            <text fg={theme.textDim}>{hint}</text>
          </Show>
        </box>
      )
    }

    case "StatusBadge": {
      const label = asString(resolveProp(comp, "label", surface) ?? resolveProp(comp, "text", surface))
      if (!label) return null
      const detail = asString(resolveProp(comp, "detail", surface) ?? resolveProp(comp, "hint", surface))
      const toneColor =
        resolveSemanticColor(asString(resolveProp(comp, "tone", surface)), theme) ?? theme.textMuted

      return (
        <box flexDirection="row" gap={1}>
          <text fg={toneColor}>
            <b>● {label}</b>
          </text>
          <Show when={detail.length > 0}>
            <text fg={theme.textDim}>{detail}</text>
          </Show>
        </box>
      )
    }

    default:
      return undefined
  }
}

/** Calm single-band in-place terminal indicator shown while `<a2ui>` is streaming. */
export function TuiA2uiStreamingRow(props: { theme: ResolvedTheme; title?: string }) {
  return (
    <box
      flexDirection="row"
      justifyContent="space-between"
      width="100%"
      backgroundColor={props.theme.backgroundPanel}
      border={["left"]}
      borderColor={props.theme.accent}
      paddingLeft={2}
      paddingRight={2}
      gap={1}
    >
      <box flexDirection="row" gap={1}>
        <Spinner fg={props.theme.accent} />
        <text fg={props.theme.textMuted}>
          <b>{props.title || "Rendering interactive panel"}</b>
        </text>
      </box>
      <text fg={props.theme.textDim}>streaming…</text>
    </box>
  )
}

/** Compact 1-line summary bar for historical (`archived`/`submitted`/`expired`) surfaces. */
export function TuiA2uiCollapsedBar(props: {
  theme: ResolvedTheme
  surface: A2uiSurfaceState
  badge: { text: string; fg: string } | null
}) {
  const hint = () => buildCollapsedA2uiHint(props.surface)
  return (
    <box
      flexDirection="row"
      justifyContent="space-between"
      width="100%"
      backgroundColor={props.theme.backgroundPanel}
      border={["left"]}
      borderColor={props.theme.borderSubtle}
      paddingLeft={2}
      paddingRight={2}
      gap={1}
    >
      <box flexDirection="row" gap={1}>
        <text fg={props.theme.textDim}>▸</text>
        <text fg={props.theme.textMuted}>
          <b>{props.surface.title || props.surface.surfaceId}</b>
        </text>
        <Show when={hint().length > 0}>
          <text fg={props.theme.textDim}>· {hint()}</text>
        </Show>
      </box>
      <box flexDirection="row" gap={2}>
        <Show when={props.badge}>{(b) => <text fg={b().fg}>{b().text}</text>}</Show>
        <text fg={props.theme.textDim}>[ctrl+o expand]</text>
      </box>
    </box>
  )
}

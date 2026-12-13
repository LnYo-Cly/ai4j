import type { SyntaxStyle } from "@opentui/core"
import { For, Show } from "solid-js"
import type { A2uiComponent, A2uiSurfaceState } from "../client/a2uiTypes.js"
import { resolveDynamicValue } from "../lib/a2uiStore.js"
import {
  countUnifiedDiffStats,
  formatChartNumber,
  inferDiffFiletype,
  isComponentDisabled,
  normalizeChartModel,
  renderUnicodeBar,
  renderUnicodeSparkline,
  resolveDiffPatch,
} from "../lib/a2uiDataHelpers.js"
import { stringDisplayWidth } from "../lib/displayWidth.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { padCellDisplay } from "./TuiA2uiDataWidgets.js"

export interface TuiRichWidgetOptions {
  diffView?: "unified" | "split"
  syntaxStyle?: SyntaxStyle
  buttonNumberById?: Map<string, number>
}

const BAR_GLYPHS = ["█", "▓", "▒", "░"]

function resolveChartTone(tone: string | undefined, idx: number, theme: ResolvedTheme): string {
  switch ((tone || "").trim().toLowerCase()) {
    case "success":
    case "ok":
      return theme.success
    case "warning":
    case "warn":
      return theme.warning
    case "error":
    case "danger":
      return theme.error
    case "info":
      return theme.info
    case "accent":
      return theme.accent
    default: {
      const palette = [theme.primary, theme.accent, theme.success, theme.warning, theme.info]
      return palette[idx % palette.length]
    }
  }
}

function renderFallbackDiffLines(patch: string, theme: ResolvedTheme) {
  const lines = patch.replace(/\r/g, "").split("\n")
  return (
    <box flexDirection="column" width="100%" gap={0}>
      <For each={lines}>
        {(line) => {
          const fg = line.startsWith("+++") || line.startsWith("---")
            ? theme.textDim
            : line.startsWith("@@")
              ? theme.accent
              : line.startsWith("+")
                ? theme.diffAddedSign
                : line.startsWith("-")
                  ? theme.diffRemovedSign
                  : theme.textMuted
          return <text fg={fg}>{line}</text>
        }}
      </For>
    </box>
  )
}

/**
 * Native OpenTUI renderers for Wave 2 Studio rich primitives:
 * - `Chart`: Unicode horizontal bars (`█`/`▓`) and block sparklines (`▁▂▃▄▅▆▇█`), clean down to 80 cols.
 * - `DiffView`: Native OpenTUI `<diff>` (`unified`/`split` toggle via Ctrl+D) + numbered `@call` actions.
 */
export function renderTuiRichWidget(
  comp: A2uiComponent,
  surface: A2uiSurfaceState,
  theme: ResolvedTheme,
  availableWidth: number,
  opts: TuiRichWidgetOptions = {},
): any | undefined {
  const dm = surface.dataModel

  if (comp.component === "Chart") {
    const model = normalizeChartModel(comp, dm)
    if (!model) return null
    const refLine = model.referenceLine
    const refLabel = refLine
      ? `${refLine.label ? `${refLine.label} = ` : ""}${formatChartNumber(refLine.value, model.yUnit)}`
      : ""

    if (model.chartType === "bar") {
      const allNums = model.series.flatMap((s) => s.data)
      if (refLine) allNums.push(refLine.value)
      const maxVal = Math.max(1e-6, ...allNums)
      const labelWidth = Math.min(
        16,
        Math.max(6, ...model.labels.map((l) => stringDisplayWidth(l))),
      )
      const barWidth = Math.max(10, Math.min(34, availableWidth - labelWidth - 22))
      const multi = model.series.length > 1

      return (
        <box flexDirection="column" width="100%" gap={0}>
          <Show when={model.title.length > 0 || refLabel.length > 0}>
            <box flexDirection="row" justifyContent="space-between" width="100%">
              <text fg={theme.text}>
                <b>{model.title || "Chart"}</b>
              </text>
              <Show when={refLabel.length > 0}>
                <text fg={theme.warning}>┄ {refLabel}</text>
              </Show>
            </box>
          </Show>
          <Show when={multi}>
            <box flexDirection="row" gap={2} flexWrap="wrap">
              <For each={model.series}>
                {(s, sIdx) => (
                  <text fg={resolveChartTone(s.tone, sIdx(), theme)}>
                    {BAR_GLYPHS[sIdx() % BAR_GLYPHS.length]} {s.name}
                  </text>
                )}
              </For>
            </box>
          </Show>
          <For each={model.labels}>
            {(lbl, lIdx) => (
              <For each={model.series}>
                {(s, sIdx) => {
                  const val = s.data[lIdx()] ?? 0
                  const glyph = BAR_GLYPHS[sIdx() % BAR_GLYPHS.length]
                  const bar = renderUnicodeBar(val, maxVal, barWidth, glyph)
                  const color = resolveChartTone(s.tone, sIdx(), theme)
                  const rowLabel = sIdx() === 0 ? lbl : ""
                  return (
                    <box flexDirection="row" gap={1} width="100%">
                      <text fg={theme.textDim}>{padCellDisplay(rowLabel, labelWidth, "left")}</text>
                      <text fg={color}>{bar || "▏"}</text>
                      <text fg={theme.textMuted}>{formatChartNumber(val, model.yUnit)}</text>
                    </box>
                  )
                }}
              </For>
            )}
          </For>
        </box>
      )
    }

    // line / area / sparkline -> crisp Unicode block sparklines per series
    const nameWidth = Math.min(
      14,
      Math.max(6, ...model.series.map((s) => stringDisplayWidth(s.name))),
    )
    const sparkWidth = Math.max(10, Math.min(30, availableWidth - nameWidth - 28))
    const axisCaption =
      model.labels.length >= 2
        ? model.labels.join(" · ").length <= Math.max(24, availableWidth - 14)
          ? model.labels.join(" · ")
          : `${model.labels[0]} → ${model.labels[model.labels.length - 1]} (${model.labels.length} pts)`
        : model.labels[0] || ""

    return (
      <box flexDirection="column" width="100%" gap={0}>
        <Show when={model.title.length > 0 || refLabel.length > 0}>
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <text fg={theme.text}>
              <b>{model.title || "Chart"}</b>
            </text>
            <Show when={refLabel.length > 0}>
              <text fg={theme.warning}>┄ {refLabel}</text>
            </Show>
          </box>
        </Show>
        <For each={model.series}>
          {(s, sIdx) => {
            const color = resolveChartTone(s.tone, sIdx(), theme)
            const spark = renderUnicodeSparkline(s.data, sparkWidth)
            const min = Math.min(...s.data)
            const max = Math.max(...s.data)
            const latest = s.data[s.data.length - 1] ?? 0
            return (
              <box flexDirection="row" gap={1} width="100%">
                <text fg={color}>●</text>
                <text fg={theme.textMuted}>{padCellDisplay(s.name, nameWidth, "left")}</text>
                <text fg={color}>{spark}</text>
                <text fg={theme.text}>
                  <b>{formatChartNumber(latest, model.yUnit)}</b>
                </text>
                <text fg={theme.textDim}>
                  ({formatChartNumber(min, model.yUnit)}..{formatChartNumber(max, model.yUnit)})
                </text>
              </box>
            )
          }}
        </For>
        <Show when={axisCaption.length > 0}>
          <text fg={theme.textDim}>{axisCaption}</text>
        </Show>
      </box>
    )
  }

  if (comp.component === "DiffView") {
    const { filePath, patch } = resolveDiffPatch(comp, dm)
    const stats = countUnifiedDiffStats(patch)
    const diffView = opts.diffView ?? "unified"
    const explicitLang = typeof comp.language === "string" ? comp.language : undefined
    const filetype = inferDiffFiletype(filePath, explicitLang)
    const rawActions = Array.isArray(comp.actions) ? comp.actions : []
    const disabled = surface.state !== "active" || isComponentDisabled(comp, dm)

    return (
      <box flexDirection="column" width="100%" gap={0}>
        <box flexDirection="row" justifyContent="space-between" width="100%">
          <box flexDirection="row" gap={1}>
            <text fg={theme.text}>
              <b>{filePath}</b>
            </text>
            <text fg={theme.success}>+{stats.added}</text>
            <text fg={theme.error}>-{stats.removed}</text>
          </box>
          <text fg={theme.textDim}>[{diffView} · ctrl+d]</text>
        </box>

        <Show when={patch.length > 0} fallback={<text fg={theme.textDim}>No diff changes</text>}>
          <Show
            when={opts.syntaxStyle}
            fallback={renderFallbackDiffLines(patch, theme)}
          >
            {(style) => (
              <diff
                diff={patch}
                view={diffView}
                filetype={filetype}
                syntaxStyle={style()}
                showLineNumbers={true}
                wrapMode="word"
                fg={theme.text}
                addedBg={theme.diffAddedBg}
                removedBg={theme.diffRemovedBg}
                contextBg={theme.diffContextBg}
                addedSignColor={theme.diffAddedSign}
                removedSignColor={theme.diffRemovedSign}
                lineNumberFg={theme.textDim}
                width="100%"
              />
            )}
          </Show>
        </Show>

        <Show when={rawActions.length > 0}>
          <box flexDirection="row" gap={2} flexWrap="wrap" marginTop={0}>
            <For each={rawActions}>
              {(act, idx) => {
                const rec = act && typeof act === "object" ? (act as Record<string, unknown>) : null
                const label = String(resolveDynamicValue(rec?.label ?? "Action", dm) ?? "Action")
                const variant = String(rec?.variant ?? "primary").toLowerCase()
                const actionKey = `${comp.id}:action:${idx()}`
                const num = opts.buttonNumberById?.get(actionKey)
                const prefix = num !== undefined ? `[${num}] ` : ""
                const fg = disabled
                  ? theme.textDim
                  : variant === "danger" || variant === "destructive"
                    ? theme.error
                    : variant === "primary"
                      ? theme.primary
                      : theme.textMuted
                return (
                  <text fg={fg}>
                    {!disabled && variant === "primary" ? <b>{`${prefix}${label}`}</b> : `${prefix}${label}`}
                  </text>
                )
              }}
            </For>
          </box>
        </Show>
      </box>
    )
  }

  return undefined
}

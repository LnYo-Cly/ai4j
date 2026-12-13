import type { SyntaxStyle } from "@opentui/core"
import { useTerminalDimensions } from "@opentui/solid"
import { For, Show, createMemo } from "solid-js"
import type { A2uiComponent, A2uiSurfaceState } from "../client/a2uiTypes.js"
import type { A2uiFocusState } from "../lib/a2uiFocusState.js"
import {
  collectActiveActionButtons,
  findDuplicateLeadingTitleId,
  isPathDirective,
  isSafeA2uiUrl,
  normalizeChoiceOptions,
  normalizePointer,
  resolveDynamicValue,
  resolvePointer,
  resolveSurfaceEffectiveRootId,
} from "../lib/a2uiStore.js"
import { isComponentDisabled, isComponentVisible } from "../lib/a2uiDataHelpers.js"
import type { ResolvedTheme } from "../theme/themes.js"
import {
  TuiA2uiCollapsedBar,
  TuiA2uiStreamingRow,
  renderTuiDataWidget,
} from "./TuiA2uiDataWidgets.js"
import { renderTuiRichWidget } from "./TuiA2uiRichWidgets.js"

export interface TuiA2uiSurfaceProps {
  theme: ResolvedTheme
  surface: A2uiSurfaceState
  compact?: boolean
  expanded?: boolean
  diffView?: "unified" | "split"
  syntaxStyle?: SyntaxStyle
  focusState?: A2uiFocusState | null
}

const ICON_GLYPHS: Record<string, string> = {
  check: "✓",
  success: "✓",
  warning: "▲",
  alert: "▲",
  error: "✗",
  info: "ℹ",
  sparkles: "✦",
  search: "⌕",
  code: "</>",
  file: "▪",
  link: "↗",
}

function resolveToneColor(tone: string | undefined, theme: ResolvedTheme): string | null {
  switch ((tone || "").toLowerCase()) {
    case "success":
    case "ok":
      return theme.success
    case "warning":
    case "warn":
      return theme.warning
    case "error":
    case "danger":
      return theme.error
    case "accent":
      return theme.accent
    case "info":
      return theme.info
    default:
      return null
  }
}

export function renderSliderBar(val: number, min: number, max: number, width = 14): string {
  const span = Math.max(1e-6, max - min)
  const ratio = Math.max(0, Math.min(1, (val - min) / span))
  const pos = Math.round(ratio * (width - 1))
  let out = ""
  for (let i = 0; i < width; i++) {
    if (i === pos) out += "●"
    else if (i < pos) out += "━"
    else out += "─"
  }
  return out
}

function lifecycleLabel(surface: A2uiSurfaceState, theme: ResolvedTheme): { text: string; fg: string } | null {
  if (surface.state === "active") {
    return surface.blocking ? { text: "● Awaiting Input", fg: theme.accent } : null
  }
  if (surface.state === "submitted") return { text: "✓ Submitted", fg: theme.success }
  if (surface.state === "expired") return { text: "Expired", fg: theme.warning }
  if (surface.state === "archived") return { text: "Archived", fg: theme.textDim }
  return null
}

/**
 * Editorial, borderless-left-accent terminal renderer for A2UI v1.0 surfaces.
 * Avoids card-in-card nesting, omits developer protocol tags, aligns metric rows
 * into hairline-separated columns, and respects semantic `tone` tokens.
 */
export function TuiA2uiSurface(props: TuiA2uiSurfaceProps) {
  const dims = useTerminalDimensions()
  const wideEnoughForGrid = () => dims().width >= 72
  const duplicateTitleId = createMemo(() => findDuplicateLeadingTitleId(props.surface))
  const activeButtons = createMemo(() => collectActiveActionButtons(props.surface))
  const buttonNumberById = createMemo(() => {
    const map = new Map<string, number>()
    for (const btn of activeButtons()) map.set(btn.componentId, btn.index)
    return map
  })

  const resolveText = (raw: unknown): string => {
    const v = resolveDynamicValue(raw, props.surface.dataModel)
    if (v === undefined || v === null) return ""
    return String(v)
  }

  const resolveFieldValue = (comp: A2uiComponent): unknown => {
    if (isPathDirective(comp.value)) {
      return resolvePointer(props.surface.dataModel, comp.value["@path"])
    }
    return resolveDynamicValue(comp.value, props.surface.dataModel)
  }

  const renderMetricItem = (comp: A2uiComponent, colIdx: number, inGrid: boolean) => {
    const label = resolveText(comp.label)
    const value = resolveText(comp.value)
    const hint = resolveText(comp.hint ?? comp.detail)
    const toneColor = resolveToneColor(typeof comp.tone === "string" ? comp.tone : undefined, props.theme)
    return (
      <box
        flexDirection="column"
        flexGrow={inGrid ? 1 : 0}
        flexShrink={1}
        border={inGrid && colIdx > 0 ? ["left"] : undefined}
        borderColor={props.theme.borderSubtle}
        paddingLeft={inGrid && colIdx > 0 ? 2 : 0}
        paddingRight={inGrid ? 1 : 0}
        gap={0}
      >
        <box flexDirection="row" gap={1}>
          <Show when={toneColor !== null}>
            <text fg={toneColor!}>●</text>
          </Show>
          <text fg={props.theme.textDim}>{label}</text>
        </box>
        <text fg={props.theme.text}>
          <b>{value || "—"}</b>
        </text>
        <Show when={hint.length > 0}>
          <text fg={toneColor ?? props.theme.textMuted}>{hint}</text>
        </Show>
      </box>
    )
  }

  const renderNode = (id: string, depth: number): any => {
    if (depth > 14 || id === duplicateTitleId()) return null
    const comp = props.surface.components[id]
    if (!comp || !isComponentVisible(comp, props.surface.dataModel)) return null
    const dataWidget = renderTuiDataWidget(comp, props.surface, props.theme, dims().width, props.focusState)
    if (dataWidget !== undefined) return dataWidget
    const richWidget = renderTuiRichWidget(comp, props.surface, props.theme, dims().width, {
      diffView: props.diffView,
      syntaxStyle: props.syntaxStyle,
      buttonNumberById: buttonNumberById(),
    })
    if (richWidget !== undefined) return richWidget
    const dm = props.surface.dataModel

    switch (comp.component) {
      case "Card": {
        const kids = typeof comp.child === "string" ? [comp.child] : (comp.children ?? [])
        return (
          <box
            flexDirection="column"
            width="100%"
            border={["left"]}
            borderColor={props.theme.borderSubtle}
            paddingLeft={2}
            gap={1}
          >
            <For each={kids}>{(cid) => renderNode(cid, depth + 1)}</For>
          </box>
        )
      }

      case "Column": {
        const kids = typeof comp.child === "string" ? [comp.child] : (comp.children ?? [])
        const gap = comp.gap === "xs" || comp.gap === "none" ? 0 : 1
        return (
          <box flexDirection="column" width="100%" gap={gap}>
            <For each={kids}>{(cid) => renderNode(cid, depth + 1)}</For>
          </box>
        )
      }

      case "Row": {
        const kids = (typeof comp.child === "string" ? [comp.child] : (comp.children ?? [])).filter(
          (cid) => Boolean(props.surface.components[cid]),
        )
        const allMetrics =
          kids.length >= 2 &&
          kids.every((cid) => props.surface.components[cid]?.component === "KeyValueMetric")
        if (allMetrics) {
          const useRow = wideEnoughForGrid() && kids.length <= 4
          return (
            <box
              flexDirection={useRow ? "row" : "column"}
              width="100%"
              gap={useRow ? 0 : 1}
            >
              <For each={kids}>
                {(cid, idx) => renderMetricItem(props.surface.components[cid], idx(), useRow)}
              </For>
            </box>
          )
        }
        return (
          <box flexDirection="row" width="100%" gap={2} flexWrap="wrap">
            <For each={kids}>{(cid) => renderNode(cid, depth + 1)}</For>
          </box>
        )
      }

      case "Text": {
        const text = resolveText(comp.text ?? comp.value)
        if (!text) return null
        const variant = String(comp.variant ?? "body").toLowerCase()
        if (variant === "h1" || variant === "h2" || variant === "h3") {
          return (
            <text fg={props.theme.text}>
              <b>{text}</b>
            </text>
          )
        }
        if (variant === "caption" || variant === "muted") {
          return <text fg={props.theme.textDim}>{text}</text>
        }
        if (variant === "code") {
          return <text fg={props.theme.syntaxFunction}>{text}</text>
        }
        return <text fg={props.theme.text}>{text}</text>
      }

      case "Divider": {
        const lineLen = Math.max(24, Math.min(72, dims().width - 18))
        return <text fg={props.theme.borderSubtle}>{"─".repeat(lineLen)}</text>
      }

      case "List": {
        const kids = comp.children ?? []
        return (
          <box flexDirection="column" width="100%" gap={0}>
            <For each={kids}>
              {(cid) => (
                <box flexDirection="row" gap={1} width="100%">
                  <text fg={props.theme.textDim}>•</text>
                  <box flexDirection="column" flexGrow={1}>
                    {renderNode(cid, depth + 1)}
                  </box>
                </box>
              )}
            </For>
          </box>
        )
      }

      case "Tabs": {
        const rawTabs = Array.isArray(comp.tabs) ? comp.tabs : []
        const tabs = rawTabs
          .filter((t): t is Record<string, unknown> => Boolean(t && typeof t === "object"))
          .map((t, i) => ({
            title: resolveText(t.title ?? t.label ?? `Tab ${i + 1}`),
            child: typeof t.child === "string" ? t.child : "",
          }))
        if (tabs.length === 0) return null
        return (
          <box flexDirection="column" width="100%" gap={1}>
            <box flexDirection="row" gap={2}>
              <For each={tabs}>
                {(t, idx) => (
                  <text fg={idx() === 0 ? props.theme.primary : props.theme.textDim}>
                    {idx() === 0 ? <b>{t.title}</b> : t.title}
                  </text>
                )}
              </For>
            </box>
            <Show when={tabs[0].child}>{renderNode(tabs[0].child, depth + 1)}</Show>
          </box>
        )
      }

      case "Icon": {
        const name = resolveText(comp.name ?? comp.icon).toLowerCase()
        const glyph = ICON_GLYPHS[name] ?? "▪"
        return <text fg={props.theme.primary}>{glyph}</text>
      }

      case "Image":
      case "Video":
      case "AudioPlayer": {
        const url = resolveText(comp.url ?? comp.src)
        const alt = resolveText(comp.alt ?? comp.title ?? comp.component)
        if (!isSafeA2uiUrl(url)) {
          return <text fg={props.theme.textDim}>[{comp.component.toLowerCase()} blocked: unsafe URL]</text>
        }
        return (
          <text fg={props.theme.textMuted}>
            [{comp.component.toLowerCase()}] {alt ? `${alt} · ` : ""}{url}
          </text>
        )
      }

      case "Modal": {
        const title = resolveText(comp.title)
        const childId = typeof comp.child === "string" ? comp.child : comp.children?.[0]
        return (
          <box
            flexDirection="column"
            width="100%"
            border={["left"]}
            borderColor={props.theme.accent}
            paddingLeft={2}
            gap={1}
          >
            <Show when={title.length > 0}>
              <text fg={props.theme.accent}>
                <b>{title}</b>
              </text>
            </Show>
            <Show when={childId}>{renderNode(childId!, depth + 1)}</Show>
          </box>
        )
      }

      case "KeyValueMetric":
        return renderMetricItem(comp, 0, false)

      case "RagCitationCard": {
        const title = resolveText(comp.sourceTitle ?? comp.title ?? "Citation")
        const snippet = resolveText(comp.snippet ?? comp.excerpt)
        const cid = resolveText(comp.citationId)
        const scoreRaw = resolveDynamicValue(comp.score, dm)
        const score = typeof scoreRaw === "number" ? ` · ${scoreRaw.toFixed(2)}` : ""
        return (
          <box
            flexDirection="column"
            width="100%"
            border={["left"]}
            borderColor={props.theme.info}
            paddingLeft={2}
            gap={0}
          >
            <box flexDirection="row" gap={1}>
              <Show when={cid.length > 0}>
                <text fg={props.theme.info}>
                  <b>[{cid}]</b>
                </text>
              </Show>
              <text fg={props.theme.text}>
                <b>{title}</b>
              </text>
              <Show when={score.length > 0}>
                <text fg={props.theme.textDim}>{score}</text>
              </Show>
            </box>
            <Show when={snippet.length > 0}>
              <text fg={props.theme.textMuted}>{snippet}</text>
            </Show>
          </box>
        )
      }

      case "FormStatusBanner": {
        const msg = resolveText(comp.message ?? comp.text)
        const tone = resolveToneColor(typeof comp.tone === "string" ? comp.tone : "info", props.theme) ?? props.theme.info
        return (
          <box
            flexDirection="row"
            width="100%"
            border={["left"]}
            borderColor={tone}
            paddingLeft={2}
            gap={1}
          >
            <text fg={tone}>●</text>
            <text fg={props.theme.text}>{msg}</text>
          </box>
        )
      }

      case "CodePreviewCard": {
        const title = resolveText(comp.title ?? comp.path ?? "Snippet")
        const lang = resolveText(comp.language)
        const code = resolveText(comp.code)
        return (
          <box
            flexDirection="column"
            width="100%"
            backgroundColor={props.theme.backgroundElement}
            border={["left"]}
            borderColor={props.theme.border}
            paddingLeft={2}
            paddingRight={2}
            gap={0}
          >
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.text}>
                <b>{title}</b>
              </text>
              <Show when={lang.length > 0}>
                <text fg={props.theme.textDim}>({lang})</text>
              </Show>
            </box>
            <text fg={props.theme.textMuted}>{code}</text>
          </box>
        )
      }

      case "TextField":
      case "DateTimeInput": {
        const label = resolveText(comp.label)
        const val = String(resolveFieldValue(comp) ?? "")
        const placeholder = resolveText(comp.placeholder)
        const path = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : ""
        const err = path ? props.surface.validationErrors[path] : undefined
        return (
          <box flexDirection="column" gap={0}>
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.textDim}>{label || "Input"}:</text>
              <text fg={val ? props.theme.text : props.theme.textDim}>
                {val || placeholder || "—"}
              </text>
            </box>
            <Show when={err}>
              <text fg={props.theme.error}>✗ {err}</text>
            </Show>
          </box>
        )
      }

      case "ChoicePicker": {
        const label = resolveText(comp.label)
        const opts = normalizeChoiceOptions(resolveDynamicValue(comp.options, dm))
        const rawVal = resolveFieldValue(comp)
        const selectedSet = new Set(
          Array.isArray(rawVal)
            ? rawVal.map(String)
            : rawVal !== undefined && rawVal !== null
              ? [String(rawVal)]
              : [],
        )
        return (
          <box flexDirection="row" gap={1} flexWrap="wrap">
            <Show when={label.length > 0}>
              <text fg={props.theme.textDim}>{label}:</text>
            </Show>
            <For each={opts}>
              {(opt) => {
                const on = selectedSet.has(opt.value)
                return (
                  <text fg={on ? props.theme.primary : props.theme.textDim}>
                    {on ? <b>● {opt.label}</b> : `○ ${opt.label}`}
                  </text>
                )
              }}
            </For>
          </box>
        )
      }

      case "CheckBox": {
        const label = resolveText(comp.label)
        const checked = Boolean(resolveFieldValue(comp))
        return (
          <box flexDirection="row" gap={1}>
            <text fg={checked ? props.theme.primary : props.theme.textDim}>
              {checked ? "[✓]" : "[ ]"}
            </text>
            <text fg={props.theme.text}>{label}</text>
          </box>
        )
      }

      case "Slider": {
        const label = resolveText(comp.label)
        const min = typeof comp.min === "number" ? comp.min : 0
        const max = typeof comp.max === "number" ? comp.max : 100
        const raw = Number(resolveFieldValue(comp))
        const val = Number.isNaN(raw) ? min : raw
        return (
          <box flexDirection="row" gap={1}>
            <Show when={label.length > 0}>
              <text fg={props.theme.textDim}>{label}:</text>
            </Show>
            <text fg={props.theme.primary}>{renderSliderBar(val, min, max)}</text>
            <text fg={props.theme.text}>
              <b>{val}</b>
            </text>
            <text fg={props.theme.textDim}>
              ({min}..{max})
            </text>
          </box>
        )
      }

      case "Button": {
        const label = resolveText(comp.label ?? comp.text ?? "Action")
        const variant = String(comp.variant ?? "primary").toLowerCase()
        const num = buttonNumberById().get(comp.id)
        const isActive = props.surface.state === "active" && !isComponentDisabled(comp, dm)
        const fg = !isActive
          ? props.theme.textDim
          : variant === "danger" || variant === "destructive"
            ? props.theme.error
            : variant === "primary"
              ? props.theme.primary
              : props.theme.textMuted
        const prefix = num !== undefined ? `[${num}] ` : ""
        return (
          <text fg={fg}>
            {variant === "primary" && isActive ? <b>{`${prefix}${label}`}</b> : `${prefix}${label}`}
          </text>
        )
      }

      default:
        return null
    }
  }

  const badge = () => lifecycleLabel(props.surface, props.theme)
  const effectiveRoot = () => resolveSurfaceEffectiveRootId(props.surface)
  const isStreaming = () => props.surface.state === "streaming"
  const isCollapsed = () =>
    props.surface.state !== "active" &&
    props.surface.state !== "streaming" &&
    !props.expanded &&
    props.focusState?.surfaceId !== props.surface.surfaceId
  const hasHeader = () => Boolean(props.surface.title?.trim() || badge())
  const hasTable = () =>
    Object.values(props.surface.components).some((c) => c?.component === "DataTable")
  const showInlineActionHint = () =>
    !props.surface.blocking && props.surface.state === "active" && (activeButtons().length > 0 || hasTable())

  return (
    <Show
      when={!isStreaming()}
      fallback={<TuiA2uiStreamingRow theme={props.theme} title={props.surface.title} />}
    >
      <Show
        when={!isCollapsed()}
        fallback={<TuiA2uiCollapsedBar theme={props.theme} surface={props.surface} badge={badge()} />}
      >
        <box
          flexDirection="column"
          width="100%"
          backgroundColor={props.theme.backgroundPanel}
          border={["left"]}
          borderColor={props.surface.blocking ? props.theme.accent : props.theme.border}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={props.compact ? 0 : 1}
          paddingBottom={props.compact ? 0 : 1}
          gap={1}
        >
          <Show when={hasHeader()}>
            <box flexDirection="row" justifyContent="space-between" width="100%">
              <text fg={props.theme.text}>
                <b>{props.surface.title || ""}</b>
              </text>
              <Show when={badge()}>
                {(b) => <text fg={b().fg}>{b().text}</text>}
              </Show>
            </box>
          </Show>

          {renderNode(effectiveRoot(), 0)}

          <Show when={showInlineActionHint()}>
            <text fg={props.theme.textDim}>
              {activeButtons().length > 0
                ? `Run /a2ui ${activeButtons().length === 1 ? "1" : `1..${activeButtons().length}`} to trigger · /a2ui focus · /a2ui copy`
                : "/a2ui focus · /a2ui copy"}
            </text>
          </Show>
        </box>
      </Show>
    </Show>
  )
}

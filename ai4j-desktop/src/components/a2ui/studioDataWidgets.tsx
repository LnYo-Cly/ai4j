import type { ReactNode } from "react"
import type { A2uiComponent } from "@/a2ui/types"
import type { A2uiRenderContext } from "@/components/a2ui/basicCatalog"
import { StudioChartWidget } from "@/components/a2ui/studioChartWidget"
import { StudioDiffWidget } from "@/components/a2ui/studioDiffWidget"
import { StudioDataTableWidget } from "@/components/a2ui/studioTableWidget"
import { resolveDynamicValue } from "@/lib/a2uiStore"
import { cn } from "@/lib/utils"

interface SemanticToneStyle {
  toneKey: string
  dotClass: string
  pillClass: string
  barClass: string
  textClass: string
}

function asString(val: unknown, fallback = ""): string {
  if (val === undefined || val === null) return fallback
  if (Array.isArray(val)) {
    return val
      .map((item) => asString(item))
      .filter(Boolean)
      .join(", ")
  }
  return String(val)
}

function resolveProp(comp: A2uiComponent, key: string, ctx: A2uiRenderContext): unknown {
  return resolveDynamicValue(comp[key], ctx.surface.dataModel)
}

export function resolveSemanticTone(toneRaw: string): SemanticToneStyle {
  const tone = toneRaw.trim().toLowerCase()
  if (tone === "success" || tone === "positive" || tone === "ok" || tone === "pass") {
    return {
      toneKey: "success",
      dotClass: "bg-[var(--ai4j-success)]",
      pillClass: "bg-[var(--ai4j-diff-added-bg)] text-[var(--ai4j-success)]",
      barClass: "bg-[var(--ai4j-success)]",
      textClass: "text-[var(--ai4j-success)]",
    }
  }
  if (tone === "warning" || tone === "warn" || tone === "pending") {
    return {
      toneKey: "warning",
      dotClass: "bg-[var(--ai4j-warning)]",
      pillClass: "bg-amber-500/12 text-[var(--ai4j-warning)]",
      barClass: "bg-[var(--ai4j-warning)]",
      textClass: "text-[var(--ai4j-warning)]",
    }
  }
  if (tone === "error" || tone === "danger" || tone === "negative" || tone === "fail" || tone === "failed") {
    return {
      toneKey: "error",
      dotClass: "bg-[var(--ai4j-danger)]",
      pillClass: "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]",
      barClass: "bg-[var(--ai4j-danger)]",
      textClass: "text-[var(--ai4j-danger)]",
    }
  }
  if (tone === "accent" || tone === "info") {
    return {
      toneKey: "info",
      dotClass: "bg-[var(--ai4j-accent)]",
      pillClass: "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]",
      barClass: "bg-[var(--ai4j-accent)]",
      textClass: "text-[var(--ai4j-accent)]",
    }
  }
  return {
    toneKey: "neutral",
    dotClass: "bg-[var(--ai4j-text-dim)]",
    pillClass: "bg-[var(--ai4j-alpha-subtle)] text-[var(--ai4j-text-secondary)]",
    barClass: "bg-[var(--ai4j-accent)]",
    textClass: "text-[var(--ai4j-text-secondary)]",
  }
}

function formatCompactNumber(num: number): string {
  return Math.abs(num - Math.round(num)) < 0.0001 ? String(Math.round(num)) : num.toFixed(1)
}

/**
 * Renders the Studio data & rich visualization primitives
 * (`DataTable`, `Chart`, `DiffView`, `ProgressBar`, `StatusBadge`)
 * in a flat, hairline editorial style without card-in-card stacking.
 */
export function renderStudioDataWidget(
  comp: A2uiComponent,
  ctx: A2uiRenderContext,
): ReactNode | undefined {
  switch (comp.component) {
    case "DataTable":
      return <StudioDataTableWidget comp={comp} ctx={ctx} />

    case "Chart":
      return <StudioChartWidget comp={comp} ctx={ctx} />

    case "DiffView":
      return <StudioDiffWidget comp={comp} ctx={ctx} />

    case "ProgressBar": {
      const label = asString(resolveProp(comp, "label", ctx)).trim()
      const rawVal = Number(resolveProp(comp, "value", ctx))
      const rawMax = Number(resolveProp(comp, "max", ctx))
      const value = Number.isFinite(rawVal) ? rawVal : 0
      const max = Number.isFinite(rawMax) && rawMax > 0 ? rawMax : 100
      const pct = Math.max(0, Math.min(100, (value / max) * 100))
      const toneRaw = asString(resolveProp(comp, "tone", ctx))
      const hint = asString(resolveProp(comp, "hint", ctx)).trim()
      const tone = resolveSemanticTone(toneRaw || "info")
      const showFraction = Math.abs(max - 100) > 0.0001

      return (
        <div data-a2ui-progress-tone={tone.toneKey} className="space-y-1.5 py-0.5">
          <div className="flex items-baseline justify-between gap-3">
            <span className="truncate text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
              {label || "Progress"}
            </span>
            <div className="flex shrink-0 items-baseline gap-1.5 font-mono tabular-nums">
              <span className="text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                {Math.round(pct)}%
              </span>
              {showFraction && (
                <span className="text-[11px] text-[var(--ai4j-text-muted)]">
                  {formatCompactNumber(value)}/{formatCompactNumber(max)}
                </span>
              )}
            </div>
          </div>
          <div
            role="progressbar"
            aria-label={label || "Progress"}
            aria-valuenow={value}
            aria-valuemin={0}
            aria-valuemax={max}
            className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--ai4j-alpha-soft)]"
          >
            <div
              className={cn("h-full rounded-full transition-[width] duration-300 ease-out", tone.barClass)}
              style={{ width: `${pct}%` }}
            />
          </div>
          {hint && (
            <div className="text-[11px] leading-snug text-[var(--ai4j-text-muted)]">{hint}</div>
          )}
        </div>
      )
    }

    case "StatusBadge": {
      const label = asString(resolveProp(comp, "label", ctx)).trim()
      if (!label) return null
      const toneRaw = asString(resolveProp(comp, "tone", ctx))
      const detail = asString(resolveProp(comp, "detail", ctx)).trim()
      const tone = resolveSemanticTone(toneRaw)

      return (
        <span
          data-a2ui-status-tone={tone.toneKey}
          className="inline-flex flex-wrap items-center gap-2 py-0.5"
        >
          <span
            className={cn(
              "inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-[11px] font-medium leading-tight",
              tone.pillClass,
            )}
          >
            <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", tone.dotClass)} />
            <span>{label}</span>
          </span>
          {detail && (
            <span className="text-[12px] leading-snug text-[var(--ai4j-text-muted)]">{detail}</span>
          )}
        </span>
      )
    }

    default:
      return undefined
  }
}

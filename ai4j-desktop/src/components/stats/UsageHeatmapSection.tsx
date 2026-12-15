import { CalendarDays } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { StatusPill } from "@/components/control-plane/controlPlanePrimitives"
import { SegmentedControl } from "@/components/ui/segmented-control"
import {
  computeCacheHitPercent,
  formatUsd,
  resolveTopModel,
  toLocalIsoDate,
} from "@/lib/usageStats"
import { cn, formatTokens } from "@/lib/utils"
import type { HeatmapDayItem, StatsHeatmapResponse } from "@/types"

export type HeatmapMetric = "tokens" | "cache" | "turns" | "cost"

export const HEATMAP_WEEKS = 53
export const HEATMAP_FETCH_DAYS = HEATMAP_WEEKS * 7

const SWATCHES: Record<0 | 1 | 2 | 3 | 4, string> = {
  0: "bg-[var(--ai4j-surface-2)]",
  1: "bg-[color-mix(in_srgb,var(--ai4j-accent)_22%,var(--ai4j-surface-2))]",
  2: "bg-[color-mix(in_srgb,var(--ai4j-accent)_45%,var(--ai4j-surface-2))]",
  3: "bg-[color-mix(in_srgb,var(--ai4j-accent)_72%,var(--ai4j-surface-2))]",
  4: "bg-[var(--ai4j-accent)]",
}

const metricVal = (d: HeatmapDayItem | null, m: HeatmapMetric) =>
  !d
    ? 0
    : m === "cache"
      ? d.cacheReadTokens || 0
      : m === "turns"
        ? d.turns || 0
        : m === "cost"
          ? d.estimatedCostUsd || 0
          : d.totalTokens || 0

const formatMetricVal = (val: number, m: HeatmapMetric) =>
  m === "turns" ? String(Math.round(val)) : m === "cost" ? formatUsd(val) : formatTokens(val)

const levelOf = (v: number, max: number): 0 | 1 | 2 | 3 | 4 =>
  !v || v <= 0 || max <= 0 ? 0 : v / max <= 0.2 ? 1 : v / max <= 0.45 ? 2 : v / max <= 0.75 ? 3 : 4

export function UsageHeatmapSection({
  data,
  hasCost,
  referenceDate,
}: {
  data: StatsHeatmapResponse
  hasCost: boolean
  referenceDate?: Date
}) {
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const [metric, setMetric] = useState<HeatmapMetric>("tokens")
  const [hovered, setHovered] = useState<{ date: string; item: HeatmapDayItem | null } | null>(null)
  const effectiveMetric: HeatmapMetric = !hasCost && metric === "cost" ? "tokens" : metric

  const { weeks, monthLabels, maxVal, peakVal, totalTokensWindow, activeDaysWindow } = useMemo(() => {
    const byDate = new Map<string, HeatmapDayItem>()
    for (const d of data.days ?? []) {
      if (d?.date) byDate.set(d.date, d)
    }
    for (const d of data.allDays ?? []) {
      if (d?.date) byDate.set(d.date, d)
    }
    const now = referenceDate ?? new Date()
    const today = new Date(now.getFullYear(), now.getMonth(), now.getDate())
    const startOffset = HEATMAP_WEEKS * 7 - 1 - (6 - today.getDay())
    const months: Array<{ weekIdx: number; label: string }> = []
    let lastMonth = -1
    let maxM = 0
    let sumTok = 0
    let activeDays = 0
    const grid = Array.from({ length: HEATMAP_WEEKS }, (_, w) =>
      Array.from({ length: 7 }, (_, d) => {
        const cur = new Date(today.getFullYear(), today.getMonth(), today.getDate() - startOffset + w * 7 + d)
        const iso = toLocalIsoDate(cur)
        const inFuture = cur.getTime() > today.getTime()
        const item = inFuture ? null : (byDate.get(iso) ?? null)
        maxM = Math.max(maxM, metricVal(item, effectiveMetric))
        if (item && ((item.totalTokens || 0) > 0 || (item.turns || 0) > 0)) {
          sumTok += item.totalTokens || 0
          activeDays += 1
        }
        if (d === 0 && cur.getMonth() !== lastMonth && !inFuture) {
          lastMonth = cur.getMonth()
          const label = isEn ? cur.toLocaleString("en-US", { month: "short" }) : `${lastMonth + 1}月`
          const prev = months[months.length - 1]
          if (prev && w - prev.weekIdx < 3) {
            months[months.length - 1] = { weekIdx: w, label }
          } else {
            months.push({ weekIdx: w, label })
          }
        }
        return { date: iso, inFuture, item }
      }),
    )
    const peak = maxM || (effectiveMetric === "tokens" ? data.peakTokens || 0 : 0)
    return {
      weeks: grid,
      monthLabels: months,
      maxVal: maxM,
      peakVal: peak,
      totalTokensWindow: sumTok,
      activeDaysWindow: activeDays,
    }
  }, [data, isEn, effectiveMetric, referenceDate])

  const hi = hovered?.item ?? null
  const hasHi = Boolean(hi && (hi.totalTokens > 0 || hi.turns > 0))
  const cacheHitPct = hi ? computeCacheHitPercent(hi.inputTokens || 0, hi.cacheReadTokens || 0) : 0
  const topModel = resolveTopModel(hi)
  const metricOptions = useMemo(
    () => [
      { value: "tokens" as const, label: t("statsView.heatmap.metricTokens") },
      { value: "cache" as const, label: t("statsView.heatmap.metricCache") },
      { value: "turns" as const, label: t("statsView.heatmap.metricTurns") },
      ...(hasCost ? [{ value: "cost" as const, label: t("statsView.heatmap.metricCost") }] : []),
    ],
    [hasCost, t],
  )

  return (
    <section data-testid="usage-heatmap-section" className="space-y-3 pt-1">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2">
          <CalendarDays className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
          <h3 className="text-sm font-medium text-[var(--ai4j-text-primary)]">{t("statsView.heatmap.title")}</h3>
          <StatusPill mono variant="blue">{t("statsView.heatmap.streakPill", { days: data.streakDays || 0 })}</StatusPill>
          <StatusPill mono>{t("statsView.heatmap.peakPill", { value: formatMetricVal(peakVal, effectiveMetric) })}</StatusPill>
        </div>
        <SegmentedControl<HeatmapMetric>
          size="xs"
          value={effectiveMetric}
          onValueChange={setMetric}
          testIdPrefix="usage-heatmap-metric"
          options={metricOptions}
        />
      </div>

      <div className="overflow-x-auto pb-1">
        <div className="inline-flex min-w-full flex-col gap-1.5">
          <div className="grid grid-cols-[20px_1fr] items-center gap-2">
            <div />
            <div className="relative h-4 text-xs text-[var(--ai4j-text-dim)]">
              {monthLabels.map((m) => (
                <span
                  key={`${m.weekIdx}-${m.label}`}
                  style={{ left: `${(m.weekIdx / HEATMAP_WEEKS) * 100}%` }}
                  className="absolute top-0 whitespace-nowrap"
                >
                  {m.label}
                </span>
              ))}
            </div>
          </div>
          <div className="grid grid-cols-[20px_1fr] items-start gap-2">
            <div className="grid grid-rows-7 gap-[2px] text-[11px] leading-[11px] text-[var(--ai4j-text-dim)] select-none">
              {["", isEn ? "Mon" : "一", "", isEn ? "Wed" : "三", "", isEn ? "Fri" : "五", ""].map((d, i) => (
                <span key={i}>{d}</span>
              ))}
            </div>
            <div
              data-testid="usage-heatmap-grid"
              data-weeks={HEATMAP_WEEKS}
              className="grid gap-[2px]"
              style={{ gridTemplateColumns: `repeat(${HEATMAP_WEEKS}, minmax(9px, 1fr))` }}
            >
              {weeks.map((col, wIdx) => (
                <div key={`w-${wIdx}`} className="grid grid-rows-7 gap-[2px]">
                  {col.map((cell) => (
                    <button
                      key={cell.date}
                      type="button"
                      disabled={cell.inFuture}
                      onMouseEnter={() => !cell.inFuture && setHovered({ date: cell.date, item: cell.item })}
                      onMouseLeave={() => setHovered((cur) => (cur?.date === cell.date ? null : cur))}
                      aria-label={cell.date}
                      className={cn(
                        "aspect-square w-full min-w-[9px] max-w-[12px] rounded-[2px] transition-transform",
                        cell.inFuture
                          ? "bg-[var(--ai4j-surface-1)] opacity-25"
                          : cn(SWATCHES[levelOf(metricVal(cell.item, effectiveMetric), maxVal)], "cursor-pointer hover:scale-125 hover:ring-2 hover:ring-[var(--ai4j-accent)]/60"),
                      )}
                    />
                  ))}
                </div>
              ))}
            </div>
          </div>
        </div>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--ai4j-border-subtle)] pt-2.5 text-xs">
        <div className="flex min-h-[20px] flex-wrap items-center gap-x-3 gap-y-1 text-[var(--ai4j-text-muted)]">
          {hovered ? (
            hasHi && hi ? (
              <>
                <span className="font-mono font-semibold text-[var(--ai4j-text-primary)]">{hovered.date}</span>
                <span>{t("statsView.heatmap.tooltipTokens")}: <strong className="font-mono text-[var(--ai4j-text-primary)]">{formatTokens(hi.totalTokens)}</strong></span>
                <span>{t("statsView.heatmap.tooltipCacheHit")}: <strong className="font-mono text-emerald-600 dark:text-emerald-400">{cacheHitPct}%</strong></span>
                <span>{t("statsView.heatmap.tooltipTurns")}: <strong className="font-mono text-[var(--ai4j-text-primary)]">{hi.turns}</strong></span>
                {(hi.estimatedCostUsd || 0) > 0 && (
                  <span>{t("statsView.heatmap.tooltipCost")}: <strong className="font-mono text-[var(--ai4j-text-primary)]">{formatUsd(hi.estimatedCostUsd)}</strong></span>
                )}
                {topModel && (
                  <span>{t("statsView.heatmap.tooltipTopModel")}: <strong className="font-mono text-[var(--ai4j-accent)]">{topModel}</strong></span>
                )}
              </>
            ) : (
              <span><strong className="font-mono font-medium text-[var(--ai4j-text-primary)]">{hovered.date}</strong> {t("statsView.heatmap.noActivity")}</span>
            )
          ) : (
            <span className="font-mono text-[var(--ai4j-text-dim)]">
              {totalTokensWindow > 0
                ? t("statsView.heatmap.windowSummary", { tokens: formatTokens(totalTokensWindow), days: activeDaysWindow })
                : t("statsView.heatmap.noActivity")}
            </span>
          )}
        </div>
        <div className="flex shrink-0 items-center gap-1.5 text-[var(--ai4j-text-dim)]">
          <span>{t("statsView.heatmap.less")}</span>
          {([0, 1, 2, 3, 4] as const).map((lvl) => (
            <span key={lvl} className={cn("h-2.5 w-2.5 rounded-[2px]", SWATCHES[lvl])} />
          ))}
          <span>{t("statsView.heatmap.more")}</span>
        </div>
      </div>
    </section>
  )
}

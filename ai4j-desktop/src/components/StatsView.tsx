import { CalendarDays, ChevronDown, Cpu, RefreshCw } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { StatusPill } from "@/components/control-plane/controlPlanePrimitives"
import {
  SETTINGS_BTN_CLS,
  SETTINGS_CARD_CLS,
  SETTINGS_DIVIDE_CARD_CLS,
  SettingsSectionHeader,
} from "@/components/settings/settingsPrimitives"
import { SegmentedControl } from "@/components/ui/segmented-control"
import {
  buildUsageOverview,
  computeCacheHitPercent,
  formatUsd,
  resolveTopModel,
  toLocalIsoDate,
  type UsageRange,
} from "@/lib/usageStats"
import { cn, formatTokens } from "@/lib/utils"
import type { HeatmapDayItem, StatsHeatmapResponse } from "@/types"

type HeatmapMetric = "tokens" | "cache" | "turns" | "cost"
type ModelSortBy = "tokens" | "cost"

const EMPTY_HEATMAP: StatsHeatmapResponse = {
  days: [],
  streakDays: 0,
  peakTokens: 0,
  totalTokens30d: 0,
  totalCost30dUsd: 0,
}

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

function TokenCalendarHeatmapSection({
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
    const byDate = new Map((data.days ?? []).filter((d) => d?.date).map((d) => [d.date, d]))
    const now = referenceDate ?? new Date()
    const today = new Date(now.getFullYear(), now.getMonth(), now.getDate())
    const startOffset = 26 * 7 - 1 - (6 - today.getDay())
    const months: Array<{ weekIdx: number; label: string }> = []
    let lastMonth = -1
    let maxM = 0
    let sumTok = 0
    let activeDays = 0
    const grid = Array.from({ length: 26 }, (_, w) =>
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
          months.push({ weekIdx: w, label: isEn ? cur.toLocaleString("en-US", { month: "short" }) : `${lastMonth + 1}月` })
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
          <div className="grid grid-cols-[24px_1fr] items-center gap-2">
            <div />
            <div className="relative h-4 text-xs text-[var(--ai4j-text-dim)]">
              {monthLabels.map((m) => (
                <span key={`${m.weekIdx}-${m.label}`} style={{ left: `${(m.weekIdx / 26) * 100}%` }} className="absolute top-0 whitespace-nowrap">
                  {m.label}
                </span>
              ))}
            </div>
          </div>
          <div className="grid grid-cols-[24px_1fr] items-start gap-2">
            <div className="grid grid-rows-7 gap-[3px] text-xs leading-[12px] text-[var(--ai4j-text-dim)] select-none">
              {["", isEn ? "Mon" : "一", "", isEn ? "Wed" : "三", "", isEn ? "Fri" : "五", ""].map((d, i) => (
                <span key={i}>{d}</span>
              ))}
            </div>
            <div className="grid gap-[3px]" style={{ gridTemplateColumns: "repeat(26, minmax(10px, 1fr))" }}>
              {weeks.map((col, wIdx) => (
                <div key={`w-${wIdx}`} className="grid grid-rows-7 gap-[3px]">
                  {col.map((cell) => (
                    <button
                      key={cell.date}
                      type="button"
                      disabled={cell.inFuture}
                      onMouseEnter={() => !cell.inFuture && setHovered({ date: cell.date, item: cell.item })}
                      onMouseLeave={() => setHovered((cur) => (cur?.date === cell.date ? null : cur))}
                      aria-label={cell.date}
                      className={cn(
                        "aspect-square w-full min-w-[10px] max-w-[14px] rounded-[3px] transition-transform",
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
            <span key={lvl} className={cn("h-2.5 w-2.5 rounded-[2.5px]", SWATCHES[lvl])} />
          ))}
          <span>{t("statsView.heatmap.more")}</span>
        </div>
      </div>
    </section>
  )
}

export interface StatsViewProps {
  fetchHeatmap?: (days?: number) => Promise<StatsHeatmapResponse>
  initialData?: StatsHeatmapResponse
  referenceDate?: Date
}

export function StatsView({ fetchHeatmap, initialData, referenceDate }: StatsViewProps) {
  const { t } = useTranslation()
  const [data, setData] = useState<StatsHeatmapResponse>(initialData ?? EMPTY_HEATMAP)
  const [loading, setLoading] = useState(false)
  const [range, setRange] = useState<UsageRange>("30d")
  const [modelSort, setModelSort] = useState<ModelSortBy>("tokens")
  const [showAllDays, setShowAllDays] = useState(false)

  const loadData = useCallback(async () => {
    if (!fetchHeatmap) return
    setLoading(true)
    try {
      const res = await fetchHeatmap(182)
      setData(res)
    } catch {
      setData((prev) => (prev.days.length > 0 ? prev : EMPTY_HEATMAP))
    } finally {
      setLoading(false)
    }
  }, [fetchHeatmap])

  useEffect(() => {
    if (!fetchHeatmap) return
    let cancelled = false
    setLoading(true)
    void fetchHeatmap(182)
      .then((res) => { if (!cancelled) setData(res) })
      .catch(() => { if (!cancelled) setData((prev) => (prev.days.length > 0 ? prev : EMPTY_HEATMAP)) })
      .finally(() => { if (!cancelled) setLoading(false) })
    return () => { cancelled = true }
  }, [fetchHeatmap])

  const overview = useMemo(
    () => buildUsageOverview(data, range, referenceDate),
    [data, range, referenceDate],
  )

  const { summary } = overview
  const dailyAvgCost = summary.activeDays > 0 ? summary.estimatedCostUsd / summary.activeDays : 0
  const hasRangeCost = summary.estimatedCostUsd > 0
  const hasAnyCost = useMemo(
    () => (data.totalCost30dUsd || 0) > 0 || (data.days ?? []).some((d) => (d?.estimatedCostUsd || 0) > 0),
    [data],
  )
  const effectiveModelSort: ModelSortBy = hasRangeCost ? modelSort : "tokens"

  const sortedModels = useMemo(() => {
    if (effectiveModelSort === "cost") {
      return [...overview.models].sort((a, b) =>
        b.estimatedCostUsd !== a.estimatedCostUsd
          ? b.estimatedCostUsd - a.estimatedCostUsd
          : b.totalTokens - a.totalTokens,
      )
    }
    return overview.models
  }, [overview.models, effectiveModelSort])

  const visibleDays = showAllDays ? overview.activeDays : overview.activeDays.slice(0, 7)

  return (
    <div data-testid="global-usage-view" className="mx-auto max-w-3xl space-y-6">
      <SettingsSectionHeader
        title={t("statsView.header.title")}
        actions={
          <>
            <SegmentedControl<UsageRange>
              size="sm"
              value={range}
              onValueChange={(next) => { setRange(next); setShowAllDays(false) }}
              testIdPrefix="usage-range"
              options={[
                { value: "7d", label: t("statsView.range.7d") },
                { value: "30d", label: t("statsView.range.30d") },
                { value: "182d", label: t("statsView.range.182d") },
              ]}
            />
            {fetchHeatmap && (
              <button
                type="button"
                disabled={loading}
                onClick={() => void loadData()}
                data-testid="usage-refresh-btn"
                className={SETTINGS_BTN_CLS}
              >
                <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
                <span>{t("statsView.header.refresh")}</span>
              </button>
            )}
          </>
        }
      />

      <div
        data-testid="usage-summary-strip"
        className="grid grid-cols-2 divide-y divide-[var(--ai4j-border-subtle)] border-y border-[var(--ai4j-border-subtle)] sm:grid-cols-4 sm:divide-x sm:divide-y-0"
      >
        <div className="py-3 pr-3 sm:py-3.5">
          <div className="text-xs text-[var(--ai4j-text-muted)]">{t("statsView.summary.totalTokens")}</div>
          <div className="mt-1 font-mono text-lg font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
            {formatTokens(summary.totalTokens)}
          </div>
          <div className="mt-0.5 font-mono text-xs text-[var(--ai4j-text-dim)]">
            {t("statsView.summary.inOutSplit", {
              inTok: formatTokens(summary.inputTokens),
              outTok: formatTokens(summary.outputTokens),
            })}
          </div>
        </div>

        <div className="py-3 pl-3 sm:px-4 sm:py-3.5">
          <div className="text-xs text-[var(--ai4j-text-muted)]">{t("statsView.summary.cacheHit")}</div>
          <div className="mt-1 font-mono text-lg font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
            {summary.cacheHitPercent}%
          </div>
          <div className="mt-0.5 font-mono text-xs text-[var(--ai4j-text-dim)]">
            {t("statsView.summary.cacheSaved", { tokens: formatTokens(summary.cacheReadTokens) })}
          </div>
        </div>

        <div className="py-3 pr-3 sm:px-4 sm:py-3.5">
          <div className="text-xs text-[var(--ai4j-text-muted)]">{t("statsView.summary.turns")}</div>
          <div className="mt-1 font-mono text-lg font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
            {summary.turns.toLocaleString()}
          </div>
          <div className="mt-0.5 font-mono text-xs text-[var(--ai4j-text-dim)]">
            {t("statsView.summary.activeStreak", { active: summary.activeDays, streak: summary.streakDays })}
          </div>
        </div>

        <div className="py-3 pl-3 sm:py-3.5 sm:pl-4">
          <div className="text-xs text-[var(--ai4j-text-muted)]">
            {hasRangeCost ? t("statsView.summary.estCost") : t("statsView.summary.peakDayLabel")}
          </div>
          <div className="mt-1 font-mono text-lg font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
            {hasRangeCost ? formatUsd(summary.estimatedCostUsd) : formatTokens(summary.peakTokens)}
          </div>
          <div className="mt-0.5 font-mono text-xs text-[var(--ai4j-text-dim)]">
            {hasRangeCost
              ? t("statsView.summary.avgPerActiveDay", { cost: formatUsd(dailyAvgCost) })
              : (summary.peakDate || "—")}
          </div>
        </div>
      </div>

      <TokenCalendarHeatmapSection data={data} hasCost={hasAnyCost} referenceDate={referenceDate} />

      <section data-testid="usage-model-breakdown" className={cn(SETTINGS_CARD_CLS, "pt-5 space-y-3")}>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <Cpu className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
            <h3 className="text-sm font-medium text-[var(--ai4j-text-primary)]">{t("statsView.models.title")}</h3>
            {sortedModels.length > 0 && (
              <span className="font-mono text-xs text-[var(--ai4j-text-dim)]">{sortedModels.length}</span>
            )}
          </div>
          {sortedModels.length > 1 && hasRangeCost && (
            <SegmentedControl<ModelSortBy>
              size="xs"
              value={effectiveModelSort}
              onValueChange={setModelSort}
              testIdPrefix="usage-model-sort"
              options={[
                { value: "tokens", label: t("statsView.models.sortTokens") },
                { value: "cost", label: t("statsView.models.sortCost") },
              ]}
            />
          )}
        </div>

        {sortedModels.length === 0 ? (
          <div className="border-t border-[var(--ai4j-border-subtle)] py-6 text-center text-xs text-[var(--ai4j-text-dim)]">
            {t("statsView.models.empty")}
          </div>
        ) : (
          <div className={SETTINGS_DIVIDE_CARD_CLS}>
            {sortedModels.map((row) => {
              const barPct = Math.max(row.totalTokens > 0 ? 3 : 0, row.sharePercent)
              return (
                <div key={row.model} className="space-y-1.5 py-3">
                  <div className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1">
                    <span className="min-w-0 truncate font-mono text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                      {row.model}
                    </span>
                    <div className="flex shrink-0 items-center gap-3 font-mono text-xs tabular-nums">
                      <span className="font-medium text-[var(--ai4j-text-primary)]">{formatTokens(row.totalTokens)}</span>
                      <span className="text-[var(--ai4j-text-muted)]">{row.sharePercent}%</span>
                      <span className="text-[var(--ai4j-text-muted)]">{t("statsView.models.turnsCount", { count: row.turns })}</span>
                      {row.estimatedCostUsd > 0 && (
                        <span className="text-[var(--ai4j-text-secondary)]">{formatUsd(row.estimatedCostUsd)}</span>
                      )}
                    </div>
                  </div>
                  <div className="h-1 overflow-hidden rounded-full bg-[var(--ai4j-surface-2)]">
                    <div
                      className="h-full rounded-full bg-[var(--ai4j-accent)] transition-[width] duration-200"
                      style={{ width: `${barPct}%` }}
                    />
                  </div>
                  <div className="flex flex-wrap items-center gap-x-3 gap-y-0.5 font-mono text-xs text-[var(--ai4j-text-dim)]">
                    <span>{t("statsView.models.inOut", { inTok: formatTokens(row.inputTokens), outTok: formatTokens(row.outputTokens) })}</span>
                    {row.cacheReadTokens > 0 && (
                      <span>{t("statsView.models.cacheHit", { pct: row.cacheHitPercent, tokens: formatTokens(row.cacheReadTokens) })}</span>
                    )}
                  </div>
                </div>
              )
            })}
          </div>
        )}
      </section>

      <section data-testid="usage-daily-breakdown" className={cn(SETTINGS_CARD_CLS, "pt-5 space-y-3")}>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <h3 className="text-sm font-medium text-[var(--ai4j-text-primary)]">{t("statsView.daily.title")}</h3>
            {overview.activeDays.length > 0 && (
              <span className="font-mono text-xs text-[var(--ai4j-text-dim)]">{overview.activeDays.length}</span>
            )}
          </div>
          {overview.activeDays.length > 7 && (
            <button
              type="button"
              onClick={() => setShowAllDays((v) => !v)}
              className="inline-flex cursor-pointer items-center gap-1 rounded-md px-2 py-1 text-xs text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
            >
              <span>
                {showAllDays
                  ? t("statsView.daily.collapse")
                  : t("statsView.daily.expandAll", { count: overview.activeDays.length })}
              </span>
              <ChevronDown className={cn("h-3.5 w-3.5 transition-transform", showAllDays && "rotate-180")} />
            </button>
          )}
        </div>

        {visibleDays.length === 0 ? (
          <div className="border-t border-[var(--ai4j-border-subtle)] py-6 text-center text-xs text-[var(--ai4j-text-dim)]">
            {t("statsView.daily.empty")}
          </div>
        ) : (
          <div className={SETTINGS_DIVIDE_CARD_CLS}>
            {visibleDays.map((day) => (
              <div key={day.date} className="flex flex-wrap items-center justify-between gap-x-4 gap-y-1 py-2.5 text-xs">
                <div className="flex min-w-0 items-center gap-3">
                  <span className="shrink-0 font-mono font-medium text-[var(--ai4j-text-primary)]">{day.date}</span>
                  {day.topModel && (
                    <span className="max-w-[240px] truncate font-mono text-[var(--ai4j-text-muted)]">{day.topModel}</span>
                  )}
                </div>
                <div className="flex shrink-0 items-center gap-3 font-mono tabular-nums">
                  <span className="text-[var(--ai4j-text-muted)]">{t("statsView.daily.turnsCount", { count: day.turns })}</span>
                  {day.cacheHitPercent > 0 && (
                    <span className="text-emerald-600 dark:text-emerald-400">{t("statsView.daily.cachePct", { pct: day.cacheHitPercent })}</span>
                  )}
                  <span className="font-medium text-[var(--ai4j-text-primary)]">{formatTokens(day.totalTokens)}</span>
                  {day.estimatedCostUsd > 0 && (
                    <span className="text-[var(--ai4j-text-secondary)]">{formatUsd(day.estimatedCostUsd)}</span>
                  )}
                </div>
              </div>
            ))}
          </div>
        )}
      </section>
    </div>
  )
}

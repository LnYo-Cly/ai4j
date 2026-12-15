import { ChevronDown, Cpu, RefreshCw } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  SETTINGS_BTN_CLS,
  SETTINGS_CARD_CLS,
  SETTINGS_DIVIDE_CARD_CLS,
  SETTINGS_INPUT_CLS,
  SettingsSectionHeader,
} from "@/components/settings/settingsPrimitives"
import { HEATMAP_FETCH_DAYS, UsageHeatmapSection } from "@/components/stats/UsageHeatmapSection"
import { SegmentedControl } from "@/components/ui/segmented-control"
import {
  buildUsageOverview,
  defaultCustomRange,
  formatUsd,
  toLocalIsoDate,
  type CustomDateRange,
  type UsageRange,
} from "@/lib/usageStats"
import { cn, formatTokens } from "@/lib/utils"
import type { StatsHeatmapResponse } from "@/types"

type ModelSortBy = "tokens" | "cost"

const EMPTY_HEATMAP: StatsHeatmapResponse = {
  days: [],
  streakDays: 0,
  peakTokens: 0,
  totalTokens30d: 0,
  totalCost30dUsd: 0,
}

export interface StatsViewProps {
  fetchHeatmap?: (days?: number) => Promise<StatsHeatmapResponse>
  initialData?: StatsHeatmapResponse
  initialRange?: UsageRange
  initialCustomRange?: CustomDateRange
  referenceDate?: Date
}

export function StatsView({
  fetchHeatmap,
  initialData,
  initialRange = "today",
  initialCustomRange,
  referenceDate,
}: StatsViewProps) {
  const { t } = useTranslation()
  const [data, setData] = useState<StatsHeatmapResponse>(initialData ?? EMPTY_HEATMAP)
  const [loading, setLoading] = useState(false)
  const [range, setRange] = useState<UsageRange>(initialRange)
  const [customRange, setCustomRange] = useState<CustomDateRange>(() => initialCustomRange ?? defaultCustomRange(referenceDate))
  const [modelSort, setModelSort] = useState<ModelSortBy>("tokens")
  const [showAllRows, setShowAllRows] = useState(false)

  const todayIso = useMemo(() => toLocalIsoDate(referenceDate ?? new Date()), [referenceDate])

  const loadData = useCallback(async () => {
    if (!fetchHeatmap) return
    setLoading(true)
    try {
      const res = await fetchHeatmap(HEATMAP_FETCH_DAYS)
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
    void fetchHeatmap(HEATMAP_FETCH_DAYS)
      .then((res) => { if (!cancelled) setData(res) })
      .catch(() => { if (!cancelled) setData((prev) => (prev.days.length > 0 ? prev : EMPTY_HEATMAP)) })
      .finally(() => { if (!cancelled) setLoading(false) })
    return () => { cancelled = true }
  }, [fetchHeatmap])

  const overview = useMemo(
    () => buildUsageOverview(data, range, { referenceDate, customRange }),
    [data, range, referenceDate, customRange],
  )

  const { summary, breakdownKind, breakdownRows } = overview
  const hasRangeCost = summary.estimatedCostUsd > 0
  const hasAnyCost = useMemo(
    () =>
      (data.totalCost30dUsd || 0) > 0
      || (data.days ?? []).some((d) => (d?.estimatedCostUsd || 0) > 0)
      || (data.allDays ?? []).some((d) => (d?.estimatedCostUsd || 0) > 0),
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

  const visibleRows = showAllRows ? breakdownRows : breakdownRows.slice(0, 7)
  const isSingleDayWindow = range === "today" || range === "24h"
  const dailyAvgCost = summary.activeDays > 0 ? summary.estimatedCostUsd / summary.activeDays : 0
  const perTurnCost = summary.turns > 0 ? summary.estimatedCostUsd / summary.turns : 0

  const turnsMeta = range === "today"
    ? t("statsView.summary.streakOnly", { streak: summary.streakDays })
    : breakdownKind === "hourly"
      ? t("statsView.summary.activeHoursStreak", { hours: summary.activeHours, streak: summary.streakDays })
      : t("statsView.summary.activeStreak", { active: summary.activeDays, streak: summary.streakDays })

  const fourthColLabel = hasRangeCost
    ? t("statsView.summary.estCost")
    : breakdownKind === "hourly"
      ? t("statsView.summary.peakHourLabel")
      : t("statsView.summary.peakDayLabel")

  const fourthColValue = hasRangeCost
    ? formatUsd(summary.estimatedCostUsd)
    : formatTokens(summary.peakTokens)

  const fourthColMeta = hasRangeCost
    ? isSingleDayWindow
      ? t("statsView.summary.avgPerTurn", { cost: formatUsd(perTurnCost) })
      : t("statsView.summary.avgPerActiveDay", { cost: formatUsd(dailyAvgCost) })
    : (summary.peakLabel || "—")

  return (
    <div data-testid="global-usage-view" className="mx-auto max-w-3xl space-y-6">
      <SettingsSectionHeader
        title={t("statsView.header.title")}
        actions={
          <>
            <SegmentedControl<UsageRange>
              size="xs"
              value={range}
              onValueChange={(next) => { setRange(next); setShowAllRows(false) }}
              testIdPrefix="usage-range"
              options={[
                { value: "today", label: t("statsView.range.today") },
                { value: "24h", label: t("statsView.range.24h") },
                { value: "7d", label: t("statsView.range.7d") },
                { value: "30d", label: t("statsView.range.30d") },
                { value: "all", label: t("statsView.range.all") },
                { value: "custom", label: t("statsView.range.custom") },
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

      {range === "custom" && (
        <div
          data-testid="usage-custom-range-bar"
          className="flex flex-wrap items-center justify-end gap-2 text-xs text-[var(--ai4j-text-muted)]"
        >
          <input
            type="date"
            aria-label={t("statsView.custom.start")}
            data-testid="usage-custom-start"
            max={customRange.end || todayIso}
            value={customRange.start}
            onChange={(e) => {
              const v = e.target.value
              if (!v) return
              setCustomRange((prev) => ({ start: v, end: prev.end && prev.end < v ? v : prev.end }))
              setShowAllRows(false)
            }}
            className={cn(SETTINGS_INPUT_CLS, "h-7 font-mono")}
          />
          <span className="text-[var(--ai4j-text-dim)]">—</span>
          <input
            type="date"
            aria-label={t("statsView.custom.end")}
            data-testid="usage-custom-end"
            min={customRange.start}
            max={todayIso}
            value={customRange.end}
            onChange={(e) => {
              const v = e.target.value
              if (!v) return
              setCustomRange((prev) => ({ start: prev.start && prev.start > v ? v : prev.start, end: v }))
              setShowAllRows(false)
            }}
            className={cn(SETTINGS_INPUT_CLS, "h-7 font-mono")}
          />
        </div>
      )}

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
          <div className="mt-0.5 font-mono text-xs text-[var(--ai4j-text-dim)]">{turnsMeta}</div>
        </div>

        <div className="py-3 pl-3 sm:py-3.5 sm:pl-4">
          <div className="text-xs text-[var(--ai4j-text-muted)]">{fourthColLabel}</div>
          <div className="mt-1 font-mono text-lg font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
            {fourthColValue}
          </div>
          <div className="mt-0.5 font-mono text-xs text-[var(--ai4j-text-dim)]">{fourthColMeta}</div>
        </div>
      </div>

      <UsageHeatmapSection data={data} hasCost={hasAnyCost} referenceDate={referenceDate} />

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
            <h3 className="text-sm font-medium text-[var(--ai4j-text-primary)]">
              {breakdownKind === "hourly" ? t("statsView.hourly.title") : t("statsView.daily.title")}
            </h3>
            {breakdownRows.length > 0 && (
              <span className="font-mono text-xs text-[var(--ai4j-text-dim)]">{breakdownRows.length}</span>
            )}
          </div>
          {breakdownRows.length > 7 && (
            <button
              type="button"
              onClick={() => setShowAllRows((v) => !v)}
              className="inline-flex cursor-pointer items-center gap-1 rounded-md px-2 py-1 text-xs text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
            >
              <span>
                {showAllRows
                  ? t("statsView.daily.collapse")
                  : t("statsView.daily.expandAll", { count: breakdownRows.length })}
              </span>
              <ChevronDown className={cn("h-3.5 w-3.5 transition-transform", showAllRows && "rotate-180")} />
            </button>
          )}
        </div>

        {visibleRows.length === 0 ? (
          <div className="border-t border-[var(--ai4j-border-subtle)] py-6 text-center text-xs text-[var(--ai4j-text-dim)]">
            {t("statsView.daily.empty")}
          </div>
        ) : (
          <div className={SETTINGS_DIVIDE_CARD_CLS}>
            {visibleRows.map((row) => (
              <div key={row.key} className="flex flex-wrap items-center justify-between gap-x-4 gap-y-1 py-2.5 text-xs">
                <div className="flex min-w-0 items-center gap-3">
                  <span className="shrink-0 font-mono font-medium text-[var(--ai4j-text-primary)]">{row.label}</span>
                  {row.topModel && (
                    <span className="max-w-[240px] truncate font-mono text-[var(--ai4j-text-muted)]">{row.topModel}</span>
                  )}
                </div>
                <div className="flex shrink-0 items-center gap-3 font-mono tabular-nums">
                  <span className="text-[var(--ai4j-text-muted)]">{t("statsView.daily.turnsCount", { count: row.turns })}</span>
                  {row.cacheHitPercent > 0 && (
                    <span className="text-emerald-600 dark:text-emerald-400">{t("statsView.daily.cachePct", { pct: row.cacheHitPercent })}</span>
                  )}
                  <span className="font-medium text-[var(--ai4j-text-primary)]">{formatTokens(row.totalTokens)}</span>
                  {row.estimatedCostUsd > 0 && (
                    <span className="text-[var(--ai4j-text-secondary)]">{formatUsd(row.estimatedCostUsd)}</span>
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

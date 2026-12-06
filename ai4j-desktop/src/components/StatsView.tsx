import {
  Activity,
  CalendarDays,
  ChevronDown,
  Cpu,
  Database,
  Flame,
  Gauge,
  GitBranch,
  Layers,
  Loader2,
  MessageSquare,
  Minimize2,
  RefreshCw,
  Search,
  Sparkles,
  Tag,
  Wrench,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { DataGrid, DataGridTags, type DataGridTagItem } from "@/components/ui/data-grid"
import { HighlightText } from "@/components/ui/marker"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { cn, formatTokens } from "@/lib/utils"
import type { HeatmapDayItem, SessionListItem, SessionStats, StatsHeatmapResponse } from "@/types"

type HeatmapMetric = "tokens" | "cache" | "turns" | "cost"

const EMPTY_HEATMAP: StatsHeatmapResponse = {
  days: [],
  streakDays: 0,
  peakTokens: 0,
  totalTokens30d: 0,
  totalCost30dUsd: 0,
}

function toIsoDate(d: Date): string {
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, "0")
  const day = String(d.getDate()).padStart(2, "0")
  return `${y}-${m}-${day}`
}

function formatUsd(val: number): string {
  if (!val || val <= 0) return "$0.00"
  if (val < 0.01) return `$${val.toFixed(4)}`
  return `$${val.toFixed(2)}`
}

function metricValueOf(day: HeatmapDayItem | null, metric: HeatmapMetric): number {
  if (!day) return 0
  if (metric === "cache") return day.cacheReadTokens || 0
  if (metric === "turns") return day.turns || 0
  if (metric === "cost") return day.estimatedCostUsd || 0
  return day.totalTokens || 0
}

function intensityLevel(value: number, maxValue: number): 0 | 1 | 2 | 3 | 4 {
  if (!value || value <= 0 || maxValue <= 0) return 0
  const ratio = value / maxValue
  if (ratio <= 0.2) return 1
  if (ratio <= 0.45) return 2
  if (ratio <= 0.75) return 3
  return 4
}

const HEATMAP_SWATCH_CLASSES: Record<0 | 1 | 2 | 3 | 4, string> = {
  0: "bg-[var(--ai4j-surface-2)]",
  1: "bg-[color-mix(in_srgb,var(--ai4j-accent)_22%,var(--ai4j-surface-2))]",
  2: "bg-[color-mix(in_srgb,var(--ai4j-accent)_45%,var(--ai4j-surface-2))]",
  3: "bg-[color-mix(in_srgb,var(--ai4j-accent)_72%,var(--ai4j-surface-2))]",
  4: "bg-[var(--ai4j-accent)]",
}

function TokenCalendarHeatmapCard({
  fetchHeatmap,
}: {
  fetchHeatmap?: (days?: number) => Promise<StatsHeatmapResponse>
}) {
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const [data, setData] = useState<StatsHeatmapResponse>(EMPTY_HEATMAP)
  const [loading, setLoading] = useState(false)
  const [metric, setMetric] = useState<HeatmapMetric>("tokens")
  const [hoveredCell, setHoveredCell] = useState<{
    date: string
    item: HeatmapDayItem | null
    weekIdx: number
    dayIdx: number
  } | null>(null)

  useEffect(() => {
    if (!fetchHeatmap) return
    let cancelled = false
    setLoading(true)
    void fetchHeatmap(182)
      .then((res) => {
        if (!cancelled) setData(res)
      })
      .catch(() => {
        if (!cancelled) setData(EMPTY_HEATMAP)
      })
      .finally(() => {
        if (!cancelled) setLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [fetchHeatmap])

  const { weeks, monthLabels, maxVal, peakMetricValue } = useMemo(() => {
    const byDate = new Map<string, HeatmapDayItem>()
    for (const d of data.days ?? []) {
      if (d?.date) byDate.set(d.date, d)
    }

    const today = new Date()
    today.setHours(0, 0, 0, 0)
    // Align grid to 26 complete weeks ending on the week containing today (Mon..Sun or Sun..Sat -> Sun=0..Sat=6)
    const endDow = today.getDay() // 0 = Sun ... 6 = Sat
    const totalCells = 26 * 7
    const startOffset = totalCells - 1 - (6 - endDow)
    const startDate = new Date(today)
    startDate.setDate(today.getDate() - startOffset)

    const gridWeeks: Array<Array<{ date: string; inFuture: boolean; item: HeatmapDayItem | null }>> = []
    const months: Array<{ weekIdx: number; label: string }> = []
    let lastMonth = -1
    let maxMetric = 0

    for (let w = 0; w < 26; w++) {
      const col: Array<{ date: string; inFuture: boolean; item: HeatmapDayItem | null }> = []
      for (let d = 0; d < 7; d++) {
        const cur = new Date(startDate)
        cur.setDate(startDate.getDate() + w * 7 + d)
        const iso = toIsoDate(cur)
        const inFuture = cur.getTime() > today.getTime()
        const item = inFuture ? null : (byDate.get(iso) ?? null)
        const v = metricValueOf(item, metric)
        if (v > maxMetric) maxMetric = v
        if (d === 0 && cur.getMonth() !== lastMonth && !inFuture) {
          lastMonth = cur.getMonth()
          const monthLabel = isEn
            ? cur.toLocaleString("en-US", { month: "short" })
            : `${cur.getMonth() + 1}月`
          months.push({ weekIdx: w, label: monthLabel })
        }
        col.push({ date: iso, inFuture, item })
      }
      gridWeeks.push(col)
    }

    // Peak in last 30 days for active metric
    const cutoff30 = new Date(today)
    cutoff30.setDate(today.getDate() - 29)
    let peak30 = 0
    for (const d of data.days ?? []) {
      const dt = new Date(`${d.date}T00:00:00`)
      if (dt >= cutoff30 && dt <= today) {
        const v = metricValueOf(d, metric)
        if (v > peak30) peak30 = v
      }
    }

    return {
      weeks: gridWeeks,
      monthLabels: months,
      maxVal: maxMetric,
      peakMetricValue: peak30 || (metric === "tokens" ? data.peakTokens || 0 : maxMetric),
    }
  }, [data, isEn, metric])

  const formatMetricPill = (val: number): string => {
    if (metric === "cost") return formatUsd(val)
    if (metric === "turns") return `${val}`
    return formatTokens(val)
  }

  return (
    <div className="rounded-2xl border border-zinc-200/80 bg-white p-5 shadow-[0_1px_2px_rgba(0,0,0,0.02)] dark:border-zinc-800 dark:bg-[#161619]">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-2">
          <CalendarDays className="h-4 w-4 text-[#6B6BF0] dark:text-[#9D9BFF]" />
          <span className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
            {t("statsView.heatmap.title")}
          </span>
          {loading && <Loader2 className="h-3.5 w-3.5 animate-spin text-zinc-400" />}
          <span className="inline-flex items-center gap-1 rounded-full border border-[#DCD9FF] bg-[#F4F3FF] px-2 py-0.5 font-mono text-[11px] font-medium text-[#5360E8] dark:border-[#3A387A] dark:bg-[#23214A] dark:text-[#BEB8FF]">
            <Flame className="h-3 w-3" />
            <span>{t("statsView.heatmap.streakPill", { days: data.streakDays || 0 })}</span>
          </span>
          <span className="inline-flex items-center gap-1 rounded-full bg-zinc-100 px-2 py-0.5 font-mono text-[11px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
            <Sparkles className="h-3 w-3 text-[#8785F5]" />
            <span>{t("statsView.heatmap.peakPill", { value: formatMetricPill(peakMetricValue) })}</span>
          </span>
          {data.totalTokens30d > 0 && (
            <span className="hidden rounded-full bg-zinc-100/80 px-2 py-0.5 font-mono text-[11px] text-zinc-500 sm:inline-flex dark:bg-zinc-800/80 dark:text-zinc-400">
              {t("statsView.heatmap.total30dPill", { tokens: formatTokens(data.totalTokens30d) })}
            </span>
          )}
        </div>

        <SegmentedControl<HeatmapMetric>
          size="sm"
          value={metric}
          onValueChange={setMetric}
          options={[
            { value: "tokens", label: t("statsView.heatmap.metricTokens") },
            { value: "cache", label: t("statsView.heatmap.metricCache") },
            { value: "turns", label: t("statsView.heatmap.metricTurns") },
            { value: "cost", label: t("statsView.heatmap.metricCost") },
          ]}
        />
      </div>

      {/* 26-Week SVG/CSS Grid Heatmap */}
      <div className="relative mt-4 overflow-x-auto pb-1">
        <div className="inline-flex flex-col gap-1.5 min-w-full">
          {/* Month labels row */}
          <div className="grid grid-cols-[26px_1fr] items-center gap-2">
            <div />
            <div className="relative h-4 text-[10.5px] text-zinc-400">
              {monthLabels.map((m) => (
                <span
                  key={`${m.weekIdx}-${m.label}`}
                  style={{ left: `${(m.weekIdx / 26) * 100}%` }}
                  className="absolute top-0 whitespace-nowrap"
                >
                  {m.label}
                </span>
              ))}
            </div>
          </div>

          {/* Weekday labels + 26 week columns */}
          <div className="grid grid-cols-[26px_1fr] items-start gap-2">
            <div className="grid grid-rows-7 gap-[3px] text-[10px] leading-[12px] text-zinc-400 select-none">
              <span />
              <span>{isEn ? "Mon" : "一"}</span>
              <span />
              <span>{isEn ? "Wed" : "三"}</span>
              <span />
              <span>{isEn ? "Fri" : "五"}</span>
              <span />
            </div>

            <div className="grid grid-cols-26 gap-[3px]" style={{ gridTemplateColumns: "repeat(26, minmax(11px, 1fr))" }}>
              {weeks.map((col, wIdx) => (
                <div key={`w-${wIdx}`} className="grid grid-rows-7 gap-[3px]">
                  {col.map((cell, dIdx) => {
                    const val = metricValueOf(cell.item, metric)
                    const level = cell.inFuture ? 0 : intensityLevel(val, maxVal)
                    return (
                      <button
                        key={cell.date}
                        type="button"
                        disabled={cell.inFuture}
                        onMouseEnter={() =>
                          !cell.inFuture &&
                          setHoveredCell({
                            date: cell.date,
                            item: cell.item,
                            weekIdx: wIdx,
                            dayIdx: dIdx,
                          })
                        }
                        onMouseLeave={() =>
                          setHoveredCell((cur) => (cur?.date === cell.date ? null : cur))
                        }
                        aria-label={cell.date}
                        className={cn(
                          "aspect-square w-full min-w-[10px] max-w-[14px] rounded-[3px] transition-transform",
                          cell.inFuture
                            ? "opacity-25 bg-zinc-100 dark:bg-zinc-900"
                            : cn(
                                HEATMAP_SWATCH_CLASSES[level],
                                "hover:scale-125 hover:ring-2 hover:ring-[#8785F5]/60 cursor-pointer",
                              ),
                        )}
                      />
                    )
                  })}
                </div>
              ))}
            </div>
          </div>
        </div>
      </div>

      {/* Footer: Interactive Hover Readout + Intensity Legend */}
      <div className="mt-3 flex flex-wrap items-center justify-between gap-3 border-t border-zinc-100 pt-2.5 text-[11.5px] dark:border-zinc-800/80">
        <div className="min-h-[20px] flex flex-wrap items-center gap-x-3 gap-y-1 text-zinc-500 dark:text-zinc-400">
          {hoveredCell ? (
            hoveredCell.item && (hoveredCell.item.totalTokens > 0 || hoveredCell.item.turns > 0) ? (
              <>
                <span className="font-mono font-semibold text-zinc-800 dark:text-zinc-100">
                  {hoveredCell.date}
                </span>
                <span>
                  {t("statsView.heatmap.tooltipTokens")}:{" "}
                  <strong className="font-mono text-zinc-800 dark:text-zinc-100">
                    {formatTokens(hoveredCell.item.totalTokens)}
                  </strong>
                </span>
                <span>
                  {t("statsView.heatmap.tooltipCacheHit")}:{" "}
                  <strong className="font-mono text-emerald-600 dark:text-emerald-400">
                    {Math.round(
                      ((hoveredCell.item.cacheReadTokens || 0) /
                        Math.max(
                          1,
                          (hoveredCell.item.inputTokens || 0) + (hoveredCell.item.cacheReadTokens || 0),
                        )) *
                        100,
                    )}
                    %
                  </strong>
                </span>
                <span>
                  {t("statsView.heatmap.tooltipTurns")}:{" "}
                  <strong className="font-mono text-zinc-700 dark:text-zinc-200">
                    {hoveredCell.item.turns}
                  </strong>
                </span>
                {hoveredCell.item.topModel && (
                  <span>
                    {t("statsView.heatmap.tooltipTopModel")}:{" "}
                    <strong className="font-mono text-[#5360E8] dark:text-[#BEB8FF]">
                      {hoveredCell.item.topModel}
                    </strong>
                  </span>
                )}
                <span>
                  {t("statsView.heatmap.tooltipCost")}:{" "}
                  <strong className="font-mono text-zinc-700 dark:text-zinc-200">
                    {formatUsd(hoveredCell.item.estimatedCostUsd)}
                  </strong>
                </span>
              </>
            ) : (
              <>
                <span className="font-mono font-medium text-zinc-700 dark:text-zinc-200">
                  {hoveredCell.date}
                </span>
                <span>{t("statsView.heatmap.noActivity")}</span>
              </>
            )
          ) : (
            <span className="text-[11px] text-zinc-400">
              {data.totalCost30dUsd > 0
                ? `${t("statsView.heatmap.tooltipCost")} (30d): ${formatUsd(data.totalCost30dUsd)}`
                : t("statsView.heatmap.noActivity")}
            </span>
          )}
        </div>

        <div className="flex shrink-0 items-center gap-1.5 text-[10.5px] text-zinc-400">
          <span>{t("statsView.heatmap.less")}</span>
          {([0, 1, 2, 3, 4] as const).map((lvl) => (
            <span
              key={lvl}
              className={cn("h-2.5 w-2.5 rounded-[2.5px]", HEATMAP_SWATCH_CLASSES[lvl])}
            />
          ))}
          <span>{t("statsView.heatmap.more")}</span>
        </div>
      </div>
    </div>
  )
}

function formatCompactLimit(n: number): string {
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1).replace(/\.0$/, "")}M`
  if (n >= 1_000) return `${Math.round(n / 1_000)}K`
  return String(n)
}

function SessionContextRing({ percent }: { percent: number }) {
  const clamped = Math.max(0, Math.min(100, percent))
  const r = 7
  const c = 2 * Math.PI * r
  const offset = c * (1 - clamped / 100)
  return (
    <svg className="h-4 w-4 -rotate-90 shrink-0" viewBox="0 0 18 18" aria-hidden="true">
      <circle
        cx="9"
        cy="9"
        r={r}
        fill="none"
        stroke="currentColor"
        strokeWidth="2.2"
        className="text-zinc-200 dark:text-zinc-700"
      />
      <circle
        cx="9"
        cy="9"
        r={r}
        fill="none"
        stroke="currentColor"
        strokeWidth="2.2"
        strokeDasharray={c}
        strokeDashoffset={offset}
        strokeLinecap="round"
        className={cn(
          clamped > 85
            ? "text-rose-500"
            : clamped > 60
              ? "text-amber-500"
              : "text-blue-500 dark:text-blue-400",
        )}
      />
    </svg>
  )
}

export function StatsView({
  stats,
  model,
  sessions,
  activeSessionId,
  workspaceName,
  contextLimit,
  compacting,
  fetchHeatmap,
  onCompact,
  onOpenTrajectory,
  onResumeSession,
  onRefreshModelMeta,
}: {
  stats: SessionStats
  model: string
  sessions?: SessionListItem[]
  activeSessionId?: string | null
  workspaceName?: string
  contextLimit?: number
  compacting?: boolean
  fetchHeatmap?: (days?: number) => Promise<StatsHeatmapResponse>
  onCompact?: () => void
  onOpenTrajectory?: () => void
  onResumeSession?: (sid: string) => void
  onRefreshModelMeta?: () => void
}) {
  const { t } = useTranslation()
  const [showAllSessions, setShowAllSessions] = useState(false)
  const [sessionQuery, setSessionQuery] = useState("")

  const effectiveLimit = Math.max(1024, contextLimit || stats.contextLimit || 128000)
  const ctxPct = Math.min(
    100,
    Math.round(((stats.contextTokens || 0) / effectiveLimit) * 100),
  )
  const cachePct = Math.min(100, Math.max(0, Math.round(stats.cacheHitPercent || 0)))
  const byKind = stats.byKind || {}
  const toolBreakdown = stats.toolBreakdown || {}
  const toolEntries = Object.entries(toolBreakdown).sort((a, b) => b[1] - a[1])

  const recentSessions = useMemo(() => {
    const list = (sessions ?? []).filter((s) => !s.archived)
    return [...list].sort((a, b) => {
      const aCur = a.sessionId === activeSessionId || Boolean(a.isCurrent) ? 1 : 0
      const bCur = b.sessionId === activeSessionId || Boolean(b.isCurrent) ? 1 : 0
      if (aCur !== bCur) return bCur - aCur
      return (b.updatedAt ?? b.createdAt ?? 0) - (a.updatedAt ?? a.createdAt ?? 0)
    })
  }, [sessions, activeSessionId])

  const filteredSessions = useMemo(() => {
    const q = sessionQuery.trim().toLowerCase()
    if (!q) return recentSessions
    return recentSessions.filter((s) => {
      const hay = `${s.summary || ""} ${s.sessionId} ${s.model || ""} ${s.workspaceName || ""}`.toLowerCase()
      return hay.includes(q)
    })
  }, [recentSessions, sessionQuery])

  const visibleSessions =
    showAllSessions || sessionQuery.trim().length > 0
      ? filteredSessions
      : filteredSessions.slice(0, 6)

  const sessionAgg = useMemo(() => {
    let totalTok = 0
    let pctSum = 0
    for (const sess of filteredSessions) {
      const isCur = sess.sessionId === activeSessionId || Boolean(sess.isCurrent)
      const tok = isCur ? stats.contextTokens || 0 : sess.contextTokens ?? 0
      const lim = Math.max(1024, isCur ? effectiveLimit : sess.contextLimit || effectiveLimit)
      totalTok += tok
      pctSum += Math.min(100, Math.round((tok / lim) * 100))
    }
    const avgPct = filteredSessions.length > 0 ? Math.round(pctSum / filteredSessions.length) : 0
    return { totalTok, avgPct }
  }, [filteredSessions, activeSessionId, stats.contextTokens, effectiveLimit])

  const cards = [
    {
      id: "turns-steps",
      label: t("statsView.cards.turnsStepsLabel"),
      value: t("statsView.cards.turnsStepsValue", { turns: stats.turns, steps: stats.steps }),
      sub: t("statsView.cards.turnsStepsSub", {
        toolCalls: stats.toolCalls,
        errors: stats.errorCount,
      }),
      icon: <Activity className="h-4 w-4 text-blue-500" />,
    },
    {
      id: "total-tokens",
      label: t("statsView.cards.totalTokensLabel"),
      value: formatTokens(stats.totalTokens),
      sub: stats.tokensPerSec
        ? t("statsView.cards.totalTokensSubRate", { rate: stats.tokensPerSec.toFixed(0) })
        : t("statsView.cards.totalTokensSubPending"),
      icon: <Database className="h-4 w-4 text-violet-500" />,
    },
    {
      id: "prefix-cache",
      label: t("statsView.cards.prefixCacheLabel"),
      value: `${cachePct}%`,
      sub: t("statsView.cards.prefixCacheSub"),
      icon: <Gauge className="h-4 w-4 text-emerald-500" />,
    },
    {
      id: "context-usage",
      label: t("statsView.cards.contextUsageLabel"),
      value: `${ctxPct}%`,
      sub: `${formatTokens(stats.contextTokens)} / ${formatCompactLimit(effectiveLimit)}`,
      icon: <Cpu className="h-4 w-4 text-amber-500" />,
    },
  ]

  const kindRows = [
    { key: "user", label: t("statsView.kinds.user"), color: "bg-blue-500" },
    { key: "context", label: t("statsView.kinds.context"), color: "bg-emerald-500" },
    { key: "thinking", label: t("statsView.kinds.thinking"), color: "bg-sky-500 dark:bg-cyan-400" },
    { key: "assistant", label: t("statsView.kinds.assistant"), color: "bg-violet-500" },
    { key: "tool", label: t("statsView.kinds.tool"), color: "bg-amber-500" },
  ]
  const totalEntities = Math.max(
    1,
    kindRows.reduce((sum, r) => sum + (byKind[r.key] || 0), 0),
  )

  return (
    <div className="flex-1 overflow-y-auto bg-[#FAFAFB] px-8 py-7 dark:bg-[#0C0C0E]">
      <div className="mx-auto max-w-4xl space-y-6">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <div>
            <h2 className="text-[17px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
              {t("statsView.header.title")}
            </h2>
            <p className="mt-0.5 flex items-center gap-2 text-[12.5px] text-zinc-500 dark:text-zinc-400">
              <span>
                {t("statsView.header.activeModel")}
                <span className="font-mono text-zinc-700 dark:text-zinc-300">{model}</span>
                <span className="ml-1.5 rounded bg-zinc-200/70 px-1.5 py-0.5 font-mono text-[10.5px] text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                  {formatCompactLimit(effectiveLimit)}
                </span>
              </span>
              {onRefreshModelMeta && (
                <button
                  type="button"
                  onClick={onRefreshModelMeta}
                  title={t("statsView.header.syncMetaTitle")}
                  className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11.5px] text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                >
                  <RefreshCw className="h-3 w-3" />
                  <span>{t("statsView.header.syncMeta")}</span>
                </button>
              )}
            </p>
          </div>
          {onOpenTrajectory && (
            <Button variant="outline" size="sm" onClick={onOpenTrajectory}>
              <GitBranch className="h-3.5 w-3.5" />
              <span>{t("statsView.header.viewTrajectory")}</span>
            </Button>
          )}
        </div>

        {/* GitHub-Style 26-Week Tokens Calendar Heatmap */}
        <TokenCalendarHeatmapCard fetchHeatmap={fetchHeatmap} />

        {/* Visual Context Window Progress Bar Card */}
        <div
          className={cn(
            "rounded-2xl border bg-white p-4 shadow-[0_1px_2px_rgba(0,0,0,0.02)] dark:bg-[#161619]",
            ctxPct >= 90
              ? "border-rose-300/90 dark:border-rose-900/70"
              : ctxPct >= 75
                ? "border-amber-300/90 dark:border-amber-900/70"
                : "border-zinc-200/80 dark:border-zinc-800",
          )}
        >
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-2">
              <Cpu
                className={cn(
                  "h-4 w-4",
                  ctxPct >= 90
                    ? "text-rose-500"
                    : ctxPct >= 75
                      ? "text-amber-500"
                      : "text-blue-500",
                )}
              />
              <span className="text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                {t("statsView.contextBar.title")}
              </span>
              <span
                className={cn(
                  "rounded-full px-2 py-0.5 font-mono text-[11px] font-medium",
                  ctxPct >= 90
                    ? "bg-rose-50 text-rose-600 dark:bg-rose-500/16 dark:text-rose-400"
                    : ctxPct >= 75
                      ? "bg-amber-50 text-amber-700 dark:bg-amber-500/16 dark:text-amber-400"
                      : "bg-zinc-100 text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300",
                )}
              >
                {ctxPct}%
              </span>
              {ctxPct >= 75 && (
                <span
                  className={cn(
                    "text-[11.5px]",
                    ctxPct >= 90
                      ? "text-rose-600 dark:text-rose-400"
                      : "text-amber-600 dark:text-amber-400",
                  )}
                >
                  {ctxPct >= 90
                    ? t("statsView.contextBar.warnCritical")
                    : t("statsView.contextBar.warnHigh")}
                </span>
              )}
            </div>
            <div className="flex items-center gap-2">
              <span className="font-mono text-[12px] text-zinc-500 dark:text-zinc-400">
                {formatTokens(stats.contextTokens)} / {formatCompactLimit(effectiveLimit)} tok
              </span>
              {onCompact && (
                <Button
                  variant={ctxPct >= 75 ? "primary" : "outline"}
                  size="sm"
                  disabled={compacting}
                  onClick={onCompact}
                >
                  {compacting ? (
                    <>
                      <Loader2 className="h-3.5 w-3.5 animate-spin" />
                      <span>{t("statsView.contextBar.compacting")}</span>
                    </>
                  ) : (
                    <>
                      <Minimize2 className="h-3.5 w-3.5" />
                      <span>{t("statsView.contextBar.compact")}</span>
                    </>
                  )}
                </Button>
              )}
            </div>
          </div>
          <div className="mt-3 h-2 overflow-hidden rounded-full bg-zinc-100 dark:bg-zinc-800">
            <div
              className={cn(
                "h-full rounded-full transition-all duration-300",
                ctxPct >= 90
                  ? "bg-rose-500"
                  : ctxPct >= 75
                    ? "bg-amber-500"
                    : "bg-blue-500",
              )}
              style={{ width: `${Math.max(ctxPct > 0 ? 2 : 0, ctxPct)}%` }}
            />
          </div>
        </div>

        {/* 4 KPI cards */}
        <div className="grid grid-cols-1 gap-3.5 sm:grid-cols-2 lg:grid-cols-4">
          {cards.map((card) => (
            <div
              key={card.id}
              className="rounded-2xl border border-zinc-200/80 bg-white p-4 shadow-[0_1px_2px_rgba(0,0,0,0.02)] dark:border-zinc-800 dark:bg-[#161619]"
            >
              <div className="flex items-center justify-between text-[12px] text-zinc-500 dark:text-zinc-400">
                <span>{card.label}</span>
                {card.icon}
              </div>
              <div className="mt-2 font-mono text-[20px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
                {card.value}
              </div>
              <div className="mt-1 text-[11.5px] leading-snug text-zinc-400">{card.sub}</div>
            </div>
          ))}
        </div>

        {/* Multi-Session Context Watermarks (Attio-style DataGrid with Pinned Column & Footer Summary) */}
        {recentSessions.length > 0 && (
          <DataGrid
            rows={visibleSessions}
            getRowKey={(sess) => sess.sessionId}
            isRowActive={(sess) => sess.sessionId === activeSessionId || Boolean(sess.isCurrent)}
            onRowClick={(sess) => onResumeSession?.(sess.sessionId)}
            emptyMessage={t("statsView.sessions.noMatch", { query: sessionQuery })}
            toolbar={
              <>
                <div className="flex items-center gap-2 text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                  <MessageSquare className="h-4 w-4 text-zinc-400" />
                  <span>{t("statsView.sessions.title")}</span>
                  <span className="rounded-full bg-zinc-200/75 px-2 py-0.5 font-mono text-[11px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                    {filteredSessions.length}
                  </span>
                </div>
                <div className="flex items-center gap-2">
                  <div className="flex h-7 items-center gap-1.5 rounded-lg border border-zinc-200/90 bg-white px-2 text-[12px] dark:border-zinc-700/80 dark:bg-zinc-900">
                    <Search className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                    <input
                      type="text"
                      value={sessionQuery}
                      onChange={(e) => setSessionQuery(e.target.value)}
                      placeholder={t("statsView.sessions.searchPlaceholder")}
                      className="w-36 bg-transparent text-[12px] text-zinc-800 placeholder:text-zinc-400 focus:outline-none dark:text-zinc-100"
                    />
                  </div>
                  {filteredSessions.length > 6 && !sessionQuery.trim() && (
                    <button
                      type="button"
                      onClick={() => setShowAllSessions((v) => !v)}
                      className="inline-flex items-center gap-1 rounded-lg px-2 py-1 text-[12px] text-zinc-500 transition-colors hover:bg-zinc-100 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                    >
                      <span>
                        {showAllSessions
                          ? t("statsView.sessions.collapse")
                          : t("statsView.sessions.expandAll", { count: filteredSessions.length })}
                      </span>
                      <ChevronDown
                        className={cn("h-3.5 w-3.5 transition-transform", showAllSessions && "rotate-180")}
                      />
                    </button>
                  )}
                </div>
              </>
            }
            columns={[
              {
                id: "session",
                header: t("statsView.sessions.colSession"),
                headerIcon: <MessageSquare className="h-3.5 w-3.5" />,
                pinned: true,
                minWidth: "220px",
                render: (sess) => {
                  const isCurrent = sess.sessionId === activeSessionId || Boolean(sess.isCurrent)
                  return (
                    <div className="flex min-w-0 items-center gap-2">
                      <span
                        className={cn(
                          "h-2 w-2 shrink-0 rounded-full",
                          isCurrent
                            ? "bg-blue-500"
                            : sess.status === "running"
                              ? "animate-pulse bg-emerald-500"
                              : "bg-zinc-300 dark:bg-zinc-600",
                        )}
                      />
                      <span className="max-w-[240px] truncate text-[12.5px] font-medium text-zinc-800 dark:text-zinc-100">
                        <HighlightText
                          text={sess.summary || t("statsView.sessions.untitled")}
                          query={sessionQuery}
                        />
                      </span>
                      <span className="shrink-0 font-mono text-[10px] text-zinc-400">
                        {sess.sessionId.slice(0, 7)}
                      </span>
                    </div>
                  )
                },
                footer: <span>{t("statsView.sessions.footerCount", { count: filteredSessions.length })}</span>,
              },
              {
                id: "tags",
                header: t("statsView.sessions.colWorkspaceModel"),
                headerIcon: <Tag className="h-3.5 w-3.5" />,
                minWidth: "180px",
                render: (sess) => {
                  const tags: DataGridTagItem[] = []
                  const wsLabel = sess.workspaceName || workspaceName || "workspace"
                  tags.push({ label: wsLabel, tone: "blue" })
                  if (sess.model) {
                    tags.push({ label: sess.model, tone: "violet" })
                  }
                  if (sess.status === "running") {
                    tags.push({ label: t("statsView.sessions.statusRunning"), tone: "emerald" })
                  }
                  return <DataGridTags items={tags} maxVisible={2} />
                },
                footer: <span className="text-zinc-400">{t("statsView.sessions.footerSortedByUpdated")}</span>,
              },
              {
                id: "tokens",
                header: t("statsView.sessions.colContextTokens"),
                headerIcon: <Database className="h-3.5 w-3.5" />,
                align: "right",
                minWidth: "130px",
                render: (sess) => {
                  const isCurrent = sess.sessionId === activeSessionId || Boolean(sess.isCurrent)
                  const sTokens = isCurrent ? stats.contextTokens || 0 : sess.contextTokens ?? 0
                  const sLimit = Math.max(
                    1024,
                    isCurrent ? effectiveLimit : sess.contextLimit || effectiveLimit,
                  )
                  return (
                    <span className="font-mono text-[11.5px] text-zinc-600 dark:text-zinc-300">
                      {sTokens > 0
                        ? `${formatTokens(sTokens)} / ${formatCompactLimit(sLimit)}`
                        : `— / ${formatCompactLimit(sLimit)}`}
                    </span>
                  )
                },
                footer: (
                  <span>
                    {t("statsView.sessions.footerTotal", { tokens: formatTokens(sessionAgg.totalTok) })}
                  </span>
                ),
              },
              {
                id: "watermark",
                header: t("statsView.sessions.colWatermark"),
                headerIcon: <Gauge className="h-3.5 w-3.5" />,
                align: "right",
                minWidth: "100px",
                render: (sess) => {
                  const isCurrent = sess.sessionId === activeSessionId || Boolean(sess.isCurrent)
                  const sTokens = isCurrent ? stats.contextTokens || 0 : sess.contextTokens ?? 0
                  const sLimit = Math.max(
                    1024,
                    isCurrent ? effectiveLimit : sess.contextLimit || effectiveLimit,
                  )
                  const sPct = Math.min(100, Math.round((sTokens / sLimit) * 100))
                  return (
                    <div className="inline-flex items-center justify-end gap-1.5">
                      <SessionContextRing percent={sPct} />
                      <span
                        className={cn(
                          "w-8 text-right font-mono text-[11.5px] font-medium",
                          sPct > 85
                            ? "text-rose-600 dark:text-rose-400"
                            : sPct > 60
                              ? "text-amber-600 dark:text-amber-400"
                              : "text-zinc-600 dark:text-zinc-300",
                        )}
                      >
                        {sPct}%
                      </span>
                    </div>
                  )
                },
                footer: <span>{t("statsView.sessions.footerAverage", { pct: sessionAgg.avgPct })}</span>,
              },
            ]}
          />
        )}

        <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
          {/* Entity Distribution */}
          <div className="rounded-2xl border border-zinc-200/80 bg-white p-5 dark:border-zinc-800 dark:bg-[#161619]">
            <div className="mb-4 flex items-center gap-2 text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              <Layers className="h-4 w-4 text-zinc-400" />
              <span>{t("statsView.entityDistribution.title")}</span>
            </div>
            <div className="space-y-3">
              {kindRows.map((row) => {
                const count = byKind[row.key] || 0
                const pct = Math.round((count / totalEntities) * 100)
                return (
                  <div key={row.key} className="space-y-1">
                    <div className="flex items-center justify-between text-[12px]">
                      <span className="text-zinc-600 dark:text-zinc-300">{row.label}</span>
                      <span className="font-mono text-zinc-500">{count}</span>
                    </div>
                    <div className="h-1.5 overflow-hidden rounded-full bg-zinc-100 dark:bg-zinc-800">
                      <div
                        className={`h-full rounded-full ${row.color} transition-all`}
                        style={{ width: `${Math.max(count > 0 ? 4 : 0, pct)}%` }}
                      />
                    </div>
                  </div>
                )
              })}
            </div>
          </div>

          {/* Tool Breakdown */}
          <div className="rounded-2xl border border-zinc-200/80 bg-white p-5 dark:border-zinc-800 dark:bg-[#161619]">
            <div className="mb-4 flex items-center gap-2 text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              <Wrench className="h-4 w-4 text-zinc-400" />
              <span>{t("statsView.toolBreakdown.title")}</span>
            </div>
            {toolEntries.length === 0 ? (
              <div className="py-8 text-center text-[12.5px] text-zinc-400">
                {t("statsView.toolBreakdown.empty")}
              </div>
            ) : (
              <div className="space-y-2.5">
                {toolEntries.map(([name, count]) => (
                  <div
                    key={name}
                    className="flex items-center justify-between rounded-xl border border-zinc-100 bg-zinc-50/70 px-3 py-2 dark:border-zinc-800/80 dark:bg-[#0C0C0E]/80"
                  >
                    <span className="font-mono text-[12.5px] text-zinc-800 dark:text-zinc-200">
                      {name}
                    </span>
                    <span className="rounded-md bg-white px-2 py-0.5 font-mono text-[11.5px] text-zinc-600 shadow-2xs dark:bg-zinc-800 dark:text-zinc-300">
                      {t("statsView.toolBreakdown.countUnit", { count })}
                    </span>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  )
}

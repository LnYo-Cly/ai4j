import {
  Activity, CalendarDays, ChevronDown, Cpu, Database, Flame, Gauge, GitBranch,
  Layers, Loader2, MessageSquare, Minimize2, RefreshCw, Sparkles, Wrench,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  DataTable, EmptyState, KvGrid, PageShell, SearchField, SectionCard, StatusPill,
} from "@/components/control-plane/controlPlanePrimitives"
import { Button } from "@/components/ui/button"
import { HighlightText } from "@/components/ui/marker"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { cn, formatTokens } from "@/lib/utils"
import type { HeatmapDayItem, SessionListItem, SessionStats, StatsHeatmapResponse } from "@/types"

type HeatmapMetric = "tokens" | "cache" | "turns"
const EMPTY_HEATMAP: StatsHeatmapResponse = { days: [], streakDays: 0, peakTokens: 0, totalTokens30d: 0, totalCost30dUsd: 0 }
const SWATCHES: Record<0 | 1 | 2 | 3 | 4, string> = {
  0: "bg-[var(--ai4j-surface-2)]",
  1: "bg-[color-mix(in_srgb,var(--ai4j-accent)_22%,var(--ai4j-surface-2))]",
  2: "bg-[color-mix(in_srgb,var(--ai4j-accent)_45%,var(--ai4j-surface-2))]",
  3: "bg-[color-mix(in_srgb,var(--ai4j-accent)_72%,var(--ai4j-surface-2))]",
  4: "bg-[var(--ai4j-accent)]",
}
const KIND_META = [["user", "bg-blue-500"], ["context", "bg-emerald-500"], ["thinking", "bg-sky-500 dark:bg-cyan-400"], ["assistant", "bg-violet-500"], ["tool", "bg-amber-500"]] as const
const toIso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`
const metricVal = (d: HeatmapDayItem | null, m: HeatmapMetric) => (!d ? 0 : m === "cache" ? d.cacheReadTokens || 0 : m === "turns" ? d.turns || 0 : d.totalTokens || 0)
const levelOf = (v: number, max: number): 0 | 1 | 2 | 3 | 4 => (!v || v <= 0 || max <= 0 ? 0 : v / max <= 0.2 ? 1 : v / max <= 0.45 ? 2 : v / max <= 0.75 ? 3 : 4)
const compactLimit = (n: number) => (n >= 1_000_000 ? `${(n / 1_000_000).toFixed(1).replace(/\.0$/, "")}M` : n >= 1_000 ? `${Math.round(n / 1_000)}K` : String(n))

function TokenCalendarHeatmapCard({ fetchHeatmap }: { fetchHeatmap?: (days?: number) => Promise<StatsHeatmapResponse> }) {
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const [data, setData] = useState<StatsHeatmapResponse>(EMPTY_HEATMAP)
  const [loading, setLoading] = useState(false)
  const [metric, setMetric] = useState<HeatmapMetric>("tokens")
  const [hovered, setHovered] = useState<{ date: string; item: HeatmapDayItem | null } | null>(null)

  useEffect(() => {
    if (!fetchHeatmap) return
    let cancelled = false
    setLoading(true)
    void fetchHeatmap(182)
      .then((res) => { if (!cancelled) setData(res) })
      .catch(() => { if (!cancelled) setData(EMPTY_HEATMAP) })
      .finally(() => { if (!cancelled) setLoading(false) })
    return () => { cancelled = true }
  }, [fetchHeatmap])

  const { weeks, monthLabels, maxVal, peakVal } = useMemo(() => {
    const byDate = new Map((data.days ?? []).filter((d) => d?.date).map((d) => [d.date, d]))
    const now = new Date()
    const today = new Date(now.getFullYear(), now.getMonth(), now.getDate())
    const startOffset = 26 * 7 - 1 - (6 - today.getDay())
    const months: Array<{ weekIdx: number; label: string }> = []
    let lastMonth = -1
    let maxM = 0
    const grid = Array.from({ length: 26 }, (_, w) =>
      Array.from({ length: 7 }, (_, d) => {
        const cur = new Date(today.getFullYear(), today.getMonth(), today.getDate() - startOffset + w * 7 + d)
        const iso = toIso(cur)
        const inFuture = cur.getTime() > today.getTime()
        const item = inFuture ? null : (byDate.get(iso) ?? null)
        maxM = Math.max(maxM, metricVal(item, metric))
        if (d === 0 && cur.getMonth() !== lastMonth && !inFuture) {
          lastMonth = cur.getMonth()
          months.push({ weekIdx: w, label: isEn ? cur.toLocaleString("en-US", { month: "short" }) : `${lastMonth + 1}月` })
        }
        return { date: iso, inFuture, item }
      }),
    )
    const cutoff = today.getTime() - 29 * 86_400_000
    const peak30 = (data.days ?? []).reduce((best, d) => {
      const ts = new Date(`${d.date}T00:00:00`).getTime()
      return ts >= cutoff && ts <= today.getTime() ? Math.max(best, metricVal(d, metric)) : best
    }, 0)
    return { weeks: grid, monthLabels: months, maxVal: maxM, peakVal: peak30 || (metric === "tokens" ? data.peakTokens || 0 : maxM) }
  }, [data, isEn, metric])

  const hi = hovered?.item
  const hasHi = Boolean(hi && (hi.totalTokens > 0 || hi.turns > 0))
  const cacheHitPct = hi ? Math.round(((hi.cacheReadTokens || 0) / Math.max(1, (hi.inputTokens || 0) + (hi.cacheReadTokens || 0))) * 100) : 0

  return (
    <SectionCard
      padded
      title={t("statsView.heatmap.title")}
      icon={<CalendarDays className="h-4 w-4 text-[var(--ai4j-accent)]" />}
      badge={
        <>
          {loading && <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-text-dim)]" />}
          <StatusPill mono variant="blue"><Flame className="h-3 w-3" />{t("statsView.heatmap.streakPill", { days: data.streakDays || 0 })}</StatusPill>
          <StatusPill mono><Sparkles className="h-3 w-3 text-[var(--ai4j-accent)]" />{t("statsView.heatmap.peakPill", { value: metric === "turns" ? `${peakVal}` : formatTokens(peakVal) })}</StatusPill>
          {data.totalTokens30d > 0 && <StatusPill mono className="hidden sm:inline-flex">{t("statsView.heatmap.total30dPill", { tokens: formatTokens(data.totalTokens30d) })}</StatusPill>}
        </>
      }
      actions={<SegmentedControl<HeatmapMetric> size="sm" value={metric} onValueChange={setMetric} options={[{ value: "tokens", label: t("statsView.heatmap.metricTokens") }, { value: "cache", label: t("statsView.heatmap.metricCache") }, { value: "turns", label: t("statsView.heatmap.metricTurns") }]} />}
    >
      <div className="overflow-x-auto pb-1">
        <div className="inline-flex min-w-full flex-col gap-1.5">
          <div className="grid grid-cols-[26px_1fr] items-center gap-2">
            <div />
            <div className="relative h-4 text-[10.5px] text-[var(--ai4j-text-dim)]">
              {monthLabels.map((m) => <span key={`${m.weekIdx}-${m.label}`} style={{ left: `${(m.weekIdx / 26) * 100}%` }} className="absolute top-0 whitespace-nowrap">{m.label}</span>)}
            </div>
          </div>
          <div className="grid grid-cols-[26px_1fr] items-start gap-2">
            <div className="grid grid-rows-7 gap-[3px] text-[10px] leading-[12px] text-[var(--ai4j-text-dim)] select-none">
              {["", isEn ? "Mon" : "一", "", isEn ? "Wed" : "三", "", isEn ? "Fri" : "五", ""].map((d, i) => <span key={i}>{d}</span>)}
            </div>
            <div className="grid gap-[3px]" style={{ gridTemplateColumns: "repeat(26, minmax(11px, 1fr))" }}>
              {weeks.map((col, wIdx) => (
                <div key={`w-${wIdx}`} className="grid grid-rows-7 gap-[3px]">
                  {col.map((cell) => (
                    <button key={cell.date} type="button" disabled={cell.inFuture} onMouseEnter={() => !cell.inFuture && setHovered({ date: cell.date, item: cell.item })} onMouseLeave={() => setHovered((cur) => (cur?.date === cell.date ? null : cur))} aria-label={cell.date} className={cn("aspect-square w-full min-w-[10px] max-w-[14px] rounded-[3px] transition-transform", cell.inFuture ? "bg-[var(--ai4j-surface-1)] opacity-25" : cn(SWATCHES[levelOf(metricVal(cell.item, metric), maxVal)], "cursor-pointer hover:scale-125 hover:ring-2 hover:ring-[var(--ai4j-accent)]/60"))} />
                  ))}
                </div>
              ))}
            </div>
          </div>
        </div>
      </div>
      <div className="mt-3 flex flex-wrap items-center justify-between gap-3 border-t border-[var(--ai4j-border-subtle)] pt-2.5 text-[11.5px]">
        <div className="flex min-h-[20px] flex-wrap items-center gap-x-3 gap-y-1 text-[var(--ai4j-text-muted)]">
          {hovered ? (hasHi && hi ? (
            <>
              <span className="font-mono font-semibold text-[var(--ai4j-text-primary)]">{hovered.date}</span>
              <span>{t("statsView.heatmap.tooltipTokens")}: <strong className="font-mono text-[var(--ai4j-text-primary)]">{formatTokens(hi.totalTokens)}</strong></span>
              <span>{t("statsView.heatmap.tooltipCacheHit")}: <strong className="font-mono text-emerald-600 dark:text-emerald-400">{cacheHitPct}%</strong></span>
              <span>{t("statsView.heatmap.tooltipTurns")}: <strong className="font-mono text-[var(--ai4j-text-primary)]">{hi.turns}</strong></span>
              {hi.topModel && <span>{t("statsView.heatmap.tooltipTopModel")}: <strong className="font-mono text-[var(--ai4j-accent)]">{hi.topModel}</strong></span>}
            </>
          ) : <span><strong className="font-mono font-medium text-[var(--ai4j-text-primary)]">{hovered.date}</strong> {t("statsView.heatmap.noActivity")}</span>) : (
            <span className="text-[11px] text-[var(--ai4j-text-dim)]">{data.totalTokens30d > 0 ? t("statsView.heatmap.total30dPill", { tokens: formatTokens(data.totalTokens30d) }) : t("statsView.heatmap.noActivity")}</span>
          )}
        </div>
        <div className="flex shrink-0 items-center gap-1.5 text-[10.5px] text-[var(--ai4j-text-dim)]">
          <span>{t("statsView.heatmap.less")}</span>
          {([0, 1, 2, 3, 4] as const).map((lvl) => <span key={lvl} className={cn("h-2.5 w-2.5 rounded-[2.5px]", SWATCHES[lvl])} />)}
          <span>{t("statsView.heatmap.more")}</span>
        </div>
      </div>
    </SectionCard>
  )
}

export interface StatsViewProps {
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
}

export function StatsView(props: StatsViewProps) {
  const { stats, model, sessions, activeSessionId, workspaceName, contextLimit, compacting, fetchHeatmap, onCompact, onOpenTrajectory, onResumeSession, onRefreshModelMeta } = props
  const { t } = useTranslation()
  const [showAllSessions, setShowAllSessions] = useState(false)
  const [sessionQuery, setSessionQuery] = useState("")

  const effectiveLimit = Math.max(1024, contextLimit || stats.contextLimit || 128000)
  const ctxPct = Math.min(100, Math.round(((stats.contextTokens || 0) / effectiveLimit) * 100))
  const cachePct = Math.min(100, Math.max(0, Math.round(stats.cacheHitPercent || 0)))
  const byKind = stats.byKind || {}
  const toolEntries = Object.entries(stats.toolBreakdown || {}).sort((a, b) => b[1] - a[1])
  const totalEntities = Math.max(1, KIND_META.reduce((sum, [k]) => sum + (byKind[k] || 0), 0))
  const ctxTone = ctxPct >= 90 ? "rose" : ctxPct >= 75 ? "amber" : "blue"

  const { allCount, filteredSessions } = useMemo(() => {
    const active = [...(sessions ?? []).filter((s) => !s.archived)].sort((a, b) => {
      const aCur = a.sessionId === activeSessionId || Boolean(a.isCurrent) ? 1 : 0
      const bCur = b.sessionId === activeSessionId || Boolean(b.isCurrent) ? 1 : 0
      return aCur !== bCur ? bCur - aCur : (b.updatedAt ?? b.createdAt ?? 0) - (a.updatedAt ?? a.createdAt ?? 0)
    })
    const q = sessionQuery.trim().toLowerCase()
    return { allCount: active.length, filteredSessions: q ? active.filter((s) => `${s.summary || ""} ${s.sessionId} ${s.model || ""} ${s.workspaceName || ""}`.toLowerCase().includes(q)) : active }
  }, [sessions, activeSessionId, sessionQuery])

  const visibleSessions = showAllSessions || sessionQuery.trim().length > 0 ? filteredSessions : filteredSessions.slice(0, 6)
  const metricsOf = (s: SessionListItem) => {
    const isCur = s.sessionId === activeSessionId || Boolean(s.isCurrent)
    return { tok: isCur ? stats.contextTokens || 0 : s.contextTokens ?? 0, lim: Math.max(1024, isCur ? effectiveLimit : s.contextLimit || effectiveLimit) }
  }
  const totalSessionTok = filteredSessions.reduce((sum, s) => sum + metricsOf(s).tok, 0)

  return (
    <PageShell maxWidth="4xl" className="bg-[var(--ai4j-surface-0)]" innerClassName="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h2 className="text-[17px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t("statsView.header.title")}</h2>
          <p className="mt-0.5 flex items-center gap-2 text-[12.5px] text-[var(--ai4j-text-muted)]">
            <span>{t("statsView.header.activeModel")}<span className="font-mono text-[var(--ai4j-text-primary)]">{model}</span><span className="ml-1.5 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-secondary)]">{compactLimit(effectiveLimit)}</span></span>
            {onRefreshModelMeta && <button type="button" onClick={onRefreshModelMeta} title={t("statsView.header.syncMetaTitle")} className="inline-flex cursor-pointer items-center gap-1 rounded-md px-1.5 py-0.5 text-[11.5px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><RefreshCw className="h-3 w-3" /><span>{t("statsView.header.syncMeta")}</span></button>}
          </p>
        </div>
        {onOpenTrajectory && <Button variant="outline" size="sm" onClick={onOpenTrajectory}><GitBranch className="h-3.5 w-3.5" /><span>{t("statsView.header.viewTrajectory")}</span></Button>}
      </div>

      <TokenCalendarHeatmapCard fetchHeatmap={fetchHeatmap} />

      <SectionCard
        padded
        className={ctxTone === "rose" ? "border-rose-300/90 dark:border-rose-900/70" : ctxTone === "amber" ? "border-amber-300/90 dark:border-amber-900/70" : undefined}
        title={t("statsView.contextBar.title")}
        icon={<Cpu className={cn("h-4 w-4", ctxTone === "rose" ? "text-rose-500" : ctxTone === "amber" ? "text-amber-500" : "text-blue-500")} />}
        badge={<><StatusPill mono variant={ctxTone === "blue" ? "default" : ctxTone}>{formatTokens(stats.contextTokens)} / {compactLimit(effectiveLimit)}</StatusPill>{ctxPct >= 75 && <span className={cn("text-[11.5px] font-normal", ctxTone === "rose" ? "text-rose-600 dark:text-rose-400" : "text-amber-600 dark:text-amber-400")}>{t(ctxPct >= 90 ? "statsView.contextBar.warnCritical" : "statsView.contextBar.warnHigh")}</span>}</>}
        actions={onCompact && <Button variant={ctxPct >= 75 ? "primary" : "outline"} size="sm" disabled={compacting} onClick={onCompact}>{compacting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Minimize2 className="h-3.5 w-3.5" />}<span>{t(compacting ? "statsView.contextBar.compacting" : "statsView.contextBar.compact")}</span></Button>}
      >
        <div className="h-2 overflow-hidden rounded-full bg-[var(--ai4j-surface-2)]">
          <div className={cn("h-full rounded-full transition-all duration-300", ctxTone === "rose" ? "bg-rose-500" : ctxTone === "amber" ? "bg-amber-500" : "bg-blue-500")} style={{ width: `${Math.max(ctxPct > 0 ? 2 : 0, ctxPct)}%` }} />
        </div>
      </SectionCard>

      <KvGrid items={[
        { key: "turns-steps", label: t("statsView.cards.turnsStepsLabel"), value: t("statsView.cards.turnsStepsValue", { turns: stats.turns, steps: stats.steps }), hint: t("statsView.cards.turnsStepsSub", { toolCalls: stats.toolCalls, errors: stats.errorCount }), icon: <Activity className="h-4 w-4 text-blue-500" /> },
        { key: "total-tokens", label: t("statsView.cards.totalTokensLabel"), value: formatTokens(stats.totalTokens), hint: stats.tokensPerSec ? t("statsView.cards.totalTokensSubRate", { rate: stats.tokensPerSec.toFixed(0) }) : t("statsView.cards.totalTokensSubPending"), icon: <Database className="h-4 w-4 text-violet-500" /> },
        { key: "prefix-cache", label: t("statsView.cards.prefixCacheLabel"), value: `${cachePct}%`, hint: t("statsView.cards.prefixCacheSub"), icon: <Gauge className="h-4 w-4 text-emerald-500" /> },
        { key: "context-usage", label: t("statsView.cards.contextUsageLabel"), value: formatTokens(stats.contextTokens), hint: `${formatTokens(stats.contextTokens)} / ${compactLimit(effectiveLimit)}`, icon: <Cpu className="h-4 w-4 text-amber-500" /> },
      ]} />

      {allCount > 0 && (
        <SectionCard
          title={t("statsView.sessions.title")}
          count={filteredSessions.length}
          subtitle={`${t("statsView.sessions.footerTotal", { tokens: formatTokens(totalSessionTok) })} · ${t("statsView.sessions.footerSortedByUpdated")}`}
          icon={<MessageSquare className="h-4 w-4 text-[var(--ai4j-text-dim)]" />}
          actions={
            <>
              <SearchField value={sessionQuery} onChange={setSessionQuery} placeholder={t("statsView.sessions.searchPlaceholder")} className="w-44" inputClassName="h-7" />
              {filteredSessions.length > 6 && !sessionQuery.trim() && (
                <button type="button" onClick={() => setShowAllSessions((v) => !v)} className="inline-flex cursor-pointer items-center gap-1 rounded-lg px-2 py-1 text-[12px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                  <span>{showAllSessions ? t("statsView.sessions.collapse") : t("statsView.sessions.expandAll", { count: filteredSessions.length })}</span>
                  <ChevronDown className={cn("h-3.5 w-3.5 transition-transform", showAllSessions && "rotate-180")} />
                </button>
              )}
            </>
          }
        >
          <DataTable
            rows={visibleSessions}
            getRowKey={(s) => s.sessionId}
            isRowActive={(s) => s.sessionId === activeSessionId || Boolean(s.isCurrent)}
            onRowClick={(s) => onResumeSession?.(s.sessionId)}
            emptyText={t("statsView.sessions.noMatch", { query: sessionQuery })}
            columns={[
              { id: "session", header: t("statsView.sessions.colSession"), render: (s) => (
                <div className="flex min-w-0 items-center gap-2">
                  <span className={cn("h-2 w-2 shrink-0 rounded-full", s.sessionId === activeSessionId || s.isCurrent ? "bg-blue-500" : s.status === "running" ? "animate-pulse bg-emerald-500" : "bg-[var(--ai4j-border-strong)]")} />
                  <span className="max-w-[240px] truncate font-medium text-[var(--ai4j-text-primary)]"><HighlightText text={s.summary || t("statsView.sessions.untitled")} query={sessionQuery} /></span>
                  <span className="shrink-0 font-mono text-[10px] text-[var(--ai4j-text-dim)]">{s.sessionId.slice(0, 7)}</span>
                </div>
              ) },
              { id: "tags", header: t("statsView.sessions.colWorkspaceModel"), render: (s) => (
                <div className="flex flex-wrap items-center gap-1">
                  <StatusPill variant="blue" label={s.workspaceName || workspaceName || "workspace"} />
                  {s.model && <StatusPill variant="violet" label={s.model} />}
                  {s.status === "running" && <StatusPill variant="emerald" label={t("statsView.sessions.statusRunning")} />}
                </div>
              ) },
              { id: "tokens", header: t("statsView.sessions.colContextTokens"), align: "right", render: (s) => {
                const { tok, lim } = metricsOf(s)
                return <span className="font-mono text-[11.5px] text-[var(--ai4j-text-secondary)]">{tok > 0 ? `${formatTokens(tok)} / ${compactLimit(lim)}` : `— / ${compactLimit(lim)}`}</span>
              } },
            ]}
          />
        </SectionCard>
      )}

      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        <SectionCard padded title={t("statsView.entityDistribution.title")} icon={<Layers className="h-4 w-4 text-[var(--ai4j-text-dim)]" />} bodyClassName="space-y-3">
          {KIND_META.map(([key, color]) => {
            const count = byKind[key] || 0
            return (
              <div key={key} className="space-y-1">
                <div className="flex items-center justify-between text-[12px]">
                  <span className="text-[var(--ai4j-text-secondary)]">{t(`statsView.kinds.${key}`)}</span>
                  <span className="font-mono text-[var(--ai4j-text-muted)]">{count}</span>
                </div>
                <div className="h-1.5 overflow-hidden rounded-full bg-[var(--ai4j-surface-2)]">
                  <div className={`h-full rounded-full ${color} transition-all`} style={{ width: `${Math.max(count > 0 ? 4 : 0, Math.round((count / totalEntities) * 100))}%` }} />
                </div>
              </div>
            )
          })}
        </SectionCard>
        <SectionCard padded title={t("statsView.toolBreakdown.title")} icon={<Wrench className="h-4 w-4 text-[var(--ai4j-text-dim)]" />}>
          {toolEntries.length === 0 ? <EmptyState compact title={t("statsView.toolBreakdown.empty")} /> : (
            <div className="space-y-2.5">
              {toolEntries.map(([name, count]) => (
                <div key={name} className="flex items-center justify-between rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2">
                  <span className="font-mono text-[12.5px] text-[var(--ai4j-text-primary)]">{name}</span>
                  <span className="rounded-md bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-[11.5px] text-[var(--ai4j-text-secondary)] shadow-2xs">{t("statsView.toolBreakdown.countUnit", { count })}</span>
                </div>
              ))}
            </div>
          )}
        </SectionCard>
      </div>
    </PageShell>
  )
}

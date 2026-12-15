import type {
  HeatmapDayItem,
  HeatmapHourItem,
  HeatmapModelUsage,
  StatsHeatmapResponse,
} from "@/types"

export type UsageRange = "today" | "24h" | "7d" | "30d" | "all" | "custom"

export interface CustomDateRange {
  start: string
  end: string
}

export interface UsageSummary {
  activeDays: number
  activeHours: number
  totalTokens: number
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheHitPercent: number
  turns: number
  estimatedCostUsd: number
  peakTokens: number
  peakLabel: string
  streakDays: number
}

export interface ModelUsageRow {
  model: string
  totalTokens: number
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheHitPercent: number
  turns: number
  estimatedCostUsd: number
  sharePercent: number
}

export interface UsageBreakdownRow {
  key: string
  label: string
  totalTokens: number
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheHitPercent: number
  turns: number
  estimatedCostUsd: number
  topModel: string
}

export interface UsageOverview {
  summary: UsageSummary
  models: ModelUsageRow[]
  breakdownKind: "daily" | "hourly"
  breakdownRows: UsageBreakdownRow[]
}

export function toLocalIsoDate(date: Date): string {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`
}

export function defaultCustomRange(referenceDate: Date = new Date()): CustomDateRange {
  const today = new Date(referenceDate.getFullYear(), referenceDate.getMonth(), referenceDate.getDate())
  const start = new Date(today.getFullYear(), today.getMonth(), today.getDate() - 29)
  return { start: toLocalIsoDate(start), end: toLocalIsoDate(today) }
}

export function formatUsd(cost: number | undefined | null): string {
  if (!cost || cost <= 0) return "$0.00"
  if (cost < 0.01) return `$${cost.toFixed(4)}`
  return `$${cost.toFixed(2)}`
}

export function computeCacheHitPercent(inputTokens: number, cacheReadTokens: number): number {
  const safeCache = Math.max(0, cacheReadTokens || 0)
  const denom = Math.max(inputTokens || 0, safeCache)
  if (safeCache <= 0 || denom <= 0) return 0
  return Math.min(100, Math.round((safeCache / denom) * 100))
}

export function resolveTopModel(
  bucket: Pick<HeatmapDayItem, "topModel" | "byModel"> | null | undefined,
): string {
  if (!bucket) return ""
  if (bucket.topModel && bucket.topModel.trim()) return bucket.topModel.trim()
  const entries = Object.entries(bucket.byModel ?? {})
  if (entries.length === 0) return ""
  let bestName = ""
  let bestTokens = -1
  let bestTurns = -1
  for (const [name, mb] of entries) {
    const tok = mb?.totalTokens || 0
    const turns = mb?.turns || 0
    if (tok > bestTokens || (tok === bestTokens && turns > bestTurns)) {
      bestName = name
      bestTokens = tok
      bestTurns = turns
    }
  }
  return bestName
}

export function formatHourLabel(hourKey: string): string {
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2})$/.exec(hourKey.trim())
  if (!m) return hourKey
  return `${m[2]}-${m[3]} ${m[4]}:00`
}

function parseIsoDayMs(iso: string): number {
  const parts = iso.split("-")
  if (parts.length !== 3) return Number.NaN
  const y = Number(parts[0])
  const m = Number(parts[1])
  const d = Number(parts[2])
  if (!Number.isFinite(y) || !Number.isFinite(m) || !Number.isFinite(d)) return Number.NaN
  return new Date(y, m - 1, d).getTime()
}

export function mergeAllRecordedDays(data: StatsHeatmapResponse): HeatmapDayItem[] {
  const byDate = new Map<string, HeatmapDayItem>()
  for (const d of data.days ?? []) {
    if (d?.date) byDate.set(d.date, d)
  }
  for (const d of data.allDays ?? []) {
    if (d?.date) byDate.set(d.date, d)
  }
  return Array.from(byDate.values()).sort((a, b) => a.date.localeCompare(b.date))
}

function buildModelRows(
  modelMap: Map<string, HeatmapModelUsage>,
  totalTokens: number,
): ModelUsageRow[] {
  return Array.from(modelMap.entries())
    .map(([model, b]) => ({
      model,
      totalTokens: b.totalTokens,
      inputTokens: b.inputTokens,
      outputTokens: b.outputTokens,
      cacheReadTokens: b.cacheReadTokens,
      cacheHitPercent: computeCacheHitPercent(b.inputTokens, b.cacheReadTokens),
      turns: b.turns,
      estimatedCostUsd: b.estimatedCostUsd,
      sharePercent: totalTokens > 0 ? Math.round((b.totalTokens / totalTokens) * 100) : 0,
    }))
    .sort((a, b) => (b.totalTokens !== a.totalTokens ? b.totalTokens - a.totalTokens : b.turns - a.turns))
}

function addModelUsage(
  modelMap: Map<string, HeatmapModelUsage>,
  modelId: string,
  bucket: HeatmapModelUsage,
) {
  const key = modelId.trim() || "unknown"
  const prev = modelMap.get(key) ?? {
    totalTokens: 0,
    inputTokens: 0,
    outputTokens: 0,
    cacheReadTokens: 0,
    turns: 0,
    estimatedCostUsd: 0,
  }
  prev.totalTokens += Math.max(0, bucket.totalTokens || 0)
  prev.inputTokens += Math.max(0, bucket.inputTokens || 0)
  prev.outputTokens += Math.max(0, bucket.outputTokens || 0)
  prev.cacheReadTokens += Math.max(0, bucket.cacheReadTokens || 0)
  prev.turns += Math.max(0, bucket.turns || 0)
  prev.estimatedCostUsd += Math.max(0, bucket.estimatedCostUsd || 0)
  modelMap.set(key, prev)
}

function buildRolling24hOverview(
  data: StatsHeatmapResponse,
  referenceDate: Date,
): UsageOverview | null {
  const r24 = data.rolling24h
  if (!r24) return null
  const hasReal24h = Boolean(r24.hasHourlyData) || (r24.totalTokens || 0) > 0 || (r24.turns || 0) > 0
  if (!hasReal24h) return null

  const totalTokens = Math.max(0, r24.totalTokens || 0)
  const inputTokens = Math.max(0, r24.inputTokens || 0)
  const outputTokens = Math.max(0, r24.outputTokens || 0)
  const cacheReadTokens = Math.max(0, r24.cacheReadTokens || 0)
  const turns = Math.max(0, r24.turns || 0)
  const estimatedCostUsd = Math.max(0, r24.estimatedCostUsd || 0)

  const modelMap = new Map<string, HeatmapModelUsage>()
  for (const [modelId, mb] of Object.entries(r24.byModel ?? {})) {
    if (mb && ((mb.totalTokens || 0) > 0 || (mb.turns || 0) > 0)) {
      addModelUsage(modelMap, modelId, mb)
    }
  }

  let peakTokens = 0
  let peakLabel = ""
  const hourlyRows: UsageBreakdownRow[] = []
  const rawHours: HeatmapHourItem[] = r24.hours ?? []
  for (const h of rawHours) {
    const hTok = Math.max(0, h.totalTokens || 0)
    const hIn = Math.max(0, h.inputTokens || 0)
    const hOut = Math.max(0, h.outputTokens || 0)
    const hCache = Math.max(0, h.cacheReadTokens || 0)
    const hTurns = Math.max(0, h.turns || 0)
    const hCost = Math.max(0, h.estimatedCostUsd || 0)
    if (hTok <= 0 && hTurns <= 0) continue
    const label = formatHourLabel(h.hour)
    if (hTok > peakTokens) {
      peakTokens = hTok
      peakLabel = label
    }
    hourlyRows.push({
      key: h.hour,
      label,
      totalTokens: hTok,
      inputTokens: hIn,
      outputTokens: hOut,
      cacheReadTokens: hCache,
      cacheHitPercent: computeCacheHitPercent(hIn, hCache),
      turns: hTurns,
      estimatedCostUsd: hCost,
      topModel: resolveTopModel(h),
    })
  }
  hourlyRows.sort((a, b) => b.key.localeCompare(a.key))

  // If hourly data exists with 0 in last 24h while today already has legacy daily tokens, let caller fallback
  if (totalTokens === 0 && turns === 0) {
    const todayIso = toLocalIsoDate(referenceDate)
    const todayDay = mergeAllRecordedDays(data).find((d) => d.date === todayIso)
    if (todayDay && ((todayDay.totalTokens || 0) > 0 || (todayDay.turns || 0) > 0)) {
      return null
    }
  }

  return {
    summary: {
      activeDays: totalTokens > 0 || turns > 0 ? 1 : 0,
      activeHours: hourlyRows.length,
      totalTokens,
      inputTokens,
      outputTokens,
      cacheReadTokens,
      cacheHitPercent: computeCacheHitPercent(inputTokens, cacheReadTokens),
      turns,
      estimatedCostUsd,
      peakTokens: peakTokens || totalTokens,
      peakLabel,
      streakDays: Math.max(0, data.streakDays || 0),
    },
    models: buildModelRows(modelMap, totalTokens),
    breakdownKind: "hourly",
    breakdownRows: hourlyRows,
  }
}

export function filterDaysForRange(
  days: HeatmapDayItem[],
  range: Exclude<UsageRange, "24h">,
  referenceDate: Date = new Date(),
  customRange?: CustomDateRange,
): HeatmapDayItem[] {
  const today = new Date(referenceDate.getFullYear(), referenceDate.getMonth(), referenceDate.getDate())
  const todayIso = toLocalIsoDate(today)
  const todayMs = today.getTime()

  if (range === "all") {
    return (days ?? []).filter((d) => Boolean(d?.date))
  }
  if (range === "today") {
    return (days ?? []).filter((d) => d?.date === todayIso)
  }
  if (range === "custom") {
    const fallback = defaultCustomRange(referenceDate)
    const sRaw = customRange?.start || fallback.start
    const eRaw = customRange?.end || fallback.end
    const startIso = sRaw <= eRaw ? sRaw : eRaw
    const endIso = sRaw <= eRaw ? eRaw : sRaw
    return (days ?? []).filter((d) => Boolean(d?.date) && d.date >= startIso && d.date <= endIso)
  }

  const windowDays = range === "7d" ? 7 : 30
  const cutoffMs = todayMs - (windowDays - 1) * 86_400_000
  return (days ?? []).filter((d) => {
    if (!d?.date) return false
    const ts = parseIsoDayMs(d.date)
    return Number.isFinite(ts) && ts >= cutoffMs && ts <= todayMs
  })
}

export function buildUsageOverview(
  data: StatsHeatmapResponse,
  range: UsageRange,
  opts?: { referenceDate?: Date; customRange?: CustomDateRange },
): UsageOverview {
  const referenceDate = opts?.referenceDate ?? new Date()
  if (range === "24h") {
    const rolling = buildRolling24hOverview(data, referenceDate)
    if (rolling) return rolling
  }

  const effectiveDailyRange: Exclude<UsageRange, "24h"> = range === "24h" ? "today" : range
  const allDays = mergeAllRecordedDays(data)
  const rangeDays = filterDaysForRange(allDays, effectiveDailyRange, referenceDate, opts?.customRange)

  let totalTokens = 0
  let inputTokens = 0
  let outputTokens = 0
  let cacheReadTokens = 0
  let turns = 0
  let estimatedCostUsd = 0
  let peakTokens = 0
  let peakLabel = ""

  const modelMap = new Map<string, HeatmapModelUsage>()
  const activeDays: UsageBreakdownRow[] = []

  for (const day of rangeDays) {
    const dayTok = Math.max(0, day.totalTokens || 0)
    const dayIn = Math.max(0, day.inputTokens || 0)
    const dayOut = Math.max(0, day.outputTokens || 0)
    const dayCache = Math.max(0, day.cacheReadTokens || 0)
    const dayTurns = Math.max(0, day.turns || 0)
    const dayCost = Math.max(0, day.estimatedCostUsd || 0)

    totalTokens += dayTok
    inputTokens += dayIn
    outputTokens += dayOut
    cacheReadTokens += dayCache
    turns += dayTurns
    estimatedCostUsd += dayCost

    if (dayTok > peakTokens) {
      peakTokens = dayTok
      peakLabel = day.date
    }

    const byModelEntries = Object.entries(day.byModel ?? {})
    if (byModelEntries.length > 0) {
      for (const [modelId, bucket] of byModelEntries) {
        if (bucket && ((bucket.totalTokens || 0) > 0 || (bucket.turns || 0) > 0)) {
          addModelUsage(modelMap, modelId, bucket)
        }
      }
    } else if (dayTok > 0 || dayTurns > 0) {
      addModelUsage(modelMap, day.topModel || "unknown", {
        totalTokens: dayTok,
        inputTokens: dayIn,
        outputTokens: dayOut,
        cacheReadTokens: dayCache,
        turns: dayTurns,
        estimatedCostUsd: dayCost,
      })
    }

    if (dayTok > 0 || dayTurns > 0) {
      activeDays.push({
        key: day.date,
        label: day.date,
        totalTokens: dayTok,
        inputTokens: dayIn,
        outputTokens: dayOut,
        cacheReadTokens: dayCache,
        cacheHitPercent: computeCacheHitPercent(dayIn, dayCache),
        turns: dayTurns,
        estimatedCostUsd: dayCost,
        topModel: resolveTopModel(day),
      })
    }
  }

  activeDays.sort((a, b) => b.key.localeCompare(a.key))

  return {
    summary: {
      activeDays: activeDays.length,
      activeHours: 0,
      totalTokens,
      inputTokens,
      outputTokens,
      cacheReadTokens,
      cacheHitPercent: computeCacheHitPercent(inputTokens, cacheReadTokens),
      turns,
      estimatedCostUsd,
      peakTokens,
      peakLabel,
      streakDays: Math.max(0, data.streakDays || 0),
    },
    models: buildModelRows(modelMap, totalTokens),
    breakdownKind: "daily",
    breakdownRows: activeDays,
  }
}

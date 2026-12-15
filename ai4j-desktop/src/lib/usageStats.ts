import type { HeatmapDayItem, HeatmapModelUsage, StatsHeatmapResponse } from "@/types"

export type UsageRange = "7d" | "30d" | "182d"

export interface UsageSummary {
  windowDays: number
  activeDays: number
  totalTokens: number
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheHitPercent: number
  turns: number
  estimatedCostUsd: number
  peakTokens: number
  peakDate: string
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

export interface DailyUsageRow {
  date: string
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
  activeDays: DailyUsageRow[]
  rangeDays: HeatmapDayItem[]
}

export function toLocalIsoDate(date: Date): string {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`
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

export function resolveTopModel(day: HeatmapDayItem | null | undefined): string {
  if (!day) return ""
  if (day.topModel && day.topModel.trim()) return day.topModel.trim()
  const entries = Object.entries(day.byModel ?? {})
  if (entries.length === 0) return ""
  let bestName = ""
  let bestTokens = -1
  let bestTurns = -1
  for (const [name, bucket] of entries) {
    const tok = bucket?.totalTokens || 0
    const turns = bucket?.turns || 0
    if (tok > bestTokens || (tok === bestTokens && turns > bestTurns)) {
      bestName = name
      bestTokens = tok
      bestTurns = turns
    }
  }
  return bestName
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

export function windowDaysForRange(range: UsageRange): number {
  return range === "7d" ? 7 : range === "30d" ? 30 : 182
}

export function filterDaysForRange(
  days: HeatmapDayItem[],
  range: UsageRange,
  referenceDate: Date = new Date(),
): HeatmapDayItem[] {
  const today = new Date(referenceDate.getFullYear(), referenceDate.getMonth(), referenceDate.getDate())
  const windowDays = windowDaysForRange(range)
  const cutoffMs = today.getTime() - (windowDays - 1) * 86_400_000
  const todayMs = today.getTime()
  return (days ?? []).filter((d) => {
    if (!d?.date) return false
    const ts = parseIsoDayMs(d.date)
    return Number.isFinite(ts) && ts >= cutoffMs && ts <= todayMs
  })
}

export function buildUsageOverview(
  data: StatsHeatmapResponse,
  range: UsageRange,
  referenceDate: Date = new Date(),
): UsageOverview {
  const windowDays = windowDaysForRange(range)
  const rangeDays = filterDaysForRange(data.days ?? [], range, referenceDate)

  let totalTokens = 0
  let inputTokens = 0
  let outputTokens = 0
  let cacheReadTokens = 0
  let turns = 0
  let estimatedCostUsd = 0
  let peakTokens = 0
  let peakDate = ""

  const modelMap = new Map<string, HeatmapModelUsage>()
  const activeDays: DailyUsageRow[] = []

  const addModelBucket = (modelId: string, bucket: HeatmapModelUsage) => {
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
      peakDate = day.date
    }

    const byModelEntries = Object.entries(day.byModel ?? {})
    if (byModelEntries.length > 0) {
      for (const [modelId, bucket] of byModelEntries) {
        if (bucket && ((bucket.totalTokens || 0) > 0 || (bucket.turns || 0) > 0)) {
          addModelBucket(modelId, bucket)
        }
      }
    } else if (dayTok > 0 || dayTurns > 0) {
      addModelBucket(day.topModel || "unknown", {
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
        date: day.date,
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

  activeDays.sort((a, b) => b.date.localeCompare(a.date))

  const models: ModelUsageRow[] = Array.from(modelMap.entries())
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

  return {
    summary: {
      windowDays,
      activeDays: activeDays.length,
      totalTokens,
      inputTokens,
      outputTokens,
      cacheReadTokens,
      cacheHitPercent: computeCacheHitPercent(inputTokens, cacheReadTokens),
      turns,
      estimatedCostUsd,
      peakTokens,
      peakDate,
      streakDays: Math.max(0, data.streakDays || 0),
    },
    models,
    activeDays,
    rangeDays,
  }
}

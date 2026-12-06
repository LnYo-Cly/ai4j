import type { A2uiComponent } from "../client/a2uiTypes.js"
import { resolveDynamicValue, resolvePointer } from "./a2uiStore.js"

const MAX_CONDITION_DEPTH = 8
const MAX_LCS_LINES = 400
const MAX_CHART_POINTS = 500
const SPARK_BLOCKS = ["▁", "▂", "▃", "▄", "▅", "▆", "▇", "█"]

export type A2uiChartType = "bar" | "line" | "area" | "sparkline"

export interface A2uiChartSeries {
  name: string
  data: number[]
  tone?: string
}

export interface A2uiChartReferenceLine {
  value: number
  label?: string
  tone?: string
}

export interface A2uiChartModel {
  chartType: A2uiChartType
  title: string
  labels: string[]
  series: A2uiChartSeries[]
  referenceLine?: A2uiChartReferenceLine
  yUnit: string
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

export function isConditionTruthy(value: unknown): boolean {
  if (value === undefined || value === null) return false
  if (typeof value === "boolean") return value
  if (typeof value === "number") return Number.isFinite(value) && Math.abs(value) > 0
  if (typeof value === "string") return value.trim().length > 0
  if (Array.isArray(value)) return value.length > 0
  if (typeof value === "object") return Object.keys(value as Record<string, unknown>).length > 0
  return true
}

function condEq(a: unknown, b: unknown): boolean {
  if (a === b) return true
  if (a == null || b == null) return false
  if (typeof a === "number" && typeof b === "number") return Math.abs(a - b) < 1e-9
  return String(a) === String(b)
}

/** Evaluates Wave 2 declarative `visibleWhen` / `disabledWhen` predicates (parity with Java `A2uiConditionEvaluator`). */
export function evaluateA2uiCondition(
  predicate: unknown,
  dataModel: Record<string, unknown>,
  depth = 0,
): boolean {
  if (predicate === undefined || predicate === null || depth > MAX_CONDITION_DEPTH) return true
  if (typeof predicate === "boolean") return predicate
  if (typeof predicate !== "object" || Array.isArray(predicate)) return isConditionTruthy(predicate)

  const m = predicate as Record<string, unknown>
  if (Array.isArray(m.all) && m.all.some((item) => !evaluateA2uiCondition(item, dataModel, depth + 1))) {
    return false
  }
  if (Array.isArray(m.any) && !m.any.some((item) => evaluateA2uiCondition(item, dataModel, depth + 1))) {
    return false
  }
  if ("not" in m && evaluateA2uiCondition(m.not, dataModel, depth + 1)) {
    return false
  }
  if (typeof m.path === "string" && m.path.trim().length > 0) {
    const actual = resolvePointer(dataModel, m.path)
    let explicit = false
    if ("eq" in m) {
      explicit = true
      if (!condEq(actual, m.eq)) return false
    }
    if ("neq" in m) {
      explicit = true
      if (condEq(actual, m.neq)) return false
    }
    if ("in" in m) {
      explicit = true
      const list = Array.isArray(m.in) ? m.in : []
      if (!list.some((i) => condEq(actual, i))) return false
    }
    if ("notIn" in m) {
      explicit = true
      const list = Array.isArray(m.notIn) ? m.notIn : []
      if (list.some((i) => condEq(actual, i))) return false
    }
    if ("truthy" in m) {
      explicit = true
      if (isConditionTruthy(actual) !== (m.truthy === true)) return false
    }
    if ("falsy" in m) {
      explicit = true
      if (!isConditionTruthy(actual) !== (m.falsy === true)) return false
    }
    if (!explicit) return isConditionTruthy(actual)
  }
  return true
}

export function isComponentVisible(
  comp: A2uiComponent | undefined,
  dataModel: Record<string, unknown>,
): boolean {
  if (!comp) return false
  const rule = comp.visibleWhen
  return rule === undefined || rule === null || evaluateA2uiCondition(rule, dataModel)
}

export function isComponentDisabled(
  comp: A2uiComponent | undefined,
  dataModel: Record<string, unknown>,
): boolean {
  if (!comp) return false
  const rule = comp.disabledWhen
  return rule !== undefined && rule !== null && evaluateA2uiCondition(rule, dataModel)
}

function splitLines(raw: string): string[] {
  if (!raw) return []
  const norm = raw.replace(/\r\n/g, "\n").replace(/\r/g, "\n")
  const trimmed = norm.endsWith("\n") ? norm.slice(0, -1) : norm
  return trimmed.length === 0 ? [] : trimmed.split("\n")
}

/** Synthesizes a standard unified diff between `before` and `after` (parity with Java `A2uiDiffSupport`). */
export function buildUnifiedDiff(filePath: string, before: string, after: string): string {
  const safePath = (filePath || "").trim() || "diff.txt"
  const oldLines = splitLines(before)
  const newLines = splitLines(after)
  const out = [
    `--- a/${safePath}`,
    `+++ b/${safePath}`,
    `@@ -1,${oldLines.length} +1,${newLines.length} @@`,
  ]
  if (oldLines.length <= MAX_LCS_LINES && newLines.length <= MAX_LCS_LINES) {
    const n = oldLines.length
    const m = newLines.length
    const dp: number[][] = Array.from({ length: n + 1 }, () => new Array<number>(m + 1).fill(0))
    for (let i = n - 1; i >= 0; i--) {
      for (let j = m - 1; j >= 0; j--) {
        dp[i][j] =
          oldLines[i] === newLines[j]
            ? dp[i + 1][j + 1] + 1
            : Math.max(dp[i + 1][j], dp[i][j + 1])
      }
    }
    let i = 0
    let j = 0
    while (i < n && j < m) {
      if (oldLines[i] === newLines[j]) {
        out.push(` ${oldLines[i++]}`)
        j++
      } else if (dp[i + 1][j] >= dp[i][j + 1]) {
        out.push(`-${oldLines[i++]}`)
      } else {
        out.push(`+${newLines[j++]}`)
      }
    }
    while (i < n) out.push(`-${oldLines[i++]}`)
    while (j < m) out.push(`+${newLines[j++]}`)
  } else {
    for (const line of oldLines) out.push(`-${line}`)
    for (const line of newLines) out.push(`+${line}`)
  }
  return out.join("\n")
}

export function resolveDiffPatch(
  comp: A2uiComponent,
  dataModel: Record<string, unknown>,
): { filePath: string; patch: string } {
  const filePath = asString(resolveDynamicValue(comp.filePath ?? comp.path, dataModel)).trim() || "diff.txt"
  const explicitPatch = asString(resolveDynamicValue(comp.patch, dataModel)).trim()
  if (explicitPatch) return { filePath, patch: explicitPatch }
  const rawBefore = resolveDynamicValue(comp.before, dataModel)
  const rawAfter = resolveDynamicValue(comp.after, dataModel)
  if (rawBefore === undefined && rawAfter === undefined) {
    return { filePath, patch: "" }
  }
  return {
    filePath,
    patch: buildUnifiedDiff(
      filePath,
      rawBefore == null ? "" : String(rawBefore),
      rawAfter == null ? "" : String(rawAfter),
    ),
  }
}

export function countUnifiedDiffStats(patch: string): { added: number; removed: number } {
  let added = 0
  let removed = 0
  for (const line of (patch || "").split(/\r?\n/)) {
    if (line.startsWith("+++") || line.startsWith("---")) continue
    if (line.startsWith("+")) added += 1
    else if (line.startsWith("-")) removed += 1
  }
  return { added, removed }
}

export function inferDiffFiletype(filePath: string, explicit?: string): string {
  const raw = (explicit || "").trim().toLowerCase()
  if (raw) return raw
  const ext = (filePath || "").split(".").pop()?.toLowerCase() || ""
  switch (ext) {
    case "ts":
    case "tsx":
      return "typescript"
    case "js":
    case "jsx":
    case "mjs":
      return "javascript"
    case "java":
      return "java"
    case "yml":
    case "yaml":
      return "yaml"
    case "json":
      return "json"
    case "py":
      return "python"
    case "rs":
      return "rust"
    case "md":
      return "markdown"
    case "sh":
    case "bash":
      return "bash"
    default:
      return "text"
  }
}

function toFiniteNumber(raw: unknown): number | null {
  if (typeof raw === "number") return Number.isFinite(raw) ? raw : null
  if (typeof raw === "string" && raw.trim().length > 0) {
    const parsed = Number(raw.trim())
    return Number.isFinite(parsed) ? parsed : null
  }
  return null
}

export function normalizeChartModel(
  comp: A2uiComponent,
  dataModel: Record<string, unknown>,
): A2uiChartModel | null {
  const rawType = asString(resolveDynamicValue(comp.chartType ?? comp.type, dataModel), "bar")
    .trim()
    .toLowerCase()
  const chartType: A2uiChartType =
    rawType === "line" || rawType === "area" || rawType === "sparkline" ? rawType : "bar"
  const title = asString(resolveDynamicValue(comp.title ?? comp.caption, dataModel)).trim()
  const yUnit = asString(resolveDynamicValue(comp.yUnit ?? comp.unit, dataModel)).trim()

  const rawLabels = resolveDynamicValue(comp.labels, dataModel)
  const labels: string[] = Array.isArray(rawLabels)
    ? rawLabels.slice(0, MAX_CHART_POINTS).map((item) => asString(item).trim())
    : []

  const rawSeries = resolveDynamicValue(comp.series, dataModel)
  const rawData = resolveDynamicValue(comp.data, dataModel)
  const series: A2uiChartSeries[] = []

  if (Array.isArray(rawSeries) && rawSeries.length > 0) {
    rawSeries.forEach((item, idx) => {
      if (!item || typeof item !== "object" || Array.isArray(item)) return
      const rec = item as Record<string, unknown>
      const rawVals = Array.isArray(rec.data)
        ? rec.data
        : Array.isArray(rec.values)
          ? rec.values
          : []
      const nums = rawVals.slice(0, MAX_CHART_POINTS).map((v) => toFiniteNumber(v) ?? 0)
      if (nums.length > 0) {
        series.push({
          name: asString(rec.name, `Series ${idx + 1}`).trim() || `Series ${idx + 1}`,
          data: nums,
          tone: asString(rec.tone).trim() || undefined,
        })
      }
    })
  } else if (Array.isArray(rawData) && rawData.length > 0) {
    const nums: number[] = []
    const derivedLabels: string[] = []
    rawData.slice(0, MAX_CHART_POINTS).forEach((item, idx) => {
      if (item && typeof item === "object" && !Array.isArray(item)) {
        const rec = item as Record<string, unknown>
        derivedLabels.push(asString(rec.label ?? rec.x, `#${idx + 1}`).trim() || `#${idx + 1}`)
        nums.push(toFiniteNumber(rec.value ?? rec.y) ?? 0)
      } else {
        derivedLabels.push(`#${idx + 1}`)
        nums.push(toFiniteNumber(item) ?? 0)
      }
    })
    if (labels.length === 0) labels.push(...derivedLabels)
    if (nums.length > 0) {
      series.push({
        name: title || "Value",
        data: nums,
        tone: asString(resolveDynamicValue(comp.tone, dataModel)).trim() || undefined,
      })
    }
  }

  if (series.length === 0) return null
  const maxLen = Math.max(labels.length, ...series.map((s) => s.data.length))
  while (labels.length < maxLen) labels.push(`#${labels.length + 1}`)

  let referenceLine: A2uiChartReferenceLine | undefined
  const rawRef = resolveDynamicValue(comp.referenceLine, dataModel)
  if (typeof rawRef === "number" && Number.isFinite(rawRef)) {
    referenceLine = { value: rawRef }
  } else if (rawRef && typeof rawRef === "object" && !Array.isArray(rawRef)) {
    const rec = rawRef as Record<string, unknown>
    const val = toFiniteNumber(rec.value)
    if (val !== null) {
      referenceLine = {
        value: val,
        label: asString(rec.label).trim() || undefined,
        tone: asString(rec.tone).trim() || undefined,
      }
    }
  }

  return { chartType, title, labels, series, referenceLine, yUnit }
}

/** Renders a proportional Unicode horizontal bar (`█` / `▓`) for terminal Chart widgets. */
export function renderUnicodeBar(
  value: number,
  maxVal: number,
  barWidth: number,
  glyph = "█",
): string {
  const safeMax = Math.max(1e-6, maxVal)
  const ratio = Math.max(0, Math.min(1, value / safeMax))
  const filled = Math.max(value > 0 ? 1 : 0, Math.round(ratio * Math.max(4, barWidth)))
  return glyph.repeat(filled)
}

/** Renders a compact Unicode block sparkline (`▁▂▃▄▅▆▇█`) scaled to `[min, max]`. */
export function renderUnicodeSparkline(values: number[], targetWidth = 24): string {
  if (values.length === 0) return ""
  const min = Math.min(...values)
  const max = Math.max(...values)
  const span = max - min
  const sampled: number[] = []
  if (values.length <= targetWidth) {
    sampled.push(...values)
  } else {
    for (let i = 0; i < targetWidth; i++) {
      const idx = Math.floor((i / Math.max(1, targetWidth - 1)) * (values.length - 1))
      sampled.push(values[idx])
    }
  }
  return sampled
    .map((v) => {
      const idx = span < 1e-9 ? 4 : Math.round(((v - min) / span) * (SPARK_BLOCKS.length - 1))
      return SPARK_BLOCKS[Math.max(0, Math.min(SPARK_BLOCKS.length - 1, idx))]
    })
    .join("")
}

export function formatChartNumber(val: number, unit: string): string {
  const num =
    Math.abs(val) >= 100 || Math.abs(val - Math.round(val)) < 0.05
      ? String(Math.round(val))
      : val.toFixed(1)
  return unit ? `${num}${unit}` : num
}

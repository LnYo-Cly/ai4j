import type { A2uiComponent } from "../a2ui/types"

const MAX_CONDITION_DEPTH = 8
const MAX_LCS_LINES = 400
const MAX_CHART_POINTS = 500

function isPathDirective(value: unknown): value is { "@path": string } {
  return (
    Boolean(value) &&
    typeof value === "object" &&
    !Array.isArray(value) &&
    typeof (value as Record<string, unknown>)["@path"] === "string"
  )
}

function resolvePointer(root: Record<string, unknown>, pointer: string): unknown {
  const raw = (pointer || "").trim()
  const norm = raw.startsWith("$/") ? raw.slice(1) : raw.startsWith("$") ? `/${raw.slice(1)}` : raw
  if (!norm || norm === "/") return root
  const trimmed = norm.startsWith("/") ? norm.slice(1) : norm
  let cur: unknown = root
  for (const seg of trimmed.split("/")) {
    const key = seg.replace(/~1/g, "/").replace(/~0/g, "~")
    if (cur == null) return undefined
    if (Array.isArray(cur)) {
      const idx = Number.parseInt(key, 10)
      if (Number.isNaN(idx) || idx < 0 || idx >= cur.length) return undefined
      cur = cur[idx]
    } else if (typeof cur === "object") {
      cur = (cur as Record<string, unknown>)[key]
    } else {
      return undefined
    }
  }
  return cur
}

function resolveDynamicValue(raw: unknown, dataModel: Record<string, unknown>): unknown {
  if (isPathDirective(raw)) return resolvePointer(dataModel, raw["@path"])
  if (Array.isArray(raw)) return raw.map((item) => resolveDynamicValue(item, dataModel))
  if (raw && typeof raw === "object") {
    const rec = raw as Record<string, unknown>
    if ("@call" in rec) return rec
    const out: Record<string, unknown> = {}
    for (const [k, v] of Object.entries(rec)) {
      out[k] = resolveDynamicValue(v, dataModel)
    }
    return out
  }
  return raw
}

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
  height?: number
}

export interface NormalizedTableColumn {
  key: string
  label: string
  align: "left" | "center" | "right"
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

function conditionValuesEqual(a: unknown, b: unknown): boolean {
  if (a === b) return true
  if (a === null || a === undefined || b === null || b === undefined) return false
  if (typeof a === "number" && typeof b === "number") {
    return Math.abs(a - b) < 1e-9
  }
  return String(a) === String(b)
}

/**
 * Evaluates a declarative A2UI Wave 2 condition predicate (`visibleWhen` / `disabledWhen`)
 * in parity with Java `A2uiConditionEvaluator`.
 */
export function evaluateA2uiCondition(
  predicate: unknown,
  dataModel: Record<string, unknown>,
  depth = 0,
): boolean {
  if (predicate === undefined || predicate === null || depth > MAX_CONDITION_DEPTH) {
    return true
  }
  if (typeof predicate === "boolean") return predicate
  if (typeof predicate !== "object" || Array.isArray(predicate)) {
    return isConditionTruthy(predicate)
  }

  const map = predicate as Record<string, unknown>
  if (Array.isArray(map.all)) {
    for (const item of map.all) {
      if (!evaluateA2uiCondition(item, dataModel, depth + 1)) return false
    }
  }
  if (Array.isArray(map.any)) {
    let matched = false
    for (const item of map.any) {
      if (evaluateA2uiCondition(item, dataModel, depth + 1)) {
        matched = true
        break
      }
    }
    if (!matched) return false
  }
  if ("not" in map) {
    if (evaluateA2uiCondition(map.not, dataModel, depth + 1)) return false
  }
  if (typeof map.path === "string" && map.path.trim().length > 0) {
    const actual = resolvePointer(dataModel, map.path)
    let hasExplicitOp = false
    if ("eq" in map) {
      hasExplicitOp = true
      if (!conditionValuesEqual(actual, map.eq)) return false
    }
    if ("neq" in map) {
      hasExplicitOp = true
      if (conditionValuesEqual(actual, map.neq)) return false
    }
    if ("in" in map) {
      hasExplicitOp = true
      const list = Array.isArray(map.in) ? map.in : []
      if (!list.some((item) => conditionValuesEqual(actual, item))) return false
    }
    if ("notIn" in map) {
      hasExplicitOp = true
      const list = Array.isArray(map.notIn) ? map.notIn : []
      if (list.some((item) => conditionValuesEqual(actual, item))) return false
    }
    if ("truthy" in map) {
      hasExplicitOp = true
      const expected = map.truthy === true
      if (isConditionTruthy(actual) !== expected) return false
    }
    if ("falsy" in map) {
      hasExplicitOp = true
      const expectedFalsy = map.falsy === true
      if (!isConditionTruthy(actual) !== expectedFalsy) return false
    }
    if (!hasExplicitOp) {
      return isConditionTruthy(actual)
    }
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
  const out: string[] = [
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
        out.push(` ${oldLines[i]}`)
        i++
        j++
      } else if (dp[i + 1][j] >= dp[i][j + 1]) {
        out.push(`-${oldLines[i]}`)
        i++
      } else {
        out.push(`+${newLines[j]}`)
        j++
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
  const rawPath = resolveDynamicValue(comp.filePath ?? comp.path, dataModel)
  const filePath = asString(rawPath).trim() || "diff.txt"
  const rawPatch = resolveDynamicValue(comp.patch, dataModel)
  const patchText = asString(rawPatch).trim()
  if (patchText) {
    return { filePath, patch: patchText }
  }
  const rawBefore = resolveDynamicValue(comp.before, dataModel)
  const rawAfter = resolveDynamicValue(comp.after, dataModel)
  if (rawBefore === undefined && rawAfter === undefined) {
    return { filePath, patch: "" }
  }
  return {
    filePath,
    patch: buildUnifiedDiff(
      filePath,
      rawBefore === undefined || rawBefore === null ? "" : String(rawBefore),
      rawAfter === undefined || rawAfter === null ? "" : String(rawAfter),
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

function toFiniteNumber(raw: unknown): number | null {
  if (typeof raw === "number") return Number.isFinite(raw) ? raw : null
  if (typeof raw === "string" && raw.trim().length > 0) {
    const parsed = Number(raw.trim())
    return Number.isFinite(parsed) ? parsed : null
  }
  return null
}

/** Normalizes both multi-series `series` and shorthand `data` props into a bounded `A2uiChartModel`. */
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
  const rawHeight = toFiniteNumber(resolveDynamicValue(comp.height, dataModel))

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
      const nums = rawVals
        .slice(0, MAX_CHART_POINTS)
        .map((v) => toFiniteNumber(v) ?? 0)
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
        const lbl = asString(rec.label ?? rec.x, `#${idx + 1}`).trim()
        derivedLabels.push(lbl || `#${idx + 1}`)
        nums.push(toFiniteNumber(rec.value ?? rec.y) ?? 0)
      } else {
        derivedLabels.push(`#${idx + 1}`)
        nums.push(toFiniteNumber(item) ?? 0)
      }
    })
    if (labels.length === 0) {
      labels.push(...derivedLabels)
    }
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
  while (labels.length < maxLen) {
    labels.push(`#${labels.length + 1}`)
  }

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

  return {
    chartType,
    title,
    labels,
    series,
    referenceLine,
    yUnit,
    height: rawHeight !== null && rawHeight >= 40 && rawHeight <= 480 ? rawHeight : undefined,
  }
}

export function extractRowSelectionValue(
  row: unknown,
  columns: NormalizedTableColumn[],
  selectableKey: string | undefined,
  rowIndex: number,
  dataModel: Record<string, unknown>,
): string {
  if (row && typeof row === "object" && !Array.isArray(row)) {
    const rec = row as Record<string, unknown>
    if (selectableKey && selectableKey in rec) {
      const val = asString(resolveDynamicValue(rec[selectableKey], dataModel)).trim()
      if (val) return val
    }
    const primaryKey = columns[0]?.key
    if (primaryKey && primaryKey in rec) {
      const val = asString(resolveDynamicValue(rec[primaryKey], dataModel)).trim()
      if (val) return val
    }
  } else if (Array.isArray(row) && row.length > 0) {
    const val = asString(resolveDynamicValue(row[0], dataModel)).trim()
    if (val) return val
  }
  return `row-${rowIndex}`
}

export function serializeTableToCsv(
  columns: { label: string }[],
  rows: string[][],
): string {
  const escapeCell = (cell: string) => {
    const escaped = cell.replace(/"/g, '""')
    return /[",\r\n]/.test(escaped) ? `"${escaped}"` : escaped
  }
  const lines = [columns.map((c) => escapeCell(c.label)).join(",")]
  for (const row of rows) {
    lines.push(columns.map((_, idx) => escapeCell(row[idx] ?? "")).join(","))
  }
  return lines.join("\n")
}

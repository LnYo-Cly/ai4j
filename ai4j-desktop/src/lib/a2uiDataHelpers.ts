import type { A2uiComponent } from "../a2ui/types"

const MAX_CONDITION_DEPTH = 8
const MAX_LCS_LINES = 400
const MAX_CHART_POINTS = 500
const isRecord = (v: unknown): v is Record<string, unknown> => Boolean(v) && typeof v === "object" && !Array.isArray(v)

function resolvePointer(root: Record<string, unknown>, pointer: string): unknown {
  const raw = (pointer || "").trim()
  const norm = raw.startsWith("$/") ? raw.slice(1) : raw.startsWith("$") ? `/${raw.slice(1)}` : raw
  if (!norm || norm === "/") return root
  let cur: unknown = root
  for (const seg of (norm.startsWith("/") ? norm.slice(1) : norm).split("/")) {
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
  if (isRecord(raw) && typeof raw["@path"] === "string") return resolvePointer(dataModel, raw["@path"])
  if (Array.isArray(raw)) return raw.map((item) => resolveDynamicValue(item, dataModel))
  if (raw && typeof raw === "object") {
    const rec = raw as Record<string, unknown>
    if ("@call" in rec) return rec
    const out: Record<string, unknown> = {}
    for (const [k, v] of Object.entries(rec)) out[k] = resolveDynamicValue(v, dataModel)
    return out
  }
  return raw
}

export type A2uiChartType = "bar" | "line" | "area" | "sparkline"
export interface A2uiChartSeries { name: string; data: number[]; tone?: string }
export interface A2uiChartReferenceLine { value: number; label?: string; tone?: string }
export interface A2uiChartModel {
  chartType: A2uiChartType
  title: string
  labels: string[]
  series: A2uiChartSeries[]
  referenceLine?: A2uiChartReferenceLine
  yUnit: string
  height?: number
}
export interface NormalizedTableColumn { key: string; label: string; align: "left" | "center" | "right" }

const asString = (val: unknown, fallback = ""): string =>
  val == null ? fallback : Array.isArray(val) ? val.map((item) => asString(item)).filter(Boolean).join(", ") : String(val)

export function isConditionTruthy(value: unknown): boolean {
  if (value == null) return false
  if (typeof value === "boolean") return value
  if (typeof value === "number") return Number.isFinite(value) && Math.abs(value) > 0
  if (typeof value === "string") return value.trim().length > 0
  if (Array.isArray(value)) return value.length > 0
  return typeof value === "object" ? Object.keys(value as Record<string, unknown>).length > 0 : true
}

const conditionValuesEqual = (a: unknown, b: unknown): boolean =>
  a === b ? true : a == null || b == null ? false : typeof a === "number" && typeof b === "number" ? Math.abs(a - b) < 1e-9 : String(a) === String(b)

export function evaluateA2uiCondition(predicate: unknown, dataModel: Record<string, unknown>, depth = 0): boolean {
  if (predicate == null || depth > MAX_CONDITION_DEPTH) return true
  if (typeof predicate === "boolean") return predicate
  if (!isRecord(predicate)) return isConditionTruthy(predicate)
  if (Array.isArray(predicate.all) && predicate.all.some((item) => !evaluateA2uiCondition(item, dataModel, depth + 1))) return false
  if (Array.isArray(predicate.any) && !predicate.any.some((item) => evaluateA2uiCondition(item, dataModel, depth + 1))) return false
  if ("not" in predicate && evaluateA2uiCondition(predicate.not, dataModel, depth + 1)) return false
  if (typeof predicate.path === "string" && predicate.path.trim().length > 0) {
    const actual = resolvePointer(dataModel, predicate.path)
    if (!["eq", "neq", "in", "notIn", "truthy", "falsy"].some((k) => k in predicate)) return isConditionTruthy(actual)
    if ("eq" in predicate && !conditionValuesEqual(actual, predicate.eq)) return false
    if ("neq" in predicate && conditionValuesEqual(actual, predicate.neq)) return false
    if ("in" in predicate && (!Array.isArray(predicate.in) || !predicate.in.some((i) => conditionValuesEqual(actual, i)))) return false
    if ("notIn" in predicate && Array.isArray(predicate.notIn) && predicate.notIn.some((i) => conditionValuesEqual(actual, i))) return false
    if ("truthy" in predicate && isConditionTruthy(actual) !== (predicate.truthy === true)) return false
    if ("falsy" in predicate && !isConditionTruthy(actual) !== (predicate.falsy === true)) return false
  }
  return true
}

export const isComponentVisible = (comp: A2uiComponent | undefined, dataModel: Record<string, unknown>): boolean =>
  Boolean(comp) && (comp?.visibleWhen == null || evaluateA2uiCondition(comp.visibleWhen, dataModel))

export const isComponentDisabled = (comp: A2uiComponent | undefined, dataModel: Record<string, unknown>): boolean =>
  Boolean(comp) && comp?.disabledWhen != null && evaluateA2uiCondition(comp.disabledWhen, dataModel)

function splitLines(raw: string): string[] {
  if (!raw) return []
  const norm = raw.replace(/\r\n?/g, "\n")
  const trimmed = norm.endsWith("\n") ? norm.slice(0, -1) : norm
  return trimmed ? trimmed.split("\n") : []
}

export function buildUnifiedDiff(filePath: string, before: string, after: string): string {
  const safePath = (filePath || "").trim() || "diff.txt"
  const oldLines = splitLines(before)
  const newLines = splitLines(after)
  const out = [`--- a/${safePath}`, `+++ b/${safePath}`, `@@ -1,${oldLines.length} +1,${newLines.length} @@`]
  if (oldLines.length <= MAX_LCS_LINES && newLines.length <= MAX_LCS_LINES) {
    const n = oldLines.length
    const m = newLines.length
    const dp = Array.from({ length: n + 1 }, () => new Array<number>(m + 1).fill(0))
    for (let i = n - 1; i >= 0; i--) {
      for (let j = m - 1; j >= 0; j--) {
        dp[i][j] = oldLines[i] === newLines[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1])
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

export function resolveDiffPatch(comp: A2uiComponent, dataModel: Record<string, unknown>): { filePath: string; patch: string } {
  const filePath = asString(resolveDynamicValue(comp.filePath ?? comp.path, dataModel)).trim() || "diff.txt"
  const patchText = asString(resolveDynamicValue(comp.patch, dataModel)).trim()
  if (patchText) return { filePath, patch: patchText }
  const rawBefore = resolveDynamicValue(comp.before, dataModel)
  const rawAfter = resolveDynamicValue(comp.after, dataModel)
  if (rawBefore === undefined && rawAfter === undefined) return { filePath, patch: "" }
  return { filePath, patch: buildUnifiedDiff(filePath, rawBefore == null ? "" : String(rawBefore), rawAfter == null ? "" : String(rawAfter)) }
}

export function countUnifiedDiffStats(patch: string): { added: number; removed: number } {
  let added = 0
  let removed = 0
  for (const line of (patch || "").split(/\r?\n/)) {
    if (line.startsWith("+++") || line.startsWith("---")) continue
    if (line.startsWith("+")) added++
    else if (line.startsWith("-")) removed++
  }
  return { added, removed }
}

const toFiniteNumber = (raw: unknown): number | null => {
  if (typeof raw === "number") return Number.isFinite(raw) ? raw : null
  if (typeof raw === "string" && raw.trim()) {
    const parsed = Number(raw.trim())
    return Number.isFinite(parsed) ? parsed : null
  }
  return null
}

export function normalizeChartModel(comp: A2uiComponent, dataModel: Record<string, unknown>): A2uiChartModel | null {
  const val = (raw: unknown) => resolveDynamicValue(raw, dataModel)
  const rawType = asString(val(comp.chartType ?? comp.type), "bar").trim().toLowerCase()
  const chartType: A2uiChartType = rawType === "line" || rawType === "area" || rawType === "sparkline" ? rawType : "bar"
  const title = asString(val(comp.title ?? comp.caption)).trim()
  const yUnit = asString(val(comp.yUnit ?? comp.unit)).trim()
  const rawHeight = toFiniteNumber(val(comp.height))
  const rawLabels = val(comp.labels)
  const labels = Array.isArray(rawLabels) ? rawLabels.slice(0, MAX_CHART_POINTS).map((item) => asString(item).trim()) : []
  const rawSeries = val(comp.series)
  const rawData = val(comp.data)
  const series: A2uiChartSeries[] = []

  if (Array.isArray(rawSeries) && rawSeries.length > 0) {
    rawSeries.forEach((item, idx) => {
      if (!isRecord(item)) return
      const rawVals = Array.isArray(item.data) ? item.data : Array.isArray(item.values) ? item.values : []
      const nums = rawVals.slice(0, MAX_CHART_POINTS).map((v) => toFiniteNumber(v) ?? 0)
      if (nums.length > 0) {
        series.push({ name: asString(item.name, `Series ${idx + 1}`).trim() || `Series ${idx + 1}`, data: nums, tone: asString(item.tone).trim() || undefined })
      }
    })
  } else if (Array.isArray(rawData) && rawData.length > 0) {
    const nums: number[] = []
    const derivedLabels: string[] = []
    rawData.slice(0, MAX_CHART_POINTS).forEach((item, idx) => {
      if (isRecord(item)) {
        derivedLabels.push(asString(item.label ?? item.x, `#${idx + 1}`).trim() || `#${idx + 1}`)
        nums.push(toFiniteNumber(item.value ?? item.y) ?? 0)
      } else {
        derivedLabels.push(`#${idx + 1}`)
        nums.push(toFiniteNumber(item) ?? 0)
      }
    })
    if (labels.length === 0) labels.push(...derivedLabels)
    if (nums.length > 0) series.push({ name: title || "Value", data: nums, tone: asString(val(comp.tone)).trim() || undefined })
  }

  if (series.length === 0) return null
  const maxLen = Math.max(labels.length, ...series.map((s) => s.data.length))
  while (labels.length < maxLen) labels.push(`#${labels.length + 1}`)

  let referenceLine: A2uiChartReferenceLine | undefined
  const rawRef = val(comp.referenceLine)
  if (typeof rawRef === "number" && Number.isFinite(rawRef)) {
    referenceLine = { value: rawRef }
  } else if (isRecord(rawRef)) {
    const refVal = toFiniteNumber(rawRef.value)
    if (refVal !== null) referenceLine = { value: refVal, label: asString(rawRef.label).trim() || undefined, tone: asString(rawRef.tone).trim() || undefined }
  }
  return { chartType, title, labels, series, referenceLine, yUnit, height: rawHeight !== null && rawHeight >= 40 && rawHeight <= 480 ? rawHeight : undefined }
}

const hasOwn = (obj: Record<string, unknown>, key: string): boolean =>
  Object.prototype.hasOwnProperty.call(obj, key)

function normalizeTableKey(raw: string): string {
  return raw.trim().toLowerCase().replace(/[\s_-]+/g, "")
}

export function normalizeTableColumns(rawCols: unknown): NormalizedTableColumn[] {
  if (!Array.isArray(rawCols)) return []
  const out: NormalizedTableColumn[] = []
  for (const item of rawCols) {
    if (isRecord(item)) {
      const key = asString(item.key ?? item.id ?? item.label ?? item.title).trim()
      const label = asString(item.label ?? item.title ?? item.header ?? key).trim()
      const rawAlign = asString(item.align).trim().toLowerCase()
      const align: "left" | "center" | "right" =
        rawAlign === "right" ? "right" : rawAlign === "center" ? "center" : "left"
      if (label) {
        out.push({ key: key || label, label, align })
      }
    } else {
      const label = asString(item).trim()
      if (label) {
        out.push({ key: label, label, align: "left" })
      }
    }
  }
  return out
}

function lookupRecordField(
  rec: Record<string, unknown>,
  candidates: string[],
  lowerMap: Map<string, string>,
  normMap: Map<string, string>,
): { found: boolean; value: unknown } {
  for (const candidate of candidates) {
    if (candidate && hasOwn(rec, candidate)) {
      return { found: true, value: rec[candidate] }
    }
  }
  for (const candidate of candidates) {
    const lower = candidate.trim().toLowerCase()
    if (lower) {
      const actualKey = lowerMap.get(lower)
      if (actualKey !== undefined) {
        return { found: true, value: rec[actualKey] }
      }
    }
  }
  for (const candidate of candidates) {
    const norm = normalizeTableKey(candidate)
    if (norm) {
      const actualKey = normMap.get(norm)
      if (actualKey !== undefined) {
        return { found: true, value: rec[actualKey] }
      }
    }
  }
  return { found: false, value: undefined }
}

function buildRecordKeyMaps(rec: Record<string, unknown>) {
  const lowerMap = new Map<string, string>()
  const normMap = new Map<string, string>()
  for (const k of Object.keys(rec)) {
    const lower = k.trim().toLowerCase()
    if (lower && !lowerMap.has(lower)) lowerMap.set(lower, k)
    const norm = normalizeTableKey(k)
    if (norm && !normMap.has(norm)) normMap.set(norm, k)
  }
  return { lowerMap, normMap }
}

/**
 * Extracts display cells for a single `DataTable` row across positional arrays, exact key/label
 * objects, case-insensitive/normalized keys, and deterministic positional `Object.values` fallback
 * when an object row matches zero column keys/labels (e.g. localized headers + English keys).
 */
export function extractTableRowCells(
  row: unknown,
  columns: NormalizedTableColumn[],
  dataModel: Record<string, unknown>,
): string[] {
  const resolvedRow = resolveDynamicValue(row, dataModel)
  if (Array.isArray(resolvedRow)) {
    return columns.map((_, idx) => {
      const cell = idx < resolvedRow.length ? resolveDynamicValue(resolvedRow[idx], dataModel) : ""
      return asString(cell).trim()
    })
  }
  if (isRecord(resolvedRow)) {
    const { lowerMap, normMap } = buildRecordKeyMaps(resolvedRow)
    let matchedCount = 0
    const extracted = columns.map((col) => {
      const hit = lookupRecordField(resolvedRow, [col.key, col.label], lowerMap, normMap)
      if (hit.found) {
        matchedCount += 1
        return asString(resolveDynamicValue(hit.value, dataModel)).trim()
      }
      return ""
    })
    if (matchedCount === 0) {
      const positionalValues = Object.values(resolvedRow)
      if (positionalValues.length > 0) {
        return columns.map((_, idx) =>
          idx < positionalValues.length
            ? asString(resolveDynamicValue(positionalValues[idx], dataModel)).trim()
            : "",
        )
      }
    }
    return extracted
  }
  return columns.map((_, idx) => (idx === 0 ? asString(resolvedRow).trim() : ""))
}

export function extractRowSelectionValue(
  row: unknown,
  columns: NormalizedTableColumn[],
  selectableKey: string | undefined,
  rowIndex: number,
  dataModel: Record<string, unknown>,
): string {
  const resolvedRow = resolveDynamicValue(row, dataModel)
  if (isRecord(resolvedRow)) {
    const { lowerMap, normMap } = buildRecordKeyMaps(resolvedRow)
    if (selectableKey) {
      const explicitHit = lookupRecordField(resolvedRow, [selectableKey], lowerMap, normMap)
      if (explicitHit.found) {
        const val = asString(resolveDynamicValue(explicitHit.value, dataModel)).trim()
        if (val) return val
      }
    }
    const firstCol = columns[0]
    if (firstCol) {
      const colHit = lookupRecordField(resolvedRow, [firstCol.key, firstCol.label], lowerMap, normMap)
      if (colHit.found) {
        const val = asString(resolveDynamicValue(colHit.value, dataModel)).trim()
        if (val) return val
      }
      const firstCell = extractTableRowCells(resolvedRow, columns, dataModel)[0]
      if (firstCell) return firstCell
    }
  } else if (Array.isArray(resolvedRow) && resolvedRow.length > 0) {
    const val = asString(resolveDynamicValue(resolvedRow[0], dataModel)).trim()
    if (val) return val
  }
  return `row-${rowIndex}`
}

export function serializeTableToCsv(columns: { label: string }[], rows: string[][]): string {
  const esc = (cell: string) => {
    const escaped = cell.replace(/"/g, '""')
    return /[",\r\n]/.test(escaped) ? `"${escaped}"` : escaped
  }
  return [columns.map((c) => esc(c.label)).join(","), ...rows.map((row) => columns.map((_, idx) => esc(row[idx] ?? "")).join(","))].join("\n")
}

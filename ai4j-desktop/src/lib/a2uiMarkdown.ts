import type { A2uiComponent, A2uiSurfaceState } from "../a2ui/types"

const MAX_CONDITION_DEPTH = 8
const MAX_LCS_LINES = 400
const MAX_CHART_POINTS = 500
const INPUT_COMPONENTS = new Set(["TextField", "ChoicePicker", "CheckBox", "Slider", "DateTimeInput"])
const isRecord = (v: unknown): v is Record<string, unknown> => Boolean(v) && typeof v === "object" && !Array.isArray(v)
const isPathDirective = (v: unknown): v is { "@path": string } => isRecord(v) && typeof v["@path"] === "string"
const asString = (val: unknown, fallback = ""): string =>
  val == null ? fallback : Array.isArray(val) ? val.map((i) => asString(i)).filter(Boolean).join(", ") : String(val)
const escapeMdCell = (text: string) => (text || "").replace(/\|/g, "\\|").replace(/\r?\n/g, " ").trim()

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
    } else return undefined
  }
  return cur
}

function resolveDynamicValue(raw: unknown, dm: Record<string, unknown>): unknown {
  if (isPathDirective(raw)) return resolvePointer(dm, raw["@path"])
  if (Array.isArray(raw)) return raw.map((item) => resolveDynamicValue(item, dm))
  if (raw && typeof raw === "object") {
    const rec = raw as Record<string, unknown>
    if ("@call" in rec) return rec
    const out: Record<string, unknown> = {}
    for (const [k, v] of Object.entries(rec)) out[k] = resolveDynamicValue(v, dm)
    return out
  }
  return raw
}

function isConditionTruthy(val: unknown): boolean {
  if (val == null) return false
  if (typeof val === "boolean") return val
  if (typeof val === "number") return Number.isFinite(val) && Math.abs(val) > 0
  if (typeof val === "string") return val.trim().length > 0
  if (Array.isArray(val)) return val.length > 0
  return typeof val === "object" ? Object.keys(val as Record<string, unknown>).length > 0 : true
}

const condEq = (a: unknown, b: unknown): boolean =>
  a === b ? true : a == null || b == null ? false : typeof a === "number" && typeof b === "number" ? Math.abs(a - b) < 1e-9 : String(a) === String(b)

function evalCond(pred: unknown, dm: Record<string, unknown>, depth = 0): boolean {
  if (pred == null || depth > MAX_CONDITION_DEPTH) return true
  if (typeof pred === "boolean") return pred
  if (!isRecord(pred)) return isConditionTruthy(pred)
  if (Array.isArray(pred.all) && pred.all.some((item) => !evalCond(item, dm, depth + 1))) return false
  if (Array.isArray(pred.any) && !pred.any.some((item) => evalCond(item, dm, depth + 1))) return false
  if ("not" in pred && evalCond(pred.not, dm, depth + 1)) return false
  if (typeof pred.path === "string" && pred.path.trim().length > 0) {
    const actual = resolvePointer(dm, pred.path)
    if (!["eq", "neq", "in", "notIn", "truthy", "falsy"].some((k) => k in pred)) return isConditionTruthy(actual)
    if ("eq" in pred && !condEq(actual, pred.eq)) return false
    if ("neq" in pred && condEq(actual, pred.neq)) return false
    if ("in" in pred && (!Array.isArray(pred.in) || !pred.in.some((i) => condEq(actual, i)))) return false
    if ("notIn" in pred && Array.isArray(pred.notIn) && pred.notIn.some((i) => condEq(actual, i))) return false
    if ("truthy" in pred && isConditionTruthy(actual) !== (pred.truthy === true)) return false
    if ("falsy" in pred && !isConditionTruthy(actual) !== (pred.falsy === true)) return false
  }
  return true
}

function synthesizePatch(filePath: string, before: string, after: string): string {
  const split = (raw: string) => {
    const trimmed = (raw ? raw.replace(/\r\n?/g, "\n") : "").replace(/\n$/, "")
    return trimmed ? trimmed.split("\n") : []
  }
  const safePath = (filePath || "").trim() || "diff.txt"
  const oldLines = split(before)
  const newLines = split(after)
  const out = [`--- a/${safePath}`, `+++ b/${safePath}`, `@@ -1,${oldLines.length} +1,${newLines.length} @@`]
  if (oldLines.length <= MAX_LCS_LINES && newLines.length <= MAX_LCS_LINES) {
    const [n, m] = [oldLines.length, newLines.length]
    const dp = Array.from({ length: n + 1 }, () => new Array<number>(m + 1).fill(0))
    for (let i = n - 1; i >= 0; i--) {
      for (let j = m - 1; j >= 0; j--) {
        dp[i][j] = oldLines[i] === newLines[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1])
      }
    }
    let [i, j] = [0, 0]
    while (i < n && j < m) {
      if (oldLines[i] === newLines[j]) {
        out.push(` ${oldLines[i++]}`)
        j++
      } else out.push(dp[i + 1][j] >= dp[i][j + 1] ? `-${oldLines[i++]}` : `+${newLines[j++]}`)
    }
    while (i < n) out.push(`-${oldLines[i++]}`)
    while (j < m) out.push(`+${newLines[j++]}`)
  } else {
    for (const line of oldLines) out.push(`-${line}`)
    for (const line of newLines) out.push(`+${line}`)
  }
  return out.join("\n")
}

function parseTableColumns(rawCols: unknown): { key: string; label: string; align: string }[] {
  if (!Array.isArray(rawCols)) return []
  return rawCols.flatMap((item) => {
    if (isRecord(item)) {
      const key = asString(item.key ?? item.id ?? item.label ?? item.title).trim()
      const label = asString(item.label ?? item.title ?? item.header ?? key).trim()
      return label ? [{ key: key || label, label, align: asString(item.align).trim().toLowerCase() }] : []
    }
    const label = asString(item).trim()
    return label ? [{ key: label, label, align: "left" }] : []
  })
}

function renderChartMd(comp: A2uiComponent, dm: Record<string, unknown>, lines: string[]) {
  const val = (raw: unknown) => resolveDynamicValue(raw, dm)
  const title = asString(val(comp.title ?? comp.caption)).trim()
  const chartType = asString(val(comp.chartType ?? comp.type), "bar").trim() || "bar"
  const rawLabels = val(comp.labels)
  const labels = Array.isArray(rawLabels) ? rawLabels.slice(0, MAX_CHART_POINTS).map((i) => asString(i).trim()) : []
  const rawSeries = val(comp.series)
  const rawData = val(comp.data)
  const series: { name: string; vals: string[] }[] = []

  if (Array.isArray(rawSeries) && rawSeries.length > 0) {
    rawSeries.forEach((sObj, idx) => {
      if (!isRecord(sObj)) return
      const rawVals = Array.isArray(sObj.data) ? sObj.data : Array.isArray(sObj.values) ? sObj.values : []
      series.push({ name: asString(sObj.name, `Series ${idx + 1}`).trim() || `Series ${idx + 1}`, vals: rawVals.slice(0, MAX_CHART_POINTS).map((v) => asString(v).trim()) })
    })
  } else if (Array.isArray(rawData) && rawData.length > 0) {
    const vals: string[] = []
    rawData.slice(0, MAX_CHART_POINTS).forEach((item, idx) => {
      if (isRecord(item)) {
        if (labels.length <= idx) labels.push(asString(item.label ?? item.x, `#${idx + 1}`).trim())
        vals.push(asString(item.value ?? item.y).trim())
      } else {
        if (labels.length <= idx) labels.push(`#${idx + 1}`)
        vals.push(asString(item).trim())
      }
    })
    series.push({ name: "Value", vals })
  }
  const rowCount = series.length > 0 ? Math.max(labels.length, ...series.map((s) => s.vals.length)) : 0
  if (rowCount === 0) return

  if (title) lines.push(`**${title}** (${chartType})`, "")
  lines.push(`| Label | ${series.map((s) => escapeMdCell(s.name)).join(" | ")} |`, `| --- | ${series.map(() => "---:").join(" | ")} |`)
  for (let r = 0; r < rowCount; r++) {
    lines.push(`| ${escapeMdCell(labels[r] || `#${r + 1}`)} | ${series.map((s) => escapeMdCell(s.vals[r] ?? "")).join(" | ")} |`)
  }
  const ref = val(comp.referenceLine)
  if (ref != null) {
    const refText = isRecord(ref) ? `${asString(ref.label)} = ${asString(ref.value)}`.trim() : asString(ref).trim()
    if (refText) lines.push("", `_Target: ${refText}_`)
  }
  lines.push("")
}

export function serializeA2uiSurfaceToMarkdown(surface: A2uiSurfaceState): string {
  const dm = surface.dataModel || {}
  const lines: string[] = []
  const title = (surface.title || "").trim()
  if (title) lines.push(`### ${title}${surface.state !== "active" ? ` (${surface.state})` : ""}`, "")

  const visited = new Set<string>()
  const renderedPaths = new Set<string>()

  const renderComp = (id: string) => {
    if (!id || visited.has(id)) return
    visited.add(id)
    const comp = surface.components[id]
    if (!comp || (comp.visibleWhen != null && !evalCond(comp.visibleWhen, dm))) return
    const textOf = (key: string) => asString(resolveDynamicValue(comp[key], dm)).trim()

    if (INPUT_COMPONENTS.has(comp.component)) {
      if (isPathDirective(comp.value)) renderedPaths.add(comp.value["@path"])
      lines.push(`- **${textOf("label") || comp.component}**: ${textOf("value") || "(unset)"}`)
      return
    }
    switch (comp.component) {
      case "DataTable": {
        const cols = parseTableColumns(resolveDynamicValue(comp.columns, dm))
        const rawRows = resolveDynamicValue(comp.rows, dm)
        if (!cols.length) return
        const caption = textOf("caption")
        if (caption) lines.push(`**${caption}**`, "")
        lines.push(`| ${cols.map((c) => escapeMdCell(c.label)).join(" | ")} |`, `| ${cols.map((c) => (c.align === "right" ? "---:" : c.align === "center" ? ":---:" : "---")).join(" | ")} |`)
        if (Array.isArray(rawRows)) {
          for (const row of rawRows) {
            const cells = cols.map((col, idx) =>
              Array.isArray(row)
                ? escapeMdCell(asString(resolveDynamicValue(row[idx], dm)))
                : isRecord(row)
                  ? escapeMdCell(asString(resolveDynamicValue(col.key in row ? row[col.key] : row[col.label], dm)))
                  : idx === 0 ? escapeMdCell(asString(row)) : "",
            )
            lines.push(`| ${cells.join(" | ")} |`)
          }
        }
        lines.push("")
        return
      }
      case "Chart":
        return renderChartMd(comp, dm, lines)
      case "DiffView": {
        const filePath = textOf("filePath") || textOf("path") || "diff.txt"
        const [rawBefore, rawAfter] = [resolveDynamicValue(comp.before, dm), resolveDynamicValue(comp.after, dm)]
        const patch = textOf("patch") || (rawBefore !== undefined || rawAfter !== undefined ? synthesizePatch(filePath, rawBefore == null ? "" : String(rawBefore), rawAfter == null ? "" : String(rawAfter)) : "")
        if (patch) lines.push(`**Diff: \`${filePath}\`**`, "", "```diff", patch, "```", "")
        return
      }
      case "KeyValueMetric": {
        const [label, value, hint] = [textOf("label"), textOf("value"), textOf("hint") || textOf("delta")]
        if (label || value) lines.push(`- **${label}**: ${value}${hint ? ` (${hint})` : ""}`)
        return
      }
      case "ProgressBar": {
        const [label, hint] = [textOf("label"), textOf("hint")]
        const val = Number(resolveDynamicValue(comp.value, dm) ?? 0)
        const rawMax = Number(resolveDynamicValue(comp.max, dm) ?? 100)
        const pct = Math.round(Math.max(0, Math.min(100, (val / (Number.isFinite(rawMax) && rawMax > 0 ? rawMax : 100)) * 100)))
        lines.push(`- ${label ? `**${label}**: ` : ""}${pct}%${hint ? ` — ${hint}` : ""}`)
        return
      }
      case "StatusBadge": {
        const [label, detail] = [textOf("label"), textOf("detail")]
        if (label) lines.push(`- \`${label}\`${detail ? ` — ${detail}` : ""}`)
        return
      }
      case "CodePreviewCard": {
        const heading = textOf("title") || textOf("path")
        if (heading) lines.push(`**${heading}**`, "")
        lines.push(`\`\`\`${textOf("language")}`, asString(resolveDynamicValue(comp.code, dm)), "```", "")
        return
      }
      case "RagCitationCard": {
        const [src, snippet] = [textOf("sourceTitle"), textOf("snippet")]
        if (src) lines.push(`> **${src}**`)
        if (snippet) for (const line of snippet.split(/\r?\n/)) lines.push(`> ${line}`)
        lines.push("")
        return
      }
      case "FormStatusBanner": {
        const [msg, tone] = [textOf("message"), textOf("tone")]
        if (msg) lines.push(`> ${tone ? `**${tone.toUpperCase()}**: ` : ""}${msg}`, "")
        return
      }
      case "Text": {
        const text = textOf("text")
        if (!text) return
        const v = textOf("variant").toLowerCase()
        lines.push(v === "h1" || v === "h2" || v === "h3" ? `#### ${text}` : text, "")
        return
      }
      case "Divider":
        lines.push("---", "")
        return
      case "Button": {
        const label = textOf("label")
        if (label) lines.push(`- Action: \`${label}\``)
        return
      }
      default: {
        const kids = comp.child ? [comp.child] : Array.isArray(comp.children) ? comp.children : []
        for (const kid of kids) renderComp(kid)
      }
    }
  }

  const rootId = surface.components[surface.rootId] ? surface.rootId : surface.componentOrder[0] || ""
  if (rootId) renderComp(rootId)

  const flattenModel = (prefix: string, obj: Record<string, unknown>) => {
    for (const [k, v] of Object.entries(obj)) {
      const ptr = `${prefix}/${k}`
      if (renderedPaths.has(ptr)) continue
      if (isRecord(v)) flattenModel(ptr, v)
      else if (v != null && String(v).trim() !== "") lines.push(`- \`${ptr.slice(1)}\`: ${asString(v)}`)
    }
  }
  flattenModel("", dm)

  return lines.join("\n").replace(/\n{3,}/g, "\n\n").trim()
}

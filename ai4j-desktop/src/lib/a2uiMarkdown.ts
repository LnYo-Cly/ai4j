import type { A2uiComponent, A2uiSurfaceState } from "../a2ui/types"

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

function isConditionTruthy(value: unknown): boolean {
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

function evalCond(predicate: unknown, dataModel: Record<string, unknown>, depth = 0): boolean {
  if (predicate === undefined || predicate === null || depth > MAX_CONDITION_DEPTH) return true
  if (typeof predicate === "boolean") return predicate
  if (typeof predicate !== "object" || Array.isArray(predicate)) return isConditionTruthy(predicate)
  const m = predicate as Record<string, unknown>
  if (Array.isArray(m.all) && m.all.some((item) => !evalCond(item, dataModel, depth + 1))) return false
  if (Array.isArray(m.any) && !m.any.some((item) => evalCond(item, dataModel, depth + 1))) return false
  if ("not" in m && evalCond(m.not, dataModel, depth + 1)) return false
  if (typeof m.path === "string" && m.path.trim().length > 0) {
    const actual = resolvePointer(dataModel, m.path)
    let explicit = false
    if ("eq" in m) { explicit = true; if (!condEq(actual, m.eq)) return false }
    if ("neq" in m) { explicit = true; if (condEq(actual, m.neq)) return false }
    if ("in" in m) { explicit = true; if (!Array.isArray(m.in) || !m.in.some((i) => condEq(actual, i))) return false }
    if ("notIn" in m) { explicit = true; if (Array.isArray(m.notIn) && m.notIn.some((i) => condEq(actual, i))) return false }
    if ("truthy" in m) { explicit = true; if (isConditionTruthy(actual) !== (m.truthy === true)) return false }
    if ("falsy" in m) { explicit = true; if (!isConditionTruthy(actual) !== (m.falsy === true)) return false }
    if (!explicit) return isConditionTruthy(actual)
  }
  return true
}

function splitLines(raw: string): string[] {
  if (!raw) return []
  const norm = raw.replace(/\r\n/g, "\n").replace(/\r/g, "\n")
  const trimmed = norm.endsWith("\n") ? norm.slice(0, -1) : norm
  return trimmed.length === 0 ? [] : trimmed.split("\n")
}

function synthesizePatch(filePath: string, before: string, after: string): string {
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
        dp[i][j] = oldLines[i] === newLines[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1])
      }
    }
    let i = 0
    let j = 0
    while (i < n && j < m) {
      if (oldLines[i] === newLines[j]) { out.push(` ${oldLines[i++]}`); j++ }
      else if (dp[i + 1][j] >= dp[i][j + 1]) out.push(`-${oldLines[i++]}`)
      else out.push(`+${newLines[j++]}`)
    }
    while (i < n) out.push(`-${oldLines[i++]}`)
    while (j < m) out.push(`+${newLines[j++]}`)
  } else {
    for (const line of oldLines) out.push(`-${line}`)
    for (const line of newLines) out.push(`+${line}`)
  }
  return out.join("\n")
}

function escapeMdCell(text: string): string {
  return (text || "").replace(/\|/g, "\\|").replace(/\r?\n/g, " ").trim()
}

function parseTableColumns(rawCols: unknown): { key: string; label: string; align: string }[] {
  if (!Array.isArray(rawCols)) return []
  const out: { key: string; label: string; align: string }[] = []
  for (const item of rawCols) {
    if (item && typeof item === "object" && !Array.isArray(item)) {
      const rec = item as Record<string, unknown>
      const key = asString(rec.key ?? rec.id ?? rec.label ?? rec.title).trim()
      const label = asString(rec.label ?? rec.title ?? rec.header ?? key).trim()
      const align = asString(rec.align).trim().toLowerCase()
      if (label) out.push({ key: key || label, label, align })
    } else {
      const label = asString(item).trim()
      if (label) out.push({ key: label, label, align: "left" })
    }
  }
  return out
}

function renderChartMd(comp: A2uiComponent, dm: Record<string, unknown>, lines: string[]) {
  const title = asString(resolveDynamicValue(comp.title ?? comp.caption, dm)).trim()
  const chartType = asString(resolveDynamicValue(comp.chartType ?? comp.type, dm), "bar").trim() || "bar"
  const rawLabels = resolveDynamicValue(comp.labels, dm)
  const labels: string[] = Array.isArray(rawLabels)
    ? rawLabels.slice(0, MAX_CHART_POINTS).map((item) => asString(item).trim())
    : []
  const rawSeries = resolveDynamicValue(comp.series, dm)
  const rawData = resolveDynamicValue(comp.data, dm)
  const series: { name: string; vals: string[] }[] = []

  if (Array.isArray(rawSeries) && rawSeries.length > 0) {
    rawSeries.forEach((sObj, idx) => {
      if (!sObj || typeof sObj !== "object" || Array.isArray(sObj)) return
      const rec = sObj as Record<string, unknown>
      const rawVals = Array.isArray(rec.data) ? rec.data : Array.isArray(rec.values) ? rec.values : []
      series.push({
        name: asString(rec.name, `Series ${idx + 1}`).trim() || `Series ${idx + 1}`,
        vals: rawVals.slice(0, MAX_CHART_POINTS).map((v) => asString(v).trim()),
      })
    })
  } else if (Array.isArray(rawData) && rawData.length > 0) {
    const vals: string[] = []
    rawData.slice(0, MAX_CHART_POINTS).forEach((item, idx) => {
      if (item && typeof item === "object" && !Array.isArray(item)) {
        const rec = item as Record<string, unknown>
        if (labels.length <= idx) labels.push(asString(rec.label ?? rec.x, `#${idx + 1}`).trim())
        vals.push(asString(rec.value ?? rec.y).trim())
      } else {
        if (labels.length <= idx) labels.push(`#${idx + 1}`)
        vals.push(asString(item).trim())
      }
    })
    series.push({ name: "Value", vals })
  }
  if (series.length === 0) return
  const rowCount = Math.max(labels.length, ...series.map((s) => s.vals.length))
  if (rowCount === 0) return

  if (title) lines.push(`**${title}** (${chartType})`, "")
  lines.push(`| Label | ${series.map((s) => escapeMdCell(s.name)).join(" | ")} |`)
  lines.push(`| --- | ${series.map(() => "---:").join(" | ")} |`)
  for (let r = 0; r < rowCount; r++) {
    const lbl = labels[r] || `#${r + 1}`
    lines.push(`| ${escapeMdCell(lbl)} | ${series.map((s) => escapeMdCell(s.vals[r] ?? "")).join(" | ")} |`)
  }
  const ref = resolveDynamicValue(comp.referenceLine, dm)
  if (ref !== undefined && ref !== null) {
    const refText =
      typeof ref === "object" && !Array.isArray(ref)
        ? `${asString((ref as Record<string, unknown>).label)} = ${asString((ref as Record<string, unknown>).value)}`.trim()
        : asString(ref).trim()
    if (refText) lines.push("", `_Target: ${refText}_`)
  }
  lines.push("")
}

/**
 * Serializes an A2UI v1.0 surface into clean GitHub-Flavored Markdown
 * matching Java `A2uiMarkdownFormatter` (respecting `visibleWhen`).
 */
export function serializeA2uiSurfaceToMarkdown(surface: A2uiSurfaceState): string {
  const dm = surface.dataModel || {}
  const lines: string[] = []
  const title = (surface.title || "").trim()
  if (title) {
    const suffix = surface.state !== "active" ? ` (${surface.state})` : ""
    lines.push(`### ${title}${suffix}`, "")
  }

  const visited = new Set<string>()
  const renderedPaths = new Set<string>()

  const renderComp = (id: string) => {
    if (!id || visited.has(id)) return
    visited.add(id)
    const comp = surface.components[id]
    if (!comp) return
    if (comp.visibleWhen !== undefined && comp.visibleWhen !== null && !evalCond(comp.visibleWhen, dm)) {
      return
    }
    const resolveText = (key: string) => asString(resolveDynamicValue(comp[key], dm)).trim()
    switch (comp.component) {
      case "DataTable": {
        const cols = parseTableColumns(resolveDynamicValue(comp.columns, dm))
        const rawRows = resolveDynamicValue(comp.rows, dm)
        if (cols.length === 0) return
        const caption = resolveText("caption")
        if (caption) lines.push(`**${caption}**`, "")
        lines.push(`| ${cols.map((c) => escapeMdCell(c.label)).join(" | ")} |`)
        lines.push(
          `| ${cols.map((c) => (c.align === "right" ? "---:" : c.align === "center" ? ":---:" : "---")).join(" | ")} |`,
        )
        if (Array.isArray(rawRows)) {
          for (const row of rawRows) {
            const cells = cols.map((col, idx) => {
              if (Array.isArray(row)) return escapeMdCell(asString(resolveDynamicValue(row[idx], dm)))
              if (row && typeof row === "object") {
                const rec = row as Record<string, unknown>
                const val = col.key in rec ? rec[col.key] : rec[col.label]
                return escapeMdCell(asString(resolveDynamicValue(val, dm)))
              }
              return idx === 0 ? escapeMdCell(asString(row)) : ""
            })
            lines.push(`| ${cells.join(" | ")} |`)
          }
        }
        lines.push("")
        return
      }
      case "Chart":
        renderChartMd(comp, dm, lines)
        return
      case "DiffView": {
        const filePath = resolveText("filePath") || resolveText("path") || "diff.txt"
        const explicitPatch = resolveText("patch")
        const rawBefore = resolveDynamicValue(comp.before, dm)
        const rawAfter = resolveDynamicValue(comp.after, dm)
        const patch =
          explicitPatch ||
          (rawBefore !== undefined || rawAfter !== undefined
            ? synthesizePatch(filePath, rawBefore == null ? "" : String(rawBefore), rawAfter == null ? "" : String(rawAfter))
            : "")
        if (!patch) return
        lines.push(`**Diff: \`${filePath}\`**`, "", "```diff", patch, "```", "")
        return
      }
      case "KeyValueMetric": {
        const label = resolveText("label")
        const value = resolveText("value")
        const hint = resolveText("hint") || resolveText("delta")
        if (label || value) lines.push(`- **${label}**: ${value}${hint ? ` (${hint})` : ""}`)
        return
      }
      case "ProgressBar": {
        const label = resolveText("label")
        const val = Number(resolveDynamicValue(comp.value, dm) ?? 0)
        const rawMax = Number(resolveDynamicValue(comp.max, dm) ?? 100)
        const max = Number.isFinite(rawMax) && rawMax > 0 ? rawMax : 100
        const pct = Math.round(Math.max(0, Math.min(100, (val / max) * 100)))
        const hint = resolveText("hint")
        lines.push(`- ${label ? `**${label}**: ` : ""}${pct}%${hint ? ` — ${hint}` : ""}`)
        return
      }
      case "StatusBadge": {
        const label = resolveText("label")
        const detail = resolveText("detail")
        if (label) lines.push(`- \`${label}\`${detail ? ` — ${detail}` : ""}`)
        return
      }
      case "CodePreviewCard": {
        const lang = resolveText("language")
        const code = asString(resolveDynamicValue(comp.code, dm))
        const heading = resolveText("title") || resolveText("path")
        if (heading) lines.push(`**${heading}**`, "")
        lines.push(`\`\`\`${lang}`, code, "```", "")
        return
      }
      case "RagCitationCard": {
        const src = resolveText("sourceTitle")
        const snippet = resolveText("snippet")
        if (src) lines.push(`> **${src}**`)
        if (snippet) for (const line of snippet.split(/\r?\n/)) lines.push(`> ${line}`)
        lines.push("")
        return
      }
      case "FormStatusBanner": {
        const msg = resolveText("message")
        const tone = resolveText("tone")
        if (msg) lines.push(`> ${tone ? `**${tone.toUpperCase()}**: ` : ""}${msg}`, "")
        return
      }
      case "Text": {
        const text = resolveText("text")
        if (!text) return
        const variant = resolveText("variant").toLowerCase()
        lines.push(variant === "h1" || variant === "h2" || variant === "h3" ? `#### ${text}` : text, "")
        return
      }
      case "Divider":
        lines.push("---", "")
        return
      case "Button": {
        const label = resolveText("label")
        if (label) lines.push(`- Action: \`${label}\``)
        return
      }
      case "TextField":
      case "ChoicePicker":
      case "CheckBox":
      case "Slider":
      case "DateTimeInput": {
        const label = resolveText("label") || comp.component
        if (isPathDirective(comp.value)) renderedPaths.add(comp.value["@path"])
        const val = resolveText("value")
        lines.push(`- **${label}**: ${val || "(unset)"}`)
        return
      }
      default: {
        const kids = comp.child ? [comp.child] : Array.isArray(comp.children) ? comp.children : []
        for (const kid of kids) renderComp(kid)
      }
    }
  }

  const rootId = surface.components[surface.rootId]
    ? surface.rootId
    : surface.componentOrder[0] || ""
  if (rootId) renderComp(rootId)

  const flattenModel = (prefix: string, obj: Record<string, unknown>) => {
    for (const [k, v] of Object.entries(obj)) {
      const ptr = `${prefix}/${k}`
      if (renderedPaths.has(ptr)) continue
      if (v && typeof v === "object" && !Array.isArray(v)) {
        flattenModel(ptr, v as Record<string, unknown>)
      } else if (v !== undefined && v !== null && String(v).trim() !== "") {
        lines.push(`- \`${ptr.slice(1)}\`: ${asString(v)}`)
      }
    }
  }
  flattenModel("", dm)

  return lines.join("\n").replace(/\n{3,}/g, "\n\n").trim()
}

import type { A2uiComponent, A2uiSurfaceState } from "../client/a2uiTypes.js"
import { isPathDirective, resolveDynamicValue } from "./a2uiStore.js"
import { isComponentVisible, normalizeChartModel, resolveDiffPatch } from "./a2uiDataHelpers.js"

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

function escapeMdCell(text: string): string {
  return (text || "").replace(/\|/g, "\\|").replace(/\r?\n/g, " ").trim()
}

function parseCols(rawCols: unknown): { key: string; label: string; align: string }[] {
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

/**
 * Formats an A2UI surface into clean GitHub-Flavored Markdown for `/a2ui copy`
 * in parity with Java `A2uiMarkdownFormatter` and Desktop `a2uiMarkdown.ts`.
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
    const comp: A2uiComponent | undefined = surface.components[id]
    if (!comp || !isComponentVisible(comp, dm)) return

    const resolveText = (key: string) => asString(resolveDynamicValue(comp[key], dm)).trim()
    switch (comp.component) {
      case "DataTable": {
        const cols = parseCols(resolveDynamicValue(comp.columns, dm))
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
      case "Chart": {
        const model = normalizeChartModel(comp, dm)
        if (!model) return
        if (model.title) lines.push(`**${model.title}** (${model.chartType})`, "")
        lines.push(`| Label | ${model.series.map((s) => escapeMdCell(s.name)).join(" | ")} |`)
        lines.push(`| --- | ${model.series.map(() => "---:").join(" | ")} |`)
        model.labels.forEach((lbl, idx) => {
          const vals = model.series.map((s) =>
            idx < s.data.length ? escapeMdCell(String(s.data[idx])) : "",
          )
          lines.push(`| ${escapeMdCell(lbl)} | ${vals.join(" | ")} |`)
        })
        if (model.referenceLine) {
          const refText = model.referenceLine.label
            ? `${model.referenceLine.label} = ${model.referenceLine.value}`
            : String(model.referenceLine.value)
          lines.push("", `_Target: ${refText}_`)
        }
        lines.push("")
        return
      }
      case "DiffView": {
        const { filePath, patch } = resolveDiffPatch(comp, dm)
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
        const kids =
          typeof comp.child === "string"
            ? [comp.child]
            : Array.isArray(comp.children)
              ? comp.children
              : []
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

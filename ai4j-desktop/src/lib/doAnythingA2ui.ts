/**
 * Pure Studio A2UI surface synthesizer strictly scoped to `do-anything` (`da`) plugin outputs
 * (`da_run`, `da_session`, `da_report`).
 * Zero React/component imports — obeys unidirectional `src/lib/` layering.
 */

import {
  A2UI_STUDIO_CATALOG_ID,
  A2UI_VERSION_V1,
  type A2uiComponent,
  type A2uiEnvelope,
  type A2uiSurfaceState,
} from "../a2ui/types"
import { applyA2uiEnvelope, createEmptyA2uiStore } from "./a2uiStore"

export interface SynthesizedPluginA2ui {
  surface: A2uiSurfaceState | null
  headerSummary: string | null
  verdictTone: "success" | "error" | "warning" | "neutral"
}

function numVal(v: unknown): number | null {
  if (typeof v === "number" && Number.isFinite(v)) return v
  if (typeof v === "string" && v.trim()) {
    const n = Number(v)
    if (Number.isFinite(n)) return n
  }
  return null
}

function strVal(v: unknown): string {
  if (v === undefined || v === null) return ""
  return String(v).trim()
}

function formatKilobytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  return `${(bytes / 1024).toFixed(1)} KB`
}

function extractFailureLines(cleanText: string): string[] {
  if (!cleanText) return []
  return cleanText
    .split("\n")
    .map((l) => l.trim())
    .filter((l) => l.startsWith("└─") || l.startsWith("✗ ") || l.startsWith("! "))
    .filter((l) => !l.startsWith("└─ bundle:"))
    .slice(0, 6)
}

function extractBodyDetailLines(cleanText: string): string[] {
  if (!cleanText) return []
  return cleanText
    .split("\n")
    .map((l) => l.trimEnd())
    .filter((l) => {
      const t = l.trim()
      if (!t) return false
      if (t.startsWith("[do-anything")) return false
      if (t.startsWith("└─ bundle:")) return false
      return true
    })
    .slice(0, 10)
}

function parseAssertionRows(lines: string[]): Array<Record<string, string>> {
  const rows: Array<Record<string, string>> = []
  for (const line of lines) {
    const m = line.match(
      /^└─\s*(step\s+\d+\s*\([^)]+\))\s*:\s*(\S+)\s+(\S+)\s+(.+?)\s+\(actual\s+(.+)\)$/,
    )
    if (m) {
      rows.push({
        step: m[1].trim(),
        check: `${m[2]} ${m[3]}`,
        expected: m[4].trim(),
        actual: m[5].trim(),
      })
    }
  }
  return rows
}

function buildSurface(surfaceId: string, components: A2uiComponent[]): A2uiSurfaceState | null {
  const envelope: A2uiEnvelope = {
    version: A2UI_VERSION_V1,
    createSurface: {
      surfaceId,
      catalogId: A2UI_STUDIO_CATALOG_ID,
      rootId: "root",
      title: "",
      components,
    },
  }
  const store = applyA2uiEnvelope(createEmptyA2uiStore(), envelope, { state: "active" })
  const surface = store.surfaces[surfaceId] || null
  return surface && surface.components[surface.rootId] ? surface : null
}

function addOpenFileButtons(
  components: A2uiComponent[],
  rootChildren: string[],
  buttons: Array<{ label: string; path: string; primary?: boolean }>,
): void {
  if (buttons.length === 0) return
  const btnIds: string[] = []
  buttons.forEach((btn, idx) => {
    const id = `act_${idx}`
    btnIds.push(id)
    components.push({
      id,
      component: "Button",
      label: btn.label,
      variant: btn.primary ? "primary" : "secondary",
      action: { "@call": { name: "open_file", args: { path: btn.path } } },
    })
  })
  components.push({ id: "actions_row", component: "Row", children: btnIds })
  rootChildren.push("actions_row")
}

export function synthesizeDoAnythingSurface(
  surfaceId: string,
  pluginId: string,
  pluginTool: string,
  json: Record<string, unknown>,
  cleanText: string,
): SynthesizedPluginA2ui | null {
  const normPlugin = pluginId.trim().toLowerCase()
  const normTool = pluginTool.trim().toLowerCase()
  // Strict scope guard: never hijack unrelated plugins that happen to share generic JSON keys.
  if (normPlugin !== "do-anything" && !normTool.startsWith("da_")) {
    return null
  }

  const ok = json.ok === true
  const mode = strVal(json.mode)
  const action = strVal(json.action)
  const rootChildren: string[] = []
  const components: A2uiComponent[] = []

  // 1. da_run (mode === "run" | "lint" | "schema")
  if (mode === "run") {
    const cases = numVal(json.cases) ?? 0
    const passed = numVal(json.passed) ?? 0
    const failed = numVal(json.failed) ?? 0
    const errored = numVal(json.errored) ?? 0
    const steps = numVal(json.steps) ?? 0
    const durationMs = numVal(json.durationMs) ?? 0
    const exitCode = numVal(json.exitCode) ?? (ok ? 0 : 1)
    const verdict = ok ? "PASS" : exitCode === 3 ? "INVALID" : exitCode === 5 ? "TIMEOUT" : "FAIL"

    const summaryParts = [
      verdict,
      cases > 0 ? `${passed}/${cases} cases` : "",
      failed > 0 ? `${failed} failed` : "",
      errored > 0 ? `${errored} errored` : "",
      steps > 0 ? `${steps} steps` : "",
      durationMs > 0 ? `${durationMs} ms` : "",
    ].filter(Boolean)

    components.push({
      id: "banner",
      component: "FormStatusBanner",
      tone: ok ? "success" : "error",
      message: summaryParts.join(" · "),
    })
    rootChildren.push("banner")

    if (cases > 0) {
      components.push(
        {
          id: "m_cases",
          component: "KeyValueMetric",
          label: "Cases",
          value: `${passed}/${cases}`,
          tone: ok ? "pass" : "fail",
          hint: failed > 0 ? `${failed} failed` : errored > 0 ? `${errored} errored` : "All passed",
        },
        { id: "m_steps", component: "KeyValueMetric", label: "Steps", value: String(steps), tone: "accent" },
        {
          id: "m_dur",
          component: "KeyValueMetric",
          label: "Duration",
          value: `${durationMs} ms`,
          tone: "neutral",
          hint: `exit ${exitCode}`,
        },
        { id: "metrics_row", component: "Row", children: ["m_cases", "m_steps", "m_dur"] },
        {
          id: "progress",
          component: "ProgressBar",
          label: "Pass Rate",
          value: passed,
          max: cases,
          tone: ok ? "pass" : "fail",
        },
      )
      rootChildren.push("metrics_row", "progress")
    }

    const failures = extractFailureLines(cleanText)
    const fallbackDetails = !ok && failures.length === 0 ? extractBodyDetailLines(cleanText) : []
    const filterError = strVal(json.filterError)
    const allFailureLines =
      failures.length > 0 ? failures : filterError ? [filterError, ...fallbackDetails] : fallbackDetails

    if (allFailureLines.length > 0) {
      const assertionRows = parseAssertionRows(allFailureLines)
      if (assertionRows.length > 0) {
        components.push({
          id: "fail_table",
          component: "DataTable",
          caption: "Failed Assertions",
          columns: [
            { key: "step", label: "Step" },
            { key: "check", label: "Check" },
            { key: "expected", label: "Expected" },
            { key: "actual", label: "Actual" },
          ],
          rows: assertionRows,
        })
        rootChildren.push("fail_table")
      } else {
        components.push(
          { id: "fail_text", component: "Text", text: allFailureLines.join("\n"), variant: "caption" },
          { id: "fail_card", component: "Card", title: "Diagnostics", children: ["fail_text"] },
        )
        rootChildren.push("fail_card")
      }
    }

    const buttons: Array<{ label: string; path: string; primary?: boolean }> = []
    const bundles = Array.isArray(json.bundles) ? json.bundles.map(strVal).filter(Boolean) : []
    for (const b of bundles.slice(0, 3)) {
      buttons.push({ label: `Bundle: ${b.split(/[\\/]/).pop() || b}`, path: b })
    }
    const recordDir = strVal(json.recordDir)
    if (recordDir) buttons.push({ label: `Record: ${recordDir}`, path: recordDir })
    addOpenFileButtons(components, rootChildren, buttons)

    components.unshift({ id: "root", component: "Card", children: rootChildren })
    return {
      surface: buildSurface(surfaceId, components),
      headerSummary: summaryParts.slice(0, 3).join(" · "),
      verdictTone: ok ? "success" : "error",
    }
  }

  if (mode === "lint") {
    const files = numVal(json.files) ?? 0
    const cases = numVal(json.cases) ?? 0
    const errors = numVal(json.errors) ?? 0
    const warnings = numVal(json.warnings) ?? 0
    components.push(
      {
        id: "banner",
        component: "FormStatusBanner",
        tone: ok ? "success" : "error",
        message: `${ok ? "Lint OK" : "Lint Invalid"} · ${files} files · ${cases} cases · ${errors} errors`,
      },
      { id: "m_files", component: "KeyValueMetric", label: "Files", value: String(files), tone: "neutral" },
      { id: "m_cases", component: "KeyValueMetric", label: "Cases", value: String(cases), tone: "accent" },
      {
        id: "m_err",
        component: "KeyValueMetric",
        label: "Errors",
        value: String(errors),
        tone: errors === 0 ? "pass" : "fail",
        hint: warnings > 0 ? `${warnings} warnings` : undefined,
      },
      { id: "metrics_row", component: "Row", children: ["m_files", "m_cases", "m_err"] },
    )
    rootChildren.push("banner", "metrics_row")
    const details = extractBodyDetailLines(cleanText)
    if (!ok && details.length > 0) {
      components.push({ id: "lint_text", component: "Text", text: details.join("\n"), variant: "caption" })
      rootChildren.push("lint_text")
    }
    components.unshift({ id: "root", component: "Card", children: rootChildren })
    return {
      surface: buildSurface(surfaceId, components),
      headerSummary: `${ok ? "Lint OK" : `${errors} lint errors`} · ${cases} cases`,
      verdictTone: ok ? "success" : "error",
    }
  }

  // 2. da_session (replay / export / step / start / stop / list)
  if (action && ["replay", "export", "step", "start", "stop", "list"].includes(action)) {
    const sid = strVal(json.sessionId)
    const caseName = strVal(json.caseName)
    const replayed = numVal(json.replayedSteps)
    const healed = numVal(json.healedSteps)
    const alive = json.sessionAlive === true
    const outPath = strVal(json.outPath)
    const errMsg = strVal(json.errorMessage)

    const bannerText =
      action === "replay"
        ? `${ok ? "Replay OK" : "Replay Failed"}${caseName ? ` · ${caseName}` : ""}${sid ? ` (${sid})` : ""}`
        : action === "export"
          ? `Exported ${caseName || "case"}${numVal(json.exportedSteps) !== null ? ` · ${numVal(json.exportedSteps)} steps` : ""}`
          : `${action.toUpperCase()} ${ok ? "OK" : "FAILED"}${sid ? ` · ${sid}` : ""}${errMsg ? ` — ${errMsg}` : ""}`

    components.push({
      id: "banner",
      component: "FormStatusBanner",
      tone: ok ? (healed && healed > 0 ? "warning" : "success") : "error",
      message: bannerText,
    })
    rootChildren.push("banner")

    if (action === "replay" && replayed !== null) {
      components.push(
        { id: "m_zero", component: "KeyValueMetric", label: "0-Token Replayed", value: String(replayed), tone: "pass" },
        {
          id: "m_heal",
          component: "KeyValueMetric",
          label: "AI-Healed",
          value: String(healed ?? 0),
          tone: healed && healed > 0 ? "warn" : "pass",
        },
        {
          id: "m_state",
          component: "KeyValueMetric",
          label: "Session",
          value: alive ? "Alive" : "Closed",
          tone: alive ? "accent" : "neutral",
        },
        { id: "metrics_row", component: "Row", children: ["m_zero", "m_heal", "m_state"] },
      )
      rootChildren.push("metrics_row")
    }

    // Preserve session listings, step outputs, saved vars, and error lines so nothing useful is dropped.
    const detailLines = extractBodyDetailLines(cleanText)
    if (detailLines.length > 0 && action !== "replay") {
      components.push({ id: "sess_detail", component: "Text", text: detailLines.join("\n"), variant: "caption" })
      rootChildren.push("sess_detail")
    }

    if (outPath) {
      addOpenFileButtons(components, rootChildren, [{ label: `Open ${outPath}`, path: outPath, primary: true }])
    }

    components.unshift({ id: "root", component: "Card", children: rootChildren })
    const summary =
      action === "replay" && replayed !== null
        ? `${replayed} 0-token${healed ? ` · ${healed} healed` : ""}`
        : bannerText
    return {
      surface: buildSurface(surfaceId, components),
      headerSummary: summary,
      verdictTone: ok ? (healed && healed > 0 ? "warning" : "success") : "error",
    }
  }

  // 3. da_report (doctor / HTML report build)
  if (action === "doctor") {
    const installed = json.installed === true
    const version = strVal(json.version) || "da"
    const drivers = Array.isArray(json.drivers) ? json.drivers.map(strVal).filter(Boolean) : []
    components.push({
      id: "banner",
      component: "FormStatusBanner",
      tone: installed ? "success" : "warning",
      message: installed
        ? `READY · ${version}${strVal(json.binary) ? ` (${strVal(json.binary)})` : ""}`
        : "`da` binary not found — install do-anything to enable execution",
    })
    rootChildren.push("banner")

    if (installed && drivers.length > 0) {
      const badgeIds: string[] = []
      drivers.forEach((d, idx) => {
        const id = `drv_${idx}`
        badgeIds.push(id)
        components.push({ id, component: "StatusBadge", label: d, tone: "pass" })
      })
      components.push({ id: "drivers_row", component: "Row", children: badgeIds })
      rootChildren.push("drivers_row")
    } else if (!installed) {
      components.push({
        id: "install_code",
        component: "CodePreviewCard",
        title: "Install do-anything (da)",
        language: "bash",
        code: [
          "cargo install do-anything --locked",
          "irm https://raw.githubusercontent.com/LnYo-Cly/do-anything/main/install.ps1 | iex",
          "curl -fsSL https://raw.githubusercontent.com/LnYo-Cly/do-anything/main/install.sh | sh",
        ].join("\n"),
      })
      rootChildren.push("install_code")
    }

    components.unshift({ id: "root", component: "Card", children: rootChildren })
    return {
      surface: buildSurface(surfaceId, components),
      headerSummary: installed ? `READY · ${version}` : "NOT INSTALLED",
      verdictTone: installed ? "success" : "warning",
    }
  }

  if (typeof json.report === "string" && json.report.trim()) {
    const reportPath = json.report.trim()
    const passed = numVal(json.passed) ?? 0
    const failed = numVal(json.failed) ?? 0
    const images = numVal(json.images_embedded) ?? 0
    const bytes = numVal(json.bytes) ?? 0
    components.push(
      {
        id: "banner",
        component: "FormStatusBanner",
        tone: ok ? "success" : "error",
        message: `Offline HTML Report · ${formatKilobytes(bytes)} · ${images} screenshots`,
      },
      { id: "m_pass", component: "KeyValueMetric", label: "Passed", value: String(passed), tone: "pass" },
      {
        id: "m_fail",
        component: "KeyValueMetric",
        label: "Failed",
        value: String(failed),
        tone: failed > 0 ? "fail" : "pass",
      },
      { id: "m_imgs", component: "KeyValueMetric", label: "Screenshots", value: String(images), tone: "accent" },
      { id: "metrics_row", component: "Row", children: ["m_pass", "m_fail", "m_imgs"] },
    )
    rootChildren.push("banner", "metrics_row")
    addOpenFileButtons(components, rootChildren, [
      { label: `Open ${reportPath.split(/[\\/]/).pop() || reportPath}`, path: reportPath, primary: true },
    ])
    components.unshift({ id: "root", component: "Card", children: rootChildren })
    return {
      surface: buildSurface(surfaceId, components),
      headerSummary: `${reportPath} (${formatKilobytes(bytes)})`,
      verdictTone: ok ? "success" : "error",
    }
  }

  return null
}

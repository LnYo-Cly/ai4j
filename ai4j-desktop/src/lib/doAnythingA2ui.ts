import { A2UI_STUDIO_CATALOG_ID, A2UI_VERSION_V1, type A2uiComponent, type A2uiEnvelope, type A2uiSurfaceState } from "../a2ui/types"
import { applyA2uiEnvelope, createEmptyA2uiStore } from "./a2uiStore"

export interface SynthesizedPluginA2ui {
  surface: A2uiSurfaceState | null
  headerSummary: string | null
  verdictTone: "success" | "error" | "warning" | "neutral"
}

/** Action names emitted by synthesized `do-anything` cards and consumed by `dispatchPluginA2uiAction`. */
export const DO_ANYTHING_ACTIONS = {
  openFile: "open_file",
  openInPreview: "open_in_preview",
  zoomImage: "zoom_image",
  /** Reserved hook for an active `da session`; wired by the live-session panel, not by chat cards. */
  openDaSession: "open_da_session",
} as const

export type DoAnythingButtonAction = typeof DO_ANYTHING_ACTIONS.openFile | typeof DO_ANYTHING_ACTIONS.openInPreview | typeof DO_ANYTHING_ACTIONS.zoomImage

const PREVIEWABLE_RE = /\.(?:html?|xhtml)$/i
const ZOOMABLE_RE = /\.(?:png|jpe?g|gif|webp|bmp|avif)$/i

/** Single-file interactive reports render in the preview pane; screenshots zoom; everything else opens as a file. */
export function resolveDoAnythingButtonAction(path: string): DoAnythingButtonAction {
  const clean = path.trim().split(/[?#]/)[0] || ""
  if (PREVIEWABLE_RE.test(clean)) return DO_ANYTHING_ACTIONS.openInPreview
  if (ZOOMABLE_RE.test(clean)) return DO_ANYTHING_ACTIONS.zoomImage
  return DO_ANYTHING_ACTIONS.openFile
}

const numVal = (v: unknown): number | null => {
  if (typeof v === "number" && Number.isFinite(v)) return v
  if (typeof v === "string" && v.trim()) {
    const n = Number(v)
    if (Number.isFinite(n)) return n
  }
  return null
}
const strVal = (v: unknown): string => (v == null ? "" : String(v).trim())
const formatKb = (bytes: number): string => (bytes < 1024 ? `${bytes} B` : `${(bytes / 1024).toFixed(1)} KB`)
const baseName = (p: string): string => p.split(/[\\/]/).pop() || p
const metric = (id: string, label: string, value: string, tone: string, hint?: string): A2uiComponent =>
  hint ? { id, component: "KeyValueMetric", label, value, tone, hint } : { id, component: "KeyValueMetric", label, value, tone }

const extractLines = (cleanText: string, pred: (t: string) => boolean, limit: number, trimEndOnly = false): string[] =>
  cleanText
    ? cleanText.split("\n").map((l) => (trimEndOnly ? l.trimEnd() : l.trim())).filter((l) => pred(l.trim())).slice(0, limit)
    : []

/** Parses `└─ step 2 (check_db): rows[0].status equals "paid" (actual "pending")` diagnostics into table rows. */
export function parseDoAnythingAssertionRows(lines: string[]): Array<Record<string, string>> {
  const rows: Array<Record<string, string>> = []
  for (const line of lines) {
    const m = line.match(/^└─\s*(step\s+\d+\s*\([^)]+\))\s*:\s*(\S+)\s+(\S+)\s+(.+?)\s+\(actual\s+(.+)\)$/)
    if (m) rows.push({ step: m[1].trim(), check: `${m[2]} ${m[3]}`, expected: m[4].trim(), actual: m[5].trim() })
  }
  return rows
}

const SESSION_ACTIONS = new Set(["replay", "export", "step", "start", "stop", "list"])
const FAIL_COLS = [
  { key: "step", label: "Step" },
  { key: "check", label: "Check" },
  { key: "expected", label: "Expected" },
  { key: "actual", label: "Actual" },
]
const INSTALL_SNIPPET = [
  "cargo install do-anything --locked",
  "irm https://raw.githubusercontent.com/LnYo-Cly/do-anything/main/install.ps1 | iex",
  "curl -fsSL https://raw.githubusercontent.com/LnYo-Cly/do-anything/main/install.sh | sh",
].join("\n")

export function synthesizeDoAnythingSurface(
  surfaceId: string,
  pluginId: string,
  pluginTool: string,
  json: Record<string, unknown>,
  cleanText: string,
): SynthesizedPluginA2ui | null {
  if (pluginId.trim().toLowerCase() !== "do-anything" && !pluginTool.trim().toLowerCase().startsWith("da_")) return null

  const ok = json.ok === true
  const mode = strVal(json.mode)
  const action = strVal(json.action)
  const num = (k: string, fb = 0) => numVal(json[k]) ?? fb
  const components: A2uiComponent[] = []
  const rootChildren: string[] = []

  const pushBanner = (tone: string, message: string) => {
    components.push({ id: "banner", component: "FormStatusBanner", tone, message })
    rootChildren.push("banner")
  }
  const pushMetricRow = (items: A2uiComponent[]) => {
    components.push(...items, { id: "metrics_row", component: "Row", children: items.map((c) => c.id) })
    rootChildren.push("metrics_row")
  }
  const pushButtons = (buttons: Array<{ label: string; path: string; primary?: boolean }>) => {
    if (!buttons.length) return
    const btnIds = buttons.map((btn, idx) => {
      const id = `act_${idx}`
      components.push({ id, component: "Button", label: btn.label, variant: btn.primary ? "primary" : "secondary", action: { "@call": { name: resolveDoAnythingButtonAction(btn.path), args: { path: btn.path } } } })
      return id
    })
    components.push({ id: "actions_row", component: "Row", children: btnIds })
    rootChildren.push("actions_row")
  }
  const finish = (headerSummary: string, verdictTone: SynthesizedPluginA2ui["verdictTone"]): SynthesizedPluginA2ui => {
    const envelope: A2uiEnvelope = {
      version: A2UI_VERSION_V1,
      createSurface: { surfaceId, catalogId: A2UI_STUDIO_CATALOG_ID, rootId: "root", title: "", components: [{ id: "root", component: "Card", children: rootChildren }, ...components] },
    }
    const surface = applyA2uiEnvelope(createEmptyA2uiStore(), envelope, { state: "active" }).surfaces[surfaceId] || null
    return { surface: surface?.components[surface.rootId] ? surface : null, headerSummary, verdictTone }
  }
  const detailLines = () => extractLines(cleanText, (t) => Boolean(t) && !t.startsWith("[do-anything") && !t.startsWith("└─ bundle:"), 10, true)

  if (mode === "run") {
    const [cases, passed, failed, errored, steps, durationMs] = [num("cases"), num("passed"), num("failed"), num("errored"), num("steps"), num("durationMs")]
    const exitCode = numVal(json.exitCode) ?? (ok ? 0 : 1)
    const verdict = ok ? "PASS" : exitCode === 3 ? "INVALID" : exitCode === 5 ? "TIMEOUT" : "FAIL"
    const summaryParts = [verdict, cases > 0 ? `${passed}/${cases} cases` : "", failed > 0 ? `${failed} failed` : "", errored > 0 ? `${errored} errored` : "", steps > 0 ? `${steps} steps` : "", durationMs > 0 ? `${durationMs} ms` : ""].filter(Boolean)

    pushBanner(ok ? "success" : "error", summaryParts.join(" / "))
    if (cases > 0) {
      pushMetricRow([
        metric("m_cases", "Cases", `${passed}/${cases}`, ok ? "pass" : "fail", failed > 0 ? `${failed} failed` : errored > 0 ? `${errored} errored` : "All passed"),
        metric("m_steps", "Steps", String(steps), "accent"),
        metric("m_dur", "Duration", `${durationMs} ms`, "neutral", `exit ${exitCode}`),
      ])
      components.push({ id: "progress", component: "ProgressBar", label: "Pass Rate", value: passed, max: cases, tone: ok ? "pass" : "fail" })
      rootChildren.push("progress")
    }

    const failures = extractLines(cleanText, (t) => (t.startsWith("└─") || t.startsWith("✗ ") || t.startsWith("! ")) && !t.startsWith("└─ bundle:"), 6)
    const fallback = !ok && !failures.length ? detailLines() : []
    const filterError = strVal(json.filterError)
    const allFailures = failures.length ? failures : filterError ? [filterError, ...fallback] : fallback
    if (allFailures.length) {
      const rows = parseDoAnythingAssertionRows(allFailures)
      if (rows.length) {
        components.push({ id: "fail_table", component: "DataTable", caption: "Failed Assertions", columns: FAIL_COLS, rows })
        rootChildren.push("fail_table")
      } else {
        components.push({ id: "fail_text", component: "Text", text: allFailures.join("\n"), variant: "caption" }, { id: "fail_card", component: "Card", title: "Diagnostics", children: ["fail_text"] })
        rootChildren.push("fail_card")
      }
    }

    const buttons = (Array.isArray(json.bundles) ? json.bundles.map(strVal).filter(Boolean) : []).slice(0, 3).map((b) => ({ label: `Bundle: ${baseName(b)}`, path: b }))
    const recordDir = strVal(json.recordDir)
    if (recordDir) buttons.push({ label: `Record: ${recordDir}`, path: recordDir })
    pushButtons(buttons)
    return finish(summaryParts.slice(0, 3).join(" / "), ok ? "success" : "error")
  }

  if (mode === "lint") {
    const [files, cases, errors, warnings] = [num("files"), num("cases"), num("errors"), num("warnings")]
    pushBanner(ok ? "success" : "error", `${ok ? "Lint OK" : "Lint Invalid"} ${files} files ${cases} cases ${errors} errors`)
    pushMetricRow([
      metric("m_files", "Files", String(files), "neutral"),
      metric("m_cases", "Cases", String(cases), "accent"),
      metric("m_err", "Errors", String(errors), errors === 0 ? "pass" : "fail", warnings > 0 ? `${warnings} warnings` : undefined),
    ])
    const details = !ok ? detailLines() : []
    if (details.length) {
      components.push({ id: "lint_text", component: "Text", text: details.join("\n"), variant: "caption" })
      rootChildren.push("lint_text")
    }
    return finish(`${ok ? "Lint OK" : `${errors} lint errors`} ${cases} cases`, ok ? "success" : "error")
  }

  if (SESSION_ACTIONS.has(action)) {
    const [sid, caseName, outPath, errMsg] = [strVal(json.sessionId), strVal(json.caseName), strVal(json.outPath), strVal(json.errorMessage)]
    const [replayed, healed, exportedSteps] = [numVal(json.replayedSteps), numVal(json.healedSteps), numVal(json.exportedSteps)]
    const alive = json.sessionAlive === true
    const bannerText =
      action === "replay"
        ? `${ok ? "Replay OK" : "Replay Failed"}${caseName ? ` ${caseName}` : ""}${sid ? ` (${sid})` : ""}`
        : action === "export"
          ? `Exported ${caseName || "case"}${exportedSteps !== null ? ` ${exportedSteps} steps` : ""}`
          : `${action.toUpperCase()} ${ok ? "OK" : "FAILED"}${sid ? ` ${sid}` : ""}${errMsg ? ` — ${errMsg}` : ""}`
    const tone: SynthesizedPluginA2ui["verdictTone"] = ok ? (healed && healed > 0 ? "warning" : "success") : "error"

    pushBanner(tone, bannerText)
    if (action === "replay" && replayed !== null) {
      pushMetricRow([
        metric("m_zero", "0-Token Replayed", String(replayed), "pass"),
        metric("m_heal", "AI-Healed", String(healed ?? 0), healed && healed > 0 ? "warn" : "pass"),
        metric("m_state", "Session", alive ? "Alive" : "Closed", alive ? "accent" : "neutral"),
      ])
    }
    const details = action !== "replay" ? detailLines() : []
    if (details.length) {
      components.push({ id: "sess_detail", component: "Text", text: details.join("\n"), variant: "caption" })
      rootChildren.push("sess_detail")
    }
    if (outPath) pushButtons([{ label: `Open ${outPath}`, path: outPath, primary: true }])
    // Live sessions open in the right-dock panel; `stop`/`export` already ended the session.
    if (sid && action !== "stop" && action !== "export") {
      components.push({ id: "act_session", component: "Button", label: `Live session ${sid}`, variant: "secondary", action: { "@call": { name: DO_ANYTHING_ACTIONS.openDaSession, args: { sessionId: sid } } } })
      components.push({ id: "session_actions_row", component: "Row", children: ["act_session"] })
      rootChildren.push("session_actions_row")
    }
    return finish(action === "replay" && replayed !== null ? `${replayed} 0-token${healed ? ` ${healed} healed` : ""}` : bannerText, tone)
  }

  if (action === "doctor") {
    const installed = json.installed === true
    const version = strVal(json.version) || "da"
    const binary = strVal(json.binary)
    const drivers = Array.isArray(json.drivers) ? json.drivers.map(strVal).filter(Boolean) : []
    pushBanner(installed ? "success" : "warning", installed ? `READY ${version}${binary ? ` (${binary})` : ""}` : "`da` binary not found — install do-anything to enable execution")
    if (installed && drivers.length) {
      const badgeIds = drivers.map((d, idx) => {
        const id = `drv_${idx}`
        components.push({ id, component: "StatusBadge", label: d, tone: "pass" })
        return id
      })
      components.push({ id: "drivers_row", component: "Row", children: badgeIds })
      rootChildren.push("drivers_row")
    } else if (!installed) {
      components.push({ id: "install_code", component: "CodePreviewCard", title: "Install do-anything (da)", language: "bash", code: INSTALL_SNIPPET })
      rootChildren.push("install_code")
    }
    return finish(installed ? `READY ${version}` : "NOT INSTALLED", installed ? "success" : "warning")
  }

  if (typeof json.report === "string" && json.report.trim()) {
    const reportPath = json.report.trim()
    const [passed, failed, images, bytes] = [num("passed"), num("failed"), num("images_embedded"), num("bytes")]
    pushBanner(ok ? "success" : "error", `Offline HTML Report ${formatKb(bytes)} ${images} screenshots`)
    pushMetricRow([
      metric("m_pass", "Passed", String(passed), "pass"),
      metric("m_fail", "Failed", String(failed), failed > 0 ? "fail" : "pass"),
      metric("m_imgs", "Screenshots", String(images), "accent"),
    ])
    pushButtons([{ label: `Open ${baseName(reportPath)}`, path: reportPath, primary: true }])
    return finish(`${reportPath} (${formatKb(bytes)})`, ok ? "success" : "error")
  }

  return null
}

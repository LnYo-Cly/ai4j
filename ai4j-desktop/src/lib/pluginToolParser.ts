import { A2UI_VERSION_V1, type A2uiEnvelope, type A2uiSurfaceState, type CreateSurfaceOp } from "../a2ui/types"
import { applyA2uiEnvelope, createEmptyA2uiStore, isAcceptedA2uiVersion } from "./a2uiStore"
import { synthesizeDoAnythingSurface } from "./doAnythingA2ui"
import { classifyToolArchetype, firstString, isRecord, stripAnsi, trimmedString, truncateText, tryParseJsonObject } from "./toolParsers"

export interface PluginArgPill {
  key: string
  display: string
  fullValue: string
  isLong: boolean
}

export interface ParsedPluginOutput {
  cleanText: string
  structuredJson: Record<string, unknown> | null
  rawJsonText: string | null
}

export interface PluginA2uiResult {
  surface: A2uiSurfaceState | null
  headerSummary: string | null
  verdictTone: "success" | "error" | "warning" | "neutral"
}

export interface PluginToolLike {
  id?: string
  verb?: string
  rawName?: string
  target?: string
  arguments?: string
  rawOutput?: string
  summary?: string
  status?: string
}

const DECORATIVE_RULE_RE = /^[─━═\-_]{8,}$/
const MAX_INLINE_PILL_LEN = 72
const ARG_HINT_KEYS = ["target", "casePath", "recordDir", "url", "repo", "query", "action"] as const

const isPrimitive = (v: unknown): v is string | number | boolean =>
  typeof v === "string" || typeof v === "number" || typeof v === "boolean"

const hasValidA2uiComponents = (raw: unknown): boolean =>
  Array.isArray(raw) &&
  raw.length > 0 &&
  raw.every((item) => isRecord(item) && Boolean(trimmedString(item.id)) && Boolean(trimmedString(item.component)))

function formatPillValue(key: string, val: unknown): PluginArgPill {
  if (isPrimitive(val)) {
    const fullValue = String(val)
    const isLong = fullValue.includes("\n") || fullValue.length > MAX_INLINE_PILL_LEN
    return { key, display: isLong ? truncateText(fullValue.replace(/\s+/g, " "), MAX_INLINE_PILL_LEN) : fullValue, fullValue, isLong }
  }
  const fullValue = JSON.stringify(val, null, 2)
  const items = Array.isArray(val)
    ? (val.length > 0 && val.length <= 4 && val.every(isPrimitive) ? val.map(String) : null)
    : isRecord(val)
      ? (() => {
          const entries = Object.entries(val).filter(([, ev]) => ev !== undefined && ev !== null && ev !== "")
          return entries.length > 0 && entries.length <= 4 && entries.every(([, ev]) => isPrimitive(ev))
            ? entries.map(([ek, ev]) => `${ek}=${String(ev)}`)
            : null
        })()
      : null
  const compact = items?.join(", ")
  if (compact && compact.length <= MAX_INLINE_PILL_LEN) return { key, display: compact, fullValue, isLong: false }
  return { key, display: truncateText(JSON.stringify(val), MAX_INLINE_PILL_LEN), fullValue, isLong: true }
}

export function parsePluginArgPills(rawArgs?: string | null): PluginArgPill[] {
  const trimmed = trimmedString(rawArgs)
  if (!trimmed) return []
  const parsed = tryParseJsonObject(trimmed)
  if (!parsed) {
    return [{
      key: "input",
      display: truncateText(trimmed.replace(/\s+/g, " "), MAX_INLINE_PILL_LEN),
      fullValue: trimmed,
      isLong: trimmed.length > MAX_INLINE_PILL_LEN || trimmed.includes("\n"),
    }]
  }
  return Object.entries(parsed).flatMap(([key, val]) =>
    val === undefined || val === null || val === "" ? [] : [formatPillValue(key, val)],
  )
}

export function splitPluginOutput(rawOutput?: string | null): ParsedPluginOutput {
  const clean = stripAnsi(rawOutput || "").replace(/\r\n/g, "\n").trim()
  if (!clean) return { cleanText: "", structuredJson: null, rawJsonText: null }

  const wholeJson = tryParseJsonObject(clean)
  if (wholeJson) {
    return {
      cleanText: firstString(wholeJson.markdown, wholeJson.content, wholeJson.answer, wholeJson.summary, wholeJson.message),
      structuredJson: wholeJson,
      rawJsonText: JSON.stringify(wholeJson, null, 2),
    }
  }

  const lines = clean.split("\n")
  let trailerIdx = -1
  let trailerJson: Record<string, unknown> | null = null
  for (let i = lines.length - 1; i >= 0; i--) {
    const line = lines[i].trim()
    if (!line) continue
    const match = line.match(/^(?:JSON|A2UI)\s*:\s*(\{[\s\S]*\})$/)
    const parsed = match ? tryParseJsonObject(match[1]) : null
    if (parsed) {
      trailerIdx = i
      trailerJson = parsed
    }
    break
  }

  const bodyLines = (trailerIdx >= 0 ? lines.slice(0, trailerIdx) : lines).filter((l) => !DECORATIVE_RULE_RE.test(l.trim()))
  return {
    cleanText: bodyLines.join("\n").trim(),
    structuredJson: trailerJson,
    rawJsonText: trailerJson ? JSON.stringify(trailerJson, null, 2) : null,
  }
}

function toA2uiEnvelope(candidate: unknown, fallbackSurfaceId: string, allowBare: boolean): A2uiEnvelope | null {
  if (!isRecord(candidate)) return null
  if (
    isAcceptedA2uiVersion(candidate.version) &&
    isRecord(candidate.createSurface) &&
    trimmedString(candidate.createSurface.surfaceId) &&
    hasValidA2uiComponents(candidate.createSurface.components)
  ) return candidate as unknown as A2uiEnvelope
  if (!hasValidA2uiComponents(candidate.components)) return null
  if (trimmedString(candidate.surfaceId)) return { version: A2UI_VERSION_V1, createSurface: candidate as unknown as CreateSurfaceOp }
  return allowBare
    ? { version: A2UI_VERSION_V1, createSurface: { ...candidate, surfaceId: fallbackSurfaceId } as unknown as CreateSurfaceOp }
    : null
}

export function extractPluginA2uiSurface(params: {
  toolId?: string
  pluginId?: string
  pluginTool?: string
  rawOutput?: string | null
}): PluginA2uiResult {
  const parsed = splitPluginOutput(params.rawOutput)
  const json = parsed.structuredJson
  const surfaceId = `plugin-tool-${params.toolId || params.pluginTool || "surface"}`

  if (json) {
    const explicit = toA2uiEnvelope(json.a2ui ?? json.a2uiSurface, surfaceId, true) || toA2uiEnvelope(json, surfaceId, false)
    if (explicit) {
      const store = applyA2uiEnvelope(createEmptyA2uiStore(), explicit, { state: "active" })
      const surface = store.surfaces[explicit.createSurface?.surfaceId || surfaceId] || null
      if (surface?.components[surface.rootId]) {
        return { surface, headerSummary: surface.title || null, verdictTone: json.ok === false ? "error" : "success" }
      }
    }
    const synthesized = synthesizeDoAnythingSurface(surfaceId, params.pluginId || "", params.pluginTool || "", json, parsed.cleanText)
    if (synthesized) return synthesized
  }
  return { surface: null, headerSummary: null, verdictTone: "neutral" }
}

export function formatPluginCollapsedSubtitle(tool: PluginToolLike): string {
  const cls = classifyToolArchetype(tool.verb, tool.rawName)
  const args = tryParseJsonObject(tool.arguments)
  const argHint = args ? ARG_HINT_KEYS.map((k) => (args[k] == null ? "" : String(args[k]).trim())).find(Boolean) || "" : ""
  const a2ui = extractPluginA2uiSurface({ toolId: tool.id, pluginId: cls.pluginId, pluginTool: cls.pluginTool, rawOutput: tool.rawOutput || tool.summary })
  return [cls.pluginId && cls.pluginTool ? `${cls.pluginId} / ${cls.pluginTool}` : tool.target || "", argHint, a2ui.headerSummary || ""]
    .filter(Boolean)
    .join(" / ")
}

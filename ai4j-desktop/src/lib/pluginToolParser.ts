/**
 * Pure stateless parsers & A2UI surface extraction for `plugin__*` extension tool calls.
 * Zero React/component imports — obeys unidirectional `src/lib/` layering.
 */

import {
  A2UI_VERSION_V1,
  type A2uiEnvelope,
  type A2uiSurfaceState,
  type CreateSurfaceOp,
} from "../a2ui/types"
import { applyA2uiEnvelope, createEmptyA2uiStore, isAcceptedA2uiVersion } from "./a2uiStore"
import { synthesizeDoAnythingSurface } from "./doAnythingA2ui"
import { classifyToolArchetype, stripAnsi } from "./toolParsers"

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

function isRecord(v: unknown): v is Record<string, unknown> {
  return Boolean(v) && typeof v === "object" && !Array.isArray(v)
}

function isPrimitive(v: unknown): v is string | number | boolean {
  return typeof v === "string" || typeof v === "number" || typeof v === "boolean"
}

function tryParseJsonObject(raw?: string | null): Record<string, unknown> | null {
  if (!raw) return null
  const trimmed = raw.trim()
  if (!trimmed.startsWith("{")) return null
  try {
    const parsed = JSON.parse(trimmed)
    return isRecord(parsed) ? parsed : null
  } catch {
    return null
  }
}

function strVal(v: unknown): string {
  if (v === undefined || v === null) return ""
  return String(v).trim()
}

function stringOnly(v: unknown): string {
  return typeof v === "string" ? v.trim() : ""
}

function truncateText(text: string, maxLen: number): string {
  if (text.length <= maxLen) return text
  return `${text.slice(0, Math.max(0, maxLen - 1))}…`
}

function hasValidA2uiComponents(raw: unknown): boolean {
  if (!Array.isArray(raw) || raw.length === 0) return false
  return raw.every(
    (item) =>
      isRecord(item) &&
      typeof item.id === "string" &&
      item.id.trim().length > 0 &&
      typeof item.component === "string" &&
      item.component.trim().length > 0,
  )
}

/**
 * Formats plugin tool JSON arguments into compact inline pills rather than oversized grid boxes.
 * Shallow key-value maps (e.g. `vars: { env: "staging" }`) collapse to `env=staging` pills.
 */
export function parsePluginArgPills(rawArgs?: string | null): PluginArgPill[] {
  if (!rawArgs || !rawArgs.trim()) return []
  const parsed = tryParseJsonObject(rawArgs)
  if (!parsed) {
    const text = rawArgs.trim()
    return [
      {
        key: "input",
        display: truncateText(text.replace(/\s+/g, " "), MAX_INLINE_PILL_LEN),
        fullValue: text,
        isLong: text.length > MAX_INLINE_PILL_LEN || text.includes("\n"),
      },
    ]
  }

  const pills: PluginArgPill[] = []
  for (const [key, val] of Object.entries(parsed)) {
    if (val === undefined || val === null || val === "") continue
    if (isPrimitive(val)) {
      const fullValue = String(val)
      const isLong = fullValue.includes("\n") || fullValue.length > MAX_INLINE_PILL_LEN
      pills.push({
        key,
        display: isLong ? truncateText(fullValue.replace(/\s+/g, " "), MAX_INLINE_PILL_LEN) : fullValue,
        fullValue,
        isLong,
      })
      continue
    }

    if (Array.isArray(val) && val.length > 0 && val.length <= 4 && val.every(isPrimitive)) {
      const joined = val.map(String).join(", ")
      if (joined.length <= MAX_INLINE_PILL_LEN) {
        pills.push({ key, display: joined, fullValue: JSON.stringify(val, null, 2), isLong: false })
        continue
      }
    }

    if (isRecord(val)) {
      const entries = Object.entries(val).filter(([, ev]) => ev !== undefined && ev !== null && ev !== "")
      if (entries.length > 0 && entries.length <= 4 && entries.every(([, ev]) => isPrimitive(ev))) {
        const inline = entries.map(([ek, ev]) => `${ek}=${String(ev)}`).join(", ")
        if (inline.length <= MAX_INLINE_PILL_LEN) {
          pills.push({ key, display: inline, fullValue: JSON.stringify(val, null, 2), isLong: false })
          continue
        }
      }
    }

    const fullValue = JSON.stringify(val, null, 2)
    pills.push({
      key,
      display: truncateText(JSON.stringify(val), MAX_INLINE_PILL_LEN),
      fullValue,
      isLong: true,
    })
  }
  return pills
}

/**
 * Separates human-readable plugin text from trailing `JSON: {...}` trailers or pure JSON envelopes
 * so GUI cards keep human output clean and tuck raw machine JSON behind a collapsible toggle.
 */
export function splitPluginOutput(rawOutput?: string | null): ParsedPluginOutput {
  const clean = stripAnsi(rawOutput || "").replace(/\r\n/g, "\n").trim()
  if (!clean) {
    return { cleanText: "", structuredJson: null, rawJsonText: null }
  }

  const wholeJson = tryParseJsonObject(clean)
  if (wholeJson) {
    const readable =
      stringOnly(wholeJson.markdown) ||
      stringOnly(wholeJson.content) ||
      stringOnly(wholeJson.answer) ||
      stringOnly(wholeJson.summary) ||
      stringOnly(wholeJson.message)
    return {
      cleanText: readable,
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
    if (match) {
      const parsed = tryParseJsonObject(match[1])
      if (parsed) {
        trailerIdx = i
        trailerJson = parsed
      }
    }
    break
  }

  const bodyLines = (trailerIdx >= 0 ? lines.slice(0, trailerIdx) : lines).filter(
    (line) => !DECORATIVE_RULE_RE.test(line.trim()),
  )
  return {
    cleanText: bodyLines.join("\n").trim(),
    structuredJson: trailerJson,
    rawJsonText: trailerJson ? JSON.stringify(trailerJson, null, 2) : null,
  }
}

function toA2uiEnvelope(
  candidate: unknown,
  fallbackSurfaceId: string,
  allowBareComponents: boolean,
): A2uiEnvelope | null {
  if (!isRecord(candidate)) return null

  if (
    isAcceptedA2uiVersion(candidate.version) &&
    isRecord(candidate.createSurface) &&
    typeof candidate.createSurface.surfaceId === "string" &&
    candidate.createSurface.surfaceId.trim().length > 0 &&
    hasValidA2uiComponents(candidate.createSurface.components)
  ) {
    return candidate as unknown as A2uiEnvelope
  }

  if (
    typeof candidate.surfaceId === "string" &&
    candidate.surfaceId.trim().length > 0 &&
    hasValidA2uiComponents(candidate.components)
  ) {
    return {
      version: A2UI_VERSION_V1,
      createSurface: candidate as unknown as CreateSurfaceOp,
    }
  }

  if (allowBareComponents && hasValidA2uiComponents(candidate.components)) {
    return {
      version: A2UI_VERSION_V1,
      createSurface: {
        ...(candidate as Record<string, unknown>),
        surfaceId: fallbackSurfaceId,
      } as unknown as CreateSurfaceOp,
    }
  }

  return null
}

/**
 * Resolves an A2UI surface for any plugin tool call:
 * 1. Explicit A2UI v1.0 envelope (`a2ui` property or valid root `createSurface`) emitted by any plugin.
 * 2. Built-in Studio A2UI synthesis strictly scoped to `do-anything` (`da_*`) outputs.
 */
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
    const explicitEnvelope =
      toA2uiEnvelope(json.a2ui ?? json.a2uiSurface, surfaceId, true) ||
      toA2uiEnvelope(json, surfaceId, false)
    if (explicitEnvelope) {
      const store = applyA2uiEnvelope(createEmptyA2uiStore(), explicitEnvelope, { state: "active" })
      const sid = explicitEnvelope.createSurface?.surfaceId || surfaceId
      const surface = store.surfaces[sid] || null
      if (surface && Boolean(surface.components[surface.rootId])) {
        return {
          surface,
          headerSummary: surface.title || null,
          verdictTone: json.ok === false ? "error" : "success",
        }
      }
    }

    const synthesized = synthesizeDoAnythingSurface(
      surfaceId,
      params.pluginId || "",
      params.pluginTool || "",
      json,
      parsed.cleanText,
    )
    if (synthesized) return synthesized
  }

  return {
    surface: null,
    headerSummary: null,
    verdictTone: "neutral",
  }
}

/**
 * Formats a concise 1-line collapsed subtitle for `plugin__*` calls in `AgentBlocks.tsx`:
 * e.g. `do-anything / da_run · cases/checkout.yaml · PASS · 1/1 cases`
 */
export function formatPluginCollapsedSubtitle(tool: PluginToolLike): string {
  const cls = classifyToolArchetype(tool.verb, tool.rawName)
  const args = tryParseJsonObject(tool.arguments)
  const argHint =
    strVal(args?.target) ||
    strVal(args?.casePath) ||
    strVal(args?.recordDir) ||
    strVal(args?.url) ||
    strVal(args?.repo) ||
    strVal(args?.query) ||
    strVal(args?.action) ||
    ""
  const a2ui = extractPluginA2uiSurface({
    toolId: tool.id,
    pluginId: cls.pluginId,
    pluginTool: cls.pluginTool,
    rawOutput: tool.rawOutput || tool.summary,
  })
  return [
    cls.pluginId && cls.pluginTool ? `${cls.pluginId} / ${cls.pluginTool}` : tool.target || "",
    argHint,
    a2ui.headerSummary || "",
  ]
    .filter(Boolean)
    .join(" · ")
}

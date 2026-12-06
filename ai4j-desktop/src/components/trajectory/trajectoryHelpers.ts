import type { TFunction } from "i18next"
import { splitContextInjections } from "@/components/ai/AgentBlocks"
import type { ChatToolCall, TrajectoryEntry } from "@/types"

export type InspectorTab = "overview" | "preview" | "raw" | "source"
export type KindFilter = "all" | "user" | "context" | "thinking" | "assistant" | "tool" | "subcall"

export const LANE_DEFS = [
  { id: 0, labelKey: "trajectoryView.lanes.input" },
  { id: 1, labelKey: "trajectoryView.lanes.context" },
  { id: 2, labelKey: "trajectoryView.lanes.thinking" },
  { id: 3, labelKey: "trajectoryView.lanes.reply" },
  { id: 4, labelKey: "trajectoryView.lanes.tool" },
] as const

export function kindMeta(entry: TrajectoryEntry, t: TFunction) {
  switch (entry.kind) {
    case "user":
      return {
        label: t("trajectoryView.kinds.user"),
        badge: "blue" as const,
        lane: 0,
        barClass: "bg-blue-400 dark:bg-blue-500",
        icon: null as "brain" | "reply" | null,
      }
    case "context":
      return {
        label: t("trajectoryView.kinds.context"),
        badge: "emerald" as const,
        lane: 1,
        barClass: "bg-emerald-500 dark:bg-emerald-400",
        icon: null as "brain" | "reply" | null,
      }
    case "compact":
      return {
        label: entry.badge || t("trajectoryView.kinds.compact"),
        badge: "teal" as const,
        lane: 1,
        barClass: "bg-teal-500 dark:bg-teal-400",
        icon: null as "brain" | "reply" | null,
      }
    case "thinking":
      return {
        label: t("trajectoryView.kinds.thinking"),
        badge: "sky" as const,
        lane: 2,
        barClass: "bg-sky-500 dark:bg-cyan-400",
        icon: "brain" as const,
      }
    case "assistant":
      return {
        label: t("trajectoryView.kinds.assistant"),
        badge: "violet" as const,
        lane: 3,
        barClass: "bg-violet-500 dark:bg-violet-400",
        icon: "reply" as const,
      }
    case "tool":
      return {
        label: t("trajectoryView.kinds.tool"),
        badge: "amber" as const,
        lane: 4,
        barClass: "bg-amber-400 dark:bg-amber-500",
        icon: null as "brain" | "reply" | null,
      }
    case "subcall": {
      const cat = entry.agentCategory || "subagent"
      const label =
        cat === "team"
          ? t("trajectoryView.kinds.team")
          : cat === "worker"
            ? t("trajectoryView.kinds.worker")
            : t("trajectoryView.kinds.subagent")
      const badge =
        cat === "team"
          ? ("blue" as const)
          : cat === "worker"
            ? ("emerald" as const)
            : ("violet" as const)
      const barClass =
        cat === "team"
          ? "bg-sky-500"
          : cat === "worker"
            ? "bg-emerald-600"
            : "bg-fuchsia-500"
      return {
        label,
        badge,
        lane: 4,
        barClass,
        icon: null as "brain" | "reply" | null,
      }
    }
    default:
      return {
        label: t("trajectoryView.kinds.error"),
        badge: "rose" as const,
        lane: 4,
        barClass: "bg-rose-500",
        icon: null as "brain" | "reply" | null,
      }
  }
}

function clipSingleLine(text: string, maxLen = 120): string {
  const clean = text.replace(/\s+/g, " ").trim()
  if (clean.length <= maxLen) return clean
  return `${clean.slice(0, maxLen - 1)}…`
}

export function normalizeTrajectoryEntries(
  entries: TrajectoryEntry[],
  toolCallOnlyLabels: string[],
): TrajectoryEntry[] {
  const out: TrajectoryEntry[] = []
  for (const e of entries) {
    if (e.kind !== "assistant") {
      out.push(e)
      continue
    }

    const blocks = Array.isArray(e.blocks) ? e.blocks : []
    const reasoningBlocks = blocks.filter(
      (b) => String(b.type || "").toUpperCase() === "REASONING" && typeof b.text === "string" && b.text.trim(),
    )
    const textBlocks = blocks.filter(
      (b) => String(b.type || "").toUpperCase() === "TEXT" && typeof b.text === "string" && b.text.trim(),
    )
    const rawObj =
      e.rawContent && typeof e.rawContent === "object"
        ? (e.rawContent as Record<string, unknown>)
        : null
    const rawThinking = rawObj && typeof rawObj.thinking === "string" ? rawObj.thinking.trim() : ""
    const rawOutput =
      typeof e.rawContent === "string"
        ? e.rawContent.trim()
        : rawObj && typeof rawObj.output === "string"
          ? rawObj.output.trim()
          : ""

    const thinkingText = (
      reasoningBlocks.map((b) => b.text!.trim()).join("\n\n") ||
      rawThinking ||
      (e.thinkingPreview || "").trim()
    ).trim()

    let replyText = (textBlocks.map((b) => b.text!).join("\n\n") || rawOutput).trim()

    if (!replyText && !e.toolCallOnly && blocks.length === 0) {
      const candidate = (e.preview || "").trim()
      if (candidate && !toolCallOnlyLabels.includes(candidate) && candidate !== thinkingText) {
        replyText = candidate
      }
    }

    const hasThinking = Boolean(thinkingText)
    const hasReply = Boolean(replyText) && !e.toolCallOnly

    if (hasThinking && hasReply) {
      out.push({
        ...e,
        id: `${e.id}:thinking`,
        kind: "thinking",
        role: "THINKING",
        toolCallOnly: false,
        summary: clipSingleLine(thinkingText),
        preview: thinkingText,
        thinkingPreview: thinkingText,
        blocks: reasoningBlocks.length > 0 ? reasoningBlocks : [{ type: "REASONING", text: thinkingText }],
      })
      const replyBlocks = blocks.filter((b) => String(b.type || "").toUpperCase() !== "REASONING")
      out.push({
        ...e,
        id: `${e.id}:reply`,
        kind: "assistant",
        thinkingPreview: undefined,
        summary: clipSingleLine(replyText) || e.summary,
        preview: replyText,
        blocks: replyBlocks.length > 0 ? replyBlocks : [{ type: "TEXT", text: replyText }],
      })
    } else if (hasThinking && !hasReply) {
      out.push({
        ...e,
        kind: "thinking",
        role: "THINKING",
        toolCallOnly: false,
        summary: clipSingleLine(thinkingText) || e.summary,
        preview: thinkingText,
        thinkingPreview: thinkingText,
        blocks: reasoningBlocks.length > 0 ? reasoningBlocks : [{ type: "REASONING", text: thinkingText }],
      })
    } else {
      out.push(e)
    }
  }
  return out
}

export function extractCompactOverview(entry: TrajectoryEntry) {
  if (entry.kind !== "compact") return null
  const meta =
    entry.sourceMeta && typeof entry.sourceMeta === "object"
      ? entry.sourceMeta
      : entry.rawContent && typeof entry.rawContent === "object"
        ? (entry.rawContent as Record<string, unknown>)
        : {}
  const num = (v: unknown): number | undefined => {
    const n = Number(v)
    return Number.isFinite(n) && n >= 0 ? n : undefined
  }
  const beforeTokens = num(meta.beforeTokens ?? meta.estimatedTokensBefore) ?? 0
  const afterTokens = num(meta.afterTokens ?? meta.estimatedTokensAfter) ?? 0
  const beforeItemCount = num(meta.beforeItemCount ?? meta.itemsBefore)
  const afterItemCount = num(meta.afterItemCount ?? meta.itemsAfter)
  const strategy =
    typeof meta.strategy === "string" && meta.strategy.trim() ? meta.strategy.trim() : undefined
  const fallbackSummary =
    typeof meta.fallbackSummary === "boolean"
      ? meta.fallbackSummary
      : typeof meta.fallback === "boolean"
        ? meta.fallback
        : undefined
  const automatic = typeof meta.automatic === "boolean" ? meta.automatic : undefined
  const forkedPrefix = typeof meta.forkedPrefix === "boolean" ? meta.forkedPrefix : undefined
  const savedPct =
    beforeTokens > 0 ? Math.max(0, Math.round((1 - afterTokens / beforeTokens) * 100)) : 0
  return {
    beforeTokens,
    afterTokens,
    beforeItemCount,
    afterItemCount,
    strategy,
    fallbackSummary,
    automatic,
    forkedPrefix,
    savedPct,
  }
}

export function statusLabel(status: string | undefined, t: TFunction): string {
  switch (status) {
    case "running":
      return t("trajectoryView.status.running")
    case "failed":
    case "error":
      return t("trajectoryView.status.failed")
    case "aborted":
      return t("trajectoryView.status.aborted")
    default:
      return t("trajectoryView.status.completed")
  }
}

export function formatTimestampMs(ms?: number): string {
  if (!ms || ms <= 0) return "-"
  const d = new Date(ms)
  const pad = (n: number, len = 2) => String(n).padStart(len, "0")
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`
}

export function formatSec(ms: number | undefined, t: TFunction): string {
  if (ms === undefined || ms === null || ms < 0) return "-"
  if (ms < 1000) return t("trajectoryView.durationMs", { value: Math.round(ms) })
  const sec = ms / 1000
  return t("trajectoryView.durationSec", { value: sec >= 10 ? sec.toFixed(1) : sec.toFixed(2) })
}

export function cleanUserSummary(entry: TrajectoryEntry): string {
  const candidates = [
    Array.isArray(entry.blocks)
      ? entry.blocks
          .filter((b) => String(b.type || "").toUpperCase() === "TEXT" && typeof b.text === "string")
          .map((b) => b.text!)
          .join(" ")
      : "",
    entry.preview || "",
    entry.summary || "",
  ]
  for (const raw of candidates) {
    if (!raw) continue
    const cleaned = splitContextInjections(raw).cleanText.replace(/\s+/g, " ").trim()
    if (cleaned) return cleaned
  }
  return (entry.summary || entry.source || "").trim()
}

function stringifyMaybeObject(v: unknown): string | undefined {
  if (typeof v === "string") return v
  if (v && typeof v === "object") {
    try {
      return JSON.stringify(v, null, 2)
    } catch {
      return undefined
    }
  }
  return undefined
}

/**
 * Converts a `kind === "tool"` TrajectoryEntry into a ChatToolCall so the Trajectory
 * inspector can render our structured BuiltInToolDetailCard / TerminalToolCard.
 */
export function trajectoryEntryToToolCall(entry: TrajectoryEntry): ChatToolCall | null {
  if (entry.kind !== "tool") return null
  const blocks = Array.isArray(entry.blocks) ? entry.blocks : []
  const callBlock = blocks.find((b) => String(b.type || "").toUpperCase() === "TOOL_CALL")
  const resultBlock = blocks.find((b) => String(b.type || "").toUpperCase() === "TOOL_RESULT")
  const rawObj =
    entry.rawContent && typeof entry.rawContent === "object"
      ? (entry.rawContent as Record<string, unknown>)
      : null

  const toolName = (entry.toolName || callBlock?.name || resultBlock?.name || entry.source || "tool").trim()
  const argumentsStr =
    stringifyMaybeObject(callBlock?.arguments) ??
    stringifyMaybeObject(rawObj?.arguments) ??
    stringifyMaybeObject(rawObj?.input)
  const resultExtra = resultBlock as (typeof resultBlock & { output?: unknown }) | undefined
  const rawOutput =
    stringifyMaybeObject(resultExtra?.output ?? resultBlock?.text) ??
    stringifyMaybeObject(rawObj?.output ?? rawObj?.result) ??
    (typeof entry.rawContent === "string" ? entry.rawContent : undefined) ??
    entry.preview

  let parsedArgs: Record<string, unknown> | null = null
  if (argumentsStr && argumentsStr.trim().startsWith("{")) {
    try {
      const obj = JSON.parse(argumentsStr)
      if (obj && typeof obj === "object" && !Array.isArray(obj)) {
        parsedArgs = obj as Record<string, unknown>
      }
    } catch {
      // ignore malformed JSON
    }
  }

  const target =
    entry.target ||
    (parsedArgs?.command ? String(parsedArgs.command) : "") ||
    (parsedArgs?.path ? String(parsedArgs.path) : "") ||
    (parsedArgs?.query ? String(parsedArgs.query) : "") ||
    (parsedArgs?.url ? String(parsedArgs.url) : "") ||
    entry.summary.replace(toolName, "").trim()

  const status: ChatToolCall["status"] =
    entry.status === "failed" || entry.status === "error"
      ? "error"
      : entry.status === "running"
        ? "running"
        : "success"

  return {
    id: entry.id,
    verb: toolName,
    rawName: toolName,
    target,
    status,
    summary: entry.summary,
    arguments: argumentsStr,
    rawOutput,
    durationMs: entry.durationMs,
  }
}

import type { TFunction } from "i18next"
import type { ChatToolCall, TrajectoryEntry } from "@/types"

export type InspectorTab = "overview" | "preview" | "raw" | "source"
export type KindFilter = "all" | "user" | "context" | "thinking" | "assistant" | "tool" | "subcall"

type MetaBadge = "blue" | "emerald" | "teal" | "sky" | "violet" | "amber" | "rose"
const KIND_META: Record<string, [string, MetaBadge, number, string, "brain" | "reply" | null]> = {
  user: ["user", "blue", 0, "bg-blue-400 dark:bg-blue-500", null],
  context: ["context", "emerald", 1, "bg-emerald-500 dark:bg-emerald-400", null],
  compact: ["compact", "teal", 1, "bg-teal-500 dark:bg-teal-400", null],
  thinking: ["thinking", "sky", 2, "bg-sky-500 dark:bg-cyan-400", "brain"],
  assistant: ["assistant", "violet", 3, "bg-violet-500 dark:bg-violet-400", "reply"],
  tool: ["tool", "amber", 4, "bg-amber-400 dark:bg-amber-500", null],
}
const SUBCALL_META: Record<string, [string, MetaBadge, string]> = {
  team: ["team", "blue", "bg-sky-500"],
  worker: ["worker", "emerald", "bg-emerald-600"],
}
const STATUS_KEYS: Record<string, string> = { running: "running", failed: "failed", error: "failed", aborted: "aborted" }

export function kindMeta(entry: TrajectoryEntry, t: TFunction) {
  if (entry.kind === "subcall") {
    const [key, badge, barClass] = SUBCALL_META[entry.agentCategory || "subagent"] ?? ["subagent", "violet" as const, "bg-fuchsia-500"]
    return { label: t(`trajectoryView.kinds.${key}`), badge, lane: 4, barClass, icon: null as "brain" | "reply" | null }
  }
  const [key, badge, lane, barClass, icon] = KIND_META[entry.kind] ?? ["error", "rose" as const, 4, "bg-rose-500", null]
  return { label: entry.kind === "compact" && entry.badge ? entry.badge : t(`trajectoryView.kinds.${key}`), badge, lane, barClass, icon }
}

export const statusLabel = (status: string | undefined, t: TFunction) => t(`trajectoryView.status.${STATUS_KEYS[status ?? ""] ?? "completed"}`)

export function formatTimestampMs(ms?: number): string {
  if (!ms || ms <= 0) return "-"
  const d = new Date(ms)
  const p = (n: number, w = 2) => String(n).padStart(w, "0")
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}.${p(d.getMilliseconds(), 3)}`
}

export const formatSec = (ms: number | undefined, t: TFunction) =>
  ms === undefined || ms === null || ms < 0 ? "-" : ms < 1000 ? t("trajectoryView.durationMs", { value: Math.round(ms) }) : t("trajectoryView.durationSec", { value: (ms / 1000).toFixed(ms >= 10_000 ? 1 : 2) })

export function tryParseJsonObj(raw?: string): Record<string, unknown> | null {
  if (!raw?.trim().startsWith("{")) return null
  try {
    const o = JSON.parse(raw)
    return o && typeof o === "object" && !Array.isArray(o) ? (o as Record<string, unknown>) : null
  } catch { return null }
}

export function extractCompactOverview(entry: TrajectoryEntry) {
  if (entry.kind !== "compact") return null
  const m = (entry.sourceMeta && typeof entry.sourceMeta === "object" ? entry.sourceMeta : entry.rawContent && typeof entry.rawContent === "object" ? entry.rawContent : {}) as Record<string, unknown>
  const num = (v: unknown) => (Number.isFinite(Number(v)) && Number(v) >= 0 ? Number(v) : undefined)
  const bool = (v: unknown) => (typeof v === "boolean" ? v : undefined)
  const beforeTokens = num(m.beforeTokens ?? m.estimatedTokensBefore) ?? 0
  const afterTokens = num(m.afterTokens ?? m.estimatedTokensAfter) ?? 0
  return {
    beforeTokens, afterTokens,
    beforeItemCount: num(m.beforeItemCount ?? m.itemsBefore), afterItemCount: num(m.afterItemCount ?? m.itemsAfter),
    strategy: typeof m.strategy === "string" && m.strategy.trim() ? m.strategy.trim() : undefined,
    fallbackSummary: bool(m.fallbackSummary) ?? bool(m.fallback), automatic: bool(m.automatic), forkedPrefix: bool(m.forkedPrefix),
    savedPct: beforeTokens > 0 ? Math.max(0, Math.round((1 - afterTokens / beforeTokens) * 100)) : 0,
  }
}

const toJsonStr = (v: unknown) => {
  if (typeof v === "string") return v
  if (!v || typeof v !== "object") return undefined
  try { return JSON.stringify(v, null, 2) } catch { return undefined }
}

export function trajectoryEntryToToolCall(entry: TrajectoryEntry): ChatToolCall | null {
  if (entry.kind !== "tool") return null
  const blocks = Array.isArray(entry.blocks) ? entry.blocks : []
  const callBlk = blocks.find((b) => String(b.type || "").toUpperCase() === "TOOL_CALL")
  const resBlk = blocks.find((b) => String(b.type || "").toUpperCase() === "TOOL_RESULT") as { name?: string; text?: string; output?: unknown } | undefined
  const raw = entry.rawContent && typeof entry.rawContent === "object" ? (entry.rawContent as Record<string, unknown>) : null
  const verb = (entry.toolName || callBlk?.name || resBlk?.name || entry.source || "tool").trim()
  const args = toJsonStr(callBlk?.arguments) ?? toJsonStr(raw?.arguments) ?? toJsonStr(raw?.input)
  const rawOutput = toJsonStr(resBlk?.output ?? resBlk?.text) ?? toJsonStr(raw?.output ?? raw?.result) ?? (typeof entry.rawContent === "string" ? entry.rawContent : undefined) ?? entry.preview
  const p = tryParseJsonObj(args)
  const target = entry.target || String(p?.command || p?.path || p?.query || p?.url || "") || entry.summary.replace(verb, "").trim()
  const status: ChatToolCall["status"] = entry.status === "failed" || entry.status === "error" ? "error" : entry.status === "running" ? "running" : "success"
  return { id: entry.id, verb, rawName: verb, target, status, summary: entry.summary, arguments: args, rawOutput, durationMs: entry.durationMs }
}

import { Asterisk, Bot, ChevronDown, Orbit, Sparkle, TriangleAlert } from "lucide-react"
import React, { useState, type ReactNode } from "react"
import { useTranslation } from "react-i18next"
import { readJsonObjectFields, tryParseJsonObject } from "@/lib/toolParsers"
import { cn } from "@/lib/utils"
import type { ChatToolCall } from "@/types"

const marks = [
  [Orbit, "text-emerald-600 dark:text-emerald-400"],
  [Sparkle, "text-violet-500 dark:text-violet-400"],
  [Asterisk, "text-rose-500 dark:text-rose-400"],
  [Bot, "text-sky-600 dark:text-sky-400"],
] as const

function mark(index: number) {
  const [Icon, color] = marks[index % marks.length]
  return <Icon key={index} aria-hidden className={cn("size-4 shrink-0", color)} />
}

// The daemon clips tool output to 4000 characters, so a long result stops being valid JSON.
const RESULT_FIELDS = ["status", "ok", "verifyFailed", "needsRework", "async", "name", "workerName"]

function describe(tool: ChatToolCall) {
  const args = tryParseJsonObject(tool.arguments)
  const result = tryParseJsonObject(tool.rawOutput) ?? readJsonObjectFields(tool.rawOutput, RESULT_FIELDS)
  const worker = ["worker", "harness_dispatch_worker"].includes((tool.rawName || tool.verb).trim().toLowerCase())
  const names = worker ? [args?.agentId, args?.workerId, args?.squadId, result?.workerName, result?.name]
    : [args?.name, result?.name, args?.role, args?.subagent_type]
  const name = names.find((n): n is string => typeof n === "string" && Boolean(n.trim()))?.trim()
  const state = String(result?.status || "").toLowerCase()
  const status = tool.status === "error" || result?.ok === false || result?.verifyFailed === true || result?.needsRework === true
    || ["failed", "error", "rejected", "cancelled", "canceled", "rework_required", "blocked", "timed_out", "timeout"].includes(state)
    ? "dispatchFailed" : tool.status === "awaiting_approval" ? "dispatchPending"
    : tool.status === "running" ? "dispatchStarting"
    : ["ready", "pending", "queued"].includes(state) ? "dispatchQueued"
    : ["completed", "success", "done"].includes(state) || (!worker && !result?.async && state !== "running")
      ? "dispatchDone" : "dispatchStarted"
  return { name, worker, status }
}

const button = "flex min-h-8 max-w-full items-center gap-2 rounded px-1 text-left hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] focus-visible:outline-2 focus-visible:outline-[var(--ai4j-accent)]"

export function AgentDispatchGroup({ tools, renderDetail }: { tools: ChatToolCall[]; renderDetail: (tool: ChatToolCall) => ReactNode }) {
  const { t, i18n } = useTranslation()
  const [open, setOpen] = useState(false)
  const [selected, setSelected] = useState<string>()
  const entries = tools.map((tool, index) => {
    const { name, worker, status } = describe(tool)
    return { tool, status, label: name || (worker ? "Worker" : t("tools.dispatchSubagent")) + (tools.length > 1 ? " " + (index + 1) : "") }
  })
  if (!entries.length) return null
  const names = entries.slice(0, 3).map(entry => entry.label).join(i18n.language.startsWith("zh") ? "、" : ", ")
  const same = entries.every(entry => entry.status === entries[0].status)
  const errors = entries.filter(entry => entry.status === "dispatchFailed").length
  const count = tools.length
  const summary = same ? t("tools." + entries[0].status) : errors ? t("tools.dispatchErrors", { count: errors }) : t("tools.dispatchMixed", { count })
  return (
    <div className="my-2 min-w-0 text-sm text-[var(--ai4j-text-muted)]" data-testid="agent-dispatch">
      <button type="button" className={button} aria-expanded={open} onClick={() => setOpen(!open)} data-testid="agent-dispatch-toggle">
        <span className="flex shrink-0 gap-0.5">{entries.slice(0, 3).map((_, i) => mark(i))}</span>
        <span className="truncate" title={names}>{names}{count > 3 && " " + t("tools.dispatchMore", { count })}</span>
        <span className={cn("shrink-0", errors > 0 && "text-destructive")}>{summary}</span>
        <ChevronDown aria-hidden className={cn("size-3.5 shrink-0", !open && "-rotate-90")} />
      </button>
      {open && count === 1 && <div className="ml-6" data-testid="agent-dispatch-detail">{renderDetail(tools[0])}</div>}
      {open && count > 1 && <ul className="ml-3 mt-1 space-y-1 border-l border-[var(--ai4j-border)] pl-3" data-testid="agent-dispatch-members">
        {entries.map(({ tool, label, status }, index) => (
          <li key={tool.id} className="min-w-0">
            <button type="button" className={button} aria-expanded={selected === tool.id}
              onClick={() => setSelected(selected === tool.id ? undefined : tool.id)}>
              {mark(index)}
              <span className="truncate" title={label}>{label}</span>
              {status === "dispatchFailed" && <TriangleAlert aria-hidden className="size-3.5 shrink-0 text-destructive" />}
              <span className="shrink-0">{t("tools." + status)}</span>
            </button>
            {selected === tool.id && <div className="ml-6 min-w-0" data-testid="agent-dispatch-detail">{renderDetail(tool)}</div>}
          </li>
        ))}
      </ul>}
    </div>
  )
}

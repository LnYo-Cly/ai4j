import type { TFunction } from "i18next"
import {
  AlertCircle, Brain, CheckCircle2, ChevronDown, ChevronRight,
  ChevronUp, Compass, Loader2, MessageSquarePlus, Sparkles,
} from "lucide-react"
import type { ReactNode } from "react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { ContextInjectionBlock, ToolCallCard, type ChatProcessMode } from "@/components/ai/AgentBlocks"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Shimmer } from "@/components/ai/Shimmer"
import { WebSearchToolCard } from "@/components/ai/WebSearchToolCard"
import { isInternalHiddenContextSource } from "@/lib/studioGuards"
import { classifyToolArchetype } from "@/lib/toolParsers"
import { cn, formatDuration } from "@/lib/utils"
import { isWebToolVerb } from "@/lib/webSearchParser"
import type { ChatTimelineItem, ChatToolCall, ContextInjectionItem } from "@/types"

export type AgentLoopStepStatus = "running" | "success" | "error" | "awaiting_approval" | "pending"

export type AgentLoopStep =
  | { id: string; kind: "thinking"; text: string; streaming?: boolean; durationMs?: number }
  | { id: string; kind: "tool"; tool: ChatToolCall }
  | { id: string; kind: "note"; text: string; timestamp?: string }
  | { id: string; kind: "context"; context: ContextInjectionItem }
  | { id: string; kind: "steer"; text: string; timestamp?: string }
  | { id: string; kind: "action"; label: string; detail?: string; status?: AgentLoopStepStatus; durationMs?: number }

export interface AgentLoopSummary {
  title: string
  stepCount: number
  toolCount: number
  searchCount: number
  thinkingCount: number
  totalDurationMs: number
  hasError: boolean
  hasRunningTool: boolean
}

export interface AgentLoopFoldBlockProps {
  /** Ordered execution steps (reasoning, tools, notes, context, steer, worker actions). */
  steps: AgentLoopStep[]
  /** True while the agent loop is actively executing or streaming intermediate steps. */
  running?: boolean
  /** Optional explicit live action title override (e.g. from Worker detail view). */
  liveTitle?: string | null
  /** Honest elapsed duration in seconds while running (never ETA or percentage). */
  elapsedSec?: number
  /** Optional total duration override in milliseconds when completed. */
  totalDurationMs?: number
  /** Initial uncontrolled expansion state; defaults to false (collapsed). */
  defaultExpanded?: boolean
  /** Optional controlled expansion state. */
  expanded?: boolean
  /** Optional controlled expansion change callback. */
  onExpandedChange?: (expanded: boolean) => void
  /** Detail density for nested tool cards. */
  processMode?: ChatProcessMode
  /** Optional custom plugin tool renderer (decoupled from UiSlotRegistry). */
  renderPluginTool?: (tool: ChatToolCall) => ReactNode | null
  /** Optional callback to open a workspace file/diff from nested tool cards. */
  onOpenFile?: (
    path: string,
    opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
  ) => void
  className?: string
}

function extractHeadline(raw: string, maxLen = 52): string {
  const first = raw.split(/\r?\n/).map((l) => l.replace(/^[#>*\-\s`_]+/, "").replace(/[*_`]+/g, "").trim()).find(Boolean)
  return !first ? "" : first.length <= maxLen ? first : `${first.slice(0, maxLen - 1)}…`
}

function formatElapsed(sec: number, t: TFunction): string {
  const s = Math.max(0, Math.floor(sec))
  return s >= 60
    ? t("chatStream.elapsedMinutesSeconds", { minutes: Math.floor(s / 60), seconds: s % 60 })
    : t("chatStream.elapsedSeconds", { seconds: s })
}

/** Pure adapter converting TP-M1-04 Worker activity steps into reusable AgentLoopStep[]. */
export function mapWorkerStepsToLoopSteps(
  rawSteps: Array<{ kind: string; name?: string; status?: string; summary?: string; ts?: number }>,
): AgentLoopStep[] {
  return rawSteps.map((s, idx) => {
    const r = (s.status || "").toLowerCase()
    const status: AgentLoopStepStatus =
      r === "running" ? "running" : r === "error" || r === "failed" ? "error" : r === "awaiting_approval" ? "awaiting_approval" : r === "pending" ? "pending" : "success"
    return { id: `worker-step-${idx}-${s.ts ?? idx}`, kind: "action", label: s.name || s.kind || "step", detail: s.summary, status }
  })
}

/**
 * Splits an assistant turn timeline into ONE single `loopSteps` fold list and expanded
 * final `replyItems` (preserving chronological inline A2UI surfaces and media).
 */
export function partitionAssistantTimeline(orderedTimeline: ChatTimelineItem[]): {
  loopSteps: AgentLoopStep[]
  replyItems: ChatTimelineItem[]
} {
  let lastProc = -1
  for (let i = 0; i < orderedTimeline.length; i++) {
    const it = orderedTimeline[i]
    if (
      it.kind === "tool" || it.kind === "steer" ||
      (it.kind === "thinking" && it.text.trim().length > 0) ||
      (it.kind === "context" && !isInternalHiddenContextSource(it.context.source))
    ) lastProc = i
  }
  if (lastProc < 0) {
    return { loopSteps: [], replyItems: orderedTimeline.filter((it) => !(it.kind === "context" && isInternalHiddenContextSource(it.context.source))) }
  }
  const loopSteps: AgentLoopStep[] = []
  const replyItems: ChatTimelineItem[] = []
  for (let i = 0; i < orderedTimeline.length; i++) {
    const it = orderedTimeline[i]
    if (it.kind === "context") { if (!isInternalHiddenContextSource(it.context.source)) loopSteps.push({ id: it.id, kind: "context", context: it.context }) }
    else if (it.kind === "thinking") { if (it.text.trim()) loopSteps.push({ id: it.id, kind: "thinking", text: it.text }) }
    else if (it.kind === "tool") loopSteps.push({ id: it.id, kind: "tool", tool: it.tool })
    else if (it.kind === "steer") loopSteps.push({ id: it.id, kind: "steer", text: it.text, timestamp: it.timestamp })
    else if (it.kind === "a2ui" || it.kind === "media") replyItems.push(it)
    else if (it.kind === "text") {
      if (i < lastProc) { if (it.text.trim()) loopSteps.push({ id: it.id, kind: "note", text: it.text }) }
      else replyItems.push(it)
    }
  }
  return { loopSteps, replyItems }
}

export function deriveAgentLoopSummary(
  steps: AgentLoopStep[], running: boolean, t: TFunction, liveTitle?: string | null, totalDurationOverrideMs?: number,
): AgentLoopSummary {
  let toolCount = 0, searchCount = 0, thinkingCount = 0, actionCount = 0, durationAcc = 0, hasError = false
  let runningTool: ChatToolCall | null = null
  let runningAction: Extract<AgentLoopStep, { kind: "action" }> | null = null
  for (const step of steps) {
    if (step.kind === "tool") {
      toolCount++
      if (isWebToolVerb(step.tool.verb)) searchCount++
      if (step.tool.durationMs > 0) durationAcc += step.tool.durationMs
      if (step.tool.status === "error") hasError = true
      if (step.tool.status === "running") runningTool = step.tool
    } else if (step.kind === "thinking") {
      if (step.text.trim()) thinkingCount++
      if (step.durationMs && step.durationMs > 0) durationAcc += step.durationMs
    } else if (step.kind === "action") {
      actionCount++
      if (step.durationMs && step.durationMs > 0) durationAcc += step.durationMs
      if (step.status === "error") hasError = true
      if (step.status === "running") runningAction = step
    }
  }
  const hasRunningTool = Boolean(runningTool || runningAction)
  const isLive = running || hasRunningTool
  const totalTools = toolCount + actionCount
  const stepCount = totalTools || (thinkingCount > 0 ? thinkingCount : steps.length)
  let title = (liveTitle || "").trim()
  if (!title) {
    if (runningTool) {
      const cls = classifyToolArchetype(runningTool.verb, runningTool.rawName)
      const verb = cls.verbKey ? t(cls.verbKey) : runningTool.verb
      const target = (runningTool.target || "").trim()
      title = target ? t("tools.runningToolWithTarget", { verb, target: target.slice(0, 48) }) : t("tools.runningTool", { verb })
    } else if (runningAction) {
      title = runningAction.detail ? `${runningAction.label} · ${runningAction.detail.slice(0, 48)}` : runningAction.label
    } else if (isLive) {
      const last = steps[steps.length - 1]
      if (last?.kind === "thinking") {
        const hl = extractHeadline(last.text)
        title = hl ? `${t("thoughtChain.thinkingLive")} · ${hl}` : t("thoughtChain.thinkingLive")
      } else title = last ? t("thoughtChain.executingLive") : t("chatStream.thinkingAndExecuting")
    } else {
      title = thinkingCount > 0 ? t("thoughtChain.thinkingDone") : t("thoughtChain.executingDone")
    }
  }
  return { title, stepCount, toolCount: totalTools, searchCount, thinkingCount, totalDurationMs: totalDurationOverrideMs ?? durationAcc, hasError, hasRunningTool }
}

function ExplorationCluster({ tools, renderTool }: { tools: ChatToolCall[]; renderTool: (t: ChatToolCall) => ReactNode }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  let read = 0, grep = 0, glob = 0, kb = 0, dur = 0, active = false
  for (const tool of tools) {
    const a = classifyToolArchetype(tool.verb, tool.rawName).archetype
    if (a === "read" || a === "image") read++
    else if (a === "grep") grep++
    else if (a === "glob") glob++
    else if (a === "kb") kb++
    dur += tool.durationMs || 0
    if (tool.status === "running") active = true
  }
  const parts = [
    read > 0 && t("tools.exploredFiles", { count: read }),
    grep > 0 && t("tools.exploredSearches", { count: grep }),
    glob > 0 && t("tools.exploredGlobs", { count: glob }),
    kb > 0 && t("tools.exploredKb", { count: kb }),
  ].filter(Boolean) as string[]
  const label = t("tools.exploredGroup", { parts: parts.length > 0 ? parts.join(" · ") : t("tools.exploredFiles", { count: tools.length }) })
  return (
    <div className="my-0.5">
      <button type="button" data-testid="exploration-group-toggle" aria-expanded={open} onClick={() => setOpen((v) => !v)} className="flex w-full items-center gap-1.5 rounded-lg px-1.5 py-[3px] text-left text-[12.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
        {active ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : open ? <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" /> : <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />}
        <Compass className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <span className="min-w-0 flex-1 truncate">{label}</span>
        {dur > 0 && !active && <span className="shrink-0 font-mono text-[11px] tabular-nums text-[var(--ai4j-text-dim)]">{formatDuration(dur)}</span>}
      </button>
      {open && <div className="mt-0.5 ml-3 space-y-0.5 border-l border-[var(--ai4j-border-subtle)] pl-2.5">{tools.map((tool) => <div key={tool.id}>{renderTool(tool)}</div>)}</div>}
    </div>
  )
}

export function AgentLoopFoldBlock({
  steps, running = false, liveTitle, elapsedSec, totalDurationMs, defaultExpanded = false,
  expanded, onExpandedChange, processMode = "concise", renderPluginTool, onOpenFile, className,
}: AgentLoopFoldBlockProps) {
  const { t } = useTranslation()
  const summary = useMemo(() => deriveAgentLoopSummary(steps, running, t, liveTitle, totalDurationMs), [steps, running, t, liveTitle, totalDurationMs])
  const isLive = running || summary.hasRunningTool
  const [internalOpen, setInternalOpen] = useState(defaultExpanded)
  const userToggledRef = useRef(false)
  const prevLiveRef = useRef(isLive)

  useEffect(() => {
    const wasLive = prevLiveRef.current
    prevLiveRef.current = isLive
    if (expanded === undefined && !userToggledRef.current && wasLive && !isLive) setInternalOpen(false)
  }, [isLive, expanded])

  const open = expanded !== undefined ? expanded : internalOpen
  const toggleOpen = () => {
    userToggledRef.current = true
    if (expanded !== undefined) onExpandedChange?.(!expanded)
    else setInternalOpen((v) => !v)
  }

  const groupedEntries = useMemo(() => {
    type Entry = { kind: "step"; step: AgentLoopStep; isLast: boolean } | { kind: "exploration"; key: string; tools: ChatToolCall[] }
    const out: Entry[] = []
    let buf: ChatToolCall[] = []
    const flush = () => {
      if (buf.length >= 2) out.push({ kind: "exploration", key: `exp:${buf[0].id}:${buf.length}`, tools: buf })
      else if (buf.length === 1) out.push({ kind: "step", step: { id: buf[0].id, kind: "tool", tool: buf[0] }, isLast: false })
      buf = []
    }
    steps.forEach((step, idx) => {
      const isLast = idx === steps.length - 1
      if (step.kind === "tool" && !renderPluginTool?.(step.tool) && !isWebToolVerb(step.tool.verb) && classifyToolArchetype(step.tool.verb, step.tool.rawName).readOnlyExploration && step.tool.status !== "error") {
        buf.push(step.tool)
      } else { flush(); out.push({ kind: "step", step, isLast }) }
    })
    flush()
    return out
  }, [steps, renderPluginTool])

  if (steps.length === 0 && !isLive && !liveTitle) return null

  const nonSearchTools = Math.max(0, summary.toolCount - summary.searchCount)
  const metaParts: string[] = []
  if (summary.searchCount > 0) metaParts.push(t("thoughtChain.searchCountMeta", { count: summary.searchCount }))
  if (nonSearchTools > 0) metaParts.push(t("thoughtChain.stepCountMeta", { count: nonSearchTools }))
  if (isLive && elapsedSec !== undefined && elapsedSec > 0) metaParts.push(formatElapsed(elapsedSec, t))
  else if (!isLive && summary.totalDurationMs > 0) metaParts.push(formatDuration(summary.totalDurationMs))
  const canExpand = steps.length > 0

  return (
    <div data-testid="agent-loop-fold-block" data-running={isLive ? "true" : "false"} data-step-count={summary.stepCount} className={cn("my-1", className)}>
      <button
        type="button"
        data-testid="agent-loop-fold-toggle"
        disabled={!canExpand}
        aria-expanded={canExpand ? open : undefined}
        aria-label={t("thoughtChain.toggleGroup")}
        onClick={() => canExpand && toggleOpen()}
        className={cn(
          "group inline-flex max-w-full items-center gap-1.5 rounded-lg px-1.5 py-1 text-left text-[13px] transition-colors",
          canExpand && "cursor-pointer",
          summary.hasError && !isLive ? "text-rose-700 hover:bg-rose-500/10 dark:text-rose-300" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
        )}
      >
        {isLive ? (summary.hasRunningTool ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : <Sparkles className="h-3.5 w-3.5 shrink-0 animate-pulse text-[var(--ai4j-accent)]" />) : summary.hasError ? <AlertCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" /> : <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />}
        <span data-testid="agent-loop-fold-title" className="min-w-0 truncate font-medium">
          {isLive ? <Shimmer>{summary.title}</Shimmer> : summary.title}
        </span>
        {metaParts.length > 0 && <span className="shrink-0 font-mono text-[11.5px] font-normal tabular-nums text-[var(--ai4j-text-dim)]">· {metaParts.join(" · ")}</span>}
        {canExpand && (open ? <ChevronUp className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" /> : <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />)}
      </button>

      {open && canExpand && (
        <div data-testid="agent-loop-fold-body" className="mt-1 ml-1.5 max-h-[460px] space-y-1 overflow-y-auto border-l border-[var(--ai4j-border-subtle)] pl-3">
          {groupedEntries.map((entry) => {
            if (entry.kind === "exploration") {
              return <ExplorationCluster key={entry.key} tools={entry.tools} renderTool={(tool) => <ToolCallCard tool={tool} processMode={processMode} onOpenFile={onOpenFile} />} />
            }
            const { step, isLast } = entry
            if (step.kind === "thinking") {
              return (
                <div key={step.id} className="my-1 space-y-1">
                  <div className="flex items-center gap-1.5 text-[11.5px] font-medium text-[var(--ai4j-text-dim)]"><Brain className="h-3 w-3 shrink-0" /><span>{t("thoughtChain.thinkingContent")}</span></div>
                  <div className="pl-4 text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
                    <MarkdownRenderer content={step.text.trim()} streaming={Boolean(step.streaming || (isLive && isLast))} className="text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)] [&_p]:my-1 [&_ul]:my-1 [&_ol]:my-1 [&_strong]:font-semibold [&_strong]:text-[var(--ai4j-text-primary)]" />
                  </div>
                </div>
              )
            }
            if (step.kind === "context") return <ContextInjectionBlock key={step.id} block={step.context} />
            if (step.kind === "note") return <div key={step.id} className="my-1 pl-1 text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]"><MarkdownRenderer content={step.text} className="text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)] [&_p]:my-1" /></div>
            if (step.kind === "steer") {
              return (
                <div key={step.id} data-steer-anchor={step.id} className="my-1 flex items-start gap-1.5 rounded-lg border border-blue-200/70 bg-blue-50/60 px-2.5 py-1.5 text-[12px] text-blue-900 dark:border-blue-800/60 dark:bg-blue-500/12 dark:text-blue-200">
                  <MessageSquarePlus className="mt-0.5 h-3.5 w-3.5 shrink-0" /><span className="min-w-0 flex-1 whitespace-pre-wrap break-words">{step.text}</span>
                  {step.timestamp && <span className="shrink-0 font-mono text-[10.5px] opacity-70">{step.timestamp}</span>}
                </div>
              )
            }
            if (step.kind === "action") {
              return (
                <div key={step.id} className="flex items-center gap-1.5 rounded-md px-1.5 py-[3px] text-[12px] text-[var(--ai4j-text-secondary)]">
                  {step.status === "running" ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : step.status === "error" ? <AlertCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" /> : <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />}
                  <span className="shrink-0 font-medium">{step.label}</span>
                  {step.detail && <span className="min-w-0 flex-1 truncate font-mono text-[11.5px] text-[var(--ai4j-text-muted)]">· {step.detail}</span>}
                  {step.durationMs && step.durationMs > 0 ? <span className="shrink-0 font-mono text-[11px] tabular-nums text-[var(--ai4j-text-dim)]">{formatDuration(step.durationMs)}</span> : null}
                </div>
              )
            }
            const pluginNode = renderPluginTool?.(step.tool)
            if (pluginNode) return <div key={step.id}>{pluginNode}</div>
            if (isWebToolVerb(step.tool.verb)) return <WebSearchToolCard key={step.id} tool={step.tool} nested processMode={processMode} />
            return <ToolCallCard key={step.id} tool={step.tool} processMode={processMode} onOpenFile={onOpenFile} />
          })}
        </div>
      )}
    </div>
  )
}

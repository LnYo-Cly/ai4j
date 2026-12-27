import type { TFunction } from "i18next"
import { AlertCircle, Brain, CheckCircle2, ChevronDown, ChevronRight, Compass, Loader2, MessageSquarePlus } from "lucide-react"
import type { ReactNode } from "react"
import React, { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { ContextInjectionBlock, ToolCallCard, type ChatProcessMode } from "@/components/ai/AgentBlocks"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Shimmer } from "@/components/ai/Shimmer"
import { WebSearchToolCard } from "@/components/ai/WebSearchToolCard"
import { useLiveElapsedSec } from "@/hooks/useLiveElapsedSec"
import { isInternalHiddenContextSource } from "@/lib/studioGuards"
import { isTodoToolVerb } from "@/lib/todoHelpers"
import { classifyToolArchetype, tryParseJsonObject } from "@/lib/toolParsers"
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
export interface AgentLoopSummary { title: string; stepCount: number; toolCount: number; searchCount: number; thinkingCount: number; totalDurationMs: number; hasError: boolean; hasRunningTool: boolean }
export interface AgentLoopFoldBlockProps {
  steps: AgentLoopStep[]; running?: boolean; liveTitle?: string | null; elapsedSec?: number; totalDurationMs?: number
  defaultExpanded?: boolean; expanded?: boolean; onExpandedChange?: (expanded: boolean) => void; processMode?: ChatProcessMode
  renderPluginTool?: (tool: ChatToolCall) => ReactNode | null
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => void
  onOpenInLivePreview?: (path: string) => void
  className?: string
}

const WORKER_STATUS: Record<string, AgentLoopStepStatus> = { running: "running", error: "error", failed: "error", awaiting_approval: "awaiting_approval", pending: "pending" }
const headline = (raw: string, max = 52) => {
  const first = raw
    .split(/\r?\n/)
    .map((l) => l.replace(/^[#>*\-\s`_]+/, "").replace(/[*`]+/g, "").replace(/(?<![A-Za-z0-9])_+|_+(?![A-Za-z0-9])/g, "").trim())
    .find(Boolean)
  return !first ? "" : first.length <= max ? first : `${first.slice(0, max - 1)}…`
}
const fmtElapsed = (sec: number, t: TFunction) => {
  const s = Math.max(0, Math.floor(sec))
  return s >= 60 ? t("chatStream.elapsedMinutesSeconds", { minutes: Math.floor(s / 60), seconds: s % 60 }) : t("chatStream.elapsedSeconds", { seconds: s })
}

export function mapWorkerStepsToLoopSteps(rawSteps: Array<{ kind: string; name?: string; status?: string; summary?: string; ts?: number }>): AgentLoopStep[] {
  return rawSteps.map((s, idx) => {
    if ((s.kind || "").toLowerCase() === "thinking" && s.summary?.trim()) {
      return { id: `worker-step-${idx}-${s.ts ?? idx}`, kind: "thinking", text: s.summary, streaming: (s.status || "").toLowerCase() === "running" }
    }
    return { id: `worker-step-${idx}-${s.ts ?? idx}`, kind: "action", label: s.name || s.kind || "step", detail: s.summary, status: WORKER_STATUS[(s.status || "").toLowerCase()] ?? "success" }
  })
}

const dispatchTools = new Set(["harness_dispatch_worker", "worker", "harness_subagent_run", "subagent", "subagent_fork"])

export type AssistantTimelineSegment =
  | { kind: "dispatch"; id: string; tools: ChatToolCall[] }
  | { kind: "segment"; id: string; loopSteps: AgentLoopStep[]; replyItems: ChatTimelineItem[] }
  | { kind: "steer"; id: string; text: string; timestamp?: string }

const isHiddenContextItem = (it: ChatTimelineItem): boolean =>
  it.kind === "context" && isInternalHiddenContextSource(it.context.source)

const isTodoToolItem = (it: ChatTimelineItem): boolean =>
  it.kind === "tool" && (isTodoToolVerb(it.tool.verb) || isTodoToolVerb(it.tool.rawName))

function toProcessStep(it: ChatTimelineItem): AgentLoopStep | null {
  if (it.kind === "context" && !isHiddenContextItem(it)) return { id: it.id, kind: "context", context: it.context }
  if (it.kind === "thinking" && it.text.trim()) return { id: it.id, kind: "thinking", text: it.text }
  if (it.kind === "tool" && !isTodoToolItem(it)) return { id: it.id, kind: "tool", tool: it.tool }
  return null
}

function isVisibleReplyItem(it: ChatTimelineItem): boolean {
  if (it.kind === "a2ui" || it.kind === "media") return true
  return it.kind === "text" && it.text.trim().length > 0
}

export function partitionAssistantTimeline(
  timeline: ChatTimelineItem[],
  _options?: { promoteLastNoteIfNoReply?: boolean },
): { loopSteps: AgentLoopStep[]; replyItems: ChatTimelineItem[] } {
  const loopSteps: AgentLoopStep[] = []
  const replyItems: ChatTimelineItem[] = []
  for (const it of timeline) {
    const step = toProcessStep(it)
    if (step) loopSteps.push(step)
    else if (isVisibleReplyItem(it)) replyItems.push(it)
  }
  return { loopSteps, replyItems }
}

export function segmentAssistantTimeline(
  timeline: ChatTimelineItem[],
  _options?: { streaming?: boolean },
): AssistantTimelineSegment[] {
  const segments: AssistantTimelineSegment[] = []
  let loopSteps: AgentLoopStep[] = []
  let replyItems: ChatTimelineItem[] = []
  let segIdx = 0

  const flush = () => {
    if (loopSteps.length === 0 && replyItems.length === 0) return
    segments.push({ kind: "segment", id: `seg-${segIdx++}`, loopSteps, replyItems })
    loopSteps = []
    replyItems = []
  }

  for (const item of timeline) {
    if (item.kind === "steer") {
      flush()
      if (item.text.trim()) {
        segments.push({ kind: "steer", id: item.id, text: item.text.trim(), timestamp: item.timestamp })
      }
      continue
    }
    if (item.kind === "tool" && dispatchTools.has((item.tool.rawName || item.tool.verb).trim().toLowerCase())) {
      flush()
      const previous = segments[segments.length - 1]
      if (previous?.kind === "dispatch") previous.tools.push(item.tool)
      else segments.push({ kind: "dispatch", id: item.id, tools: [item.tool] })
      continue
    }
    const step = toProcessStep(item)
    if (step) {
      if (replyItems.length > 0) flush()
      loopSteps.push(step)
      continue
    }
    if (isVisibleReplyItem(item)) {
      replyItems.push(item)
    }
  }
  flush()
  return segments
}

export function deriveAgentLoopSummary(steps: AgentLoopStep[], running: boolean, t: TFunction, liveTitle?: string | null, totalDurationOverrideMs?: number): AgentLoopSummary {
  const c = { tools: 0, searches: 0, thinking: 0, actions: 0, dur: 0, err: false }
  let runTool: ChatToolCall | null = null
  let runAct: Extract<AgentLoopStep, { kind: "action" }> | null = null
  for (const s of steps) {
    if (s.kind === "tool") {
      c.tools++
      if (isWebToolVerb(s.tool.verb)) c.searches++
      if (s.tool.durationMs > 0) c.dur += s.tool.durationMs
      if (s.tool.status === "error") c.err = true
      if (s.tool.status === "running") runTool = s.tool
    } else if (s.kind === "thinking") {
      if (s.text.trim()) c.thinking++
      if (s.durationMs && s.durationMs > 0) c.dur += s.durationMs
    } else if (s.kind === "action") {
      c.actions++
      if (s.durationMs && s.durationMs > 0) c.dur += s.durationMs
      if (s.status === "error") c.err = true
      if (s.status === "running") runAct = s
    }
  }
  const hasRunningTool = Boolean(runTool || runAct)
  const isLive = running || hasRunningTool
  const totalTools = c.tools + c.actions
  let title = (liveTitle || "").trim()
  if (!title) {
    if (runTool) {
      const cls = classifyToolArchetype(runTool.verb, runTool.rawName)
      const verb = cls.verbKey ? t(cls.verbKey) : runTool.verb
      const tgt = /^harness_\w+$/i.test(runTool.target) ? "" : (runTool.target || "").trim()
      title = tgt ? t("tools.runningToolWithTarget", { verb, target: tgt.slice(0, 48) }) : t("tools.runningTool", { verb })
    } else if (runAct) title = runAct.detail ? `${runAct.label} ${runAct.detail.slice(0, 48)}` : runAct.label
    else if (isLive) {
      const last = steps[steps.length - 1]
      const hl = last?.kind === "thinking" ? headline(last.text) : ""
      title = last?.kind === "thinking" ? (hl ? `${t("thoughtChain.thinkingLive")} ${hl}` : t("thoughtChain.thinkingLive")) : t(last ? "thoughtChain.executingLive" : "chatStream.thinkingAndExecuting")
    } else title = t(c.thinking > 0 ? "thoughtChain.thinkingDone" : "thoughtChain.executingDone")
  }
  return { title, stepCount: totalTools || (c.thinking > 0 ? c.thinking : steps.length), toolCount: totalTools, searchCount: c.searches, thinkingCount: c.thinking, totalDurationMs: totalDurationOverrideMs ?? c.dur, hasError: c.err, hasRunningTool }
}

type ClusterKind = "explore" | "gitShow" | "wait"

function clusterKind(tool: ChatToolCall): ClusterKind | null {
  if (tool.status === "error" || tool.status === "awaiting_approval" || tool.diff?.patch || isWebToolVerb(tool.verb)) return null
  const cls = classifyToolArchetype(tool.verb, tool.rawName)
  if (cls.readOnlyExploration) return "explore"
  if (cls.verbKey === "tools.verbs.harness_worker_wait") return "wait"
  if (cls.verbKey !== "tools.verbs.bash") return null
  const args = tryParseJsonObject(tool.arguments)
  const command = args?.command ?? args?.cmd ?? tool.target
  // Only plain git show invocations. Keep compound commands and output redirection visible.
  return typeof command === "string" && /^git[ \t]+show(?:[ \t]+[\w./:@~^=-]+)*$/.test(command.trim())
    && !command.includes("--output") ? "gitShow" : null
}

function ExplorationCluster({ kind, tools, renderTool }: { kind: ClusterKind; tools: ChatToolCall[]; renderTool: (t: ChatToolCall) => ReactNode }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const counts = { read: 0, grep: 0, glob: 0, kb: 0, mcp: 0 }
  let dur = 0
  let active = false
  for (const tool of tools) {
    const a = classifyToolArchetype(tool.verb, tool.rawName).archetype
    if (a === "read" || a === "image") counts.read++
    else if (a === "grep" || a === "glob" || a === "kb" || a === "mcp") counts[a]++
    dur += tool.durationMs || 0
    if (tool.status === "running") active = true
  }
  const parts = [counts.read > 0 && t("tools.exploredFiles", { count: counts.read }), counts.grep > 0 && t("tools.exploredSearches", { count: counts.grep }), counts.glob > 0 && t("tools.exploredGlobs", { count: counts.glob }), counts.kb > 0 && t("tools.exploredKb", { count: counts.kb }), counts.mcp > 0 && t("tools.mcpLists", { count: counts.mcp })].filter(Boolean) as string[]
  const label = kind === "explore" ? t("tools.exploredGroup", { parts: parts.join(" / ") })
    : t(kind === "gitShow" ? "tools.gitShowGroup" : "tools.workerWaitGroup", { count: tools.length })
  return (
    <div className="my-0.5">
      <button type="button" data-cluster={kind} data-testid="exploration-group-toggle" aria-expanded={open} onClick={() => setOpen((v) => !v)} className="ai4j-interactive flex w-full cursor-pointer items-center gap-1.5 rounded-lg px-1.5 py-[3px] text-left text-[12px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]">
        {active ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : <ChevronRight className={cn("h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] transition-transform duration-150", open && "rotate-90")} />}
        <Compass className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <span className="min-w-0 flex-1 truncate">{label}</span>
        {dur > 0 && !active && <span className="shrink-0 font-mono text-[12px] tabular-nums text-[var(--ai4j-text-dim)]">{formatDuration(dur)}</span>}
      </button>
      {open && <div className="ai4j-collapse-in mt-0.5 ml-3 space-y-0.5 border-l border-[var(--ai4j-border-subtle)] pl-2.5">{tools.map((tool) => <div key={tool.id}>{renderTool(tool)}</div>)}</div>}
    </div>
  )
}

export function ThinkingStepItem({
  text,
  streaming = false,
  durationMs,
  defaultOpen = false,
}: {
  text: string
  streaming?: boolean
  durationMs?: number
  defaultOpen?: boolean
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(defaultOpen)
  const trimmed = text.trim()
  const preview = useMemo(() => headline(trimmed, 72), [trimmed])

  return (
    <div className="my-0.5">
      <button
        type="button"
        data-testid="thinking-step-toggle"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
        className="ai4j-interactive flex w-full cursor-pointer items-center gap-1.5 rounded-lg px-1.5 py-[3px] text-left text-xs text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"
      >
        <ChevronRight className={cn("h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] transition-transform duration-150", open && "rotate-90")} />
        <Brain className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <span className="shrink-0 font-medium">{t("thoughtChain.thinkingContent")}</span>
        {!open && preview ? (
          <span className="min-w-0 flex-1 truncate text-[var(--ai4j-text-dim)]">{preview}</span>
        ) : (
          <span className="min-w-0 flex-1" />
        )}
        {(durationMs ?? 0) > 0 && (
          <span className="shrink-0 font-mono text-xs tabular-nums text-[var(--ai4j-text-dim)]">{formatDuration(durationMs!)}</span>
        )}
      </button>
      {open && (
        <div
          data-testid="thinking-step-body"
          className="ai4j-collapse-in mt-1 ml-3 border-l border-[var(--ai4j-border-subtle)] pl-3 text-[13px] leading-relaxed text-[var(--ai4j-text-muted)]"
        >
          <MarkdownRenderer
            content={trimmed}
            streaming={streaming}
            className="text-[13px] leading-relaxed text-[var(--ai4j-text-muted)] [&_p]:my-1 [&_ul]:my-1 [&_ol]:my-1 [&_strong]:font-semibold [&_strong]:text-[var(--ai4j-text-primary)]"
          />
        </div>
      )}
    </div>
  )
}

const AgentLoopMetaLabel = React.memo(function AgentLoopMetaLabel({
  searchCount,
  isLive,
  elapsedSec,
  totalDurationMs,
}: {
  searchCount: number
  isLive: boolean
  elapsedSec?: number
  totalDurationMs: number
}) {
  const { t } = useTranslation()
  const liveElapsedSec = useLiveElapsedSec(isLive, elapsedSec)
  const metaParts = [
    searchCount > 0 && t("thoughtChain.searchCountMeta", { count: searchCount }),
    isLive && liveElapsedSec > 0 ? fmtElapsed(liveElapsedSec, t) : !isLive && totalDurationMs > 0 ? formatDuration(totalDurationMs) : null,
  ].filter(Boolean) as string[]
  if (metaParts.length === 0) return null
  return <span className="shrink-0 font-mono text-xs font-normal tabular-nums text-[var(--ai4j-text-dim)]"> {metaParts.join(" / ")}</span>
})

export function AgentLoopFoldBlock(props: AgentLoopFoldBlockProps) {
  // Changing the preference resets nested defaults. Streaming updates preserve manual choices.
  return <AgentLoopContent key={props.processMode ?? "concise"} {...props} />
}

function AgentLoopContent({ steps, running = false, liveTitle, elapsedSec, totalDurationMs, defaultExpanded, expanded, onExpandedChange, processMode = "concise", renderPluginTool, onOpenFile, onOpenInLivePreview, className }: AgentLoopFoldBlockProps) {
  const { t } = useTranslation()
  const summary = useMemo(() => deriveAgentLoopSummary(steps, running, t, liveTitle, totalDurationMs), [steps, running, t, liveTitle, totalDurationMs])
  const isLive = running || summary.hasRunningTool
  const dense = processMode === "concise" || processMode === "standard"
  const needsAttention = summary.hasError || steps.some((s) =>
    (s.kind === "tool" ? s.tool.status : s.kind === "action" ? s.status : null) === "awaiting_approval")
  const [internalOpen, setInternalOpen] = useState(defaultExpanded ?? (processMode !== "concise" || needsAttention))
  const userToggledRef = useRef(false)
  const prevLiveRef = useRef(isLive)

  useEffect(() => {
    const wasLive = prevLiveRef.current
    prevLiveRef.current = isLive
    if (expanded !== undefined || userToggledRef.current) return
    if (needsAttention && defaultExpanded === undefined) setInternalOpen(true)
    else if (wasLive && !isLive && processMode === "concise") setInternalOpen(false)
  }, [isLive, expanded, needsAttention, defaultExpanded, processMode])

  const open = expanded !== undefined ? expanded : internalOpen
  const toggleOpen = () => {
    userToggledRef.current = true
    if (expanded !== undefined) onExpandedChange?.(!expanded)
    else setInternalOpen((v) => !v)
  }

  const grouped = useMemo(() => {
    type Entry = { kind: "step"; step: AgentLoopStep; isLast: boolean } | { kind: "exploration"; cluster: ClusterKind; key: string; tools: ChatToolCall[] }
    const out: Entry[] = []
    let buf: ChatToolCall[] = []
    let cluster: ClusterKind | null = null
    const flush = () => {
      if (cluster && buf.length >= 2) out.push({ kind: "exploration", cluster, key: `exp:${buf[0].id}`, tools: buf })
      else if (buf.length === 1) out.push({ kind: "step", step: { id: buf[0].id, kind: "tool", tool: buf[0] }, isLast: false })
      buf = []
    }
    steps.forEach((step, idx) => {
      const next = dense && step.kind === "tool" && !renderPluginTool?.(step.tool) ? clusterKind(step.tool) : null
      if (next && step.kind === "tool") {
        if (next !== cluster) flush()
        cluster = next
        buf.push(step.tool)
      } else {
        flush()
        out.push({ kind: "step", step, isLast: idx === steps.length - 1 })
      }
    })
    flush()
    return out
  }, [steps, dense, renderPluginTool])

  if (steps.length === 0 && !isLive && !liveTitle) return null
  const canExpand = steps.length > 0

  return (
    <div data-testid="agent-loop-fold-block" data-running={isLive ? "true" : "false"} data-step-count={summary.stepCount} className={cn("my-1 min-w-0", className)}>
      <button type="button" data-testid="agent-loop-fold-toggle" disabled={!canExpand} aria-expanded={canExpand ? open : undefined} aria-label={t("thoughtChain.toggleGroup")} onClick={() => canExpand && toggleOpen()} className={cn("ai4j-interactive group inline-flex max-w-full items-center gap-1.5 rounded-lg px-1.5 py-1 text-left text-[13px]", canExpand && "cursor-pointer", summary.hasError && !isLive ? "text-rose-700 hover:bg-rose-500/10 dark:text-rose-300" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")}>
        {isLive ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : summary.hasError ? <AlertCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" /> : <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />}
        <span data-testid="agent-loop-fold-title" className="min-w-0 truncate font-medium">{isLive ? <Shimmer>{summary.title}</Shimmer> : summary.title}</span>
        <AgentLoopMetaLabel searchCount={summary.searchCount} isLive={isLive} elapsedSec={elapsedSec} totalDurationMs={summary.totalDurationMs} />
        {canExpand && <ChevronDown className={cn("h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] transition-transform duration-150", open && "rotate-180")} />}
      </button>
      {open && canExpand && (
        <div data-testid="agent-loop-fold-body" className="ai4j-collapse-in mt-1.5 ml-1.5 space-y-1.5 border-l border-[var(--ai4j-border-subtle)] pl-3.5">
          {grouped.map((entry) => {
            if (entry.kind === "exploration") return <ExplorationCluster kind={entry.cluster} key={entry.key} tools={entry.tools} renderTool={(tool) => <ToolCallCard tool={tool} processMode={processMode} onOpenFile={onOpenFile} onOpenInLivePreview={onOpenInLivePreview} />} />
            const { step, isLast } = entry
            if (step.kind === "thinking") return <ThinkingStepItem defaultOpen={processMode === "expanded"} key={step.id} text={step.text} streaming={Boolean(step.streaming || (isLive && isLast))} durationMs={step.durationMs} />
            if (step.kind === "context") return <ContextInjectionBlock defaultOpen={processMode === "expanded"} key={step.id} block={step.context} />
            if (step.kind === "note") return <div key={step.id} className="my-1 pl-1 text-[13px] leading-relaxed text-[var(--ai4j-text-muted)]"><MarkdownRenderer content={step.text} className="text-[13px] leading-relaxed text-[var(--ai4j-text-muted)] [&_p]:my-1" /></div>
            if (step.kind === "steer") return <div key={step.id} data-steer-anchor={step.id} className="my-1 flex items-start gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] px-2.5 py-1.5 text-[13px] text-[var(--ai4j-text-primary)]"><MessageSquarePlus className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" /><span className="min-w-0 flex-1 whitespace-pre-wrap break-words">{step.text}</span>{step.timestamp && <span className="shrink-0 font-mono text-xs text-[var(--ai4j-text-dim)]">{step.timestamp}</span>}</div>
            if (step.kind === "action") return <div key={step.id} className="flex min-w-0 items-center gap-1.5 overflow-hidden rounded-md px-1.5 py-[3px] text-[12px] text-[var(--ai4j-text-secondary)]">{step.status === "running" ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : step.status === "error" ? <AlertCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" /> : <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />}<span title={step.label} className="min-w-0 flex-1 truncate font-medium">{step.label}</span>{step.detail && <span title={step.detail} className="max-w-[35%] shrink-0 truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">{step.detail}</span>}{step.durationMs && step.durationMs > 0 ? <span className="shrink-0 font-mono text-[12px] tabular-nums text-[var(--ai4j-text-dim)]">{formatDuration(step.durationMs)}</span> : null}</div>
            const pluginNode = renderPluginTool?.(step.tool)
            return pluginNode ? <div key={step.id}>{pluginNode}</div> : isWebToolVerb(step.tool.verb) ? <WebSearchToolCard key={step.id} tool={step.tool} nested processMode={processMode} /> : <ToolCallCard key={step.id} tool={step.tool} processMode={processMode} onOpenFile={onOpenFile} onOpenInLivePreview={onOpenInLivePreview} />
          })}
        </div>
      )}
    </div>
  )
}

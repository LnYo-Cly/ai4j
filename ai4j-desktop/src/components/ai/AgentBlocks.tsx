import {
  Bot, ChevronRight, ChevronUp, Code2, Cpu, FileText, Layers, Loader2,
  Puzzle, ShieldCheck, Sparkles, Terminal, Users, Wrench, XCircle,
} from "lucide-react"
import { type KeyboardEvent, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Shimmer } from "@/components/ai/Shimmer"
import { TodoToolCard } from "@/components/ai/TodoToolCard"
import { BuiltInToolDetailCard } from "@/components/ai/tools/BuiltInToolCards"
import { TerminalToolCard } from "@/components/ai/tools/TerminalToolCard"
import { computeDiffStats, detectLanguage, ExpandedAgentRosterCard, parseJsonSafe, tryParseSubagentRoster, UnifiedDiffView } from "@/components/ai/UnifiedDiffView"
import { WebSearchToolCard } from "@/components/ai/WebSearchToolCard"
import { parseFileRef, WorkspaceFileIcon } from "@/components/ui/file-icon"
import { formatPluginCollapsedSubtitle } from "@/lib/pluginToolParser"
import { isTodoToolVerb } from "@/lib/todoHelpers"
import { classifyToolArchetype } from "@/lib/toolParsers"
import { cn, formatDuration } from "@/lib/utils"
import { isWebToolVerb } from "@/lib/webSearchParser"
import type { ChatToolCall } from "@/types"

export { UnifiedDiffView }
export type ChatProcessMode = "concise" | "standard" | "detailed" | "expanded"
export interface ParsedContextBlock { source: string; body: string; supersedes: boolean }

const TERMINAL_VERBS = new Set(["bash", "shell", "run_command", "jobstart"])
const DIFF_VERBS = new Set(["edit", "edit_file", "apply_patch"])
const FILE_VERBS = new Set(["read", "read_file", "write", "write_file"])
const AGENT_VERBS = new Set(["subagent", "agent_list", "teamrun", "worker", "reviewer"])
const TOOL_ICON_RULES: Array<[RegExp, typeof Wrench, string]> = [
  [/^(subagent|agent_list)$/, Bot, "text-violet-500 dark:text-violet-400"],
  [/^teamrun$/, Users, "text-[var(--ai4j-accent)]"],
  [/^(worker|reviewer)$/, Cpu, "text-emerald-600 dark:text-emerald-400"],
  [/^harness/, ShieldCheck, "text-emerald-600 dark:text-emerald-400"],
  [/run_?code|ptc/, Code2, "text-indigo-500 dark:text-indigo-400"],
  [/bash|shell|run|exec/, Terminal, "text-[var(--ai4j-text-dim)]"],
  [/skill/, Sparkles, "text-violet-500 dark:text-violet-400"],
]
const firstLine = (text: string, max = 140) => {
  const flat = text.replace(/\r/g, "").replace(/\s+/g, " ").trim()
  return flat.length <= max ? flat : `${flat.slice(0, max - 1)}…`
}
const strProp = (obj: Record<string, unknown> | null, ...keys: string[]) =>
  keys.map((k) => obj?.[k]).find((v): v is string => typeof v === "string" && v.length > 0) || ""

export function splitContextInjections(rawText: string): { contexts: ParsedContextBlock[]; cleanText: string } {
  if (!rawText || !rawText.includes("<context")) return { contexts: [], cleanText: rawText }
  const contexts: ParsedContextBlock[] = []
  const push = (src: unknown, inner: unknown, suffix = "") => {
    const source = String(src || "context").trim()
    const body = String(inner || "").trim()
    if (body) contexts.push({ source, body: `${body}${suffix}`, supersedes: /time|mode|snapshot/i.test(source) })
    return ""
  }
  const cleanText = rawText
    .replace(/<context(?:\s+source=["']([^"']+)["'])?[^>]*>([\s\S]*?)<\/context>/gi, (_m, s, i) => push(s, i))
    .replace(/<context(?:\s+source=["']([^"']+)["'])?[^>]*>([\s\S]*)$/i, (_m, s, i) => push(s, i, "…"))
    .trim()
  return { contexts, cleanText }
}

export function ContextInjectionBlock({ block, defaultOpen = false }: { block: ParsedContextBlock; defaultOpen?: boolean }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(defaultOpen)
  const Chevron = open ? ChevronUp : ChevronRight
  return (
    <div className="my-0.5">
      <button type="button" onClick={() => setOpen((v) => !v)} className="group flex w-full cursor-pointer items-center gap-1.5 rounded-md px-1 py-[3px] text-left text-[12.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]">
        <Chevron className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <Layers className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <span className="shrink-0 font-medium text-[var(--ai4j-text-muted)]">{t("agentBlocks.contextInjection")}</span>
        <span className="shrink-0 text-[var(--ai4j-border-strong)]">·</span>
        <span className="truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">{block.source}</span>
      </button>
      {open && (
        <div className="mt-1 mb-2 ml-5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2.5 text-[12px] leading-relaxed">
          {block.supersedes && <div className="mb-1 text-[11px] font-medium text-[var(--ai4j-text-dim)]">{t("agentBlocks.supersedesSnapshot")}</div>}
          <div className="mb-1 font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">{block.source}</div>
          <pre className="max-h-56 overflow-auto whitespace-pre-wrap break-words font-mono text-[12px] text-[var(--ai4j-text-secondary)]">{block.body}</pre>
        </div>
      )}
    </div>
  )
}

function ToolIcon({ verb, rawName, target }: { verb: string; rawName?: string; target?: string }) {
  if (classifyToolArchetype(verb, rawName).archetype === "plugin") return <Puzzle className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
  const l = (verb || "").toLowerCase()
  const hit = TOOL_ICON_RULES.find(([re]) => re.test(l))
  if (hit) {
    const Icon = hit[1]
    return <Icon className={cn("h-3.5 w-3.5 shrink-0", hit[2])} />
  }
  if (/read|write|edit|patch/.test(l)) return target ? <WorkspaceFileIcon fileName={target} className="h-3.5 w-3.5 shrink-0" /> : <FileText className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
  return <Wrench className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
}

export function ToolCallCard({ tool, processMode = "concise", onOpenFile }: {
  tool: ChatToolCall
  processMode?: ChatProcessMode
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => void
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(processMode === "expanded")
  const lower = (tool.verb || "").toLowerCase()
  const parsedArgs = useMemo(() => parseJsonSafe(tool.arguments), [tool.arguments])
  const rosterRows = useMemo(() => tryParseSubagentRoster(tool.rawOutput), [tool.rawOutput])
  const diffStats = useMemo(() => computeDiffStats(tool.diff?.patch), [tool.diff?.patch])
  const archetype = useMemo(() => classifyToolArchetype(tool.verb, tool.rawName), [tool.verb, tool.rawName])
  const isTerminal = TERMINAL_VERBS.has(lower)
  const isFile = Boolean(tool.diff?.patch) || DIFF_VERBS.has(lower) || FILE_VERBS.has(lower)
  const isAgent = AGENT_VERBS.has(lower)
  const commandText = strProp(parsedArgs, "command", "cmd") || (isTerminal ? tool.target || "" : "")
  const commandDesc = strProp(parsedArgs, "description", "toolSummary")
  const commandCwd = strProp(parsedArgs, "cwd") || undefined
  const filePath = tool.diff?.file || strProp(parsedArgs, "path", "file_path") || (isFile ? tool.target : undefined)
  const parsedFile = useMemo(() => (filePath ? parseFileRef(filePath) : null), [filePath])
  const lineBounds = useMemo(() => {
    const rs = parsedArgs?.start_line ?? parsedArgs?.startLine ?? parsedArgs?.StartLine ?? parsedArgs?.offset
    const re = parsedArgs?.end_line ?? parsedArgs?.endLine ?? parsedArgs?.EndLine
    const startLine = typeof rs === "number" ? rs : undefined
    const endLine = typeof re === "number" ? re : undefined
    return { startLine, endLine, label: startLine !== undefined && endLine !== undefined ? `#L${startLine}-${endLine}` : startLine !== undefined ? `#L${startLine}` : "" }
  }, [parsedArgs])

  if (isWebToolVerb(tool.verb)) return <WebSearchToolCard tool={tool} processMode={processMode} />
  if (isTodoToolVerb(tool.verb)) return <TodoToolCard tool={tool} processMode={processMode} />

  const hasDetails = Boolean(tool.rawOutput || tool.arguments || tool.summary || tool.diff?.patch || commandText)
  const label = archetype.verbKey ? t(archetype.verbKey) : tool.verb
  const subtitle = archetype.archetype === "plugin" ? formatPluginCollapsedSubtitle(tool) || tool.target || tool.summary || "" : isTerminal ? commandDesc || firstLine(commandText || tool.target || tool.summary || "", 120) : rosterRows ? t("agentBlocks.agentCount", { count: rosterRows.length }) : parsedFile ? parsedFile.basename : tool.target || tool.summary || ""
  const isError = tool.status === "error"
  const Chevron = open ? ChevronUp : ChevronRight
  const onRowKey = (e: KeyboardEvent) => {
    if (!hasDetails || (e.key !== "Enter" && e.key !== " ")) return
    e.preventDefault()
    setOpen((v) => !v)
  }

  return (
    <div className="my-0.5">
      <div role={hasDetails ? "button" : undefined} tabIndex={hasDetails ? 0 : undefined} onClick={() => hasDetails && setOpen((v) => !v)} onKeyDown={onRowKey} className={cn("group flex w-full items-center gap-1.5 rounded-md px-1.5 py-[3.5px] text-left text-[12.5px] transition-colors", isError ? "bg-rose-500/10 text-rose-700 hover:bg-rose-500/15 dark:text-rose-300" : "hover:bg-[var(--ai4j-alpha-subtle)]", hasDetails && "cursor-pointer")}>
        {hasDetails ? <Chevron className={cn("h-3.5 w-3.5 shrink-0", isError ? "text-rose-500" : "text-[var(--ai4j-text-dim)]")} /> : <span className="w-3.5 shrink-0" />}
        {isFile && parsedFile ? (
          <>
            {tool.status === "running" ? <Shimmer className="shrink-0 font-normal">{label}</Shimmer> : <span className={cn("shrink-0", isError ? "font-medium text-rose-700 dark:text-rose-300" : "text-[var(--ai4j-text-muted)]")}>{label}</span>}
            <WorkspaceFileIcon fileName={parsedFile.basename} className="h-3.5 w-3.5 shrink-0" />
            {onOpenFile ? (
              <button
                type="button"
                onClick={(e) => {
                  e.stopPropagation()
                  onOpenFile(parsedFile.path, { startLine: lineBounds.startLine, endLine: lineBounds.endLine, diffPatch: tool.diff?.patch, preferDiff: Boolean(tool.diff?.patch) })
                }}
                title={t("agentBlocks.openInDockTip", { target: `${parsedFile.path}${lineBounds.label ? ` ${lineBounds.label}` : ""}` })}
                className={cn("min-w-0 cursor-pointer truncate text-[12.5px] font-medium hover:underline", isError ? "text-rose-700 dark:text-rose-300" : "text-[var(--ai4j-text-primary)] hover:text-[var(--ai4j-accent)]")}
              >{parsedFile.basename}</button>
            ) : <span className="min-w-0 truncate text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">{parsedFile.basename}</span>}
          </>
        ) : (
          <>
            {!isTerminal && <ToolIcon verb={tool.verb} rawName={tool.rawName} target={filePath} />}
            {tool.status === "running" ? <Shimmer className="shrink-0 font-medium">{label}</Shimmer> : <span className={cn("shrink-0 font-medium", isError ? "text-rose-700 dark:text-rose-300" : isAgent ? "text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-secondary)]")}>{label}</span>}
            {subtitle && <><span className={cn("shrink-0", isError ? "text-rose-400" : "text-[var(--ai4j-border-strong)]")}>·</span><span className={cn("min-w-0 truncate font-mono text-[12px]", isError ? "text-rose-700 dark:text-rose-300" : "text-[var(--ai4j-text-muted)]")}>{subtitle}</span></>}
          </>
        )}
        {lineBounds.label && <span className={cn("shrink-0 font-mono text-[11.5px]", isError ? "text-rose-500" : "text-[var(--ai4j-text-dim)]")}>{lineBounds.label}</span>}
        {(diffStats.added > 0 || diffStats.removed > 0) && <span className="inline-flex shrink-0 items-center gap-1 font-mono text-[11.5px] font-medium tabular-nums"><span className="text-emerald-600 dark:text-emerald-400">+{diffStats.added}</span><span className="text-rose-500 dark:text-rose-400">-{diffStats.removed}</span></span>}
        <span className="min-w-2 flex-1" />
        {tool.status === "running" || tool.status === "awaiting_approval" ? <span className="inline-flex shrink-0 items-center gap-1 text-[11px] text-[var(--ai4j-accent)]"><Loader2 className="h-3 w-3 animate-spin" />{tool.status === "awaiting_approval" ? <span>{t("agentBlocks.awaitingApproval")}</span> : <Shimmer variant="blue" duration={1.8}>{t("agentBlocks.running")}</Shimmer>}</span> : isError ? <XCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" /> : null}
        {tool.durationMs > 0 && <span className={cn("shrink-0 font-mono text-[11px]", isError ? "text-rose-600 dark:text-rose-400" : "text-[var(--ai4j-text-dim)]")}>{formatDuration(tool.durationMs)}</span>}
      </div>
      {open && hasDetails && (
        <div className="mt-1.5 mb-2.5 ml-5">
          {tool.diff?.patch ? <UnifiedDiffView file={filePath} patch={tool.diff.patch} onOpenInDock={parsedFile && onOpenFile ? () => onOpenFile(parsedFile.path, { diffPatch: tool.diff?.patch, preferDiff: true }) : undefined} />
            : isTerminal && commandText ? <TerminalToolCard command={commandText} cwd={commandCwd} output={tool.rawOutput || tool.summary} summary={tool.summary} status={tool.status} />
            : rosterRows ? <ExpandedAgentRosterCard rows={rosterRows} />
            : <BuiltInToolDetailCard tool={tool} filePath={parsedFile?.path || filePath} startLine={lineBounds.startLine} language={detectLanguage(parsedFile?.path || filePath)} onOpenFile={onOpenFile} />}
        </div>
      )}
    </div>
  )
}
